package org.intfar.tumble.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Just enough HTTP/1.1 for the {@link Api}: one request per connection, with firm
 * limits on size, time and the number of clients, so a misbehaving one can't tie up
 * the phone.
 */
public final class HttpServer {
    static final int MAX_HEAD_BYTES = 8 * 1024;
    static final int MAX_BODY_BYTES = 16 * 1024;
    private static final int READ_TIMEOUT_MS = 5_000;
    private static final long REQUEST_TIMEOUT_MS = 10_000;
    private static final int REFUSAL_TIMEOUT_MS = 100;

    private static final class BadRequest extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;

        BadRequest(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final Api api;
    private final ServerSocket socket = new ServerSocket();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            4, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(8));

    /** Starts listening on every network interface. Use port 0 for any free one. */
    public HttpServer(int port, Api api) throws IOException {
        this.api = api;
        workers.allowCoreThreadTimeOut(true);
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(port));
        } catch (IOException e) {
            stop();
            throw e;
        }
        Thread acceptor = new Thread(this::acceptLoop, "rest-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    public int port() {
        return socket.getLocalPort();
    }

    public void stop() {
        closeQuietly();
        workers.shutdownNow();
    }

    private void closeQuietly() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing useful can be done about a failed close.
        }
    }

    private void acceptLoop() {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                try {
                    workers.execute(() -> serve(client));
                } catch (RejectedExecutionException e) {
                    refuse(client);
                }
            } catch (IOException e) {
                // Closed by stop(), or one connection failed. Don't spin if it repeats.
                pause();
            }
        }
    }

    /** Says that too many are waiting. Everyone else waits for this, so it's brief. */
    private static void refuse(Socket client) throws IOException {
        try (Socket connection = client) {
            connection.setSoTimeout(REFUSAL_TIMEOUT_MS);
            write(connection.getOutputStream(),
                    Response.error(503, "Too many requests at once. Try again."));
            connection.shutdownOutput();
            // Closing with a request still unread could discard the answer.
            connection.getInputStream().read(new byte[MAX_HEAD_BYTES]);
        } catch (SocketTimeoutException ignored) {
            // It sent nothing.
        }
    }

    private static void pause() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void serve(Socket client) {
        try (Socket connection = client) {
            connection.setSoTimeout(READ_TIMEOUT_MS);
            Response response;
            try {
                response = api.handle(read(connection.getInputStream()));
            } catch (BadRequest e) {
                response = Response.error(e.status, e.getMessage());
            } catch (SocketTimeoutException e) {
                response = Response.error(408, "The request took too long");
            } catch (RuntimeException | Error e) {
                // One bad request must not take down the monitoring.
                response = Response.error(500, "Something went wrong on the phone");
            }
            write(connection.getOutputStream(), response);
        } catch (IOException ignored) {
            // The client went away.
        }
    }

    private static Request read(InputStream raw) throws IOException, BadRequest {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_TIMEOUT_MS);
        InputStream in = new BufferedInputStream(raw);
        String[] lines = readHead(in, deadline).split("\r\n");
        // Nothing but blank lines leaves no lines at all.
        String[] start = lines.length == 0 ? lines : lines[0].split(" ");
        if (start.length != 3 || !start[2].startsWith("HTTP/1.")) {
            throw new BadRequest(400, "That isn't an HTTP request");
        }
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon < 1) {
                throw new BadRequest(400, "Malformed header");
            }
            headers.put(lines[i].substring(0, colon).toLowerCase(Locale.ROOT),
                    lines[i].substring(colon + 1).trim());
        }
        String path = start[1];
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        return new Request(start[0], path, headers, readBody(in, headers, deadline));
    }

    private static String readHead(InputStream in, long deadline)
            throws IOException, BadRequest {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int next = readByte(in, deadline);
            head.write(next);
            if (head.size() > MAX_HEAD_BYTES) {
                throw new BadRequest(431, "The headers are too long");
            }
            boolean expected = next == (matched % 2 == 0 ? '\r' : '\n');
            matched = expected ? matched + 1 : next == '\r' ? 1 : 0;
        }
        return new String(head.toByteArray(), Text.UTF_8);
    }

    private static String readBody(InputStream in, Map<String, String> headers, long deadline)
            throws IOException, BadRequest {
        if (headers.containsKey("transfer-encoding")) {
            throw new BadRequest(411, "Send a Content-Length instead of chunks");
        }
        String header = headers.get("content-length");
        if (header == null) {
            return "";
        }
        int length;
        try {
            length = Integer.parseInt(header);
        } catch (NumberFormatException e) {
            throw new BadRequest(400, "Bad Content-Length");
        }
        if (length < 0) {
            throw new BadRequest(400, "Bad Content-Length");
        }
        if (length > MAX_BODY_BYTES) {
            throw new BadRequest(413, "The body is too long");
        }
        byte[] body = new byte[length];
        for (int i = 0; i < length; i++) {
            body[i] = (byte) readByte(in, deadline);
        }
        return new String(body, Text.UTF_8);
    }

    private static int readByte(InputStream in, long deadline) throws IOException, BadRequest {
        if (System.nanoTime() - deadline > 0) {
            throw new SocketTimeoutException();
        }
        int next = in.read();
        if (next < 0) {
            throw new BadRequest(400, "The request ended early");
        }
        return next;
    }

    private static void write(OutputStream out, Response response) throws IOException {
        StringBuilder head = new StringBuilder()
                .append("HTTP/1.1 ").append(response.status).append(' ')
                .append(response.reason()).append("\r\n")
                .append("Content-Type: ").append(response.contentType).append("\r\n")
                .append("Content-Length: ").append(response.body.length).append("\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n");
        for (Map.Entry<String, String> header : response.headers.entrySet()) {
            head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        out.write(head.append("\r\n").toString().getBytes(Text.UTF_8));
        out.write(response.body);
        out.flush();
    }
}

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
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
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
    private static final int MAX_AT_ONCE = 8;
    private static final int MAX_WAITING = 8;
    /** Fewer than can be served at once, so one address can't take every place. */
    private static final int MAX_PER_ADDRESS = 6;
    /** A client has no reason to wait once it's connected. */
    private static final int FIRST_READ_TIMEOUT_MS = 2_000;
    private static final int READ_TIMEOUT_MS = 5_000;
    private static final long REQUEST_TIMEOUT_MS = 10_000;
    /** For the answer too. The log takes a while over bad Wi-Fi. */
    private static final long CONNECTION_TIMEOUT_MS = 60_000;
    /** How long a refused connection stays open, for how many at once. */
    private static final int REFUSAL_MS = 100;
    private static final int MAX_REFUSED = 20;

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
            MAX_AT_ONCE, MAX_AT_ONCE, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(MAX_WAITING));
    private final ScheduledThreadPoolExecutor watchdog = new ScheduledThreadPoolExecutor(1);
    private final long connectionTimeoutMs;
    /** Connections being served or waiting for it. Also the lock for {@link #stopped}. */
    private final Set<Socket> clients = new HashSet<>();
    /** Connections that were told so and are about to be closed. Same lock. */
    private final Set<Socket> refused = new HashSet<>();
    private boolean stopped;

    /** Starts listening on every network interface. Use port 0 for any free one. */
    public HttpServer(int port, Api api) throws IOException {
        this(port, api, CONNECTION_TIMEOUT_MS);
    }

    HttpServer(int port, Api api, long connectionTimeoutMs) throws IOException {
        this.api = api;
        this.connectionTimeoutMs = connectionTimeoutMs;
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

    /** Stops listening and ends every connection. */
    public void stop() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing useful can be done about a failed close.
        }
        workers.shutdownNow();
        watchdog.shutdownNow();
        synchronized (clients) {
            stopped = true;
            for (Socket client : clients) {
                closeQuietly(client);
            }
            for (Socket client : refused) {
                closeQuietly(client);
            }
            clients.clear();
            refused.clear();
        }
    }

    private static void closeQuietly(Socket client) {
        try {
            client.close();
        } catch (IOException ignored) {
            // As above.
        }
    }

    private void acceptLoop() {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                if (!admit(client)) {
                    refuse(client);
                }
            } catch (IOException e) {
                // Closed by stop(), or one connection failed. Don't spin if it repeats.
                pause();
            }
        }
    }

    /** @return false if there are too many clients, or too many from the same address */
    private boolean admit(Socket client) {
        synchronized (clients) {
            int others = 0;
            for (Socket other : clients) {
                if (client.getInetAddress().equals(other.getInetAddress())) {
                    others++;
                }
            }
            if (stopped || others >= MAX_PER_ADDRESS) {
                return false;
            }
            clients.add(client);
        }
        try {
            workers.execute(() -> serve(client));
            return true;
        } catch (RejectedExecutionException e) {
            forget(client);
            return false;
        }
    }

    private void forget(Socket client) {
        synchronized (clients) {
            clients.remove(client);
        }
    }

    /** Says that too many are waiting. Everyone else waits for this, so it's brief. */
    private void refuse(Socket client) {
        try {
            write(client.getOutputStream(),
                    Response.error(503, "Too many requests at once. Try again."));
            client.shutdownOutput();
            // Closing with a request still unread could discard the answer, so the request
            // gets a moment to arrive. Meanwhile others can connect.
            synchronized (clients) {
                if (!stopped && refused.size() < MAX_REFUSED) {
                    watchdog.schedule(() -> finishRefusal(client),
                            REFUSAL_MS, TimeUnit.MILLISECONDS);
                    refused.add(client);
                    return;
                }
            }
        } catch (IOException | RejectedExecutionException ignored) {
            // The client went away, or stop() was called.
        }
        closeQuietly(client);
    }

    /** How many refused connections are still open, for the tests. */
    int refusedConnections() {
        synchronized (clients) {
            return refused.size();
        }
    }

    private void finishRefusal(Socket client) {
        try {
            InputStream in = client.getInputStream();
            if (in.available() > 0) {
                in.read(new byte[MAX_HEAD_BYTES]);
            }
        } catch (IOException ignored) {
            // The client went away.
        }
        closeQuietly(client);
        synchronized (clients) {
            refused.remove(client);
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
        ScheduledFuture<?> deadline = null;
        try (Socket connection = client) {
            // Closing it is the only way to stop waiting for a client that doesn't read.
            deadline = watchdog.schedule(() -> closeQuietly(connection),
                    connectionTimeoutMs, TimeUnit.MILLISECONDS);
            Response response;
            try {
                response = api.handle(read(connection));
            } catch (BadRequest e) {
                response = Response.error(e.status, e.getMessage());
            } catch (SocketTimeoutException e) {
                response = Response.error(408, "The request took too long");
            } catch (RuntimeException | Error e) {
                // One bad request must not take down the monitoring.
                response = Response.error(500, "Something went wrong on the phone");
            }
            write(connection.getOutputStream(), response);
            // Before it's closed, as the client may connect again at once.
            forget(client);
        } catch (IOException | RejectedExecutionException ignored) {
            // The client went away, or stop() was called.
        } finally {
            if (deadline != null) {
                deadline.cancel(false);
                // Or it would keep the connection in memory for the rest of the minute.
                watchdog.remove((Runnable) deadline);
            }
            forget(client);
        }
    }

    private static Request read(Socket connection) throws IOException, BadRequest {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_TIMEOUT_MS);
        InputStream in = new BufferedInputStream(connection.getInputStream());
        connection.setSoTimeout(FIRST_READ_TIMEOUT_MS);
        in.mark(1);
        if (in.read() >= 0) {
            in.reset();
        }
        connection.setSoTimeout(READ_TIMEOUT_MS);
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

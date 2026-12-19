package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Sends to a real server on this computer. */
public class WebhookTest {
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private final Webhook webhook = new Webhook(new Outbox(20));
    private volatile int answer = 200;
    private ServerSocket server;

    @Before
    public void startServer() throws Exception {
        server = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    answer(socket);
                } catch (IOException e) {
                    // Closed, or one bad connection. The test notices what's missing.
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    /** Reads one request, notes it down and sends back {@link #answer}. */
    private void answer(Socket socket) throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        String[] first = line(in).split(" ");
        String type = "";
        int length = 0;
        String header;
        while (!(header = line(in)).isEmpty()) {
            String value = header.substring(header.indexOf(':') + 1).trim();
            String name = header.substring(0, header.indexOf(':'));
            if (name.equalsIgnoreCase("Content-Type")) {
                type = value;
            } else if (name.equalsIgnoreCase("Content-Length")) {
                length = Integer.parseInt(value);
            }
        }
        byte[] body = new byte[length];
        in.readFully(body);
        received.add(first[0] + " " + first[1] + " " + type + " "
                + new String(body, Text.UTF_8));
        socket.getOutputStream().write(("HTTP/1.1 " + answer + " Test\r\n"
                + "Location: /elsewhere\r\nConnection: close\r\n"
                + (answer == 204 ? "" : "Content-Length: 0\r\n") + "\r\n")
                .getBytes(Text.UTF_8));
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int next;
        while ((next = in.readUnsignedByte()) != '\n') {
            if (next != '\r') {
                line.append((char) next);
            }
        }
        return line.toString();
    }

    @After
    public void stop() throws Exception {
        webhook.stop();
        server.close();
    }

    private String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/hook/1?key=a%20b";
    }

    private static String request(String body) {
        return "POST /hook/1?key=a%20b application/json " + body;
    }

    private String next() throws InterruptedException {
        return received.poll(10, TimeUnit.SECONDS);
    }

    /** Setting the URL and adding each event also try once, so this waits for more than that. */
    private void assertRetries(String body) throws InterruptedException {
        for (int i = 0; i < 5; i++) {
            assertEquals(request(body), next());
        }
    }

    private void waitUntilEmpty() throws InterruptedException {
        for (int i = 0; i < 1000 && webhook.waiting() > 0; i++) {
            Thread.sleep(10);
        }
        assertEquals(0, webhook.waiting());
    }

    @Test
    public void postsJsonToTheExactUrl() throws Exception {
        webhook.setUrl(url());
        webhook.sendEvent("{\"device\":\"Séchoir\"}");
        assertEquals(request("{\"device\":\"Séchoir\"}"), next());
        waitUntilEmpty();
        assertTrue(webhook.lastSuccess() > 0);
        assertEquals("", webhook.lastError());
    }

    @Test
    public void holdsEventsUntilThereIsAUrl() throws Exception {
        webhook.sendEvent("1");
        webhook.sendEvent("2");
        assertFalse(webhook.isConfigured());
        assertNull(received.poll(100, TimeUnit.MILLISECONDS));
        assertEquals(2, webhook.waiting());
        assertEquals("", webhook.lastError());
        webhook.setUrl(url());
        assertEquals(request("1"), next());
        assertEquals(request("2"), next());
    }

    @Test
    public void retriesInOrderUntilTheServerAccepts() throws Exception {
        answer = 500;
        webhook.setUrl(url());
        webhook.sendEvent("1");
        webhook.sendEvent("2");
        assertRetries("1");
        assertTrue(webhook.lastError(), webhook.lastError().contains("500"));
        assertEquals(0, webhook.lastSuccess());

        answer = 204;
        String request = next();
        for (int i = 0; i < 5 && request("1").equals(request); i++) {
            request = next();
        }
        assertEquals(request("2"), request);
        waitUntilEmpty();
        assertEquals("", webhook.lastError());
    }

    @Test
    public void aRedirectIsNotDelivery() throws Exception {
        answer = 302;
        webhook.setUrl(url());
        webhook.sendEvent("1");
        assertRetries("1");
        assertEquals(1, webhook.waiting());
    }
}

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
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Sends to a real server on this computer. */
@RunWith(RobolectricTestRunner.class)
public class WebhookTest {
    private static final AtomicInteger BROKEN_ATTEMPTS = new AtomicInteger();

    static {
        // Adds a protocol that always fails. Java allows this only once. The others aren't
        // affected: null means the usual handler.
        URL.setURLStreamHandlerFactory(protocol -> !protocol.equals("broken") ? null
                : new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL url) {
                        BROKEN_ATTEMPTS.incrementAndGet();
                        throw new AssertionError("getsockname failed"); // Android 4.1 does this.
                    }
                });
    }

    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private final Outbox outbox = new Outbox(20);
    private final AtomicInteger changes = new AtomicInteger();
    private final Webhook webhook = new Webhook(outbox, 1_000, changes::incrementAndGet);
    private volatile int answer = 200;
    /** Gets a 400 whatever {@link #answer} is. */
    private volatile String refused = "none";
    private volatile boolean dripping;
    private volatile Runnable beforeAnswer = () -> { };
    private volatile String connection = "";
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
        connection = "";
        int length = 0;
        String header;
        while (!(header = line(in)).isEmpty()) {
            String value = header.substring(header.indexOf(':') + 1).trim();
            String name = header.substring(0, header.indexOf(':'));
            if (name.equalsIgnoreCase("Content-Type")) {
                type = value;
            } else if (name.equalsIgnoreCase("Connection")) {
                connection = value;
            } else if (name.equalsIgnoreCase("Content-Length")) {
                length = Integer.parseInt(value);
            }
        }
        byte[] body = new byte[length];
        in.readFully(body);
        beforeAnswer.run();
        int status = new String(body, Text.UTF_8).equals(refused) ? 400 : answer;
        received.add(first[0] + " " + first[1] + " " + type + " "
                + new String(body, Text.UTF_8));
        for (int i = 0; dripping && i < 100; i++) {
            socket.getOutputStream().write(i == 0 ? "HTTP/1.1 200 ".getBytes(Text.UTF_8)
                    : new byte[] {'x'});
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
        }
        socket.getOutputStream().write(("HTTP/1.1 " + status + " Test\r\n"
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
        assertEquals("close", connection);
        waitUntilEmpty();
        assertTrue(webhook.lastSuccess() > 0);
        assertEquals("", webhook.lastError());
    }

    @Test
    public void keepsNothingWhileThereIsNoUrl() throws Exception {
        webhook.sendEvent("old done");
        webhook.sendTest("old test");
        webhook.sendCheckIn("old check-in");
        assertFalse(webhook.isConfigured());
        assertEquals(0, webhook.waiting());
        webhook.setUrl(url());
        webhook.sendTest("new test");
        assertEquals(request("new test"), next());
        waitUntilEmpty();
        assertNull(received.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test
    public void removingTheUrlForgetsWhatWasWaiting() throws Exception {
        answer = 500;
        webhook.setUrl(url());
        webhook.sendEvent("old");
        assertRetries("old");
        webhook.setUrl("");
        assertEquals(0, webhook.waiting());
        Thread.sleep(200); // Long enough for an attempt that had already started.
        received.clear();
        answer = 200;
        webhook.setUrl(url());
        webhook.sendEvent("new");
        assertEquals(request("new"), next());
    }

    @Test
    public void anotherUrlGetsWhatWasWaiting() throws Exception {
        webhook.setUrl("http://127.0.0.1:1/wrong");
        webhook.sendEvent("1");
        webhook.setUrl(url());
        assertEquals(request("1"), next());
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
    public void reportsAndRetriesWhateverGoesWrong() throws Exception {
        // Java refuses this port with an IllegalArgumentException, not an IOException.
        webhook.setUrl("http://127.0.0.1:81230/hook");
        webhook.sendEvent("1");
        for (int i = 0; i < 1000 && outbox.retryDelayMs() < 160; i++) {
            Thread.sleep(10);
        }
        assertTrue(outbox.retryDelayMs() >= 160);
        assertFalse(webhook.lastError().isEmpty());
        webhook.setUrl(url());
        assertEquals(request("1"), next());
    }

    @Test
    public void testsNeverPushOutAnEvent() throws Exception {
        answer = 500;
        webhook.setUrl(url());
        webhook.sendEvent("running");
        webhook.sendEvent("done");
        for (int i = 0; i <= Outbox.MAX_WAITING; i++) {
            webhook.sendTest("test");
        }
        assertEquals(Outbox.MAX_WAITING, webhook.waiting());
        assertEquals(3, webhook.dropped());
        answer = 200;
        webhook.sendCheckIn("now"); // Tries again at once.
        waitUntilEmpty();
        assertTrue(received.contains(request("done")));
    }

    @Test
    public void reportsAndRetriesAnAssertionError() throws Exception {
        BROKEN_ATTEMPTS.set(0);
        webhook.setUrl("broken://ha/hook");
        webhook.sendEvent("1");
        for (int i = 0; i < 1000 && BROKEN_ATTEMPTS.get() < 5; i++) {
            Thread.sleep(10);
        }
        assertTrue(BROKEN_ATTEMPTS.get() >= 5);
        assertEquals("getsockname failed", webhook.lastError());
        webhook.setUrl(url());
        assertEquals(request("1"), next());
    }

    @Test
    public void saysWhenTheWaitingMessagesChange() throws Exception {
        webhook.setUrl(url());
        assertEquals(0, changes.get());
        webhook.sendEvent("1");
        next();
        waitUntilEmpty();
        for (int i = 0; i < 1000 && changes.get() < 2; i++) {
            Thread.sleep(10);
        }
        assertEquals(2, changes.get()); // Added, delivered.
        answer = 500;
        webhook.sendTest("2");
        assertEquals(3, changes.get());
        webhook.setUrl("");
        assertEquals(4, changes.get());
    }

    @Test
    public void sendsWhatItRestoredAtOnce() throws Exception {
        Outbox earlier = new Outbox();
        earlier.addEvent("done");
        webhook.setUrl(url());
        Thread.sleep(100); // Setting the URL also looks for something to send.
        webhook.restore(earlier.undelivered());
        assertEquals(request("done"), next());
    }

    @Test
    public void sendsNothingMoreOnceStopped() throws Exception {
        beforeAnswer = webhook::stop;
        webhook.setUrl(url());
        for (int i = 0; i < 10; i++) {
            webhook.sendEvent("event " + i);
        }
        assertEquals(request("event 0"), next());
        assertNull(received.poll(300, TimeUnit.MILLISECONDS));
        assertEquals(9, webhook.waiting());
    }

    @Test
    public void aRefusedMessageDoesNotHoldUpTheNext() throws Exception {
        refused = "bad";
        webhook.setUrl(url());
        webhook.sendEvent("bad");
        assertRetries("bad");
        webhook.sendEvent("done");
        waitUntilEmpty();
        assertTrue(received.contains(request("done")));
        assertEquals(1, webhook.dropped());
        assertEquals("", webhook.lastError());
    }

    @Test
    public void aBusyServerIsNotARefusal() throws Exception {
        assertBlocksTheNext(429);
    }

    @Test
    public void aTimeoutIsNotARefusal() throws Exception {
        assertBlocksTheNext(408);
    }

    private void assertBlocksTheNext(int status) throws Exception {
        answer = status;
        webhook.setUrl(url());
        webhook.sendEvent("1");
        webhook.sendEvent("2");
        assertRetries("1");
        assertEquals(2, webhook.waiting());
    }

    @Test
    public void aNewUrlGetsWhatTheOldOneRefused() throws Exception {
        answer = 404;
        webhook.setUrl(url());
        webhook.sendEvent("done");
        assertRetries("done");
        beforeAnswer = () -> {
            // The owner corrects it, which also sends a check-in, while this is on its way.
            beforeAnswer = () -> { };
            webhook.setUrl(url() + "&new");
            webhook.sendCheckIn("now");
        };
        webhook.sendEvent("2");
        String request = next();
        while (!request.contains("&new")) {
            answer = 200;
            request = next();
        }
        assertTrue(request, request.endsWith(" done"));
        waitUntilEmpty();
        assertEquals(0, webhook.dropped());
    }

    @Test
    public void refusalsByTheOldServerDoNotCountForTheNewOne() throws Exception {
        refused = "done";
        webhook.setUrl(url());
        webhook.sendEvent("done");
        assertRetries("done");
        beforeAnswer = () -> {
            beforeAnswer = () -> { };
            webhook.setUrl(url() + "&new");
            webhook.sendCheckIn("now");
        };
        String request = next();
        while (!request.endsWith(" now")) {
            request = next();
        }
        // The new server has refused it only once, so it must still be waiting.
        refused = "none";
        waitUntilEmpty();
        assertEquals(0, webhook.dropped());
    }

    @Test
    public void aBurstDoesNotRepeatEverythingForEachMessage() throws Exception {
        answer = 404;
        beforeAnswer = () -> {
            beforeAnswer = () -> { };
            for (int i = 0; i < 40; i++) {
                webhook.sendTest("test " + i);
            }
        };
        webhook.setUrl(url());
        webhook.sendEvent("1");
        Thread.sleep(1_000);
        assertTrue("Got " + received.size(), received.size() < 41 * 10);
    }

    @Test
    public void givesUpOnAServerThatAnswersTooSlowly() throws Exception {
        dripping = true; // It would take 5 seconds, and never pauses for long.
        webhook.setUrl(url());
        webhook.sendEvent("1");
        long start = System.nanoTime();
        while (webhook.lastError().isEmpty() && System.nanoTime() - start < 10_000_000_000L) {
            Thread.sleep(10);
        }
        assertTrue(System.nanoTime() - start < 4_000_000_000L);
        assertEquals("The server took too long to answer", webhook.lastError());
        dripping = false;
        waitUntilEmpty();
    }

    @Test
    public void theOldServersAnswerSaysNothingAboutANewUrl() throws Exception {
        for (int status : new int[] {200, 500}) {
            answer = status;
            beforeAnswer = () -> webhook.setUrl("");
            webhook.setUrl(url());
            webhook.sendEvent("1");
            assertEquals(request("1"), next());
            Thread.sleep(200); // Long enough to read the answer.
            assertEquals(0, webhook.lastSuccess());
            assertEquals("", webhook.lastError());
        }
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

package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Exercises the API through a real socket. */
@RunWith(RobolectricTestRunner.class)
public class HttpServerTest {
    private static final String TOKEN = "test-token-0123456789";
    private static final String AUTH = "Authorization: Bearer " + TOKEN + "\r\n";

    private static final class FakeBackend implements Api.Backend {
        final Map<Setting, String> saved = new EnumMap<>(Setting.class);
        byte[] log = "time\n".getBytes(Text.UTF_8);
        int tests;
        int resets;

        FakeBackend() {
            saved.put(Setting.REST_TOKEN, TOKEN);
        }

        @Override
        public Settings settings() {
            return Settings.of(saved);
        }

        @Override
        public void save(Map<Setting, String> changes) {
            saved.putAll(changes);
        }

        @Override
        public JSONObject status() throws JSONException {
            return new JSONObject().put("state", "idle");
        }

        @Override
        public JSONArray sensors() throws JSONException {
            return new JSONArray().put(new JSONObject().put("key", "light"));
        }

        @Override
        public JSONObject sensor(String key) throws JSONException {
            if ("broken".equals(key)) {
                throw new IllegalStateException("boom");
            }
            if ("very-broken".equals(key)) {
                throw new AssertionError("boom");
            }
            return "light".equals(key) ? new JSONObject().put("key", "light") : null;
        }

        @Override
        public byte[] log() {
            return log;
        }

        @Override
        public void sendTest() {
            tests++;
        }

        @Override
        public void reset() {
            resets++;
        }
    }

    private final FakeBackend backend = new FakeBackend();
    private HttpServer server;

    @Before
    public void start() throws IOException {
        server = new HttpServer(0, new Api(backend));
    }

    @After
    public void stop() {
        server.stop();
    }

    private String send(String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(15_000);
            socket.getOutputStream().write(request.getBytes(Text.UTF_8));
            socket.shutdownOutput();
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            int next;
            while ((next = socket.getInputStream().read()) >= 0) {
                response.write(next);
            }
            return new String(response.toByteArray(), Text.UTF_8);
        }
    }

    private String call(String method, String path, String body) throws IOException {
        return send(method + " " + path + " HTTP/1.1\r\nHost: phone\r\n" + AUTH
                + "Content-Length: " + body.getBytes(Text.UTF_8).length + "\r\n\r\n" + body);
    }

    private static void assertStatus(int status, String response) {
        assertTrue(response, response.startsWith("HTTP/1.1 " + status + " "));
    }

    @Test
    public void answersEveryRoute() throws Exception {
        assertTrue(call("GET", "/status", "").endsWith("{\"state\":\"idle\"}"));
        assertStatus(200, call("GET", "/status?x=1", ""));
        assertTrue(call("GET", "/settings", "").contains("\"threshold_mg\":25"));
        assertTrue(call("GET", "/sensors", "").contains("light"));
        assertTrue(call("GET", "/sensors/light", "").contains("light"));
        assertTrue(call("GET", "/log", "").contains("Content-Type: text/csv"));
        assertStatus(400, call("POST", "/test", "")); // There's nowhere to send one yet.
        assertEquals(0, backend.tests);
        backend.saved.put(Setting.WEBHOOK_URL, "http://ha/hook");
        assertStatus(200, call("POST", "/test", ""));
        assertStatus(200, call("POST", "/reset", ""));
        assertEquals(1, backend.tests);
        assertEquals(1, backend.resets);
    }

    @Test
    public void everyRouteNeedsTheToken() throws Exception {
        for (String header : new String[] {"", "Authorization: Bearer wrong\r\n",
                "Authorization: Bearer \r\n", "Authorization: Basic " + TOKEN + "\r\n",
                "Authorization: Bearer " + TOKEN + "x\r\n"}) {
            for (String route : new String[] {"GET /status", "PUT /settings", "GET /log",
                    "GET /sensors", "GET /sensors/light", "POST /test", "POST /reset",
                    "GET /nothing"}) {
                assertStatus(401, send(route + " HTTP/1.1\r\n" + header + "\r\n"));
            }
        }
        assertEquals(0, backend.tests + backend.resets);
    }

    @Test
    public void onlyTheWholeTokenLetsAnyoneIn() throws Exception {
        for (String token : new String[] {TOKEN.substring(0, 10), TOKEN.substring(1),
            TOKEN + "x", TOKEN + TOKEN, TOKEN.toUpperCase(Locale.ROOT)}) {
            assertStatus(401, send("GET /status HTTP/1.1\r\nAuthorization: Bearer " + token
                    + "\r\n\r\n"));
        }
    }

    @Test
    public void anEmptyTokenLetsNobodyIn() throws Exception {
        backend.saved.remove(Setting.REST_TOKEN);
        assertStatus(401, call("GET", "/status", ""));
        assertStatus(401, send("GET /status HTTP/1.1\r\nAuthorization: Bearer \r\n\r\n"));
    }

    @Test
    public void changesSettings() throws Exception {
        String response = call("PUT", "/settings", "{\"threshold_mg\": 60}");
        assertStatus(200, response);
        assertTrue(response.contains("\"threshold_mg\":60"));
    }

    @Test
    public void oneBadValueMeansNothingChanges() throws Exception {
        String response = call("PUT", "/settings", "{\"threshold_mg\": 60, \"stop_seconds\": 1}");
        assertStatus(400, response);
        assertTrue(response.contains("stop_seconds must be a whole number from 10 to 3600"));
        assertEquals(25, backend.settings().thresholdMg());
        assertStatus(400, call("PUT", "/settings", "not json"));
    }

    /** An unfinished body with this many opening brackets. */
    private static String brackets(int count) {
        StringBuilder body = new StringBuilder("{\"threshold_mg\":");
        for (int i = 1; i < count; i++) {
            body.append(i % 2 == 0 ? "[" : "{\"a\":");
        }
        return body.toString();
    }

    @Test
    public void settingsHaveToBeFlat() throws Exception {
        assertStatus(200, call("PUT", "/settings", "{\"device_name\": \"[{Dryer}]\"}"));
        assertStatus(400, call("PUT", "/settings", "{\"threshold_mg\": [60]}"));
        assertTrue(call("PUT", "/settings", brackets(50)).contains("must be a JSON object"));
        assertTrue(call("PUT", "/settings", brackets(51)).contains("must be a flat JSON object"));
        assertEquals(25, backend.settings().thresholdMg());
    }

    @Test
    public void explainsWrongPathsAndMethods() throws Exception {
        assertStatus(404, call("GET", "/nope", ""));
        assertStatus(404, call("GET", "/sensors/camera", ""));
        assertTrue(call("DELETE", "/settings", "").contains("Allow: GET, PUT\r\n"));
        assertStatus(405, call("GET", "/reset", ""));
    }

    @Test
    public void refusesMalformedAndOversizedRequests() throws Exception {
        assertStatus(400, send("hello\r\n\r\n"));
        assertStatus(400, send("\r\n\r\n"));
        assertStatus(400, send(" \r\n\r\n"));
        assertStatus(400, send("GET /status HTTP/1.1\r\nno colon\r\n\r\n"));
        assertStatus(400, send("GET /status HTTP/1.1\r\n"));
        assertStatus(400, send("PUT /settings HTTP/1.1\r\nContent-Length: -1\r\n\r\n"));
        assertStatus(411, send("PUT /settings HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"));
        assertStatus(413, send("PUT /settings HTTP/1.1\r\nContent-Length: 99999\r\n\r\n"));
    }

    @Test
    public void survivesAnInternalError() throws Exception {
        assertStatus(500, call("GET", "/sensors/broken", ""));
        assertStatus(500, call("GET", "/sensors/very-broken", ""));
        assertStatus(200, call("GET", "/status", ""));
    }

    @Test
    public void silentClientsAreDropped() throws Exception {
        try (Socket silent = new Socket("127.0.0.1", server.port())) {
            assertStatus(200, call("GET", "/status", ""));
            long start = System.nanoTime();
            assertEquals("HTTP/1.1 408", start(silent));
            long seconds = (System.nanoTime() - start) / 1_000_000_000L;
            assertTrue("" + seconds, seconds < 4);
        }
    }

    /** Connects from another of the addresses a computer has for itself. */
    private Socket connectFrom(String address) throws IOException {
        try {
            return new Socket("127.0.0.1", server.port(), InetAddress.getByName(address), 0);
        } catch (BindException e) {
            assumeNoException("macOS has only 127.0.0.1", e);
            throw e;
        }
    }

    @Test
    public void oneDeviceCannotKeepTheOthersOut() throws Exception {
        List<Socket> silent = new ArrayList<>();
        try {
            for (int i = 0; i < 6; i++) {
                silent.add(connectFrom("127.0.0.2"));
            }
            try (Socket seventh = connectFrom("127.0.0.2")) {
                assertEquals("HTTP/1.1 503", start(seventh));
            }
            long start = System.nanoTime();
            assertStatus(200, call("GET", "/status", ""));
            assertTrue(System.nanoTime() - start < 1_000_000_000L);
        } finally {
            close(silent);
        }
    }

    @Test
    public void refusingOneDeviceDoesNotDelayOthers() throws Exception {
        List<Socket> silent = new ArrayList<>();
        try {
            for (int i = 0; i < 40; i++) {
                silent.add(connectFrom("127.0.0.2"));
            }
            long start = System.nanoTime();
            assertStatus(200, call("GET", "/status", ""));
            assertTrue(System.nanoTime() - start < 1_000_000_000L);
        } finally {
            close(silent);
        }
    }

    @Test
    public void keepsFewRefusedConnectionsAndNotForLong() throws Exception {
        List<Socket> silent = new ArrayList<>();
        try {
            int most = 0;
            for (int i = 0; i < 60; i++) {
                silent.add(connectFrom("127.0.0.2"));
                if (i >= 6) {
                    start(silent.get(i)); // Its answer means it has been refused.
                }
                most = Math.max(most, server.refusedConnections());
            }
            for (int i = 0; i < 100 && server.refusedConnections() > 0; i++) {
                most = Math.max(most, server.refusedConnections());
                Thread.sleep(20);
            }
            assertTrue("" + most, most > 0 && most <= 20);
            assertEquals(0, server.refusedConnections());
        } finally {
            close(silent);
        }
    }

    @Test
    public void oneAtATimeIsNeverTooMany() throws Exception {
        ExecutorService six = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> all = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                all.add(six.submit(() -> {
                    for (int j = 0; j < 1_000; j++) {
                        assertStatus(200, call("GET", "/status", ""));
                    }
                    return null;
                }));
            }
            for (Future<?> one : all) {
                one.get();
            }
        } finally {
            six.shutdownNow();
        }
    }

    @Test
    public void stoppingEndsEveryConnection() throws Exception {
        try (Socket silent = new Socket("127.0.0.1", server.port())) {
            assertStatus(200, call("GET", "/status", ""));
            server.stop();
            assertEnds(silent, 1_000);
        }
    }

    @Test
    public void aClientThatNeverReadsIsDropped() throws Exception {
        server.stop();
        backend.log = new byte[50_000_000]; // More than the system holds for it.
        server = new HttpServer(0, new Api(backend), 1_000);
        List<Socket> stuck = new ArrayList<>();
        try {
            for (int i = 0; i < 6; i++) {
                Socket socket = new Socket("127.0.0.1", server.port());
                stuck.add(socket);
                socket.getOutputStream().write(
                        ("GET /log HTTP/1.1\r\n" + AUTH + "\r\n").getBytes(Text.UTF_8));
            }
            assertStatus(503, call("GET", "/status", ""));
            Thread.sleep(1_500);
            assertStatus(200, call("GET", "/status", ""));
        } finally {
            close(stuck);
        }
    }

    private static void assertEnds(Socket socket, int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs);
        try {
            assertEquals(-1, socket.getInputStream().read());
        } catch (SocketTimeoutException e) {
            throw new AssertionError("Still open", e);
        } catch (SocketException expected) {
            // Reset, which ends it too.
        }
    }

    private static String start(Socket socket) throws IOException {
        socket.setSoTimeout(15_000);
        byte[] start = new byte[12];
        new DataInputStream(socket.getInputStream()).readFully(start);
        return new String(start, Text.UTF_8);
    }

    private static void close(List<Socket> sockets) throws IOException {
        for (Socket socket : sockets) {
            socket.close();
        }
    }

    @Test
    public void tellsClientsWhenThereAreTooMany() throws Exception {
        List<Socket> silent = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) {
                silent.add(connectFrom("127.0.0." + (2 + i / 6)));
            }
            // More than one address can have, so each has to give its place back.
            for (int i = 0; i < 7; i++) {
                assertStatus(503, call("GET", "/status", ""));
            }
        } finally {
            close(silent);
        }
        for (int i = 0; i < 100 && !call("GET", "/status", "").contains(" 200 "); i++) {
            Thread.sleep(20);
        }
        assertStatus(200, call("GET", "/status", ""));
    }
}

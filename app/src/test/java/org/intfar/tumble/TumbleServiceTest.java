package org.intfar.tumble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.BindException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.intfar.tumble.core.MachineState;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.core.Text;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.SensorEventBuilder;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSensor;
import org.robolectric.shadows.ShadowSensorManager;
import org.robolectric.util.ReflectionHelpers;

/** Runs the whole service, with a pretend sensor and a real webhook server. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {24, 36})
public class TumbleServiceTest {
    private static final int STRONG = 2;
    private static final int STILL = 0;

    private final Application app = RuntimeEnvironment.getApplication();
    private final ShadowSensorManager sensors = shadowOf(
            (SensorManager) app.getSystemService(Context.SENSOR_SERVICE));
    private final SettingsStore store = new SettingsStore(app);
    private final BlockingQueue<JSONObject> received = new LinkedBlockingQueue<>();
    private ServerSocket homeAssistant;
    private Sensor accelerometer;
    private ServiceController<TumbleService> controller;
    private TumbleService service;

    @Before
    public void prepare() throws IOException {
        accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER);
        sensors.addSensor(accelerometer);
        homeAssistant = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(this::receive);
        thread.setDaemon(true);
        thread.start();
        store.save(Setting.WEBHOOK_URL, "http://127.0.0.1:" + homeAssistant.getLocalPort());
        store.save(Setting.START_SECONDS, "10");
        store.save(Setting.STOP_SECONDS, "10");
        // REST also claims a .local name on the real network, so it's off in most tests.
        store.save(Setting.REST_ENABLED, "false");
        store.save(Setting.HOST_NAME, "tumble-unit-test");
    }

    private void receive() {
        while (!homeAssistant.isClosed()) {
            try (Socket socket = homeAssistant.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                int length = 0;
                String line;
                while (!(line = line(in)).isEmpty()) {
                    if (line.toLowerCase().startsWith("content-length:")) {
                        length = Integer.parseInt(line.substring(15).trim());
                    }
                }
                byte[] body = new byte[length];
                in.readFully(body);
                received.add(new JSONObject(new String(body, Text.UTF_8)));
                socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(Text.UTF_8));
            } catch (Exception e) {
                // Closed at the end of the test.
            }
        }
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int next; (next = in.read()) >= 0 && next != '\n';) {
            if (next != '\r') {
                line.append((char) next);
            }
        }
        return line.toString();
    }

    private void start() {
        controller = Robolectric.buildService(TumbleService.class).create();
        service = controller.get();
        runFor(0);
    }

    private void stop() {
        if (controller != null) {
            controller.destroy();
            controller = null;
        }
    }

    @After
    public void cleanUp() throws IOException {
        stop();
        homeAssistant.close();
    }

    /** Lets time pass for the service's own thread. */
    private void runFor(int seconds) {
        for (Looper looper : ShadowLooper.getAllLoopers()) {
            if (looper.getThread().getName().equals("monitor") && looper.getThread().isAlive()) {
                shadowOf(looper).idleFor(seconds, TimeUnit.SECONDS);
            }
        }
    }

    private void shake(int strength, int seconds) {
        for (int second = 0; second < seconds; second += 2) {
            for (int i = 0; i < 20; i++) {
                float x = i % 2 == 0 ? strength : -strength;
                sensors.sendSensorEventToListeners(SensorEventBuilder.newBuilder()
                        .setSensor(accelerometer).setValues(new float[] {x, 0, 9.8f}).build());
            }
            runFor(2);
        }
    }

    /** Waits for a message, skipping check-ins unless it's one of those. */
    private JSONObject expect(String event) throws Exception {
        JSONObject message;
        do {
            message = received.poll(10, TimeUnit.SECONDS);
            assertNotNull("No " + event, message);
        } while (message.getString("event").equals("check_in") && !event.equals("check_in"));
        assertEquals(event, message.getString("event"));
        return message;
    }

    private int waiting() throws Exception {
        return service.status().getJSONObject("webhook").getInt("waiting");
    }

    @Test
    public void reportsALoadFromStartToFinish() throws Exception {
        start();
        assertEquals("idle", expect("check_in").getString("state"));
        shake(STRONG, 30);
        JSONObject running = expect("running");
        assertEquals("running", running.getString("state"));
        assertTrue(running.getDouble("level_mg") > 25);
        assertTrue(running.getJSONObject("readings").has("battery"));
        shake(STILL, 30);
        assertEquals("done", expect("done").getString("state"));
        service.reset();
        assertEquals("idle", expect("reset").getString("state"));
        service.sendTest();
        expect("test");
    }

    @Test
    public void continuesALoadAfterARestart() throws Exception {
        start();
        shake(STRONG, 30);
        expect("running");
        // Or it would rightly be sent again: the service hasn't seen our answer yet.
        for (int i = 0; i < 500 && waiting() > 0; i++) {
            Thread.sleep(20);
        }
        assertEquals(0, waiting());
        stop();
        start();
        assertEquals(MachineState.RUNNING, service.monitor().state());
        shake(STILL, 30);
        expect("done");
    }

    @Test
    public void savesTheLastChangeWhenItStops() throws Exception {
        start();
        shake(STRONG, 30);
        expect("running");
        // Keeps its thread busy, so that only stopping can save the reset.
        Handler handler = ReflectionHelpers.getField(service, "handler");
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        handler.post(() -> {
            busy.countDown();
            try {
                stopped.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(busy.await(10, TimeUnit.SECONDS));
        service.reset();
        stop();
        stopped.countDown();
        handler.getLooper().getThread().join(10_000);
        start();
        assertEquals(MachineState.IDLE, service.monitor().state());
    }

    @Test
    public void keepsTheScreenOnOnlyIfAsked() {
        start();
        PowerManager.WakeLock screenLock = ReflectionHelpers.getField(service, "screenLock");
        assertFalse(screenLock.isHeld());
        store.save(Setting.KEEP_SCREEN_ON, "true");
        runFor(0);
        assertTrue(screenLock.isHeld());
        store.save(Setting.KEEP_SCREEN_ON, "false");
        runFor(0);
        assertFalse(screenLock.isHeld());
        store.save(Setting.KEEP_SCREEN_ON, "true");
        runFor(0);
        assertTrue(screenLock.isHeld());
        stop();
        assertFalse(screenLock.isHeld());
    }

    @Test
    public void aSensorThatStopsFinishesNothing() throws Exception {
        start();
        shake(STRONG, 30);
        runFor(60);
        assertFalse(service.monitor().sensorOk());
        assertEquals(MachineState.RUNNING, service.monitor().state());
        String log = new String(service.log(), Text.UTF_8);
        assertTrue(log, log.endsWith(",,running\n"));
    }

    @Test
    public void asksAgainForASensorThatStopped() {
        start();
        shake(STRONG, 30);
        ((SensorManager) app.getSystemService(Context.SENSOR_SERVICE)).unregisterListener(service);
        shake(STRONG, 60);
        assertTrue(sensors.hasListener(service, accelerometer));
        assertTrue(service.monitor().sensorOk());
    }

    @Test
    public void saysWhenThereIsNoSensor() {
        sensors.removeSensor(accelerometer);
        start();
        runFor(10);
        assertFalse(service.hasAccelerometer());
        assertFalse(service.monitor().sensorOk());
    }

    @Test
    public void checksInAsOftenAsSet() throws Exception {
        store.save(Setting.CHECK_IN_SECONDS, "30");
        start();
        assertEquals(30, expect("check_in").getInt("check_in_seconds"));
        runFor(20);
        assertNull(received.poll(500, TimeUnit.MILLISECONDS));
        runFor(14);
        expect("check_in");
    }

    @Test
    public void stoppingLeavesNothingBehind() throws Exception {
        Sensor light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT);
        sensors.addSensor(light);
        store.save(Setting.SHARED_SENSORS, "light");
        ServerSocket free = new ServerSocket(0);
        int port = free.getLocalPort();
        free.close();
        store.save(Setting.REST_PORT, String.valueOf(port));
        store.save(Setting.REST_ENABLED, "true");
        start();
        assertEquals(200, status(port, store.load().restToken()));
        assertFalse(sensors.getListeners().isEmpty());
        assertEquals(Notifications.ONGOING_ID,
                shadowOf(service).getLastForegroundNotificationId());
        assertTrue(locks() > 0);
        PowerManager.WakeLock cpuLock = ReflectionHelpers.getField(service, "cpuLock");
        assertTrue(cpuLock.isHeld());
        NotificationManager notifications =
                (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        assertEquals(service, TumbleService.running());
        assertEquals(1, shadowOf(notifications).size());
        stop();
        assertNull(TumbleService.running());
        assertEquals(0, shadowOf(notifications).size());
        assertTrue(sensors.getListeners().isEmpty());
        assertEquals(0, locks());
        assertFalse(cpuLock.isHeld());
        waitUntilFree(port);
    }

    /** A closed port is only free once the thread that was waiting there has noticed. */
    private static void waitUntilFree(int port) throws Exception {
        for (int i = 0; ; i++) {
            try {
                new ServerSocket(port).close();
                return;
            } catch (BindException e) {
                if (i == 500) {
                    throw e;
                }
                Thread.sleep(20);
            }
        }
    }

    /** Wi-Fi and multicast locks that are held. */
    private int locks() {
        return shadowOf((WifiManager) app.getSystemService(Context.WIFI_SERVICE))
                .getActiveLockCount();
    }

    @Test
    public void androidRestartsItIfItWasKilled() {
        start();
        assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1));
    }

    private int status(int port, String token) throws IOException {
        HttpURLConnection connection = (HttpURLConnection)
                new URL("http://127.0.0.1:" + port + "/status").openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection.getResponseCode();
    }

    @Test
    public void startsRestOnceItsPortIsFree() throws Exception {
        ServerSocket other = new ServerSocket(0);
        int port = other.getLocalPort();
        store.save(Setting.REST_PORT, String.valueOf(port));
        store.save(Setting.REST_ENABLED, "true");
        start();
        assertFalse(service.restError().isEmpty());
        other.close();
        runFor(70);
        assertEquals("", service.restError());
        String token = store.load().restToken();
        assertEquals(200, status(port, token));
        assertEquals(401, status(port, token.substring(1)));
        store.save(Setting.REST_ENABLED, "false");
        runFor(0);
        waitUntilFree(port);
    }
}

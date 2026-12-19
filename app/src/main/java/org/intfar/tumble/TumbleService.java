package org.intfar.tumble;

import android.annotation.SuppressLint;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import org.intfar.tumble.core.Api;
import org.intfar.tumble.core.HttpServer;
import org.intfar.tumble.core.LevelLog;
import org.intfar.tumble.core.MachineState;
import org.intfar.tumble.core.MdnsResponder;
import org.intfar.tumble.core.Monitor;
import org.intfar.tumble.core.SavedState;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.core.Settings;
import org.intfar.tumble.core.ThresholdAdvisor;
import org.intfar.tumble.core.Timestamps;
import org.intfar.tumble.core.Webhook;
import org.intfar.tumble.sensors.BatterySource;
import org.intfar.tumble.sensors.Reading;
import org.intfar.tumble.sensors.SensorHub;
import org.intfar.tumble.sensors.WifiSource;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Watches the machine for as long as it runs: reads the accelerometer, tells Home
 * Assistant what happens, and answers the REST API.
 *
 * <p>Sensors, the timer and settings changes all run on one background thread. REST
 * requests and the screens call in from others, so what they touch is either
 * immutable, volatile or synchronized.
 */
public final class TumbleService extends Service
        implements SensorEventListener, SharedPreferences.OnSharedPreferenceChangeListener,
        Api.Backend {
    private static final String TAG = "Tumble";
    private static final String STATE_PREFERENCES = "service";
    private static final String WANTED = "wanted";
    private static final String SAVED_PREFERENCES = "saved";
    private static final String SAVED = "state";
    private static final long SAVE_EVERY_MS = 60_000;
    /** How often to try again to open the REST port, or to wake the shared sensors. */
    private static final long RETRY_MS = 60_000;
    private static final long MAX_STOP_MS = 2_000;
    private static final long WINDOW_MS = 2_000;
    private static final int WINDOWS_PER_LOG_LINE = 5;
    private static final long MAX_LOG_BYTES = 1024 * 1024;
    private static final int SAMPLE_PERIOD_US = 20_000; // 50 a second

    private static volatile TumbleService running;

    private HandlerThread thread;
    private Handler handler;
    private SettingsStore store;
    private volatile Settings settings;
    private Monitor monitor;
    private SensorHub sensors;
    private Webhook webhook;
    private LevelLog log;
    private long startedAt;
    private PowerManager.WakeLock cpuLock;
    private PowerManager.WakeLock screenLock;
    private WifiManager.WifiLock wifiLock;

    private WifiManager.MulticastLock multicastLock;

    private volatile MdnsResponder responder;
    private String responderName = "";
    private HttpServer server;
    private int serverPort;
    private long serverTriedAt;
    private volatile String serverError = "";
    private long lastCheckIn;
    private String checkedInTo;
    private int announcedInterval;
    private long lastSave;
    private boolean savedForGood;
    private double logTotal;
    private int logWindows;
    private int logLevels;
    private volatile boolean hasAccelerometer = true;
    /** When the shared sensors were last started again, or 0 if they never were. */
    private long sensorsRestartedAt;
    /** Held from a change until its message is queued, so messages leave in order. */
    private final Object ordering = new Object();

    /** Starts monitoring, now and after every reboot. */
    public static void start(Context context) {
        setWanted(context, true);
        Intent intent = new Intent(context, TumbleService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    /** Stops monitoring until {@link #start} is called again. */
    public static void stop(Context context) {
        setWanted(context, false);
        context.stopService(new Intent(context, TumbleService.class));
    }

    /** True unless the owner has stopped monitoring. */
    public static boolean isWanted(Context context) {
        return context.getSharedPreferences(STATE_PREFERENCES, MODE_PRIVATE)
                .getBoolean(WANTED, true);
    }

    private static void setWanted(Context context, boolean wanted) {
        context.getSharedPreferences(STATE_PREFERENCES, MODE_PRIVATE)
                .edit().putBoolean(WANTED, wanted).apply();
    }

    /** The running service, or null. The screens use this; they share its process. */
    public static TumbleService running() {
        return running;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        goToForeground();
        startedAt = SystemClock.elapsedRealtime();
        store = new SettingsStore(this);
        thread = new HandlerThread("monitor");
        thread.start();
        handler = new Handler(thread.getLooper());
        webhook = new Webhook(this::saveSoon);
        loadSettings();
        monitor = new Monitor(startedAt);
        restoreState();
        sensors = SensorHub.create(this);
        log = new LevelLog(getFilesDir(), MAX_LOG_BYTES);
        acquireLocks();

        store.addListener(this);
        running = this;
        handler.post(() -> {
            startAccelerometer();
            applySettings();
        });
        handler.postDelayed(this::tick, WINDOW_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = null;
        store.removeListener(this);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> {
            sensors.share(Collections.<String>emptySet(), handler);
            stopServer();
            setHostName("");
            setScreenLock(false);
            thread.quit();
        });
        // Wait for a tick that's running. It can add an event, or start the accelerometer.
        try {
            thread.join(MAX_STOP_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        ((SensorManager) getSystemService(SENSOR_SERVICE)).unregisterListener(this);
        webhook.stop();
        saveState(true);
        multicastLock.release();
        wifiLock.release();
        cpuLock.release();
        Notifications.remove(this);
        super.onDestroy();
    }

    private void goToForeground() {
        String text = getString(R.string.state_idle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(Notifications.ONGOING_ID, Notifications.ongoing(this, text),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(Notifications.ONGOING_ID, Notifications.ongoing(this, text));
        }
    }

    private void restoreState() {
        String saved = getSharedPreferences(SAVED_PREFERENCES, MODE_PRIVATE)
                .getString(SAVED, "");
        if (!SavedState.restore(
                saved, monitor, webhook, startedAt, System.currentTimeMillis())
                && !saved.isEmpty()) {
            Log.w(TAG, "Starting over: what was saved is more than an hour old, or the "
                    + "clock is wrong. Saved: " + saved);
        }
        Notifications.update(this, getString(stateText(monitor.state())));
    }

    private void saveSoon() {
        handler.post(() -> saveState(false));
    }

    /**
     * Saves what a restart needs. Phones don't always say when they stop an app, so this
     * runs after every change, and once a minute to show how long the break was.
     *
     * @param last true to ignore any later call, which could overwrite the next service's
     */
    @SuppressLint("ApplySharedPref") // It has to be on disk before the app can be killed.
    private synchronized void saveState(boolean last) {
        if (savedForGood) {
            return;
        }
        savedForGood = last;
        lastSave = SystemClock.elapsedRealtime();
        getSharedPreferences(SAVED_PREFERENCES, MODE_PRIVATE).edit()
                .putString(SAVED, SavedState.save(
                        monitor, webhook, lastSave, System.currentTimeMillis()))
                .commit();
    }

    // Held for as long as the service runs: watching around the clock is its whole job,
    // and the phone is meant to stay plugged in.
    @SuppressLint("WakelockTimeout")
    @SuppressWarnings("deprecation") // No other way to keep a screen on from a service.
    private void acquireLocks() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        cpuLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tumble:cpu");
        cpuLock.acquire();
        screenLock = power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP, "tumble:screen");
        screenLock.setReferenceCounted(false);
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tumble:wifi");
        wifiLock.acquire();
        // Without this, phones ignore other devices asking for our host name.
        multicastLock = wifi.createMulticastLock("tumble:mdns");
        multicastLock.acquire();
    }

    @SuppressLint("WakelockTimeout")
    private void setScreenLock(boolean on) {
        if (on && !screenLock.isHeld()) {
            screenLock.acquire();
        } else if (!on && screenLock.isHeld()) {
            screenLock.release();
        }
    }

    private void startAccelerometer() {
        SensorManager manager = (SensorManager) getSystemService(SENSOR_SERVICE);
        Sensor accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        manager.unregisterListener(this);
        hasAccelerometer = accelerometer != null;
        if (accelerometer == null) {
            Log.e(TAG, "This phone has no accelerometer");
        } else if (!manager.registerListener(
                this, accelerometer, SAMPLE_PERIOD_US, handler)) {
            Log.e(TAG, "The accelerometer didn't start");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        monitor.addSample(event.values[0], event.values[1], event.values[2]);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Irrelevant to shaking.
    }

    private void tick() {
        handler.postDelayed(this::tick, WINDOW_MS);
        long now = SystemClock.elapsedRealtime();
        boolean changed;
        synchronized (ordering) {
            changed = monitor.tick(now, settings);
            if (changed) {
                MachineState state = monitor.state();
                webhook.sendEvent(message(state.wireName()));
                Notifications.update(this, getString(stateText(state)));
            }
        }
        keepSensorsGoing(now);
        writeLog(changed);
        if (changed) {
            saveState(false);
            lastCheckIn = now;
        } else if (now - lastCheckIn >= settings.checkInSeconds() * 1000L) {
            checkIn();
        }
        if (now - lastSave >= SAVE_EVERY_MS) {
            saveState(false);
        }
        if (server == null && settings.restEnabled() && now - serverTriedAt >= RETRY_MS) {
            // Another app may have let go of the port.
            startServer(settings.restPort());
        }
    }

    private void keepSensorsGoing(long now) {
        if (!monitor.sensorOk() && hasAccelerometer) {
            // Some phones stop the sensor when the screen turns off, but start it
            // again for an app that asks while it's off.
            startAccelerometer();
            // The others probably stopped too. They lose their readings, so not every time.
            if (sensorsRestartedAt == 0 || now - sensorsRestartedAt >= RETRY_MS) {
                sensors.restart(handler);
                sensorsRestartedAt = now;
            }
        }
    }

    private void writeLog(boolean flush) {
        if (monitor.sensorOk()) {
            logTotal += monitor.levelMg();
            logLevels++;
        }
        logWindows++;
        if (logWindows < WINDOWS_PER_LOG_LINE && !flush) {
            return;
        }
        try {
            log.append(System.currentTimeMillis(),
                    logLevels == 0 ? Double.NaN : logTotal / logLevels, monitor.state());
        } catch (IOException e) {
            Log.w(TAG, "Could not write the log", e);
        }
        logTotal = 0;
        logWindows = 0;
        logLevels = 0;
    }

    private void checkIn() {
        lastCheckIn = SystemClock.elapsedRealtime();
        checkedInTo = settings.webhookUrl();
        announcedInterval = settings.checkInSeconds();
        synchronized (ordering) {
            webhook.sendCheckIn(message("check_in"));
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
        loadSettings();
        handler.post(this::applySettings);
    }

    /** Sets the webhook's URL at once, so a test sent right after saving it isn't lost. */
    private void loadSettings() {
        settings = store.load();
        webhook.setUrl(settings.webhookUrl());
    }

    private void applySettings() {
        Settings current = settings;
        sensors.share(current.sharedSensors(), handler);
        setScreenLock(current.keepScreenOn());
        if (server != null && (!current.restEnabled() || serverPort != current.restPort())) {
            stopServer();
        }
        if (current.restEnabled() && server == null) {
            startServer(current.restPort());
        }
        setHostName(current.restEnabled() ? current.hostName() : "");
        if (!current.webhookUrl().equals(checkedInTo)
                || current.checkInSeconds() != announcedInterval) {
            // Shows at once whether a new URL works, and says when to expect the next one.
            checkIn();
        }
    }

    /** @param name the name to answer to, or an empty string for none */
    private void setHostName(String name) {
        if (name.equals(responderName)) {
            return;
        }
        if (responder != null) {
            responder.stop();
        }
        responder = name.isEmpty() ? null : new MdnsResponder(name);
        responderName = name;
    }

    private void startServer(int port) {
        serverTriedAt = SystemClock.elapsedRealtime();
        try {
            server = new HttpServer(port, new Api(this));
            serverPort = port;
            serverError = "";
        } catch (IOException e) {
            Log.w(TAG, "Could not start REST", e);
            serverError = String.valueOf(e.getMessage());
        }
    }

    private void stopServer() {
        if (server != null) {
            server.stop();
            server = null;
        }
        serverError = "";
    }

    /** What to show for a state. */
    public static int stateText(MachineState state) {
        switch (state) {
            case RUNNING: return R.string.state_running;
            case DONE: return R.string.state_done;
            default: return R.string.state_idle;
        }
    }

    // What the screens need.

    public Monitor monitor() {
        return monitor;
    }

    public boolean hasAccelerometer() {
        return hasAccelerometer;
    }

    /** Why REST isn't running although it's switched on, or an empty string. */
    public String restError() {
        return serverError;
    }

    /** The host name in use, such as {@code tumble.local}, or an empty string. */
    public String host() {
        MdnsResponder current = responder;
        return current == null ? "" : current.host();
    }

    public boolean webhookConfigured() {
        return webhook.isConfigured();
    }

    public String webhookError() {
        return webhook.lastError();
    }

    public long webhookLastSuccess() {
        return webhook.lastSuccess();
    }

    /** A trigger level based on the last minute, or 0 if it's too still to say. */
    public int suggestThreshold() {
        return ThresholdAdvisor.suggest(monitor.recentLevels());
    }

    // What REST needs.

    @Override
    public Settings settings() {
        return settings;
    }

    @Override
    public void save(Map<Setting, String> changes) {
        store.save(changes);
        loadSettings();
    }

    @Override
    public JSONObject status() throws JSONException {
        return describe()
                .put("threshold_mg", settings.thresholdMg())
                .put("uptime_seconds", (SystemClock.elapsedRealtime() - startedAt) / 1000)
                .put("webhook", new JSONObject()
                        .put("configured", webhook.isConfigured())
                        .put("last_success", webhook.lastSuccess() == 0
                                ? JSONObject.NULL : Timestamps.iso(webhook.lastSuccess()))
                        .put("last_error", webhook.lastError())
                        .put("waiting", webhook.waiting())
                        .put("dropped", webhook.dropped()));
    }

    @Override
    public JSONArray sensors() throws JSONException {
        return sensors.describeAll();
    }

    @Override
    public JSONObject sensor(String key) throws JSONException {
        return sensors.describeShared(key);
    }

    @Override
    public byte[] log() throws IOException {
        return log.read();
    }

    @Override
    public void sendTest() {
        synchronized (ordering) {
            webhook.sendTest(message("test"));
        }
    }

    @Override
    public void reset() {
        synchronized (ordering) {
            monitor.reset(SystemClock.elapsedRealtime());
            Notifications.update(this, getString(R.string.state_idle));
            webhook.sendEvent(message("reset"));
        }
        saveSoon();
    }

    private String message(String event) {
        try {
            return describe()
                    .put("event", event)
                    .put("time", Timestamps.iso(System.currentTimeMillis()))
                    .put("check_in_seconds", settings.checkInSeconds())
                    .put("readings", sensors.sharedReadings())
                    .toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What a status answer and a webhook message have in common. */
    private JSONObject describe() throws JSONException {
        long age = SystemClock.elapsedRealtime() - monitor.since();
        Reading wifi = new WifiSource(this).latest();
        return new JSONObject()
                .put("device", settings.deviceName())
                .put("host", host())
                .put("state", monitor.state().wireName())
                .put("state_since", Timestamps.iso(System.currentTimeMillis() - age))
                .put("level_mg", Math.round(monitor.levelMg() * 10) / 10.0)
                .put("sensor_ok", monitor.sensorOk())
                .put("battery", SensorHub.valuesOf(new BatterySource(this).latest()))
                .put("wifi_dbm", wifi == null ? JSONObject.NULL : wifi.values().get("value"))
                .put("app_version", BuildConfig.VERSION_NAME);
    }
}

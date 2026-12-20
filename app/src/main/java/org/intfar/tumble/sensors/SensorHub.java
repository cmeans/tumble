package org.intfar.tumble.sensors;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.Handler;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.intfar.tumble.core.Timestamps;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Every reading this phone offers, and which of them are being shared. */
public final class SensorHub {
    /** In every message anyway, so there's no choice to offer. */
    private static final Set<String> ALWAYS_SHARED = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(BatterySource.KEY, WifiSource.KEY)));

    private final Map<String, ReadingSource> sources = new LinkedHashMap<>();
    private volatile Set<String> shared = Collections.emptySet();

    private SensorHub() {
    }

    /** Finds everything readable on this phone. Nothing is started yet. */
    public static SensorHub create(Context context) {
        SensorHub hub = new SensorHub();
        hub.add(new BatterySource(context));
        hub.add(new WifiSource(context));
        // To offer something new, implement ReadingSource and add it here.
        hub.addHardware((SensorManager) context.getSystemService(Context.SENSOR_SERVICE));
        return hub;
    }

    private void add(ReadingSource source) {
        sources.put(source.key(), source);
    }

    private void addHardware(SensorManager manager) {
        for (Sensor sensor : manager.getSensorList(Sensor.TYPE_ALL)) {
            if (!HardwareSensorSource.isReadable(sensor)) {
                continue;
            }
            SensorTypes.Description description = SensorTypes.describe(sensor.getType());
            String key = description.key;
            for (int copy = 2; sources.containsKey(key); copy++) {
                key = description.key + "_" + copy;
            }
            add(new HardwareSensorSource(manager, sensor, description, key));
        }
    }

    public Collection<ReadingSource> sources() {
        return Collections.unmodifiableCollection(sources.values());
    }

    /** True if the owner can't stop sharing a source. */
    public static boolean isAlwaysShared(String key) {
        return ALWAYS_SHARED.contains(key);
    }

    /** Starts sources that have become shared and stops those that no longer are. */
    public void share(Set<String> chosen, Handler handler) {
        Set<String> wanted = new LinkedHashSet<>(ALWAYS_SHARED);
        wanted.addAll(chosen);
        run(wanted, handler);
    }

    public void stop() {
        run(Collections.<String>emptySet(), null);
    }

    private synchronized void run(Set<String> wanted, Handler handler) {
        Set<String> next = new LinkedHashSet<>();
        for (ReadingSource source : sources.values()) {
            boolean was = shared.contains(source.key());
            boolean is = wanted.contains(source.key());
            if (is) {
                next.add(source.key());
            }
            if (is && !was) {
                source.start(handler);
            } else if (was && !is) {
                source.stop();
            }
        }
        shared = Collections.unmodifiableSet(next);
    }

    /** Starts the shared sources again, in case the phone has stopped them. */
    public synchronized void restart(Handler handler) {
        for (String key : shared) {
            ReadingSource source = sources.get(key);
            source.stop();
            source.start(handler);
        }
    }

    /** Describes every source, with a reading for those that are shared. */
    public JSONArray describeAll() throws JSONException {
        JSONArray all = new JSONArray();
        for (ReadingSource source : sources.values()) {
            all.put(describe(source));
        }
        return all;
    }

    /** Describes one shared source, or returns null. */
    public JSONObject describeShared(String key) throws JSONException {
        return shared.contains(key) ? describe(sources.get(key)) : null;
    }

    /** The values of every shared source, by key. */
    public JSONObject sharedReadings() throws JSONException {
        JSONObject readings = new JSONObject();
        for (String key : shared) {
            readings.put(key, valuesOf(sources.get(key).latest()));
        }
        return readings;
    }

    /** Turns a reading's values into JSON, or JSON null if there's no reading. */
    public static Object valuesOf(Reading reading) throws JSONException {
        if (reading == null) {
            return JSONObject.NULL;
        }
        JSONObject values = new JSONObject();
        for (Map.Entry<String, Object> value : reading.values().entrySet()) {
            values.put(value.getKey(), value.getValue());
        }
        return values;
    }

    private JSONObject describe(ReadingSource source) throws JSONException {
        boolean isShared = shared.contains(source.key());
        JSONObject json = new JSONObject()
                .put("key", source.key())
                .put("name", source.label())
                .put("unit", source.unit())
                .put("shared", isShared);
        if (isShared) {
            Reading reading = source.latest();
            json.put("values", valuesOf(reading));
            json.put("time", reading == null
                    ? JSONObject.NULL : Timestamps.iso(reading.wallClock()));
        }
        return json;
    }
}

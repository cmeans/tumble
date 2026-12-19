package org.intfar.tumble.sensors;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import java.util.LinkedHashMap;
import java.util.Map;

/** Any sensor Android's {@link SensorManager} knows about. */
final class HardwareSensorSource implements ReadingSource, SensorEventListener {
    private final SensorManager manager;
    private final Sensor sensor;
    private final SensorTypes.Description description;
    private final String key;
    private volatile Reading latest;

    /** @param key the description's key, made unique if the phone has two of them */
    HardwareSensorSource(SensorManager manager, Sensor sensor,
            SensorTypes.Description description, String key) {
        this.manager = manager;
        this.sensor = sensor;
        this.description = description;
        this.key = key;
    }

    /** One-shot sensors fire once and need a different API, so they can't be read. */
    static boolean isReadable(Sensor sensor) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP
                || sensor.getReportingMode() != Sensor.REPORTING_MODE_ONE_SHOT;
    }

    @Override
    public String key() {
        return key;
    }

    @Override
    public String label() {
        return sensor.getName();
    }

    @Override
    public String unit() {
        return description.unit;
    }

    @Override
    public void start(Handler handler) {
        manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler);
    }

    @Override
    public void stop() {
        manager.unregisterListener(this);
        latest = null;
    }

    @Override
    public Reading latest() {
        return latest;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        Map<String, Object> values = new LinkedHashMap<>();
        String[] fields = description.fields;
        int count = fields.length == 0 ? event.values.length
                : Math.min(fields.length, event.values.length);
        for (int i = 0; i < count; i++) {
            float value = event.values[i];
            // JSON has no way to write NaN or infinity.
            if (!Float.isNaN(value) && !Float.isInfinite(value)) {
                values.put(fields.length == 0 ? "value_" + i : fields[i], (double) value);
            }
        }
        latest = new Reading(System.currentTimeMillis(), values);
    }

    @Override
    public void onAccuracyChanged(Sensor changed, int accuracy) {
        // Not reported.
    }
}

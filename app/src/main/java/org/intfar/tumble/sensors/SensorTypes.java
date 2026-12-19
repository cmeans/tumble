package org.intfar.tumble.sensors;

import android.annotation.SuppressLint;
import android.hardware.Sensor;
import android.util.SparseArray;

/**
 * Names, units and value names for the hardware sensors we know. Others still work,
 * as {@code type_<number>} with numbered values; add a line here to name them.
 */
final class SensorTypes {
    static final class Description {
        final String key;
        final String unit;
        final String[] fields;

        Description(String key, String unit, String... fields) {
            this.key = key;
            this.unit = unit;
            this.fields = fields;
        }
    }

    private static final SparseArray<Description> KNOWN = new SparseArray<>();

    static {
        describeAll();
    }

    private SensorTypes() {
    }

    // The constants are compiled in as numbers, so naming newer sensors is harmless on
    // Android versions that don't have them. TYPE_ORIENTATION is deprecated but is the
    // easiest compass on old phones.
    @SuppressLint("InlinedApi")
    @SuppressWarnings("deprecation")
    private static void describeAll() {
        add(Sensor.TYPE_ACCELEROMETER, "accelerometer", "m/s²", "x", "y", "z");
        add(Sensor.TYPE_LINEAR_ACCELERATION, "linear_acceleration", "m/s²", "x", "y", "z");
        add(Sensor.TYPE_GRAVITY, "gravity", "m/s²", "x", "y", "z");
        add(Sensor.TYPE_GYROSCOPE, "gyroscope", "rad/s", "x", "y", "z");
        add(Sensor.TYPE_MAGNETIC_FIELD, "magnetic_field", "µT", "x", "y", "z");
        add(Sensor.TYPE_ORIENTATION, "orientation", "°", "azimuth", "pitch", "roll");
        add(Sensor.TYPE_ROTATION_VECTOR, "rotation_vector", "", "x", "y", "z", "w", "accuracy");
        add(Sensor.TYPE_LIGHT, "light", "lx", "value");
        add(Sensor.TYPE_PROXIMITY, "proximity", "cm", "value");
        add(Sensor.TYPE_PRESSURE, "pressure", "hPa", "value");
        add(Sensor.TYPE_AMBIENT_TEMPERATURE, "ambient_temperature", "°C", "value");
        add(Sensor.TYPE_RELATIVE_HUMIDITY, "relative_humidity", "%", "value");
    }

    private static void add(int type, String key, String unit, String... fields) {
        KNOWN.put(type, new Description(key, unit, fields));
    }

    static Description describe(int type) {
        Description known = KNOWN.get(type);
        return known != null ? known : new Description("type_" + type, "");
    }
}

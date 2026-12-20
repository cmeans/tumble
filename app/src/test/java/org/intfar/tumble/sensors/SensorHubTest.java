package org.intfar.tumble.sensors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.SensorEventBuilder;
import org.robolectric.shadows.ShadowSensor;
import org.robolectric.shadows.ShadowSensorManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {24, 36})
public class SensorHubTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ShadowSensorManager manager = shadowOf(
            (SensorManager) context.getSystemService(Context.SENSOR_SERVICE));
    private Sensor light;
    private SensorHub hub;

    @Before
    public void createHub() {
        light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT);
        manager.addSensor(light);
        manager.addSensor(ShadowSensor.newInstance(Sensor.TYPE_LIGHT));
        manager.addSensor(ShadowSensor.newInstance(1234));
        hub = SensorHub.create(context);
    }

    private void measure(float lux) {
        manager.sendSensorEventToListeners(SensorEventBuilder.newBuilder()
                .setSensor(light).setValues(new float[] {lux}).build());
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void findsEverySensorAndNamesEachDifferently() {
        Set<String> keys = new HashSet<>();
        for (ReadingSource source : hub.sources()) {
            assertTrue(source.key(), keys.add(source.key()));
        }
        for (String key : new String[] {
            "battery", "wifi_signal", "light", "light_2", "type_1234"}) {
            assertTrue(key, keys.contains(key));
        }
    }

    @Test
    public void readsOnlyWhatIsShared() throws Exception {
        measure(10);
        assertNull(hub.describeShared("light"));
        assertTrue(manager.getListeners().isEmpty());

        hub.share(Collections.singleton("light"), handler);
        measure(20);
        assertEquals(20, hub.sharedReadings().getJSONObject("light").getDouble("value"), 0);
        assertEquals(20, hub.describeShared("light")
                .getJSONObject("values").getDouble("value"), 0);

        hub.share(Collections.<String>emptySet(), handler);
        measure(30);
        assertNull(hub.describeShared("light"));
        assertFalse(hub.sharedReadings().has("light"));
        assertTrue(manager.getListeners().isEmpty());
        // What it last said is old by the time it's shared again.
        hub.share(Collections.singleton("light"), handler);
        assertTrue(hub.sharedReadings().isNull("light"));
    }

    @Test
    public void alwaysSharesWhatEveryMessageHolds() throws Exception {
        hub.share(Collections.<String>emptySet(), handler);
        assertTrue(hub.sharedReadings().has("battery"));
        assertTrue(hub.sharedReadings().has("wifi_signal"));
        JSONArray all = hub.describeAll();
        for (int i = 0; i < all.length(); i++) {
            JSONObject sensor = all.getJSONObject(i);
            assertEquals(SensorHub.isAlwaysShared(sensor.getString("key")),
                    sensor.getBoolean("shared"));
            assertEquals(sensor.getBoolean("shared"), sensor.has("values"));
        }
    }

    @Test
    public void ignoresUnknownSensorsAndRestartsAndStopsTheOthers() throws Exception {
        hub.share(new HashSet<>(Arrays.asList("light", "no_such_thing")), handler);
        assertFalse(hub.sharedReadings().has("no_such_thing"));
        // As some phones do when the screen turns off.
        ((SensorManager) context.getSystemService(Context.SENSOR_SERVICE))
                .unregisterListener(manager.getListeners().get(0));
        measure(30);
        assertTrue(hub.sharedReadings().isNull("light"));
        hub.restart(handler);
        measure(40);
        assertEquals(40, hub.sharedReadings().getJSONObject("light").getDouble("value"), 0);
        hub.stop();
        assertEquals(0, hub.sharedReadings().length());
        assertTrue(manager.getListeners().isEmpty());
    }
}

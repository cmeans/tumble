package org.intfar.tumble.sensors;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import java.util.LinkedHashMap;
import java.util.Map;

/** Battery charge, temperature and whether it's plugged in. */
public final class BatterySource implements ReadingSource {
    static final String KEY = "battery";

    private final Context context;

    public BatterySource(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String label() {
        return "Battery";
    }

    @Override
    public String unit() {
        return "";
    }

    @Override
    public void start(Handler handler) {
        // Android keeps the last battery report, so there's nothing to listen for.
    }

    @Override
    public void stop() {
        // Nothing was started.
    }

    @Override
    public Reading latest() {
        Intent report = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (report == null) {
            return null;
        }
        int level = report.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
        int scale = Math.max(1, report.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("percent", 100 * level / scale);
        values.put("temperature_c",
                report.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0);
        values.put("plugged_in", report.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
        return new Reading(System.currentTimeMillis(), values);
    }
}

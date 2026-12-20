package org.intfar.tumble.sensors;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import java.util.Collections;

/** Wi-Fi signal strength. */
public final class WifiSource implements ReadingSource {
    static final String KEY = "wifi_signal";
    /** What Android reports when it isn't connected. */
    private static final int NO_SIGNAL = -127;

    private final WifiManager wifi;

    public WifiSource(Context context) {
        wifi = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String label() {
        return "Wi-Fi signal";
    }

    @Override
    public String unit() {
        return "dBm";
    }

    @Override
    public void start(Handler handler) {
        // Read on demand.
    }

    @Override
    public void stop() {
        // Nothing was started.
    }

    @Override
    @SuppressWarnings("deprecation") // The replacement needs Android 12.
    public Reading latest() {
        WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
        if (info == null || info.getRssi() <= NO_SIGNAL) {
            return null;
        }
        return new Reading(System.currentTimeMillis(),
                Collections.<String, Object>singletonMap("value", info.getRssi()));
    }
}

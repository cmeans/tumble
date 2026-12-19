package org.intfar.tumble.sensors;

import android.os.Handler;

/**
 * Something on the phone that can be read. Implement this and add it in
 * {@link SensorHub#create} to make it available on the Sensors screen, over REST and
 * in check-ins. Hardware sensors are found automatically and don't need one.
 */
public interface ReadingSource {
    /** A short, stable name: lower-case letters, digits and underscores. */
    String key();

    /** The name shown to people. */
    String label();

    /** The unit of the values, or an empty string. */
    String unit();

    /** Begins reading. Only called while the owner is sharing this source. */
    void start(Handler handler);

    void stop();

    /** The newest reading, or null if there hasn't been one. Called from any thread. */
    Reading latest();
}

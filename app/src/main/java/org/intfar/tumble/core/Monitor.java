package org.intfar.tumble.core;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

/**
 * Follows one machine: takes samples in, keeps the current level and state. Safe to
 * use from several threads.
 */
public final class Monitor {
    /** Fewer samples than this in a window means the sensor has stopped. */
    static final int MIN_SAMPLES = 5;
    private static final int RECENT_LEVELS = 30;

    private final VibrationMeter meter = new VibrationMeter();
    private final LinkedList<Double> recent = new LinkedList<>();
    private final ActivityDetector detector;
    private double level;
    private long lastLevelAt;
    private boolean sensorOk = true;

    public Monitor(long now) {
        detector = new ActivityDetector(now);
    }

    public synchronized void addSample(double x, double y, double z) {
        meter.add(x, y, z);
    }

    /**
     * Closes the current window. Call it every couple of seconds.
     *
     * @return true if the state changed
     */
    public synchronized boolean tick(long now, Settings settings) {
        if (now - lastLevelAt > ActivityDetector.MAX_GAP_MS) {
            // Levels from before a hole like this say nothing about the machine now.
            recent.clear();
        }
        sensorOk = meter.count() >= MIN_SAMPLES;
        double drained = meter.drainMg();
        if (!sensorOk) {
            // No data isn't the same as no shaking: never call a run done because of it.
            level = 0;
            return false;
        }
        level = drained;
        lastLevelAt = now;
        recent.addLast(level);
        if (recent.size() > RECENT_LEVELS) {
            recent.removeFirst();
        }
        return detector.update(now, level, settings);
    }

    public synchronized void reset(long now) {
        detector.reset(now);
    }

    synchronized void restore(MachineState state, long since) {
        detector.restore(state, since);
    }

    public synchronized double levelMg() {
        return level;
    }

    /** False if the accelerometer has stopped sending readings. */
    public synchronized boolean sensorOk() {
        return sensorOk;
    }

    public synchronized MachineState state() {
        return detector.state();
    }

    public synchronized long since() {
        return detector.since();
    }

    /**
     * Levels from about the last minute, oldest first. Forgotten once the sensor has been
     * stopped for {@link ActivityDetector#MAX_GAP_MS}.
     */
    public synchronized List<Double> recentLevels() {
        return new ArrayList<>(recent);
    }
}

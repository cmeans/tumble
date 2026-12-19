package org.intfar.tumble.core;

/**
 * Turns raw accelerometer samples into one number: how much the phone is shaking.
 *
 * <p>The level is the standard deviation of the acceleration over a window, all
 * three axes combined, in thousandths of a g (mg). Gravity is constant within a
 * window, so it cancels out and the phone can sit at any angle.
 */
public final class VibrationMeter {
    private static final double MG_PER_MS2 = 1000.0 / 9.80665;

    private final double[] mean = new double[3];
    private final double[] squares = new double[3];
    private int count;

    /** Adds one sample, in m/s² as Android reports it. */
    public void add(double x, double y, double z) {
        count++;
        accumulate(0, x);
        accumulate(1, y);
        accumulate(2, z);
    }

    // Welford's method: stable, and needs no sample buffer.
    private void accumulate(int axis, double value) {
        double delta = value - mean[axis];
        mean[axis] += delta / count;
        squares[axis] += delta * (value - mean[axis]);
    }

    /** Samples in the current window. */
    public int count() {
        return count;
    }

    /** Returns the level for the current window and starts a new one. */
    public double drainMg() {
        double level = count < 2
                ? 0
                : Math.sqrt((squares[0] + squares[1] + squares[2]) / count) * MG_PER_MS2;
        count = 0;
        for (int axis = 0; axis < 3; axis++) {
            mean[axis] = 0;
            squares[axis] = 0;
        }
        return level;
    }
}

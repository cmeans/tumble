package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class VibrationMeterTest {
    private static final double G = 9.80665;
    private final VibrationMeter meter = new VibrationMeter();

    @Test
    public void stillPhoneReadsZeroAtAnyAngle() {
        for (int i = 0; i < 100; i++) {
            meter.add(G * 0.6, 0, G * 0.8);
        }
        assertEquals(0, meter.drainMg(), 0.001);
    }

    @Test
    public void measuresShakingInThousandthsOfAG() {
        for (int i = 0; i < 100; i++) {
            meter.add(0, 0, G + (i % 2 == 0 ? 0.05 : -0.05) * G);
        }
        assertEquals(50, meter.drainMg(), 0.001);
    }

    @Test
    public void combinesAllThreeAxes() {
        for (int i = 0; i < 100; i++) {
            double sign = i % 2 == 0 ? 1 : -1;
            meter.add(0.03 * G * sign, 0.04 * G * sign, G);
        }
        assertEquals(50, meter.drainMg(), 0.001);
    }

    @Test
    public void drainingStartsANewWindow() {
        meter.add(5, 5, 5);
        meter.add(-5, -5, -5);
        meter.drainMg();
        assertEquals(0, meter.count());
        assertEquals(0, meter.drainMg(), 0);
    }
}

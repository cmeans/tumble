package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import org.junit.Test;

public class MonitorTest {
    /** What the README says a still phone can read. */
    private static final double STILL_PHONE = 10;

    private final Settings settings = TestSettings.with(
            Setting.START_SECONDS, 10, Setting.STOP_SECONDS, 10);
    private final Monitor monitor = new Monitor(0);
    private long now;

    private boolean window(double wobble, int samples) {
        for (int i = 0; i < samples; i++) {
            monitor.addSample(0, 0, 9.8 + (i % 2 == 0 ? wobble : -wobble));
        }
        now += 2000;
        return monitor.tick(now, settings);
    }

    @Test
    public void goesFromSamplesToState() {
        boolean changed = false;
        for (int i = 0; i < 10; i++) {
            changed |= window(1, 100);
        }
        assertTrue(changed);
        assertEquals(MachineState.RUNNING, monitor.state());
        assertEquals(102, monitor.levelMg(), 1);
        assertEquals(51, ThresholdAdvisor.suggest(monitor.recentLevels()));
    }

    @Test
    public void aStoppedSensorNeverLooksLikeAFinishedRun() {
        for (int i = 0; i < 10; i++) {
            window(1, 100);
        }
        for (int i = 0; i < 100; i++) {
            assertFalse(window(0, 0));
        }
        assertFalse(monitor.sensorOk());
        assertEquals(MachineState.RUNNING, monitor.state());
    }

    @Test
    public void suggestsNothingWhenStillOrTooSoon() {
        assertEquals(0, ThresholdAdvisor.suggest(Collections.nCopies(30, 6.0)));
        assertEquals(0, ThresholdAdvisor.suggest(Collections.nCopies(3, 90.0)));
    }

    @Test
    public void neverSuggestsALevelThatAStillPhoneReaches() {
        for (double level = 0; level <= 4000; level += 0.5) {
            int suggestion = ThresholdAdvisor.suggest(Collections.nCopies(30, level));
            if (suggestion != 0) {
                assertTrue(level + " gave " + suggestion, suggestion >= 1.5 * STILL_PHONE);
                assertTrue(level + " gave " + suggestion, suggestion <= 0.75 * level);
            }
        }
        assertEquals(0, ThresholdAdvisor.suggest(Collections.nCopies(30, 19.0)));
        assertEquals(15, ThresholdAdvisor.suggest(Collections.nCopies(30, 20.0)));
    }

    @Test
    public void aGentleMachineFinishesAtTheSuggestedLevel() {
        Settings suggested = TestSettings.with(Setting.THRESHOLD_MG,
                ThresholdAdvisor.suggest(Collections.nCopies(30, 21.0)));
        ActivityDetector detector = new ActivityDetector(0);
        long time = 0;
        for (int i = 0; i < 300; i++) {
            detector.update(time += 2000, 21, suggested);
        }
        assertEquals(MachineState.RUNNING, detector.state());
        for (int i = 0; i < 300; i++) {
            detector.update(time += 2000, STILL_PHONE, suggested);
        }
        assertEquals(MachineState.DONE, detector.state());
    }

    @Test
    public void suggestsNothingFromBeforeTheSensorStopped() {
        for (int i = 0; i < 30; i++) {
            window(3, 100);
        }
        for (int i = 0; i < 20; i++) {
            window(0, 0);
        }
        assertEquals(0, ThresholdAdvisor.suggest(monitor.recentLevels()));
        for (int i = 0; i < 10; i++) {
            window(0.6, 100);
        }
        assertEquals(31, ThresholdAdvisor.suggest(monitor.recentLevels()));
    }

    @Test
    public void suggestsNothingFromBeforeThePhoneSlept() {
        for (int i = 0; i < 30; i++) {
            window(3, 100);
        }
        now += 3_600_000;
        for (int i = 0; i < 5; i++) {
            window(0.6, 100);
        }
        assertEquals(0, ThresholdAdvisor.suggest(monitor.recentLevels()));
    }

    @Test
    public void aMissedWindowDoesNotSpoilCalibration() {
        for (int i = 0; i < 30; i++) {
            window(1, i % 10 == 0 ? 0 : 100);
        }
        assertEquals(51, ThresholdAdvisor.suggest(monitor.recentLevels()));
    }
}

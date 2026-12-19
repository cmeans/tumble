package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ActivityDetectorTest {
    private static final int STEP = 2;
    private static final double SHAKING = 80;
    private static final double STILL = 5;

    private final Settings settings = TestSettings.with(
            Setting.THRESHOLD_MG, 25, Setting.START_SECONDS, 120, Setting.STOP_SECONDS, 300);
    private final ActivityDetector detector = new ActivityDetector(0);
    private long seconds;

    private int feed(int duration, double level) {
        int changes = 0;
        for (int i = 0; i < duration; i += STEP) {
            seconds += STEP;
            if (detector.update(seconds * 1000, level, settings)) {
                changes++;
            }
        }
        return changes;
    }

    @Test
    public void followsAWholeRun() {
        feed(600, STILL);
        assertEquals(MachineState.IDLE, detector.state());
        assertEquals(1, feed(1800, SHAKING));
        assertEquals(MachineState.RUNNING, detector.state());
        assertEquals(1, feed(600, STILL));
        assertEquals(MachineState.DONE, detector.state());
    }

    @Test
    public void reportsWhenTheRunReallyStartedAndEnded() {
        feed(600, STILL);
        feed(1800, SHAKING);
        assertEquals(600_000, detector.since(), 40_000);
        feed(600, STILL);
        assertEquals(2_400_000, detector.since(), 70_000);
    }

    @Test
    public void ignoresABumpOrAClosingDoor() {
        feed(300, STILL);
        assertEquals(0, feed(20, SHAKING * 10));
        assertEquals(0, feed(300, STILL));
        assertEquals(MachineState.IDLE, detector.state());
    }

    @Test
    public void staysRunningThroughAPause() {
        feed(600, SHAKING);
        assertEquals(0, feed(120, STILL));
        assertEquals(0, feed(600, SHAKING));
        assertEquals(MachineState.RUNNING, detector.state());
    }

    @Test
    public void finishesDespiteOccasionalTumblingAfterward() {
        feed(1800, SHAKING);
        for (int i = 0; i < 4; i++) {
            feed(110, STILL);
            feed(10, SHAKING);
        }
        assertEquals(MachineState.DONE, detector.state());
    }

    @Test
    public void occasionalTumblingDoesNotStartANewRun() {
        feed(1800, SHAKING);
        feed(600, STILL);
        for (int i = 0; i < 10; i++) {
            assertEquals(0, feed(10, SHAKING) + feed(110, STILL));
        }
    }

    @Test
    public void detectsTheNextRunAfterDone() {
        feed(600, SHAKING);
        feed(600, STILL);
        assertEquals(1, feed(600, SHAKING));
        assertEquals(MachineState.RUNNING, detector.state());
    }

    @Test
    public void aHoleInTheReadingsIsNotStillness() {
        feed(600, SHAKING);
        seconds += 3600;
        assertEquals(0, feed(60, STILL));
        assertEquals(MachineState.RUNNING, detector.state());
    }

    @Test
    public void aShortStartAndLongStopDoNotFinishImmediately() {
        Settings lopsided = TestSettings.with(
                Setting.START_SECONDS, 10, Setting.STOP_SECONDS, 3600);
        boolean started = false;
        for (int t = 0; t <= 600; t += STEP) {
            started |= detector.update(t * 1000L, t < 300 ? STILL : SHAKING, lopsided);
        }
        assertTrue(started);
        assertEquals(MachineState.RUNNING, detector.state());
    }

    @Test
    public void resetGoesBackToIdle() {
        feed(600, SHAKING);
        detector.reset(seconds * 1000);
        assertEquals(MachineState.IDLE, detector.state());
        assertEquals(seconds * 1000, detector.since());
    }
}

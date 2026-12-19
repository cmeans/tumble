package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import org.junit.Test;

public class MonitorTest {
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
}

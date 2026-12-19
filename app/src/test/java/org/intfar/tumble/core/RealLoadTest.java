package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * Replays levels recorded on a real dryer: two loads, each followed by a short tumble
 * that keeps clothes from creasing. Neither tumble is a load of its own.
 *
 * <p>The recording has a level about every 10 seconds. The app makes one every 2.
 */
public class RealLoadTest {
    private static final double FIRST_STOP = 1_057;
    private static final double SECOND_STOP = 2_177;

    private final List<MachineState> changes = new ArrayList<>();
    private final List<Long> sinceSeconds = new ArrayList<>();

    private void replay(Settings settings) throws IOException {
        ActivityDetector detector = new ActivityDetector(0);
        try (BufferedReader csv = new BufferedReader(new InputStreamReader(
                RealLoadTest.class.getResourceAsStream("/dryer-loads.csv"), Text.UTF_8))) {
            csv.readLine(); // The header.
            String line;
            while ((line = csv.readLine()) != null) {
                String[] cells = line.split(",");
                long now = Long.parseLong(cells[0]) * 1000;
                if (detector.update(now, Double.parseDouble(cells[1]), settings)) {
                    changes.add(detector.state());
                    sinceSeconds.add(detector.since() / 1000);
                }
            }
        }
    }

    private void assertTwoLoads() {
        assertEquals(Arrays.asList(MachineState.RUNNING, MachineState.DONE,
                MachineState.RUNNING, MachineState.DONE), changes);
    }

    @Test
    public void finishesOncePerLoadWithSettingsTunedOnTheDryer() throws Exception {
        replay(TestSettings.with(Setting.THRESHOLD_MG, 76,
                Setting.START_SECONDS, 120, Setting.STOP_SECONDS, 30));
        assertTwoLoads();
        assertEquals(FIRST_STOP, sinceSeconds.get(1), 15);
        assertEquals(SECOND_STOP, sinceSeconds.get(3), 15);
    }

    @Test
    public void finishesOncePerLoadWithTheDefaults() throws Exception {
        replay(TestSettings.with());
        assertTwoLoads();
    }
}

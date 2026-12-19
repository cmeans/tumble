package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LevelLogTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void writesCsv() throws Exception {
        LevelLog log = new LevelLog(folder.getRoot(), 1000);
        log.append(0, 12.34, MachineState.IDLE);
        assertEquals("time,level_mg,state\n1970-01-01T00:00:00Z,12.3,idle\n",
                new String(log.read(), Text.UTF_8));
    }

    @Test
    public void leavesOutALevelItDoesNotHave() throws Exception {
        LevelLog log = new LevelLog(folder.getRoot(), 1000);
        log.append(0, Double.NaN, MachineState.RUNNING);
        assertTrue(new String(log.read(), Text.UTF_8).endsWith("\n1970-01-01T00:00:00Z,,running\n"));
    }

    @Test
    public void dropsTheOldestAndStaysSmall() throws Exception {
        LevelLog log = new LevelLog(folder.getRoot(), 1000);
        for (int i = 0; i < 500; i++) {
            log.append(i * 1000L, i, MachineState.RUNNING);
        }
        String csv = new String(log.read(), Text.UTF_8);
        assertTrue(csv.length() < 2200);
        assertTrue(csv.endsWith(",499.0,running\n"));
    }
}

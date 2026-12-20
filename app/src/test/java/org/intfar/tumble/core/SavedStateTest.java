package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Each test saves from one monitor and webhook and continues in new ones. */
@RunWith(RobolectricTestRunner.class)
public class SavedStateTest {
    private static final long WALL = 1_800_000_000_000L;
    private static final long MINUTE = 60_000;
    private static final String NOWHERE = "http://127.0.0.1:1/";

    private final Settings settings = TestSettings.with(
            Setting.START_SECONDS, 10, Setting.STOP_SECONDS, 10);
    private final Outbox before = new Outbox();
    private final Outbox after = new Outbox();
    private final Webhook webhookBefore = new Webhook(before, 60_000, () -> { });
    private final Webhook webhookAfter = new Webhook(after, 60_000, () -> { });
    private final Monitor monitorBefore = new Monitor(0);
    private final Monitor monitorAfter = new Monitor(1_000);

    @After
    public void stop() {
        webhookBefore.stop();
        webhookAfter.stop();
    }

    private static boolean window(Monitor monitor, long now, double wobble, Settings settings) {
        for (int i = 0; i < 100; i++) {
            monitor.addSample(0, 0, 9.8 + (i % 2 == 0 ? wobble : -wobble));
        }
        return monitor.tick(now, settings);
    }

    /** Runs the machine, so it has been running since 2 s when the clock says 20 s. */
    private String saveWhileRunning() {
        for (long now = 2_000; now <= 20_000; now += 2_000) {
            window(monitorBefore, now, 1, settings);
        }
        assertEquals(MachineState.RUNNING, monitorBefore.state());
        assertEquals(2_000, monitorBefore.since());
        return SavedState.save(monitorBefore, webhookBefore, 20_000, WALL);
    }

    private boolean restore(String saved, long wallClock) {
        return SavedState.restore(saved, monitorAfter, webhookAfter, 1_000, wallClock);
    }

    @Test
    public void aLoadFinishesAfterARestart() {
        restore(saveWhileRunning(), WALL + 5 * MINUTE);
        assertEquals(MachineState.RUNNING, monitorAfter.state());
        assertEquals(1_000 - 5 * MINUTE - 18_000, monitorAfter.since());
        boolean changed = false;
        for (long now = 3_000; now <= 13_000; now += 2_000) {
            assertFalse(changed);
            changed = window(monitorAfter, now, 0, settings);
        }
        assertTrue(changed);
        assertEquals(MachineState.DONE, monitorAfter.state());
    }

    @Test
    public void ignoresWhatIsTooOldOrFromTheFuture() {
        webhookAfter.setUrl(NOWHERE);
        before.addEvent("done");
        String saved = saveWhileRunning();
        assertFalse(restore(saved, WALL + SavedState.MAX_AGE_MS + 1));
        assertFalse(restore(saved, WALL - SavedState.MAX_AGE_MS - 1));
        assertEquals(MachineState.IDLE, monitorAfter.state());
        assertEquals(0, after.size());
        assertTrue(restore(saved, WALL + SavedState.MAX_AGE_MS));
        assertEquals(MachineState.RUNNING, monitorAfter.state());
        assertEquals(1, after.size());
    }

    @Test
    public void aClockSetBackNeverMakesTheLoadYounger() {
        restore(saveWhileRunning(), WALL - MINUTE);
        assertEquals(1_000 - 18_000, monitorAfter.since());
    }

    @Test
    public void undeliveredEventsAndTestsKeepTheirOrder() throws Exception {
        before.addEvent("running");
        before.addTest("test \"é\"");
        before.addCheckIn("old news");
        before.addEvent("done");
        String saved = SavedState.save(monitorBefore, webhookBefore, 0, WALL);
        assertEquals(3, new JSONObject(saved).getJSONArray("messages").length());
        // Not through a webhook: its own thread would compete for the messages.
        after.restore(new JSONObject(saved).getJSONArray("messages"));
        for (int i = 0; i < Outbox.MAX_WAITING; i++) {
            after.addTest("later test");
        }
        List<String> sent = new ArrayList<>();
        after.deliver(sent::add, () -> { });
        assertEquals(Outbox.MAX_WAITING, sent.size());
        assertEquals(Arrays.asList("running", "done", "later test"), sent.subList(0, 3));
    }

    @Test
    public void restoresNoMessagesWithoutAUrl() {
        before.addEvent("done");
        restore(saveWhileRunning(), WALL);
        assertEquals(MachineState.RUNNING, monitorAfter.state());
        assertEquals(0, after.size());
    }

    @Test
    public void ignoresWhatItCannotRead() {
        webhookAfter.setUrl(NOWHERE);
        String good = saveWhileRunning();
        for (String bad : new String[] {"", "{}", "[]", good.substring(0, good.length() / 2),
                good.replace("RUNNING", "SPINNING"), good.replace("messages", "letters")}) {
            assertFalse(restore(bad, WALL));
            assertEquals(bad, MachineState.IDLE, monitorAfter.state());
        }
        restore(good.replace("[]", "[1,{},{\"kind\":\"POEM\",\"body\":\"x\"},"
                + "{\"kind\":\"EVENT\",\"body\":\"done\"}]"), WALL);
        assertEquals(1, after.size());
    }
}

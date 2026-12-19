package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class OutboxTest {
    private final Outbox outbox = new Outbox();
    private final List<String> sent = new ArrayList<>();

    private void failOnce() {
        try {
            outbox.deliver(message -> {
                throw new IOException("offline");
            });
            fail("Should have thrown");
        } catch (IOException expected) {
            // The webhook is unreachable.
        }
    }

    @Test
    public void keepsEventsInOrderUntilDelivered() throws Exception {
        outbox.addEvent("running");
        failOnce();
        outbox.addEvent("done");
        failOnce();
        outbox.deliver(sent::add);
        assertEquals(Arrays.asList("running", "done"), sent);
        assertEquals(0, outbox.size());
    }

    @Test
    public void onlyTheNewestCheckInWaits() throws Exception {
        outbox.addCheckIn("old");
        outbox.addEvent("done");
        outbox.addCheckIn("new");
        outbox.deliver(sent::add);
        assertEquals(Arrays.asList("done", "new"), sent);
    }

    @Test
    public void waitsLongerAfterEachFailureThenRecovers() throws Exception {
        outbox.addEvent("done");
        assertEquals(5_000, outbox.retryDelayMs());
        failOnce();
        assertEquals(5_000, outbox.retryDelayMs());
        failOnce();
        assertEquals(10_000, outbox.retryDelayMs());
        for (int i = 0; i < 60; i++) {
            failOnce();
        }
        assertEquals(300_000, outbox.retryDelayMs());
        outbox.deliver(sent::add);
        assertEquals(5_000, outbox.retryDelayMs());
    }

    @Test
    public void neverGrowsWithoutLimit() {
        for (int i = 0; i < 200; i++) {
            outbox.addEvent("event " + i);
        }
        assertEquals(Outbox.MAX_WAITING, outbox.size());
    }
}

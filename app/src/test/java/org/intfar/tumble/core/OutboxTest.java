package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class OutboxTest {
    private final Outbox outbox = new Outbox();
    private final List<String> sent = new ArrayList<>();

    private void deliver() throws IOException {
        outbox.deliver(sent::add, () -> { });
    }

    private void failOnce() {
        try {
            outbox.deliver(message -> {
                throw new IOException("offline");
            }, () -> { });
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
        deliver();
        assertEquals(Arrays.asList("running", "done"), sent);
        assertEquals(0, outbox.size());
    }

    @Test
    public void onlyTheNewestCheckInWaits() throws Exception {
        outbox.addCheckIn("old");
        outbox.addEvent("done");
        outbox.addCheckIn("new");
        deliver();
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
        deliver();
        assertEquals(5_000, outbox.retryDelayMs());
    }

    @Test
    public void retriesAfterAnyFailure() throws Exception {
        outbox.addEvent("done");
        for (int i = 0; i < 2; i++) {
            boolean even = i % 2 == 0;
            boolean thrown = false;
            try {
                outbox.deliver(message -> {
                    if (even) {
                        throw new IllegalArgumentException("port out of range");
                    }
                    throw new AssertionError("getsockname failed");
                }, () -> { });
            } catch (IllegalArgumentException | AssertionError expected) {
                thrown = true; // Old Android does both.
            }
            assertTrue(thrown);
        }
        assertEquals(10_000, outbox.retryDelayMs());
        deliver();
        assertEquals(Arrays.asList("done"), sent);
    }

    /** Refuses messages that contain "bad". */
    private void refuseBad(String message) throws IOException {
        if (message.contains("bad")) {
            throw new Outbox.RefusedException("The server answered 400");
        }
        sent.add(message);
    }

    private void deliverRefused() throws IOException {
        try {
            outbox.deliver(this::refuseBad, () -> { });
            fail("Should have thrown");
        } catch (Outbox.RefusedException expected) {
            // Nothing after it was accepted.
        }
    }

    @Test
    public void aRefusedMessageDoesNotHoldUpTheRest() throws Exception {
        outbox.addEvent("bad 1");
        outbox.addTest("bad 2");
        outbox.addCheckIn("bad 3");
        outbox.addEvent("done");
        deliverRefused();
        assertEquals(Arrays.asList("done"), sent);
        assertEquals(3, outbox.size());
        assertEquals(0, outbox.dropped());
        outbox.addEvent("running");
        outbox.deliver(this::refuseBad, () -> { });
        assertEquals(Arrays.asList("done", "running"), sent);
        assertEquals(0, outbox.size());
        assertEquals(2, outbox.dropped()); // Check-ins don't count.
    }

    @Test
    public void aMessageRefusedOnceGetsAnotherChance() throws Exception {
        outbox.addEvent("bad");
        outbox.addCheckIn("now");
        deliverRefused();
        deliver(); // The server was only starting.
        assertEquals(Arrays.asList("now", "bad"), sent);
        assertEquals(0, outbox.dropped());
    }

    @Test
    public void anotherServerGetsTwoTriesToo() throws Exception {
        outbox.addEvent("bad");
        deliverRefused();
        deliverRefused();
        outbox.forgetRefusals();
        outbox.addEvent("done");
        deliverRefused();
        assertEquals(1, outbox.size());
        assertEquals(0, outbox.dropped());
    }

    @Test
    public void doesNotCountARefusedMessageThatIsGoneAlready() throws Exception {
        outbox.addEvent("bad");
        deliverRefused();
        outbox.addEvent("done");
        outbox.deliver(message -> {
            if (message.equals("done")) {
                outbox.clear();
            }
            refuseBad(message);
        }, () -> { });
        assertEquals(0, outbox.dropped());
    }

    @Test
    public void keepsEverythingWhileAllOfItIsRefused() throws Exception {
        outbox.addEvent("bad 1");
        outbox.addEvent("bad 2");
        deliverRefused();
        deliverRefused();
        assertEquals(2, outbox.size());
        assertEquals(0, outbox.dropped());
        assertEquals(10_000, outbox.retryDelayMs());
        deliver();
        assertEquals(Arrays.asList("bad 1", "bad 2"), sent);
    }

    @Test
    public void aRefusedMessageWaitsForALaterOneToBeAccepted() throws Exception {
        outbox.addEvent("running");
        outbox.addEvent("bad");
        deliverRefused();
        deliverRefused();
        assertEquals(Arrays.asList("running"), sent);
        assertEquals(1, outbox.size());
        outbox.addCheckIn("now");
        outbox.deliver(this::refuseBad, () -> { });
        assertEquals(0, outbox.size());
        assertEquals(1, outbox.dropped());
    }

    private void addEvents(int count) {
        for (int i = 0; i < count; i++) {
            outbox.addEvent("event " + i);
        }
    }

    @Test
    public void dropsTheOldestEventWhenOnlyEventsWait() throws Exception {
        addEvents(Outbox.MAX_WAITING + 2);
        assertEquals(Outbox.MAX_WAITING, outbox.size());
        assertEquals(2, outbox.dropped());
        deliver();
        assertEquals("event 2", sent.get(0));
        assertEquals("event " + (Outbox.MAX_WAITING + 1), sent.get(sent.size() - 1));
    }

    @Test
    public void testsNeverPushOutAnEvent() throws Exception {
        outbox.addEvent("done");
        for (int i = 0; i < 2 * Outbox.MAX_WAITING; i++) {
            outbox.addTest("test " + i);
        }
        assertEquals(Outbox.MAX_WAITING, outbox.size());
        assertEquals(Outbox.MAX_WAITING + 1, outbox.dropped());
        deliver();
        assertEquals("done", sent.get(0));
        assertEquals("test " + (2 * Outbox.MAX_WAITING - 1), sent.get(sent.size() - 1));
    }

    @Test
    public void aCheckInNeverPushesOutAnEvent() throws Exception {
        addEvents(Outbox.MAX_WAITING);
        outbox.addCheckIn("now");
        assertEquals(0, outbox.dropped());
        deliver();
        assertEquals(Outbox.MAX_WAITING, sent.size());
        assertEquals("event 0", sent.get(0));
        assertFalse(sent.contains("now"));
    }

    @Test
    public void anEventPushesOutACheckInThenATest() throws Exception {
        outbox.addTest("test");
        outbox.addCheckIn("now");
        addEvents(Outbox.MAX_WAITING - 1);
        assertEquals(0, outbox.dropped());
        outbox.addEvent("done");
        assertEquals(1, outbox.dropped());
        deliver();
        assertEquals("event 0", sent.get(0));
        assertEquals("done", sent.get(sent.size() - 1));
        assertEquals(Outbox.MAX_WAITING, sent.size());
    }

    @Test
    public void clearingStartsOver() {
        outbox.addEvent("done");
        failOnce();
        failOnce();
        outbox.clear();
        assertEquals(0, outbox.size());
        assertEquals(5_000, outbox.retryDelayMs());
    }

    @Test
    public void aTestBeingSentMakesRoomForAnEvent() throws Exception {
        outbox.addTest("test");
        addEvents(Outbox.MAX_WAITING - 1);
        try {
            outbox.deliver(message -> {
                outbox.addEvent("last");
                throw new IOException("offline");
            }, () -> { });
            fail("Should have thrown");
        } catch (IOException expected) {
            // The webhook is unreachable.
        }
        deliver();
        assertEquals("event 0", sent.get(0));
        assertEquals("last", sent.get(sent.size() - 1));
        assertEquals(Outbox.MAX_WAITING, sent.size());
    }

    @Test
    public void neverDropsTheEventBeingSent() throws Exception {
        outbox.addEvent("first");
        outbox.deliver(message -> {
            if (message.equals("first")) {
                addEvents(Outbox.MAX_WAITING);
            }
            sent.add(message);
        }, () -> { });
        assertEquals(1, outbox.dropped());
        assertEquals("first", sent.get(0));
        assertEquals("event 1", sent.get(1));
        assertEquals(Outbox.MAX_WAITING, sent.size());
    }
}

package org.intfar.tumble.core;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Decides when the machine starts and finishes.
 *
 * <p>Single levels are noisy: someone bumps the machine, the drum pauses to change
 * direction, or it tumbles for a few seconds now and then once a cycle is over. So
 * each decision looks at a whole period. The machine is running when at least 80%
 * of the start period was shaking, and done when at least 80% of the stop period was still.
 *
 * <p>Times are milliseconds from any clock that never goes backwards.
 */
public final class ActivityDetector {
    static final double RUNNING_SHARE = 0.8;
    static final double STILL_SHARE = 0.2;
    /** A hole in the readings longer than this means we don't know what happened. */
    static final long MAX_GAP_MS = 30_000;

    private static final class Entry {
        final long time;
        final boolean shaking;

        Entry(long time, boolean shaking) {
            this.time = time;
            this.shaking = shaking;
        }
    }

    private final Deque<Entry> history = new ArrayDeque<>();
    private MachineState state = MachineState.IDLE;
    private long since;

    public ActivityDetector(long now) {
        since = now;
    }

    public MachineState state() {
        return state;
    }

    /** When the current state began: the start of the period that proved it. */
    public long since() {
        return since;
    }

    /** Continues from an earlier state. Call it before the first level. */
    public void restore(MachineState earlier, long earlierSince) {
        state = earlier;
        since = earlierSince;
    }

    /**
     * Feeds in one level.
     *
     * @return true if the state changed
     */
    public boolean update(long now, double levelMg, Settings settings) {
        if (!history.isEmpty() && now - history.peekLast().time > MAX_GAP_MS) {
            history.clear();
        }
        history.addLast(new Entry(now, levelMg >= settings.thresholdMg()));

        boolean running = state == MachineState.RUNNING;
        long period = 1000L * (running ? settings.stopSeconds() : settings.startSeconds());
        long from = now - period;
        // Keep one entry at or before the start, as proof the period is fully covered.
        while (history.size() > 1 && second().time <= from) {
            history.removeFirst();
        }
        if (history.peekFirst().time > from) {
            return false;
        }

        double share = shakingShare();
        if (!running && share >= RUNNING_SHARE) {
            enter(MachineState.RUNNING, from);
            return true;
        }
        if (running && share <= STILL_SHARE) {
            enter(MachineState.DONE, from);
            return true;
        }
        return false;
    }

    /** Forgets any run and goes back to idle. */
    public void reset(long now) {
        enter(MachineState.IDLE, now);
    }

    private void enter(MachineState next, long when) {
        state = next;
        since = when;
        // The evidence for one decision must not count toward the next.
        history.clear();
    }

    private Entry second() {
        java.util.Iterator<Entry> entries = history.iterator();
        entries.next();
        return entries.next();
    }

    private double shakingShare() {
        int shaking = 0;
        for (Entry entry : history) {
            if (entry.shaking) {
                shaking++;
            }
        }
        return (double) shaking / history.size();
    }
}

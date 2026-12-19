package org.intfar.tumble.core;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * Messages waiting to reach the webhook, in order.
 *
 * <p>Events such as "done" are kept until they're delivered. A check-in only says how
 * things are right now, so a newer one replaces any that's still waiting.
 */
public final class Outbox {
    /** Delivers one message, or throws if it didn't arrive. */
    public interface Transport {
        void send(String message) throws IOException;
    }

    static final int MAX_WAITING = 50;
    private static final long FIRST_RETRY_MS = 5_000;
    private static final long MAX_RETRY_MS = 300_000;

    private static final class Message {
        final String body;
        final boolean event;

        Message(String body, boolean event) {
            this.body = body;
            this.event = event;
        }
    }

    private final Deque<Message> waiting = new ArrayDeque<>();
    private final long firstRetryMs;
    private int failures;

    public Outbox() {
        this(FIRST_RETRY_MS);
    }

    Outbox(long firstRetryMs) {
        this.firstRetryMs = firstRetryMs;
    }

    /** Adds something that must arrive, even if late. */
    public synchronized void addEvent(String body) {
        add(new Message(body, true));
    }

    /** Adds a report of the current situation. */
    public synchronized void addCheckIn(String body) {
        Iterator<Message> messages = waiting.iterator();
        while (messages.hasNext()) {
            if (!messages.next().event) {
                messages.remove();
            }
        }
        add(new Message(body, false));
    }

    private void add(Message message) {
        if (waiting.size() >= MAX_WAITING) {
            waiting.removeFirst();
        }
        waiting.addLast(message);
    }

    public synchronized int size() {
        return waiting.size();
    }

    /** How long to wait before trying again after a failure. */
    public synchronized long retryDelayMs() {
        int doublings = Math.min(Math.max(failures - 1, 0), 10);
        return Math.min(firstRetryMs << doublings, MAX_RETRY_MS);
    }

    /**
     * Sends everything that's waiting, stopping at the first failure. Call it from one
     * thread at a time; messages can be added from others meanwhile.
     */
    public void deliver(Transport transport) throws IOException {
        Message next;
        while ((next = peek()) != null) {
            try {
                transport.send(next.body);
            } catch (IOException e) {
                synchronized (this) {
                    failures++;
                }
                throw e;
            }
            synchronized (this) {
                failures = 0;
                waiting.remove(next);
            }
        }
    }

    private synchronized Message peek() {
        return waiting.peekFirst();
    }
}

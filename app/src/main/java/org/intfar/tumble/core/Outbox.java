package org.intfar.tumble.core;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Messages waiting to reach the webhook, in order.
 *
 * <p>Events such as "done" are kept until they're delivered or refused. A check-in only says how
 * things are right now, so a newer one replaces any that's still waiting. When too many
 * are waiting, a check-in goes first, then the oldest test, then the oldest event.
 */
public final class Outbox {
    /** Delivers one message, or throws if it didn't arrive. */
    public interface Transport {
        void send(String message) throws IOException;
    }

    /** The server got a message but didn't want it, so sending it again may not help. */
    public static final class RefusedException extends IOException {
        public RefusedException(String reason) {
            super(reason);
        }
    }

    static final int MAX_WAITING = 50;
    private static final long FIRST_RETRY_MS = 5_000;
    private static final long MAX_RETRY_MS = 300_000;

    /** What a message is, in the order they're dropped when there are too many. */
    private enum Kind { CHECK_IN, TEST, EVENT }

    private static final class Message {
        final String body;
        final Kind kind;
        /** How many rounds it was refused in. Only the delivering thread uses it. */
        int refusals;

        Message(String body, Kind kind) {
            this.body = body;
            this.kind = kind;
        }
    }

    private final Deque<Message> waiting = new ArrayDeque<>();
    private final long firstRetryMs;
    private int failures;
    private int dropped;
    /** The one being sent right now, or null. An event that may have arrived isn't dropped. */
    private Message sending;

    public Outbox() {
        this(FIRST_RETRY_MS);
    }

    Outbox(long firstRetryMs) {
        this.firstRetryMs = firstRetryMs;
    }

    /** Adds something that should arrive, even if late. */
    public synchronized void addEvent(String body) {
        add(new Message(body, Kind.EVENT));
    }

    /** Adds a test, which matters less than a real event. */
    public synchronized void addTest(String body) {
        add(new Message(body, Kind.TEST));
    }

    /** Adds a report of the current situation. */
    public synchronized void addCheckIn(String body) {
        Iterator<Message> messages = waiting.iterator();
        while (messages.hasNext()) {
            if (messages.next().kind == Kind.CHECK_IN) {
                messages.remove();
            }
        }
        add(new Message(body, Kind.CHECK_IN));
    }

    private void add(Message message) {
        waiting.addLast(message);
        if (waiting.size() > MAX_WAITING) {
            dropOne();
        }
    }

    private void dropOne() {
        Message least = null;
        for (Message message : waiting) {
            if ((message != sending || message.kind != Kind.EVENT)
                    && (least == null || message.kind.compareTo(least.kind) < 0)) {
                least = message;
            }
        }
        waiting.remove(least);
        if (least.kind != Kind.CHECK_IN) {
            dropped++;
        }
    }

    /** The events and tests that are waiting. A new check-in will say more than an old one. */
    synchronized JSONArray undelivered() throws JSONException {
        JSONArray saved = new JSONArray();
        for (Message message : waiting) {
            if (message.kind != Kind.CHECK_IN) {
                saved.put(new JSONObject()
                        .put("kind", message.kind.name()).put("body", message.body));
            }
        }
        return saved;
    }

    /** Adds what {@link #undelivered} returned, skipping anything it can't read. */
    synchronized void restore(JSONArray saved) {
        for (int i = 0; i < saved.length(); i++) {
            try {
                JSONObject message = saved.getJSONObject(i);
                add(new Message(message.getString("body"),
                        Kind.valueOf(message.getString("kind"))));
            } catch (JSONException | IllegalArgumentException ignored) {
                // Saved by another version.
            }
        }
    }

    /** Forgets everything that's waiting. */
    public synchronized void clear() {
        waiting.clear();
        failures = 0;
    }

    public synchronized int size() {
        return waiting.size();
    }

    /** How many events and tests were dropped: too many were waiting, or it was refused. */
    public synchronized int dropped() {
        return dropped;
    }

    /** How long to wait before trying again after a failure. */
    public synchronized long retryDelayMs() {
        int doublings = Math.min(Math.max(failures - 1, 0), 10);
        return Math.min(firstRetryMs << doublings, MAX_RETRY_MS);
    }

    /**
     * Sends everything that's waiting, stopping at the first failure. Call it from one
     * thread at a time; messages can be added from others meanwhile.
     *
     * <p>A refused message doesn't hold up the rest, and gets another chance in the next
     * round. Once it was refused in two rounds and the server accepts a later one, it's
     * dropped. If the server refuses them all, it's set up wrong, so they all wait.
     *
     * @param onDelivered called after each one that arrived
     */
    public void deliver(Transport transport, Runnable onDelivered) throws IOException {
        List<Message> refused = new ArrayList<>();
        RefusedException refusal = null;
        Message next;
        while ((next = startNext(refused)) != null) {
            try {
                transport.send(next.body);
            } catch (RefusedException e) {
                next.refusals++;
                refused.add(next);
                refusal = e;
                continue;
            } catch (IOException | RuntimeException | AssertionError e) {
                synchronized (this) {
                    failures++;
                    sending = null;
                }
                throw e;
            }
            synchronized (this) {
                failures = 0;
                sending = null;
                waiting.remove(next);
                dropHopeless(refused);
            }
            onDelivered.run();
        }
        if (!refused.isEmpty()) {
            synchronized (this) {
                failures++;
            }
            throw refusal;
        }
    }

    /** Gives every message a fresh start with another server. Call it between rounds. */
    synchronized void forgetRefusals() {
        for (Message message : waiting) {
            message.refusals = 0;
        }
    }

    private void dropHopeless(List<Message> refused) {
        Iterator<Message> messages = refused.iterator();
        while (messages.hasNext()) {
            Message message = messages.next();
            if (message.refusals > 1) {
                messages.remove();
                if (waiting.remove(message) && message.kind != Kind.CHECK_IN) {
                    dropped++;
                }
            }
        }
    }

    /** The first one that wasn't refused in this round, or null. */
    private synchronized Message startNext(List<Message> refused) {
        sending = null;
        for (Message message : waiting) {
            if (!refused.contains(message)) {
                sending = message;
                break;
            }
        }
        return sending;
    }
}

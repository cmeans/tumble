package org.intfar.tumble.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Delivers messages to a webhook, retrying until they arrive or are refused. Without a URL it keeps
 * nothing: by the time there is one, old news such as "done" would only mislead.
 */
public final class Webhook {
    /** For connecting, and for each wait for more data. */
    private static final int TIMEOUT_MS = 10_000;
    /** For the whole exchange, in case a server keeps sending a little at a time. */
    private static final long DEADLINE_MS = 60_000;

    private final Outbox outbox;
    private final Runnable onChange;
    private final long deadlineMs;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService watchdog =
            Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> retry;
    /** True if a round is about to start, which will include any new message. */
    private final AtomicBoolean queued = new AtomicBoolean();
    /** Where this round's messages go. Only the worker thread uses it. */
    private String attempted = "";
    private volatile String url = "";
    private volatile long lastSuccess;
    private volatile String lastError = "";

    /** @param onChange called when the waiting messages may have changed, from any thread */
    public Webhook(Runnable onChange) {
        this(new Outbox(), DEADLINE_MS, onChange);
    }

    Webhook(Outbox outbox, long deadlineMs, Runnable onChange) {
        this.outbox = outbox;
        this.deadlineMs = deadlineMs;
        this.onChange = onChange;
    }

    /** @param url where to send, or an empty string for nowhere */
    public synchronized void setUrl(String url) {
        if (!url.equals(this.url)) {
            this.url = url;
            if (url.isEmpty()) {
                outbox.clear();
                onChange.run();
            }
            lastError = "";
            lastSuccess = 0;
            deliverSoon();
        }
    }

    public synchronized void sendEvent(String json) {
        if (isConfigured()) {
            outbox.addEvent(json);
            onChange.run();
            deliverSoon();
        }
    }

    public synchronized void sendTest(String json) {
        if (isConfigured()) {
            outbox.addTest(json);
            onChange.run();
            deliverSoon();
        }
    }

    public synchronized void sendCheckIn(String json) {
        if (isConfigured()) {
            outbox.addCheckIn(json);
            deliverSoon();
        }
    }

    JSONArray undelivered() throws JSONException {
        return outbox.undelivered();
    }

    synchronized void restore(JSONArray messages) {
        if (isConfigured()) {
            outbox.restore(messages);
            deliverSoon();
        }
    }

    public boolean isConfigured() {
        return !url.isEmpty();
    }

    /** When a message last arrived, or 0. */
    public long lastSuccess() {
        return lastSuccess;
    }

    /** What went wrong with the latest attempt, or an empty string. */
    public String lastError() {
        return lastError;
    }

    public int waiting() {
        return outbox.size();
    }

    /** How many events and tests were lost: too many were waiting, or it was refused. */
    public int dropped() {
        return outbox.dropped();
    }

    /** Stops sending, except for a message that's already on its way. */
    public void stop() {
        worker.shutdownNow();
        watchdog.shutdown();
    }

    /** Tries at once, even during the wait after a failure: the server may be back by now. */
    private void deliverSoon() {
        if (queued.getAndSet(true)) {
            return;
        }
        try {
            worker.execute(this::deliver);
        } catch (RejectedExecutionException ignored) {
            // Already stopped.
        }
    }

    // Only ever runs on the worker thread.
    private void deliver() {
        queued.set(false);
        if (retry != null) {
            retry.cancel(false);
            retry = null;
        }
        String current = url;
        if (current.isEmpty()) {
            return;
        }
        if (!current.equals(attempted)) {
            attempted = current;
            outbox.forgetRefusals();
        }
        try {
            outbox.deliver(this::post, onChange);
        } catch (IOException | RuntimeException | AssertionError e) {
            // Old Android throws the last two for some network problems.
            String reason = e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage();
            synchronized (this) {
                if (attempted.equals(url)) {
                    lastError = reason;
                }
            }
            if (!worker.isShutdown()) {
                retry = worker.schedule(this::deliver, outbox.retryDelayMs(),
                        TimeUnit.MILLISECONDS);
            }
        }
    }

    private void post(String json) throws IOException {
        if (worker.isShutdown()) {
            // The rest has been saved for the next start, which would send it again.
            throw new IOException("Stopped");
        }
        if (!attempted.equals(url)) {
            // The new server hasn't refused anything yet, so it gets a round of its own.
            throw new IOException("The URL changed");
        }
        byte[] body = json.getBytes(Text.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(attempted).openConnection();
        AtomicBoolean tooSlow = new AtomicBoolean();
        ScheduledFuture<?> deadline = limit(connection, tooSlow);
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            // Old Android would reuse one the server has closed since, and fail.
            connection.setRequestProperty("Connection", "close");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = connection.getOutputStream()) {
                if (tooSlow.get()) {
                    // There was no connection to end yet at the deadline.
                    throw new IOException("Connecting took too long");
                }
                out.write(body);
            }
            int status = statusOf(connection);
            if (status < 200 || status > 299) {
                String reason = "The server answered " + status;
                throw isRefusal(status)
                        ? new Outbox.RefusedException(reason) : new IOException(reason);
            }
            synchronized (this) {
                // It may have been changed meanwhile, and this says nothing about the new one.
                if (attempted.equals(url)) {
                    lastSuccess = System.currentTimeMillis();
                    lastError = "";
                }
            }
        } catch (IOException | RuntimeException | AssertionError e) {
            if (tooSlow.get()) {
                throw new IOException("The server took too long to answer");
            }
            throw e;
        } finally {
            if (deadline != null) {
                deadline.cancel(false);
            }
            connection.disconnect();
        }
    }

    private static int statusOf(HttpURLConnection connection) throws IOException {
        try {
            return connection.getResponseCode();
        } catch (IOException e) {
            // Android 4.1 throws this for a 401 that doesn't say how to log in.
            if (String.valueOf(e.getMessage()).contains("authentication challenge")) {
                return HttpURLConnection.HTTP_UNAUTHORIZED;
            }
            throw e;
        }
    }

    /** Ends the connection if it's still open at the deadline. */
    private ScheduledFuture<?> limit(HttpURLConnection connection, AtomicBoolean tooSlow) {
        try {
            return watchdog.schedule(() -> {
                tooSlow.set(true);
                connection.disconnect();
            }, deadlineMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return null; // Stopped just now.
        }
    }

    /** Whether the server objects to this message, and not to the moment. */
    private static boolean isRefusal(int status) {
        return status >= 400 && status <= 499 && status != 408 && status != 429;
    }
}

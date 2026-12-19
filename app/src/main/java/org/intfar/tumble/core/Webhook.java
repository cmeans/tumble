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
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Delivers messages to a webhook, retrying until they arrive. Without a URL it keeps
 * nothing: by the time there is one, old news such as "done" would only mislead.
 */
public final class Webhook {
    private static final int TIMEOUT_MS = 10_000;

    private final Outbox outbox;
    private final Runnable onChange;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> retry;
    private volatile String url = "";
    private volatile long lastSuccess;
    private volatile String lastError = "";

    /** @param onChange called when the waiting messages may have changed, from any thread */
    public Webhook(Runnable onChange) {
        this(new Outbox(), onChange);
    }

    Webhook(Outbox outbox, Runnable onChange) {
        this.outbox = outbox;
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

    /** How many events and tests were lost because too many were waiting. */
    public int dropped() {
        return outbox.dropped();
    }

    /** Stops sending, except for a message that's already on its way. */
    public void stop() {
        worker.shutdownNow();
    }

    private void deliverSoon() {
        try {
            worker.execute(this::deliver);
        } catch (RejectedExecutionException ignored) {
            // Already stopped.
        }
    }

    // Only ever runs on the worker thread.
    private void deliver() {
        if (retry != null) {
            retry.cancel(false);
            retry = null;
        }
        if (url.isEmpty()) {
            return;
        }
        try {
            outbox.deliver(this::post, onChange);
        } catch (IOException | RuntimeException | AssertionError e) {
            // Old Android throws the last two for some network problems.
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
        byte[] body = json.getBytes(Text.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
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
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status > 299) {
                throw new IOException("The server answered " + status);
            }
            lastSuccess = System.currentTimeMillis();
            lastError = "";
        } finally {
            connection.disconnect();
        }
    }
}

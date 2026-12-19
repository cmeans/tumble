package org.intfar.tumble.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What survives a restart: the machine's state and the messages still to deliver. After
 * a longer break it's all ignored, because old news such as "done" would only mislead.
 */
public final class SavedState {
    static final long MAX_AGE_MS = 60 * 60 * 1000;

    private SavedState() {
    }

    /**
     * @param now the time on the monitor's clock, which starts over with the phone
     * @param wallClock the same moment on the wall clock, which doesn't
     */
    public static String save(Monitor monitor, Webhook webhook, long now, long wallClock) {
        try {
            JSONObject saved = new JSONObject();
            synchronized (monitor) {
                saved.put("state", monitor.state().name())
                        .put("since", wallClock - (now - monitor.since()));
            }
            return saved.put("saved_at", wallClock)
                    .put("messages", webhook.undelivered())
                    .toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Continues from what {@link #save} returned, if it's recent. Set the webhook's URL
     * first: without one, it takes no messages.
     *
     * @return false if it was ignored
     */
    public static boolean restore(String text, Monitor monitor, Webhook webhook, long now,
            long wallClock) {
        MachineState state;
        long since;
        JSONArray messages;
        try {
            JSONObject saved = new JSONObject(text);
            // The clock can be wrong either way until the phone has been online.
            long savedAt = saved.getLong("saved_at");
            if (Math.abs(wallClock - savedAt) > MAX_AGE_MS) {
                return false;
            }
            state = MachineState.valueOf(saved.getString("state"));
            // If the clock went back, the state is still as old as when it was saved.
            since = now - (Math.max(savedAt, wallClock) - saved.getLong("since"));
            messages = saved.getJSONArray("messages");
        } catch (JSONException | IllegalArgumentException e) {
            return false; // Nothing saved yet, or not by this version.
        }
        monitor.restore(state, since);
        webhook.restore(messages);
        return true;
    }
}

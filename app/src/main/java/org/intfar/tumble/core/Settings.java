package org.intfar.tumble.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** One consistent, validated set of settings. Immutable, so any thread may hold it. */
public final class Settings {
    private final Map<Setting, String> values;

    private Settings(Map<Setting, String> values) {
        this.values = values;
    }

    /** Builds settings from saved values. Missing or bad ones fall back to the default. */
    public static Settings of(Map<Setting, String> saved) {
        Map<Setting, String> values = new EnumMap<>(Setting.class);
        for (Setting setting : Setting.values()) {
            String value = setting.defaultValue();
            if (saved.containsKey(setting)) {
                try {
                    value = setting.normalize(saved.get(setting));
                } catch (InvalidSettingException e) {
                    value = setting.defaultValue();
                }
            }
            values.put(setting, value);
        }
        return new Settings(values);
    }

    /**
     * Checks a JSON object of changes from the network. All of it is checked before
     * anything is returned, so a bad value never leaves a change half applied.
     */
    public static Map<Setting, String> parseRemoteChanges(JSONObject json)
            throws InvalidSettingException {
        Map<Setting, String> changes = new EnumMap<>(Setting.class);
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Setting setting = Setting.byKey(key);
            if (setting == null) {
                throw new InvalidSettingException("there is no setting called " + key);
            }
            if (!setting.isRemote()) {
                throw new InvalidSettingException(key + " can only be changed on the phone");
            }
            Object value = json.opt(key);
            if (!(value instanceof String) && !(value instanceof Number)) {
                throw new InvalidSettingException(key + " must be a number or text");
            }
            changes.put(setting, setting.normalize(String.valueOf(value)));
        }
        return changes;
    }

    /** The settings the network may see. Never includes the token. */
    public JSONObject toRemoteJson() throws JSONException {
        JSONObject json = new JSONObject();
        for (Setting setting : Setting.values()) {
            if (setting.isRemote()) {
                json.put(setting.key(), setting.kind() == Setting.Kind.NUMBER
                        ? (Object) number(setting)
                        : values.get(setting));
            }
        }
        return json;
    }

    public String get(Setting setting) {
        return values.get(setting);
    }

    public int thresholdMg() {
        return number(Setting.THRESHOLD_MG);
    }

    public int startSeconds() {
        return number(Setting.START_SECONDS);
    }

    public int stopSeconds() {
        return number(Setting.STOP_SECONDS);
    }

    public int checkInSeconds() {
        return number(Setting.CHECK_IN_SECONDS);
    }

    public String deviceName() {
        return values.get(Setting.DEVICE_NAME);
    }

    /** The wanted host name, without {@code .local}. */
    public String hostName() {
        return values.get(Setting.HOST_NAME);
    }

    public boolean restEnabled() {
        return on(Setting.REST_ENABLED);
    }

    public int restPort() {
        return number(Setting.REST_PORT);
    }

    public String restToken() {
        return values.get(Setting.REST_TOKEN);
    }

    public boolean keepScreenOn() {
        return on(Setting.KEEP_SCREEN_ON);
    }

    /** Keys of the readings the owner has chosen to share. */
    public Set<String> sharedSensors() {
        String list = values.get(Setting.SHARED_SENSORS);
        if (list.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(list.split(","))));
    }

    /** Where to send events, or an empty string if that isn't set up yet. */
    public String webhookUrl() {
        return values.get(Setting.WEBHOOK_URL);
    }

    private int number(Setting setting) {
        return Integer.parseInt(values.get(setting));
    }

    private boolean on(Setting setting) {
        return Boolean.parseBoolean(values.get(setting));
    }
}

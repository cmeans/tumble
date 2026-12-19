package org.intfar.tumble;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import java.util.EnumMap;
import java.util.Map;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.core.Settings;

/**
 * Keeps settings in the phone's preferences, which the settings screen edits too, so
 * there's only ever one copy of each value.
 */
@SuppressWarnings("deprecation") // The replacement is a library; this app has none.
public final class SettingsStore {
    private final SharedPreferences preferences;

    public SettingsStore(Context context) {
        preferences = PreferenceManager.getDefaultSharedPreferences(context);
        if (!preferences.contains(Setting.REST_TOKEN.key())) {
            replaceToken();
        }
    }

    /** Swaps the REST token for a new random one. */
    public void replaceToken() {
        preferences.edit().putString(Setting.REST_TOKEN.key(), Secrets.generate()).apply();
    }

    public Settings load() {
        Map<Setting, String> saved = new EnumMap<>(Setting.class);
        Map<String, ?> all = preferences.getAll();
        for (Setting setting : Setting.values()) {
            Object value = all.get(setting.key());
            if (value != null) {
                saved.put(setting, value.toString());
            }
        }
        return Settings.of(saved);
    }

    /** Saves values that have already been through {@link Setting#normalize}. */
    public void save(Map<Setting, String> changes) {
        SharedPreferences.Editor editor = preferences.edit();
        for (Map.Entry<Setting, String> change : changes.entrySet()) {
            Setting setting = change.getKey();
            if (setting.kind() == Setting.Kind.SWITCH) {
                editor.putBoolean(setting.key(), Boolean.parseBoolean(change.getValue()));
            } else {
                editor.putString(setting.key(), change.getValue());
            }
        }
        editor.apply();
    }

    public void save(Setting setting, String value) {
        Map<Setting, String> change = new EnumMap<>(Setting.class);
        change.put(setting, value);
        save(change);
    }

    public void addListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    public void removeListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }
}

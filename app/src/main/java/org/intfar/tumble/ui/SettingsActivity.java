package org.intfar.tumble.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.preference.EditTextPreference;
import android.preference.Preference;
import android.preference.PreferenceFragment;
import android.widget.Toast;
import org.intfar.tumble.R;
import org.intfar.tumble.SettingsStore;
import org.intfar.tumble.core.InvalidSettingException;
import org.intfar.tumble.core.Setting;
import org.intfar.tumble.core.Settings;

/** Edits every setting. The rules are in {@link Setting}, shared with REST. */
public final class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.settings);
        if (saved == null) {
            getFragmentManager().beginTransaction()
                    .replace(R.id.settings_list, new SettingsFragment())
                    .commit();
        }
    }

    /** The list of settings. */
    @SuppressWarnings("deprecation") // The replacement is a library; this app has none.
    public static final class SettingsFragment extends PreferenceFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {
        private SettingsStore store;

        @Override
        public void onCreate(Bundle saved) {
            super.onCreate(saved);
            store = new SettingsStore(getActivity());
            addPreferencesFromResource(R.xml.settings);
            for (Setting setting : Setting.values()) {
                Preference preference = findPreference(setting.key());
                if (preference instanceof EditTextPreference) {
                    preference.setOnPreferenceChangeListener(
                            (changed, value) -> accept(setting, (String) value));
                }
            }
            findPreference(Setting.REST_TOKEN.key()).setOnPreferenceClickListener(clicked -> {
                showToken();
                return true;
            });
        }

        @Override
        public void onResume() {
            super.onResume();
            store.addListener(this);
            showValues();
        }

        @Override
        public void onPause() {
            store.removeListener(this);
            super.onPause();
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences preferences, String key) {
            showValues(); // Also catches changes made over REST while this is open.
        }

        private void showValues() {
            Settings settings = store.load();
            for (Setting setting : Setting.values()) {
                Preference preference = findPreference(setting.key());
                String value = settings.get(setting);
                if (preference instanceof EditTextPreference
                        && !value.equals(((EditTextPreference) preference).getText())) {
                    ((EditTextPreference) preference).setText(value);
                }
                if (setting.kind() == Setting.Kind.SECRET) {
                    preference.setSummary(R.string.secret_hidden);
                } else if (preference != null && setting.kind() != Setting.Kind.SWITCH) {
                    preference.setSummary(value.isEmpty() ? getString(R.string.not_set) : value);
                }
            }
        }

        /** Saves the tidied-up value itself, so always tells Android not to. */
        private boolean accept(Setting setting, String value) {
            try {
                store.save(setting, setting.normalize(value));
            } catch (InvalidSettingException e) {
                throw new IllegalArgumentException(e); // SettingPreference has checked it.
            }
            return false;
        }

        private void showToken() {
            String token = store.load().restToken();
            new AlertDialog.Builder(getActivity())
                    .setTitle(R.string.rest_token)
                    .setMessage(token)
                    .setPositiveButton(R.string.copy, (dialog, which) -> copy(token))
                    .setNeutralButton(R.string.replace, (dialog, which) -> confirmReplace())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void copy(String token) {
            ClipboardManager clipboard = (ClipboardManager)
                    getActivity().getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = ClipData.newPlainText(getString(R.string.rest_token), token);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Keeps it out of the preview Android shows.
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
            }
            clipboard.setPrimaryClip(clip);
            Toast.makeText(getActivity(), R.string.copied, Toast.LENGTH_SHORT).show();
        }

        private void confirmReplace() {
            new AlertDialog.Builder(getActivity())
                    .setMessage(R.string.replace_token)
                    .setPositiveButton(R.string.replace, (dialog, which) ->
                            store.replaceToken())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }
}

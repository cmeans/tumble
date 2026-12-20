package org.intfar.tumble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.preference.PreferenceManager;
import java.util.EnumMap;
import java.util.Map;
import org.intfar.tumble.core.Setting;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
@SuppressWarnings("deprecation")
public class SettingsStoreTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @Test
    public void makesOneTokenAndKeepsIt() {
        String token = new SettingsStore(context).load().restToken();
        assertTrue(token, token.matches("[0-9a-f]{32}"));
        assertEquals(token, new SettingsStore(context).load().restToken());
        new SettingsStore(context).replaceToken();
        assertNotEquals(token, new SettingsStore(context).load().restToken());
    }

    @Test
    public void remembersWhatIsSaved() {
        Map<Setting, String> changes = new EnumMap<>(Setting.class);
        changes.put(Setting.THRESHOLD_MG, "60");
        changes.put(Setting.KEEP_SCREEN_ON, "true");
        new SettingsStore(context).save(changes);
        new SettingsStore(context).save(Setting.DEVICE_NAME, "Washer");
        assertEquals(60, new SettingsStore(context).load().thresholdMg());
        assertTrue(new SettingsStore(context).load().keepScreenOn());
        assertEquals("Washer", new SettingsStore(context).load().deviceName());
        // The settings screen reads the same preferences, and needs a real boolean there.
        assertTrue(PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(Setting.KEEP_SCREEN_ON.key(), false));
    }

    @Test
    public void startsWithTheDefaults() {
        SettingsStore store = new SettingsStore(context);
        for (Setting setting : Setting.values()) {
            if (setting != Setting.REST_TOKEN) {
                assertEquals(setting.defaultValue(), store.load().get(setting));
            }
        }
        assertFalse(store.load().keepScreenOn());
    }
}

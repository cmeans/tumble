package org.intfar.tumble.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class SettingsTest {
    private static final String ID = "0123456789abcdef";

    private static void assertRefused(Setting setting, String... values) {
        for (String value : values) {
            try {
                setting.normalize(value);
                fail(setting + " accepted: " + value);
            } catch (InvalidSettingException e) {
                assertTrue(e.getMessage().startsWith(setting.key() + " must ")
                        || e.getMessage().startsWith(setting.key() + " can't "));
            }
        }
    }

    private static void assertRemoteRefused(String json) throws Exception {
        try {
            Settings.parseRemoteChanges(new JSONObject(json));
            fail("Accepted " + json);
        } catch (InvalidSettingException expected) {
            // That's the point.
        }
    }

    @Test
    public void everyDefaultIsAllowedByItsOwnRules() throws Exception {
        for (Setting setting : Setting.values()) {
            if (setting.kind() != Setting.Kind.SECRET) {
                assertEquals(setting.defaultValue(), setting.normalize(setting.defaultValue()));
            }
        }
    }

    @Test
    public void refusesBadValues() {
        assertRefused(Setting.THRESHOLD_MG, "", "1", "2001", "-5", "ten", "25.5", "25.50", ".0",
                "4.0e1", null);
        assertRefused(Setting.DEVICE_NAME, "", "  ", "a\nb",
                "more than forty characters is too long for a name", "\u200b", "\u00a0\u3164",
                "\u2800", "\ufe0f");
        assertRefused(Setting.WEBHOOK_URL, "homeassistant.local", "ftp://ha", "http://",
                "http://user:pass@ha", "http://ha/#x", "http://h a",
                "http://my_ha", "http://my_ha:8123/x", "http://ha:0", "http://ha:65536",
                "http://10.0.2.2:81230/api/webhook/x");
        assertRefused(Setting.HOST_NAME, "", "-tumble", "tumble-", "my dryer", "a.b", "tümble");
        assertRefused(Setting.REST_TOKEN, "", "short", "has spaces in the middle");
        assertRefused(Setting.REST_ENABLED, "yes", "");
        assertRefused(Setting.SHARED_SENSORS, "light,", "Light", "a b");
    }

    @Test
    public void tidiesGoodValues() throws Exception {
        assertEquals("30", Setting.THRESHOLD_MG.normalize(" 030 "));
        assertEquals("40", Setting.THRESHOLD_MG.normalize("40.0"));
        assertEquals("", Setting.WEBHOOK_URL.normalize(" "));
        assertEquals("tumble", Setting.HOST_NAME.normalize("Tumble.local"));
    }

    @Test
    public void namesCanBeInAnyScript() throws Exception {
        for (String name : new String[] {"1", "!", "Sèche-linge", "乾燥機", "مجفف", "\ud83e\uddfa",
            "\ud83d\udc55\u200d\ud83d\udc56"}) {
            assertEquals(name, Setting.DEVICE_NAME.normalize(name));
        }
    }

    @Test
    public void explainsWhatIsWrong() {
        try {
            Setting.WEBHOOK_URL.normalize("http://my_ha:8123/hook");
            fail("Accepted an underscore");
        } catch (InvalidSettingException e) {
            assertEquals("webhook_url " + e.rule(), e.getMessage());
            assertEquals("can't have an underscore in the server's name. Use its IP address",
                    e.rule());
        }
    }

    @Test
    public void badSavedValuesFallBackToDefaults() {
        assertEquals(25, TestSettings.with(Setting.THRESHOLD_MG, "rubbish").thresholdMg());
    }

    @Test
    public void keepsWebhookUrlsExactlyAsGiven() throws Exception {
        for (String url : new String[] {"http://ha:8123/api/webhook/" + ID,
            "https://example.com/hook/", "http://ha:65535/",
            "http://node-red:1880/dryer?key=a%20b"}) {
            assertEquals(url, Setting.WEBHOOK_URL.normalize(" " + url + " "));
        }
    }

    @Test
    public void acceptsRemoteChangesAsNumbersOrText() throws Exception {
        Map<Setting, String> changes = Settings.parseRemoteChanges(
                new JSONObject("{\"threshold_mg\": 40.0, \"stop_seconds\": \"600\"}"));
        assertEquals("40", changes.get(Setting.THRESHOLD_MG));
        assertEquals("600", changes.get(Setting.STOP_SECONDS));
    }

    @Test
    public void refusesUnknownLocalAndOddlyTypedRemoteChanges() throws Exception {
        assertRemoteRefused("{\"treshold_mg\": 40}");
        assertRemoteRefused("{\"threshold_mg\": null}");
        assertRemoteRefused("{\"threshold_mg\": [40]}");
        for (Setting setting : Setting.values()) {
            if (!setting.isRemote()) {
                assertRemoteRefused("{\"" + setting.key() + "\": \"" + ID + "\"}");
            }
        }
    }

    @Test
    public void neverShowsTheTokenToTheNetwork() throws Exception {
        String json = TestSettings.with(Setting.REST_TOKEN, "secret-token-0000")
                .toRemoteJson().toString();
        assertFalse(json, json.contains("secret"));
    }

    @Test
    public void splitsSharedSensors() {
        assertTrue(TestSettings.with().sharedSensors().isEmpty());
        assertEquals(2, TestSettings.with(Setting.SHARED_SENSORS, "light,battery")
                .sharedSensors().size());
    }
}

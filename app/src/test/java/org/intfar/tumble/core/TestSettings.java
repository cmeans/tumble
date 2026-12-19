package org.intfar.tumble.core;

import java.util.EnumMap;
import java.util.Map;

/** Builds settings for tests from alternating settings and values. */
final class TestSettings {
    private TestSettings() {
    }

    static Settings with(Object... pairs) {
        Map<Setting, String> values = new EnumMap<>(Setting.class);
        for (int i = 0; i < pairs.length; i += 2) {
            values.put((Setting) pairs[i], String.valueOf(pairs[i + 1]));
        }
        return Settings.of(values);
    }
}

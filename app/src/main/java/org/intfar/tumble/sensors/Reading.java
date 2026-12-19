package org.intfar.tumble.sensors;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Named values read at one moment. Immutable. */
public final class Reading {
    private final long wallClock;
    private final Map<String, Object> values;

    /** @param values numbers or booleans by name */
    public Reading(long wallClock, Map<String, Object> values) {
        this.wallClock = wallClock;
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public long wallClock() {
        return wallClock;
    }

    public Map<String, Object> values() {
        return values;
    }
}

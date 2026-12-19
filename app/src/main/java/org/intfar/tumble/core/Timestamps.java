package org.intfar.tumble.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Formats times for JSON and the log. */
public final class Timestamps {
    private Timestamps() {
    }

    /** ISO 8601 in UTC, such as {@code 2026-01-31T18:05:00Z}. */
    public static String iso(long wallClock) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(wallClock));
    }
}

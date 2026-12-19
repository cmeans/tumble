package org.intfar.tumble.core;

import java.nio.charset.Charset;

/** Small text helpers that Android 4.1 doesn't have built in. */
public final class Text {
    /** {@code StandardCharsets} only arrived in Android 4.4. */
    public static final Charset UTF_8 = Charset.forName("UTF-8");

    private Text() {
    }

    /** Compares two secrets without revealing, by timing, how much of them matched. */
    static boolean sameSecret(String expected, String given) {
        byte[] a = expected.getBytes(UTF_8);
        byte[] b = given.getBytes(UTF_8);
        int difference = a.length ^ b.length;
        for (int i = 0; i < b.length; i++) {
            difference |= b[i] ^ (a.length == 0 ? 1 : a[i % a.length]);
        }
        return difference == 0;
    }
}

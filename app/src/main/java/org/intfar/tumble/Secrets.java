package org.intfar.tumble;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;

/** Makes random tokens. */
final class Secrets {
    private static final int BYTES = 16;

    private Secrets() {
    }

    /**
     * Returns 32 random hex digits. This reads the system's random source directly
     * because {@code SecureRandom} isn't properly seeded on Android 4.1 to 4.3.
     */
    static String generate() {
        byte[] random = new byte[BYTES];
        try (DataInputStream in = new DataInputStream(new FileInputStream("/dev/urandom"))) {
            in.readFully(random);
        } catch (IOException e) {
            throw new IllegalStateException("No source of randomness", e);
        }
        StringBuilder hex = new StringBuilder(2 * BYTES);
        for (byte b : random) {
            hex.append(Character.forDigit((b >> 4) & 0xf, 16))
                    .append(Character.forDigit(b & 0xf, 16));
        }
        return hex.toString();
    }
}

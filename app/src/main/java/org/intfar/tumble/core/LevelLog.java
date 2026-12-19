package org.intfar.tumble.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * A CSV history of levels, used for choosing the trigger level. It keeps two files
 * and drops the older one when the newer fills up, so it can never fill the phone.
 */
public final class LevelLog {
    static final String HEADER = "time,level_mg,state\n";

    private final File current;
    private final File previous;
    private final long maxBytes;

    public LevelLog(File directory, long maxBytes) {
        this.current = new File(directory, "levels.csv");
        this.previous = new File(directory, "levels.old.csv");
        this.maxBytes = maxBytes;
    }

    /** @param levelMg the level, or NaN if the sensor gave none */
    public synchronized void append(long wallClock, double levelMg, MachineState state)
            throws IOException {
        if (current.length() >= maxBytes) {
            // Old Android versions won't rename over an existing file.
            if (previous.exists() && !previous.delete() || !current.renameTo(previous)) {
                throw new IOException("Could not rotate " + current);
            }
        }
        String level = Double.isNaN(levelMg) ? "" : String.format(Locale.ROOT, "%.1f", levelMg);
        String line = Timestamps.iso(wallClock) + "," + level + "," + state.wireName() + "\n";
        try (FileOutputStream out = new FileOutputStream(current, true)) {
            out.write(line.getBytes(Text.UTF_8));
        }
    }

    /** The whole history as CSV, oldest first. */
    public synchronized byte[] read() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(HEADER.getBytes(Text.UTF_8));
        copy(previous, out);
        copy(current, out);
        return out.toByteArray();
    }

    private static void copy(File file, ByteArrayOutputStream out) throws IOException {
        if (!file.exists()) {
            return;
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        }
    }
}

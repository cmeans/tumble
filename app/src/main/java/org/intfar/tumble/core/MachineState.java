package org.intfar.tumble.core;

import java.util.Locale;

/** What the watched machine is doing. */
public enum MachineState {
    /** Not running, and no finished run to report. */
    IDLE,
    /** Shaking steadily. */
    RUNNING,
    /** A run has finished. Stays until the next run or a reset. */
    DONE;

    /** The name used in JSON and the log. */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}

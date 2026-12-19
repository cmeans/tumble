package org.intfar.tumble.core;

/** A setting was refused. The message is written for the person who sent it. */
public final class InvalidSettingException extends Exception {
    private static final long serialVersionUID = 1L;

    public InvalidSettingException(String message) {
        super(message);
    }
}

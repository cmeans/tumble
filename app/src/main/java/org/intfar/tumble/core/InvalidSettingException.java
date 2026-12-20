package org.intfar.tumble.core;

/** A setting was refused. The message is written for the person who sent it. */
public final class InvalidSettingException extends Exception {
    private static final long serialVersionUID = 1L;

    private final String rule;

    public InvalidSettingException(String message) {
        super(message);
        rule = message;
    }

    /** @param rule what's wrong with the value, such as "must be true or false" */
    InvalidSettingException(Setting setting, String rule) {
        super(setting.key() + " " + rule);
        this.rule = rule;
    }

    /** The message without the setting's key, for where its name is shown already. */
    public String rule() {
        return rule;
    }
}

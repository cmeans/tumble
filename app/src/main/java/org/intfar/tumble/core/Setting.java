package org.intfar.tumble.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Every setting: its name, default and rules. The settings screen and the REST API
 * both go through {@link #normalize}, so they accept exactly the same values.
 *
 * <p>To add one, add it here, give {@link Settings} a getter, and add it to
 * {@code res/xml/settings.xml}, with a {@code SettingPreference} if it's typed in.
 */
public enum Setting {
    THRESHOLD_MG("threshold_mg", 25, 2, 2000, Access.REMOTE),
    START_SECONDS("start_seconds", 120, 10, 3600, Access.REMOTE),
    STOP_SECONDS("stop_seconds", 300, 10, 3600, Access.REMOTE),
    CHECK_IN_SECONDS("check_in_seconds", 300, 30, 86400, Access.REMOTE),
    DEVICE_NAME("device_name", Kind.NAME, "Dryer", Access.REMOTE),
    WEBHOOK_URL("webhook_url", Kind.URL, "", Access.REMOTE),
    HOST_NAME("host_name", Kind.HOST, "tumble", Access.REMOTE),

    // These decide who can reach the phone and what it gives away, so they can only
    // be changed by someone holding it.
    REST_ENABLED("rest_enabled", Kind.SWITCH, "true", Access.PHONE_ONLY),
    REST_PORT("rest_port", 8080, 1024, 65535, Access.PHONE_ONLY),
    REST_TOKEN("rest_token", Kind.SECRET, "", Access.PHONE_ONLY),
    SHARED_SENSORS("shared_sensors", Kind.KEYS, "", Access.PHONE_ONLY),
    KEEP_SCREEN_ON("keep_screen_on", Kind.SWITCH, "false", Access.PHONE_ONLY);

    /** Who may change a setting. */
    public enum Access { REMOTE, PHONE_ONLY }

    /** What sort of value a setting holds. */
    public enum Kind { NUMBER, NAME, HOST, URL, SECRET, KEYS, SWITCH }

    private static final Pattern SECRET_CHARS = Pattern.compile("[A-Za-z0-9_-]{16,128}");
    private static final Pattern HOST_LABEL =
            Pattern.compile("[a-z0-9]([a-z0-9-]{0,48}[a-z0-9])?");
    private static final Pattern KEY_LIST = Pattern.compile("([a-z0-9_]+(,[a-z0-9_]+)*)?");
    private static final int MAX_NAME = 40;
    /** Letters and symbols that look empty: Hangul fillers and the blank Braille pattern. */
    private static final String BLANKS = "\u115F\u1160\u3164\uFFA0\u2800";

    private final String key;
    private final Kind kind;
    private final String defaultValue;
    private final int min;
    private final int max;
    private final Access access;

    Setting(String key, int defaultValue, int min, int max, Access access) {
        this(key, Kind.NUMBER, String.valueOf(defaultValue), min, max, access);
    }

    Setting(String key, Kind kind, String defaultValue, Access access) {
        this(key, kind, defaultValue, 0, 0, access);
    }

    Setting(String key, Kind kind, String defaultValue, int min, int max, Access access) {
        this.key = key;
        this.kind = kind;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        this.access = access;
    }

    /** The name used in JSON and in the phone's saved preferences. */
    public String key() {
        return key;
    }

    public Kind kind() {
        return kind;
    }

    public String defaultValue() {
        return defaultValue;
    }

    public boolean isRemote() {
        return access == Access.REMOTE;
    }

    /** Finds a setting by its key, or returns null. */
    public static Setting byKey(String key) {
        for (Setting setting : values()) {
            if (setting.key.equals(key)) {
                return setting;
            }
        }
        return null;
    }

    /** Checks a value and returns it tidied up. */
    public String normalize(String raw) throws InvalidSettingException {
        String value = raw == null ? "" : raw.trim();
        switch (kind) {
            case NUMBER:
                return number(value);
            case NAME:
                require(!value.isEmpty() && value.length() <= MAX_NAME && !hasControls(value),
                        "must be 1 to " + MAX_NAME + " characters");
                require(isVisible(value), "must have a character you can see");
                return value;
            case HOST:
                String host = value.toLowerCase(Locale.ROOT);
                if (host.endsWith(".local")) {
                    host = host.substring(0, host.length() - ".local".length());
                }
                require(HOST_LABEL.matcher(host).matches(),
                        "must be up to 50 letters, digits or hyphens");
                return host;
            case URL:
                return value.isEmpty() ? "" : url(value);
            case SECRET:
                require(SECRET_CHARS.matcher(value).matches(),
                        "must be 16 to 128 letters, digits, hyphens or underscores");
                return value;
            case KEYS:
                require(KEY_LIST.matcher(value).matches(), "must be a comma-separated list");
                return value;
            case SWITCH:
                require("true".equals(value) || "false".equals(value), "must be true or false");
                return value;
            default:
                throw new AssertionError(kind);
        }
    }

    private String number(String value) throws InvalidSettingException {
        String rule = "must be a whole number from " + min + " to " + max;
        try {
            // Home Assistant's sliders send 40 as 40.0.
            int number = Integer.parseInt(value.replaceFirst("\\.0+$", ""));
            require(number >= min && number <= max, rule);
            return String.valueOf(number);
        } catch (NumberFormatException e) {
            throw refuse(rule);
        }
    }

    private String url(String value) throws InvalidSettingException {
        String rule = "must look like http://192.168.1.20:8123/api/webhook/your-id";
        try {
            URI uri = new URI(value);
            String server = uri.getRawAuthority();
            // Java and older Androids can't connect to these, although some servers have one.
            require(uri.getHost() != null || server == null
                    || server.replaceAll("^.*@|:[^:]*$", "").indexOf('_') < 0,
                    "can't have an underscore in the server's name. Use its IP address");
            boolean web = "http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme());
            require(web && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getFragment() == null
                    && (uri.getPort() == -1 || uri.getPort() >= 1 && uri.getPort() <= 65535),
                    rule);
        } catch (URISyntaxException e) {
            throw refuse(rule);
        }
        return value;
    }

    private static boolean hasControls(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** False if every character is a kind of space or has no look of its own. */
    private static boolean isVisible(String value) {
        for (int i = 0; i < value.length(); i += Character.charCount(value.codePointAt(i))) {
            int character = value.codePointAt(i);
            switch (Character.getType(character)) {
                case Character.SPACE_SEPARATOR:
                case Character.LINE_SEPARATOR:
                case Character.PARAGRAPH_SEPARATOR:
                case Character.FORMAT:
                case Character.SURROGATE:
                case Character.NON_SPACING_MARK:
                case Character.ENCLOSING_MARK:
                    break;
                default:
                    if (BLANKS.indexOf(character) < 0) {
                        return true;
                    }
            }
        }
        return false;
    }

    private void require(boolean ok, String rule) throws InvalidSettingException {
        if (!ok) {
            throw refuse(rule);
        }
    }

    private InvalidSettingException refuse(String rule) {
        return new InvalidSettingException(this, rule);
    }
}

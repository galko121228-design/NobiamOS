package org.levimc.launcher.core.mods.inbuilt.model;

import java.util.UUID;

/** A user-defined floating button that sends a chat command or message. */
public final class MacroEntry {
    public static final int MAX_LABEL_LENGTH = 16;
    public static final int MAX_ACTION_LENGTH = 256;
    private static final String FALLBACK_LABEL = "Macro";

    public final String id;
    public final String label;
    public final String action;

    public MacroEntry(String id, String label, String action) {
        this.id = id == null ? "" : id;
        this.label = label == null ? "" : label;
        this.action = action == null ? "" : action;
    }

    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * Keeps the command/message on one line, drops leading whitespace and caps the length.
     * Trailing spaces are kept on purpose: a macro ending with a space leaves the chat open
     * so the player can finish typing an argument (for example "/tpa ").
     */
    public static String sanitizeAction(String raw) {
        if (raw == null) return "";
        String value = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        int start = 0;
        while (start < value.length() && Character.isWhitespace(value.charAt(start))) start++;
        value = value.substring(start);
        if (value.length() > MAX_ACTION_LENGTH) {
            value = value.substring(0, MAX_ACTION_LENGTH);
        }
        return value;
    }

    public static String sanitizeLabel(String label, String action) {
        String value = label == null ? "" : label.replace('\r', ' ').replace('\n', ' ').trim();
        if (value.isEmpty()) value = deriveLabel(action);
        if (value.length() > MAX_LABEL_LENGTH) value = value.substring(0, MAX_LABEL_LENGTH);
        return value;
    }

    public static String deriveLabel(String action) {
        String value = sanitizeAction(action).trim();
        while (value.startsWith("/")) value = value.substring(1).trim();
        int end = 0;
        while (end < value.length() && !Character.isWhitespace(value.charAt(end))) end++;
        value = end > 0 ? value.substring(0, end) : "";
        if (value.isEmpty()) return FALLBACK_LABEL;
        value = Character.toUpperCase(value.charAt(0)) + value.substring(1);
        if (value.length() > MAX_LABEL_LENGTH) value = value.substring(0, MAX_LABEL_LENGTH);
        return value;
    }
}

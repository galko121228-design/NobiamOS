package org.levimc.launcher.core.mods.inbuilt.model;

import java.util.Locale;
import java.util.Set;

/**
 * Nickname helpers for the friends list. Shared by the editor, the persisted
 * list and the ESP coloring so every place compares names the same way.
 */
public final class FriendNames {
    public static final int MAX_LENGTH = 32;

    private FriendNames() {
    }

    /**
     * Drops Minecraft formatting codes ("§" + one char) and control characters,
     * trims the edges and caps the length. Display form shown in the editor.
     */
    public static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00a7') {
                i++;  // formatting code: skip the following char too
                continue;
            }
            if (c < 0x20 || c == 0x7f) continue;
            out.append(c);
        }
        String value = out.toString().trim();
        if (value.length() > MAX_LENGTH) value = value.substring(0, MAX_LENGTH).trim();
        return value;
    }

    /**
     * Case-insensitive comparison key. Formatting codes are ignored and internal
     * whitespace runs collapse to one space, so "§aSteve" matches " steve ".
     * Empty when the nickname has no visible characters.
     */
    public static String key(String raw) {
        String value = sanitize(raw);
        if (value.isEmpty()) return "";
        StringBuilder out = new StringBuilder(value.length());
        boolean space = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                space = true;
            } else {
                if (space && out.length() > 0) out.append(' ');
                space = false;
                out.append(c);
            }
        }
        return out.toString().toLowerCase(Locale.ROOT);
    }

    /** True when the in-game name tag belongs to one of the friend keys. */
    public static boolean matches(String candidate, Set<String> friendKeys) {
        if (friendKeys == null || friendKeys.isEmpty()) return false;
        String k = key(candidate);
        return !k.isEmpty() && friendKeys.contains(k);
    }
}

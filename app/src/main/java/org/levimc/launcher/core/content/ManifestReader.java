package org.levimc.launcher.core.content;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Reads Bedrock pack manifests the way the game does: they may start with a UTF-8 BOM and may contain
 * // and block comments as well as trailing commas, none of which org.json accepts.
 */
final class ManifestReader {
    private ManifestReader() {}

    static String readClean(File manifestFile) throws IOException {
        byte[] data = Files.readAllBytes(manifestFile.toPath());
        return clean(new String(data, StandardCharsets.UTF_8));
    }

    static String clean(String json) {
        if (json.startsWith("\uFEFF")) json = json.substring(1);
        return stripTrailingCommas(stripComments(json));
    }

    private static String stripComments(String json) {
        StringBuilder out = new StringBuilder(json.length());
        boolean inString = false;
        boolean escaped = false;
        int n = json.length();
        for (int i = 0; i < n; i++) {
            char c = json.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < n && json.charAt(i + 1) == '/') {
                while (i < n && json.charAt(i) != '\n') i++;
                if (i < n) out.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < n && json.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(json.charAt(i) == '*' && json.charAt(i + 1) == '/')) i++;
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String stripTrailingCommas(String json) {
        StringBuilder out = new StringBuilder(json.length());
        boolean inString = false;
        boolean escaped = false;
        int n = json.length();
        for (int i = 0; i < n; i++) {
            char c = json.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == ',') {
                int j = i + 1;
                while (j < n && Character.isWhitespace(json.charAt(j))) j++;
                if (j < n && (json.charAt(j) == '}' || json.charAt(j) == ']')) continue;
            }
            out.append(c);
        }
        return out.toString();
    }
}

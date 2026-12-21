package org.levimc.launcher.preloader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Validation and ordering shared by the cached download and the APK's own rules. */
final class PreloaderRulesDocument {
    private static final String[] REQUIRED = {
        "pauseMenuDtorSig", "pauseMenuOpenSig", "hudScreenDtorSig", "hudScreenOpenSig"
    };
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,9}(?:\\.[0-9]{1,9}){0,5}");
    private static final Pattern BYTE_PATTERN = Pattern.compile("[0-9a-fA-F? ]{1,2048}");

    private PreloaderRulesDocument() {}

    static void validate(String data) throws JSONException {
        parse(data);
    }

    static String merge(String bundled, String downloaded) throws JSONException {
        JSONArray local = parse(bundled);
        JSONArray output = new JSONArray();
        List<JSONObject> ordered = new ArrayList<>();
        if (downloaded != null) {
            JSONArray remote = parse(downloaded);
            for (int i = 0; i < remote.length(); i++) ordered.add(remote.getJSONObject(i));
        }
        for (int i = 0; i < local.length(); i++) {
            JSONObject rule = local.getJSONObject(i);
            if (rule.optBoolean("pinned", false)) output.put(rule);
            else ordered.add(rule);
        }
        // The native loader uses the first matching range. Older open-ended GitHub
        // ranges must not hide newer rules from the APK; ties prefer GitHub.
        Collections.sort(ordered, (a, b) -> compareVersions(b.optString("min"), a.optString("min")));
        for (JSONObject rule : ordered) output.put(rule);
        return new JSONObject().put("schemaVersion", 1).put("rules", output).toString();
    }

    private static JSONArray parse(String data) throws JSONException {
        JSONObject document = new JSONObject(data);
        Object schema = document.opt("schemaVersion");
        if (!(schema instanceof Number) || ((Number) schema).doubleValue() != 1) {
            throw new JSONException("Unsupported Preloader rules schema");
        }
        JSONArray rules = document.getJSONArray("rules");
        if (rules.length() == 0 || rules.length() > 128) throw new JSONException("Invalid Preloader rule count");
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.getJSONObject(i);
            String min = readVersion(rule, "min");
            String max = readVersion(rule, "max");
            if (!max.isEmpty() && compareVersions(min, max) > 0) throw new JSONException("Invalid Preloader range");
            JSONObject sigs = rule.has("sigs") ? rule.getJSONObject("sigs") : rule;
            for (String field : REQUIRED) {
                if (!isSignature(sigs, field)) throw new JSONException("Missing or invalid " + field);
            }
            if (!isSignature(sigs, "isShowingMenuSig") && !hasMenuIndex(sigs) && !hasMenuIndex(rule)) {
                throw new JSONException("Missing menu signature or vtable index");
            }
            for (String field : new String[] {"isShowingMenuSig", "gameModeAttackSig", "localPlayerSwingSig"}) {
                if (sigs.has(field) && !isSignature(sigs, field)) throw new JSONException("Invalid " + field);
            }
            for (JSONObject source : new JSONObject[] {rule, sigs}) {
                if (source.has("isShowingMenuVtableIndex") && !hasMenuIndex(source)) {
                    throw new JSONException("Invalid menu vtable index");
                }
            }
        }
        return rules;
    }

    private static boolean isSignature(JSONObject sigs, String field) {
        Object value = sigs.opt(field);
        return value instanceof String && !((String) value).trim().isEmpty()
                && BYTE_PATTERN.matcher((String) value).matches();
    }

    private static boolean hasMenuIndex(JSONObject rule) {
        Object index = rule.opt("isShowingMenuVtableIndex");
        return index instanceof Integer && (Integer) index >= 0 && (Integer) index < 4096;
    }

    private static String readVersion(JSONObject rule, String field) throws JSONException {
        if (!rule.has(field)) return "";
        Object value = rule.get(field);
        if (value instanceof String && (((String) value).isEmpty() || VERSION.matcher((String) value).matches())) {
            return (String) value;
        }
        throw new JSONException("Invalid " + field + " version");
    }

    private static int compareVersions(String left, String right) {
        String[] a = parts(left);
        String[] b = parts(right);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int l = i < a.length ? Integer.parseInt(a[i]) : 0;
            int r = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (l != r) return Integer.compare(l, r);
        }
        return 0;
    }

    private static String[] parts(String version) {
        if (version.isEmpty()) return new String[0];
        String[] raw = version.split("\\.");
        return Integer.parseInt(raw[0]) == 26 ? ("1." + version).split("\\.") : raw;
    }
}

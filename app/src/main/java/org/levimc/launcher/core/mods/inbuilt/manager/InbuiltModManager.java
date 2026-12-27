package org.levimc.launcher.core.mods.inbuilt.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import org.levimc.launcher.core.mods.inbuilt.model.FriendNames;
import org.levimc.launcher.core.mods.inbuilt.model.MacroEntry;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class InbuiltModManager {
    private static final String PREFS_NAME = "inbuilt_mods_prefs";
    private static final String KEY_AUTOSPRINT_KEY = "autosprint_key";
    private static final String KEY_OVERLAY_BUTTON_SIZE_PREFIX = "overlay_button_size_";
    private static final String KEY_OVERLAY_OPACITY_PREFIX = "overlay_opacity_";
    public static final String KEY_MOD_MENU_ENABLED = "mod_menu_enabled";
    private static final String KEY_FPS_UNLOCK_MENU_OPT_IN = "fps_unlock_menu_opt_in";
    private static final String KEY_QUICK_DROP_MENU_OPT_IN = "quick_drop_menu_opt_in";
    private static final String KEY_MACROS_JSON = "macros_json";
    private static final String KEY_FRIENDS_JSON = "friends_json";
    private static final String KEY_NOTIFICATIONS_ENABLED = "notifications_enabled";
    private static final String KEY_MOD_MENU_OPACITY = "mod_menu_opacity";
    private static final String KEY_MOD_MENU_BUTTON_OPACITY = "mod_menu_button_opacity";
    private static final String KEY_PAUSE_MENU_ONLY = "pause_menu_only";
    private static final String KEY_COMPACT_PANEL = "mod_menu_compact_panel";
    private static final String KEY_HAPTICS = "mod_menu_haptics";
    private static final String KEY_HANDLE_SIZE = "mod_menu_handle_size";
    private static final String KEY_HANDLE_LOCKED = "mod_menu_handle_locked";
    private static final String KEY_HANDLE_X = "mod_menu_handle_x";
    private static final String KEY_HANDLE_Y = "mod_menu_handle_y";
    private static final String KEY_HUD_SNAP = "hud_editor_snap";
    private static final String KEY_FAVORITE_MOD_KEYS = "favorite_mod_keys";
    private static final String KEY_INBUILT_MOD_ENABLED_PREFIX = "inbuilt_mod_enabled_";
    private static final String KEY_EXTERNAL_MODULE_ENABLED_PREFIX = "external_module_enabled_";
    private static final String KEY_SNAPLOOK_PERSPECTIVE = "snaplook_perspective";
    private static final String KEY_ZOOM_LEVEL = "zoom_level";
    private static final String KEY_ZOOM_KEYBIND = "zoom_keybind";
    private static final String KEY_ZOOM_TRANSITION_DURATION = "zoom_transition_duration";
    private static final String KEY_CURSOR_SENSITIVITY = "cursor_sensitivity";
    private static final String KEY_FREELOOK_SENSITIVITY = "freelook_sensitivity";
    private static final String KEY_AUTO_CLICKER_MIN_CPS = "auto_clicker_min_cps";
    private static final String KEY_AUTO_CLICKER_MAX_CPS = "auto_clicker_max_cps";
    private static final String KEY_VIEW_MODEL_POS_X = "view_model_pos_x";
    private static final String KEY_VIEW_MODEL_POS_Y = "view_model_pos_y";
    private static final String KEY_VIEW_MODEL_POS_Z = "view_model_pos_z";
    private static final String KEY_VIEW_MODEL_ROT_PITCH = "view_model_rot_pitch";
    private static final String KEY_VIEW_MODEL_ROT_YAW = "view_model_rot_yaw";
    private static final String KEY_VIEW_MODEL_ROT_ROLL = "view_model_rot_roll";
    private static final String KEY_VIEW_MODEL_HAND_SCALE = "view_model_hand_scale";
    private static final String KEY_VIEW_MODEL_ITEM_SCALE = "view_model_item_scale";
    private static final String KEY_CHUNK_BORDERS_RADIUS = "chunk_borders_radius";
    private static final String KEY_CHUNK_BORDERS_VERT_SPACING = "chunk_borders_vert_spacing";
    private static final String KEY_CHUNK_BORDERS_HORIZ_SPACING = "chunk_borders_horiz_spacing";
    private static final String KEY_CHUNK_BORDERS_THICKNESS = "chunk_borders_thickness";
    private static final String KEY_CHUNK_BORDERS_COLOR_MAIN = "chunk_borders_color_main";
    private static final String KEY_CHUNK_BORDERS_COLOR_GRID = "chunk_borders_color_grid";
    private static final String KEY_CHUNK_BORDERS_COLOR_ADJ = "chunk_borders_color_adj";
    private static final String KEY_OVERLAY_POSITION_X_PREFIX = "overlay_pos_x_";
    private static final String KEY_OVERLAY_POSITION_Y_PREFIX = "overlay_pos_y_";
    private static final String KEY_OVERLAY_LOCK_PREFIX = "overlay_lock_";
    private static final String KEY_OVERLAY_SHOW_EVERYWHERE_PREFIX = "overlay_show_everywhere_";
    private static final int DEFAULT_OVERLAY_BUTTON_SIZE = 56;
    private static final int DEFAULT_OVERLAY_OPACITY = 100;
    private static final int MIN_MOD_MENU_OPACITY = 45;
    private static final int DEFAULT_MOD_MENU_OPACITY = 90;
    private static final int DEFAULT_ZOOM_LEVEL = 10;
    private static final int DEFAULT_ZOOM_TRANSITION_DURATION = 150;
    private static final int DEFAULT_CURSOR_SENSITIVITY = 120;
    private static final int DEFAULT_FREELOOK_SENSITIVITY = 100;
    public static final int AUTO_CLICKER_CPS_MIN = 1;
    public static final int AUTO_CLICKER_CPS_MAX = 20;
    public static final int DEFAULT_AUTO_CLICKER_MIN_CPS = 5;
    public static final int DEFAULT_AUTO_CLICKER_MAX_CPS = 10;
    /** View Model: position sliders are percent of one block (-100..100), rotation is degrees (-90..90). */
    public static final int VIEW_MODEL_POS_MIN = -100;
    public static final int VIEW_MODEL_POS_MAX = 100;
    public static final int VIEW_MODEL_POS_DEFAULT = 0;
    public static final int VIEW_MODEL_ROT_MIN = -90;
    public static final int VIEW_MODEL_ROT_MAX = 90;
    public static final int VIEW_MODEL_ROT_DEFAULT = 0;
    /** View Model: hand/item scale is percent (25..200, 100 = vanilla size). */
    public static final int VIEW_MODEL_SCALE_MIN = 25;
    public static final int VIEW_MODEL_SCALE_MAX = 200;
    public static final int VIEW_MODEL_SCALE_DEFAULT = 100;
    /** Chunk Borders: radius in chunks around the player's chunk (0..3). */
    public static final int CHUNK_BORDERS_RADIUS_MIN = 0;
    public static final int CHUNK_BORDERS_RADIUS_MAX = 3;
    public static final int CHUNK_BORDERS_RADIUS_DEFAULT = 1;
    /** Chunk Borders: spacing of horizontal grid layers in blocks (0 = off). */
    public static final int CHUNK_BORDERS_VERT_SPACING_MIN = 0;
    public static final int CHUNK_BORDERS_VERT_SPACING_MAX = 16;
    public static final int CHUNK_BORDERS_VERT_SPACING_DEFAULT = 2;
    /** Chunk Borders: spacing of inner vertical grid lines in blocks (1..16). */
    public static final int CHUNK_BORDERS_HORIZ_SPACING_MIN = 1;
    public static final int CHUNK_BORDERS_HORIZ_SPACING_MAX = 16;
    public static final int CHUNK_BORDERS_HORIZ_SPACING_DEFAULT = 2;
    /** Chunk Borders: line thickness as the number of parallel copies (1..4). */
    public static final int CHUNK_BORDERS_THICKNESS_MIN = 1;
    public static final int CHUNK_BORDERS_THICKNESS_MAX = 4;
    public static final int CHUNK_BORDERS_THICKNESS_DEFAULT = 1;
    /** Chunk Borders: ARGB colors (player chunk border, inner grid, neighbours). */
    public static final int CHUNK_BORDERS_COLOR_MAIN_DEFAULT = 0xFF0000FF;
    public static final int CHUNK_BORDERS_COLOR_GRID_DEFAULT = 0xFF00FFFF;
    public static final int CHUNK_BORDERS_COLOR_ADJ_DEFAULT = 0xFFFF0000;

    private static volatile InbuiltModManager instance;
    private final SharedPreferences prefs;

    private InbuiltModManager(Context context) {
        this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
    }

    InbuiltModManager(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    public static InbuiltModManager getInstance(Context context) {
        if (instance == null) {
            synchronized (InbuiltModManager.class) {
                if (instance == null) {
                    instance = new InbuiltModManager(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    public int getAutoSprintKeybind() {
        return safeSprintKey(prefs.getInt(KEY_AUTOSPRINT_KEY, KeyEvent.KEYCODE_CTRL_LEFT));
    }

    public void setAutoSprintKeybind(int keyCode) {
        prefs.edit().putInt(KEY_AUTOSPRINT_KEY, safeSprintKey(keyCode)).apply();
    }

    static int safeSprintKey(int keyCode) {
        // Do not hold/repeat Bedrock's default Drop key via the sprint overlay.
        return keyCode == KeyEvent.KEYCODE_Q || keyCode <= KeyEvent.KEYCODE_UNKNOWN
                ? KeyEvent.KEYCODE_CTRL_LEFT : keyCode;
    }

    public java.util.List<MacroEntry> getMacros() {
        String raw = prefs.getString(KEY_MACROS_JSON, null);
        if (raw == null) return defaultMacros();
        List<MacroEntry> macros = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        try {
            org.json.JSONArray array = new org.json.JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String action = MacroEntry.sanitizeAction(item.optString("action", ""));
                if (action.trim().isEmpty()) continue;
                String label = MacroEntry.sanitizeLabel(item.optString("label", ""), action);
                String id = item.optString("id", "").trim();
                if (id.isEmpty() || seenIds.contains(id)) {
                    do {
                        id = MacroEntry.newId();
                    } while (seenIds.contains(id));
                }
                seenIds.add(id);
                macros.add(new MacroEntry(id, label, action));
            }
        } catch (Exception ignored) {
            return defaultMacros();
        }
        return macros;
    }

    public void saveMacros(List<MacroEntry> macros) {
        org.json.JSONArray array = new org.json.JSONArray();
        if (macros != null) {
            for (MacroEntry macro : macros) {
                if (macro == null || macro.id == null || macro.id.isEmpty()) continue;
                try {
                    org.json.JSONObject item = new org.json.JSONObject();
                    item.put("id", macro.id);
                    item.put("label", macro.label == null ? "" : macro.label);
                    item.put("action", macro.action == null ? "" : macro.action);
                    array.put(item);
                } catch (Exception ignored) {}
            }
        }
        prefs.edit().putString(KEY_MACROS_JSON, array.toString()).apply();
    }

    public static List<MacroEntry> defaultMacros() {
        List<MacroEntry> macros = new ArrayList<>();
        macros.add(new MacroEntry("home", "Home", "/home"));
        macros.add(new MacroEntry("spawn", "Spawn", "/spawn"));
        macros.add(new MacroEntry("tpa", "TPA", "/tpa "));
        return macros;
    }

    /** Saved friend nicknames (display form, unique case-insensitively, in list order). */
    public List<String> getFriends() {
        String raw = prefs.getString(KEY_FRIENDS_JSON, null);
        if (raw == null) return new ArrayList<>();
        List<String> friends = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            org.json.JSONArray array = new org.json.JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                String name = FriendNames.sanitize(array.optString(i, ""));
                String key = FriendNames.key(name);
                if (key.isEmpty() || !seen.add(key)) continue;
                friends.add(name);
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return friends;
    }

    public void saveFriends(List<String> friends) {
        org.json.JSONArray array = new org.json.JSONArray();
        Set<String> seen = new HashSet<>();
        if (friends != null) {
            for (String raw : friends) {
                String name = FriendNames.sanitize(raw);
                String key = FriendNames.key(name);
                if (key.isEmpty() || !seen.add(key)) continue;
                array.put(name);
            }
        }
        prefs.edit().putString(KEY_FRIENDS_JSON, array.toString()).apply();
    }

    public int getOverlayButtonSize(String modId) {
        return prefs.getInt(KEY_OVERLAY_BUTTON_SIZE_PREFIX + modId, DEFAULT_OVERLAY_BUTTON_SIZE);
    }

    public void setOverlayButtonSize(String modId, int sizeDp) {
        prefs.edit().putInt(KEY_OVERLAY_BUTTON_SIZE_PREFIX + modId, sizeDp).apply();
    }

    public int getOverlayOpacity(String modId) {
        return prefs.getInt(KEY_OVERLAY_OPACITY_PREFIX + modId, DEFAULT_OVERLAY_OPACITY);
    }

    public void setOverlayOpacity(String modId, int opacity) {
        prefs.edit().putInt(KEY_OVERLAY_OPACITY_PREFIX + modId, Math.max(0, Math.min(100, opacity))).apply();
    }

    public boolean isModMenuEnabled() {
        return prefs.getBoolean(KEY_MOD_MENU_ENABLED, true);
    }

    public void setModMenuEnabled(boolean enabled) {
        SharedPreferences.Editor edit = prefs.edit().putBoolean(KEY_MOD_MENU_ENABLED, enabled);
        if (!enabled) edit.remove(KEY_FPS_UNLOCK_MENU_OPT_IN).remove(KEY_QUICK_DROP_MENU_OPT_IN);
        edit.apply();
    }

    public void registerPreferenceListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregisterPreferenceListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }

    public boolean isFpsUnlockEnabled() {
        return isModMenuEnabled() && prefs.getBoolean(KEY_FPS_UNLOCK_MENU_OPT_IN, false);
    }

    public void setFpsUnlockFromMenu(boolean enabled) {
        prefs.edit().putBoolean(KEY_FPS_UNLOCK_MENU_OPT_IN, enabled && isModMenuEnabled()).apply();
    }

    public boolean isNotificationsEnabled() {
        return prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true);
    }

    public void setNotificationsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).apply();
    }

    public int getModMenuOpacity() {
        return Math.max(MIN_MOD_MENU_OPACITY, prefs.getInt(KEY_MOD_MENU_OPACITY, DEFAULT_MOD_MENU_OPACITY));
    }

    public void setModMenuOpacity(int opacity) {
        prefs.edit().putInt(KEY_MOD_MENU_OPACITY, Math.max(MIN_MOD_MENU_OPACITY, Math.min(100, opacity))).apply();
    }

    public int getModMenuButtonOpacity() {
        return prefs.getInt(KEY_MOD_MENU_BUTTON_OPACITY, DEFAULT_OVERLAY_OPACITY);
    }

    public void setModMenuButtonOpacity(int opacity) {
        prefs.edit().putInt(KEY_MOD_MENU_BUTTON_OPACITY, Math.max(0, Math.min(100, opacity))).apply();
    }

    public boolean isCompactPanel() {
        return prefs.getBoolean(KEY_COMPACT_PANEL, false);
    }

    public void setCompactPanel(boolean enabled) {
        prefs.edit().putBoolean(KEY_COMPACT_PANEL, enabled).apply();
    }

    /** True while the logo button sits in the right half of the screen (also before it was ever moved). */
    public boolean isHandleOnRight() {
        float x = getHandleXFraction();
        return x < 0f || x >= 0.5f;
    }

    /** Logo button side length in dp. */
    public int getHandleSize() {
        return Math.max(32, Math.min(72, prefs.getInt(KEY_HANDLE_SIZE, 48)));
    }

    public void setHandleSize(int sizeDp) {
        prefs.edit().putInt(KEY_HANDLE_SIZE, Math.max(32, Math.min(72, sizeDp))).apply();
    }

    public boolean isHandleLocked() {
        return prefs.getBoolean(KEY_HANDLE_LOCKED, false);
    }

    public void setHandleLocked(boolean locked) {
        prefs.edit().putBoolean(KEY_HANDLE_LOCKED, locked).apply();
    }

    /** Horizontal centre of the logo button as a 0..1 fraction of the screen width; -1 when never moved. */
    public float getHandleXFraction() {
        return prefs.getFloat(KEY_HANDLE_X, -1f);
    }

    public void setHandleXFraction(float fraction) {
        prefs.edit().putFloat(KEY_HANDLE_X, Math.max(0f, Math.min(1f, fraction))).apply();
    }

    /** Top edge of the logo button as a 0..1 fraction of the screen height; -1 when never moved. */
    public float getHandleYFraction() {
        return prefs.getFloat(KEY_HANDLE_Y, -1f);
    }

    public void setHandleYFraction(float fraction) {
        prefs.edit().putFloat(KEY_HANDLE_Y, Math.max(0f, Math.min(1f, fraction))).apply();
    }

    public boolean isHudSnapEnabled() {
        return prefs.getBoolean(KEY_HUD_SNAP, true);
    }

    public void setHudSnapEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_HUD_SNAP, enabled).apply();
    }

    /** Restores the appearance and behavior settings of the HUD menu to their defaults. */
    public void resetMenuSettingsToDefaults() {
        prefs.edit()
            .remove(KEY_MOD_MENU_OPACITY)
            .remove(KEY_MOD_MENU_BUTTON_OPACITY)
            .remove(KEY_NOTIFICATIONS_ENABLED)
            .remove(KEY_PAUSE_MENU_ONLY)
            .remove(KEY_COMPACT_PANEL)
            .remove(KEY_HAPTICS)
            .remove(KEY_HANDLE_SIZE)
            .remove(KEY_HANDLE_LOCKED)
            .remove(KEY_HANDLE_X)
            .remove(KEY_HANDLE_Y)
            .remove(KEY_HUD_SNAP)
            .apply();
    }

    public boolean isHapticsEnabled() {
        return prefs.getBoolean(KEY_HAPTICS, true);
    }

    public void setHapticsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply();
    }

    public boolean isPauseMenuOnly() {
        return prefs.getBoolean(KEY_PAUSE_MENU_ONLY, false);
    }

    public void setPauseMenuOnly(boolean enabled) {
        prefs.edit().putBoolean(KEY_PAUSE_MENU_ONLY, enabled).apply();
    }

    public Set<String> getFavoriteModKeys() {
        return new HashSet<>(prefs.getStringSet(KEY_FAVORITE_MOD_KEYS, new HashSet<>()));
    }

    public void setModFavorite(String favoriteKey, boolean favorite) {
        if (favoriteKey == null || favoriteKey.isEmpty()) return;
        Set<String> favorites = getFavoriteModKeys();
        if (favorite) {
            favorites.add(favoriteKey);
        } else {
            favorites.remove(favoriteKey);
        }
        prefs.edit().putStringSet(KEY_FAVORITE_MOD_KEYS, favorites).apply();
    }

    public void setQuickDropFromMenu(boolean enabled) {
        prefs.edit().putBoolean(KEY_QUICK_DROP_MENU_OPT_IN, enabled && isModMenuEnabled()).apply();
    }

    public boolean resolveInbuiltModEnabled(String modId, boolean defaultEnabled) {
        if (modId == null || modId.isEmpty()) return defaultEnabled;
        if (ModIds.FPS_UNLOCK.equals(modId)) return isFpsUnlockEnabled();
        if (ModIds.QUICK_DROP.equals(modId)) {
            // Old opt-ins could have come from bulk-enable; require a fresh deliberate choice.
            return isModMenuEnabled() && prefs.getBoolean(KEY_QUICK_DROP_MENU_OPT_IN, false);
        }
        return prefs.getBoolean(KEY_INBUILT_MOD_ENABLED_PREFIX + modId, defaultEnabled);
    }

    public void setInbuiltModEnabled(String modId, boolean enabled) {
        if (modId == null || modId.isEmpty() || ModIds.FPS_UNLOCK.equals(modId)
                || ModIds.QUICK_DROP.equals(modId)) return;
        prefs.edit().putBoolean(KEY_INBUILT_MOD_ENABLED_PREFIX + modId, enabled).apply();
    }

    public boolean resolveExternalModuleEnabled(String moduleId, boolean defaultEnabled) {
        if (moduleId == null || moduleId.isEmpty()) return defaultEnabled;
        String key = KEY_EXTERNAL_MODULE_ENABLED_PREFIX + moduleId;
        if (!prefs.contains(key)) {
            prefs.edit().putBoolean(key, defaultEnabled).apply();
            return defaultEnabled;
        }
        return prefs.getBoolean(key, defaultEnabled);
    }

    public void setExternalModuleEnabled(String moduleId, boolean enabled) {
        if (moduleId == null || moduleId.isEmpty()) return;
        prefs.edit().putBoolean(KEY_EXTERNAL_MODULE_ENABLED_PREFIX + moduleId, enabled).apply();
    }

    /** 1 = третье лицо сзади, 2 = третье лицо спереди (режим быстрого взгляда назад). */
    public int getSnaplookPerspective() {
        try {
            return prefs.getInt(KEY_SNAPLOOK_PERSPECTIVE, 2) == 2 ? 2 : 1;
        } catch (ClassCastException e) {
            prefs.edit().remove(KEY_SNAPLOOK_PERSPECTIVE).apply();
            return 2;
        }
    }

    public void setSnaplookPerspective(int perspective) {
        prefs.edit().putInt(KEY_SNAPLOOK_PERSPECTIVE, perspective == 2 ? 2 : 1).apply();
    }

    public int getZoomLevel() {
        try {
            return prefs.getInt(KEY_ZOOM_LEVEL, DEFAULT_ZOOM_LEVEL);
        } catch (ClassCastException e) {
            prefs.edit().remove(KEY_ZOOM_LEVEL).apply();
            return DEFAULT_ZOOM_LEVEL;
        }
    }

    public void setZoomLevel(int level) {
        prefs.edit().putInt(KEY_ZOOM_LEVEL, Math.max(-20, Math.min(100, level))).apply();
    }

    public int getZoomKeybind() {
        return prefs.getInt(KEY_ZOOM_KEYBIND, KeyEvent.KEYCODE_C);
    }

    public void setZoomKeybind(int keyCode) {
        prefs.edit().putInt(KEY_ZOOM_KEYBIND, keyCode).apply();
    }

    public int getZoomTransitionDuration() {
        return prefs.getInt(KEY_ZOOM_TRANSITION_DURATION, DEFAULT_ZOOM_TRANSITION_DURATION);
    }

    public void setZoomTransitionDuration(int duration) {
        prefs.edit().putInt(KEY_ZOOM_TRANSITION_DURATION, Math.max(0, Math.min(1000, duration))).apply();
    }

    public int getCursorSensitivity() {
        return prefs.getInt(KEY_CURSOR_SENSITIVITY, DEFAULT_CURSOR_SENSITIVITY);
    }

    public void setCursorSensitivity(int sensitivity) {
        prefs.edit().putInt(KEY_CURSOR_SENSITIVITY, Math.max(10, Math.min(300, sensitivity))).apply();
    }

    public int getFreelookSensitivity() {
        return prefs.getInt(KEY_FREELOOK_SENSITIVITY, DEFAULT_FREELOOK_SENSITIVITY);
    }

    public void setFreelookSensitivity(int sensitivity) {
        prefs.edit().putInt(KEY_FREELOOK_SENSITIVITY, Math.max(10, Math.min(300, sensitivity))).apply();
    }

    public int getAutoClickerMinCps() {
        return clampAutoClickerCps(prefs.getInt(KEY_AUTO_CLICKER_MIN_CPS,
                DEFAULT_AUTO_CLICKER_MIN_CPS));
    }

    public void setAutoClickerMinCps(int cps) {
        prefs.edit().putInt(KEY_AUTO_CLICKER_MIN_CPS, clampAutoClickerCps(cps)).apply();
    }

    public int getAutoClickerMaxCps() {
        return clampAutoClickerCps(prefs.getInt(KEY_AUTO_CLICKER_MAX_CPS,
                DEFAULT_AUTO_CLICKER_MAX_CPS));
    }

    public void setAutoClickerMaxCps(int cps) {
        prefs.edit().putInt(KEY_AUTO_CLICKER_MAX_CPS, clampAutoClickerCps(cps)).apply();
    }

    private static int clampAutoClickerCps(int cps) {
        return Math.max(AUTO_CLICKER_CPS_MIN, Math.min(AUTO_CLICKER_CPS_MAX, cps));
    }

    public int getViewModelPosX() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_POS_X, VIEW_MODEL_POS_DEFAULT),
                VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX);
    }

    public void setViewModelPosX(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_POS_X,
                clampRange(value, VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX)).apply();
    }

    public int getViewModelPosY() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_POS_Y, VIEW_MODEL_POS_DEFAULT),
                VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX);
    }

    public void setViewModelPosY(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_POS_Y,
                clampRange(value, VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX)).apply();
    }

    public int getViewModelPosZ() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_POS_Z, VIEW_MODEL_POS_DEFAULT),
                VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX);
    }

    public void setViewModelPosZ(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_POS_Z,
                clampRange(value, VIEW_MODEL_POS_MIN, VIEW_MODEL_POS_MAX)).apply();
    }

    public int getViewModelRotPitch() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_ROT_PITCH, VIEW_MODEL_ROT_DEFAULT),
                VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX);
    }

    public void setViewModelRotPitch(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_ROT_PITCH,
                clampRange(value, VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX)).apply();
    }

    public int getViewModelRotYaw() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_ROT_YAW, VIEW_MODEL_ROT_DEFAULT),
                VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX);
    }

    public void setViewModelRotYaw(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_ROT_YAW,
                clampRange(value, VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX)).apply();
    }

    public int getViewModelRotRoll() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_ROT_ROLL, VIEW_MODEL_ROT_DEFAULT),
                VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX);
    }

    public void setViewModelRotRoll(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_ROT_ROLL,
                clampRange(value, VIEW_MODEL_ROT_MIN, VIEW_MODEL_ROT_MAX)).apply();
    }

    public int getViewModelHandScale() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_HAND_SCALE, VIEW_MODEL_SCALE_DEFAULT),
                VIEW_MODEL_SCALE_MIN, VIEW_MODEL_SCALE_MAX);
    }

    public void setViewModelHandScale(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_HAND_SCALE,
                clampRange(value, VIEW_MODEL_SCALE_MIN, VIEW_MODEL_SCALE_MAX)).apply();
    }

    public int getViewModelItemScale() {
        return clampRange(prefs.getInt(KEY_VIEW_MODEL_ITEM_SCALE, VIEW_MODEL_SCALE_DEFAULT),
                VIEW_MODEL_SCALE_MIN, VIEW_MODEL_SCALE_MAX);
    }

    public void setViewModelItemScale(int value) {
        prefs.edit().putInt(KEY_VIEW_MODEL_ITEM_SCALE,
                clampRange(value, VIEW_MODEL_SCALE_MIN, VIEW_MODEL_SCALE_MAX)).apply();
    }

    public int getChunkBordersRadius() {
        return clampRange(prefs.getInt(KEY_CHUNK_BORDERS_RADIUS,
                        CHUNK_BORDERS_RADIUS_DEFAULT),
                CHUNK_BORDERS_RADIUS_MIN, CHUNK_BORDERS_RADIUS_MAX);
    }

    public void setChunkBordersRadius(int value) {
        prefs.edit().putInt(KEY_CHUNK_BORDERS_RADIUS,
                clampRange(value, CHUNK_BORDERS_RADIUS_MIN, CHUNK_BORDERS_RADIUS_MAX)).apply();
    }

    public int getChunkBordersVertSpacing() {
        return clampRange(prefs.getInt(KEY_CHUNK_BORDERS_VERT_SPACING,
                        CHUNK_BORDERS_VERT_SPACING_DEFAULT),
                CHUNK_BORDERS_VERT_SPACING_MIN, CHUNK_BORDERS_VERT_SPACING_MAX);
    }

    public void setChunkBordersVertSpacing(int value) {
        prefs.edit().putInt(KEY_CHUNK_BORDERS_VERT_SPACING,
                clampRange(value, CHUNK_BORDERS_VERT_SPACING_MIN,
                        CHUNK_BORDERS_VERT_SPACING_MAX)).apply();
    }

    public int getChunkBordersHorizSpacing() {
        return clampRange(prefs.getInt(KEY_CHUNK_BORDERS_HORIZ_SPACING,
                        CHUNK_BORDERS_HORIZ_SPACING_DEFAULT),
                CHUNK_BORDERS_HORIZ_SPACING_MIN, CHUNK_BORDERS_HORIZ_SPACING_MAX);
    }

    public void setChunkBordersHorizSpacing(int value) {
        prefs.edit().putInt(KEY_CHUNK_BORDERS_HORIZ_SPACING,
                clampRange(value, CHUNK_BORDERS_HORIZ_SPACING_MIN,
                        CHUNK_BORDERS_HORIZ_SPACING_MAX)).apply();
    }

    public int getChunkBordersThickness() {
        return clampRange(prefs.getInt(KEY_CHUNK_BORDERS_THICKNESS,
                        CHUNK_BORDERS_THICKNESS_DEFAULT),
                CHUNK_BORDERS_THICKNESS_MIN, CHUNK_BORDERS_THICKNESS_MAX);
    }

    public void setChunkBordersThickness(int value) {
        prefs.edit().putInt(KEY_CHUNK_BORDERS_THICKNESS,
                clampRange(value, CHUNK_BORDERS_THICKNESS_MIN,
                        CHUNK_BORDERS_THICKNESS_MAX)).apply();
    }

    public int getChunkBordersColorMain() {
        return parseArgbColor(prefs.getString(KEY_CHUNK_BORDERS_COLOR_MAIN, null),
                CHUNK_BORDERS_COLOR_MAIN_DEFAULT);
    }

    public void setChunkBordersColorMain(String value) {
        prefs.edit().putString(KEY_CHUNK_BORDERS_COLOR_MAIN,
                formatArgbColor(parseArgbColor(value, CHUNK_BORDERS_COLOR_MAIN_DEFAULT))).apply();
    }

    public int getChunkBordersColorGrid() {
        return parseArgbColor(prefs.getString(KEY_CHUNK_BORDERS_COLOR_GRID, null),
                CHUNK_BORDERS_COLOR_GRID_DEFAULT);
    }

    public void setChunkBordersColorGrid(String value) {
        prefs.edit().putString(KEY_CHUNK_BORDERS_COLOR_GRID,
                formatArgbColor(parseArgbColor(value, CHUNK_BORDERS_COLOR_GRID_DEFAULT))).apply();
    }

    public int getChunkBordersColorAdj() {
        return parseArgbColor(prefs.getString(KEY_CHUNK_BORDERS_COLOR_ADJ, null),
                CHUNK_BORDERS_COLOR_ADJ_DEFAULT);
    }

    public void setChunkBordersColorAdj(String value) {
        prefs.edit().putString(KEY_CHUNK_BORDERS_COLOR_ADJ,
                formatArgbColor(parseArgbColor(value, CHUNK_BORDERS_COLOR_ADJ_DEFAULT))).apply();
    }

    /** Accepts "#RRGGBB", "#AARRGGBB" (leading '#' optional); falls back on bad input. */
    static int parseArgbColor(String value, int fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        if (text.startsWith("#")) text = text.substring(1);
        if (text.length() == 6) text = "FF" + text;
        if (text.length() != 8) return fallback;
        try {
            return (int) Long.parseLong(text, 16);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static String formatArgbColor(int color) {
        return String.format("#%08X", color);
    }

    private static int clampRange(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public int getOverlayPositionX(String modId, int defaultX) {
        return prefs.getInt(KEY_OVERLAY_POSITION_X_PREFIX + modId, defaultX);
    }

    public int getOverlayPositionY(String modId, int defaultY) {
        return prefs.getInt(KEY_OVERLAY_POSITION_Y_PREFIX + modId, defaultY);
    }

    public void setOverlayPosition(String modId, int x, int y) {
        prefs.edit()
            .putInt(KEY_OVERLAY_POSITION_X_PREFIX + modId, x)
            .putInt(KEY_OVERLAY_POSITION_Y_PREFIX + modId, y)
            .apply();
    }

    public boolean isOverlayLocked(String modId) {
        return prefs.getBoolean(KEY_OVERLAY_LOCK_PREFIX + modId, false);
    }

    public void setOverlayLocked(String modId, boolean locked) {
        prefs.edit().putBoolean(KEY_OVERLAY_LOCK_PREFIX + modId, locked).apply();
    }

    public boolean isOverlayShowEverywhere(String modId) {
        return prefs.getBoolean(KEY_OVERLAY_SHOW_EVERYWHERE_PREFIX + modId, false);
    }

    public void setOverlayShowEverywhere(String modId, boolean showEverywhere) {
        prefs.edit().putBoolean(KEY_OVERLAY_SHOW_EVERYWHERE_PREFIX + modId, showEverywhere).apply();
    }

    private static boolean isHudLayoutKey(String key) {
        return key.startsWith(KEY_OVERLAY_BUTTON_SIZE_PREFIX) || key.startsWith(KEY_OVERLAY_POSITION_X_PREFIX)
                || key.startsWith(KEY_OVERLAY_POSITION_Y_PREFIX) || key.startsWith(KEY_OVERLAY_LOCK_PREFIX);
    }

    public java.util.Map<String, Object> snapshotHudLayout() {
        java.util.Map<String, Object> copy = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (isHudLayoutKey(e.getKey())) copy.put(e.getKey(), e.getValue());
        }
        return copy;
    }

    public void restoreHudLayout(java.util.Map<String, Object> snapshot) {
        android.content.SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (isHudLayoutKey(key)) editor.remove(key);
        }
        for (java.util.Map.Entry<String, Object> e : snapshot.entrySet()) {
            if (e.getValue() instanceof Integer) editor.putInt(e.getKey(), (Integer) e.getValue());
            else if (e.getValue() instanceof Boolean) editor.putBoolean(e.getKey(), (Boolean) e.getValue());
        }
        editor.apply();
    }
}

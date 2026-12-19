package org.levimc.launcher.core.mods.inbuilt;

import android.util.Log;

import java.util.Objects;

import org.levimc.launcher.core.mods.ModManager;

public class ExternalModBridge {
    private static final String TAG = "ExternalModBridge";

    private static native int nativeGetExternalModCount();
    private static native String nativeGetExternalModInfo(int index);
    private static native void nativeToggleExternalMod(String moduleId, boolean enabled);
    private static native void nativeSetExternalModConfig(String moduleId, String key, String value);
    private static native int nativeGetExternalButtonCount();
    private static native String nativeGetExternalButtonInfo(int index);
    private static native byte[] nativeGetExternalButtonIconBytes(String buttonId, int width, int height, boolean active);
    private static native void nativeDispatchExternalButtonEvent(String buttonId, int event, float value);
    public static native byte[] nativeGetRegisteredFontBytes(String fontId);
    public static native Object[] nativeGetRegisteredImage(String imageId);

    public static int getExternalModCount() {
        if (!ModManager.ensurePreloaderLoaded()) return 0;
        try {
            return nativeGetExternalModCount();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeGetExternalModCount not available", e);
            return 0;
        }
    }

    public static String getExternalModInfo(int index) {
        if (!ModManager.ensurePreloaderLoaded()) return "{}";
        try {
            return nativeGetExternalModInfo(index);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeGetExternalModInfo not available", e);
            return "{}";
        }
    }

    public static void toggleExternalMod(String moduleId, boolean enabled) {
        if (!ModManager.ensurePreloaderLoaded()) return;
        try {
            nativeToggleExternalMod(moduleId, enabled);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeToggleExternalMod not available", e);
        }
    }

    public static void setExternalModConfig(String moduleId, String key, String value) {
        if (!ModManager.ensurePreloaderLoaded()) return;
        try {
            nativeSetExternalModConfig(moduleId, key, value);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeSetExternalModConfig not available", e);
        }
    }

    public static int getExternalButtonCount() {
        if (!ModManager.ensurePreloaderLoaded()) return 0;
        try {
            return nativeGetExternalButtonCount();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeGetExternalButtonCount not available", e);
            return 0;
        }
    }

    public static String getExternalButtonInfo(int index) {
        if (!ModManager.ensurePreloaderLoaded()) return "{}";
        try {
            return nativeGetExternalButtonInfo(index);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeGetExternalButtonInfo not available", e);
            return "{}";
        }
    }

    public static void dispatchExternalButtonEvent(String buttonId, int event, float value) {
        if (!ModManager.ensurePreloaderLoaded()) return;
        try {
            nativeDispatchExternalButtonEvent(buttonId, event, value);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeDispatchExternalButtonEvent not available", e);
        }
    }

    public static byte[] getExternalButtonIconBytes(String buttonId, int width, int height, boolean active) {
        if (!ModManager.ensurePreloaderLoaded()) return null;
        try {
            return nativeGetExternalButtonIconBytes(buttonId, width, height, active);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeGetExternalButtonIconBytes not available", e);
            return null;
        }
    }

    public static class ExternalButton {
        public static final int BEHAVIOR_CLICK = 0;
        public static final int BEHAVIOR_HOLD = 1;
        public static final int BEHAVIOR_TOGGLE = 2;

        public static final int EVENT_CLICK = 0;
        public static final int EVENT_DOWN = 1;
        public static final int EVENT_UP = 2;
        public static final int EVENT_STATE_CHANGED = 3;
        public static final int EVENT_SCROLL = 4;

        public static final int STYLE_KEYCAP = 0;
        public static final int STYLE_ACCENT = 1;

        public static final int ICON_AUTO = 0;
        public static final int ICON_PNG = 1;
        public static final int ICON_WEBP = 2;
        public static final int ICON_SVG = 3;
        public static final int ICON_RESOURCE = 4;

        public String buttonId;
        public String moduleId;
        public String displayName;
        public String modId;
        public String label;
        public int androidKeyCode;
        public int behavior;
        public boolean defaultVisible;
        public boolean moduleEnabled;
        public int stylePreset = STYLE_KEYCAP;
        public int normalBgColor;
        public int activeBgColor;
        public int borderColor;
        public int textColor;
        public int activeTextColor;
        public float widthScale;
        public float heightScale;
        public boolean hasIcon;
        public int iconFormat = ICON_AUTO;
        public boolean hideLabelWhenIconPresent = true;

        public String positionKey() {
            return "external_button:" + buttonId;
        }
    }

    public static ExternalButton getExternalButton(int index) {
        try {
            org.json.JSONObject obj = new org.json.JSONObject(getExternalButtonInfo(index));
            String buttonId = obj.optString("button_id", "");
            String moduleId = obj.optString("module_id", "");
            if (buttonId.isEmpty() || moduleId.isEmpty()) return null;

            ExternalButton button = new ExternalButton();
            button.buttonId = buttonId;
            button.moduleId = moduleId;
            button.displayName = obj.optString("display_name", buttonId);
            button.modId = obj.optString("mod_id", "");
            button.label = obj.optString("label", "");
            button.androidKeyCode = obj.optInt("android_key_code", 0);
            button.behavior = obj.optInt("behavior", ExternalButton.BEHAVIOR_CLICK);
            button.defaultVisible = obj.optBoolean("default_visible", true);
            button.moduleEnabled = obj.optBoolean("module_enabled", false);
            button.hasIcon = obj.optBoolean("has_icon", false);
            button.iconFormat = obj.optInt("icon_format", ExternalButton.ICON_AUTO);
            button.hideLabelWhenIconPresent = obj.optBoolean("hide_label_when_icon_present", true);
            org.json.JSONObject style = obj.optJSONObject("style");
            if (style != null) {
                button.stylePreset = style.optInt("preset", ExternalButton.STYLE_KEYCAP);
                button.normalBgColor = optColor(style, "normal_bg_color");
                button.activeBgColor = optColor(style, "active_bg_color");
                button.borderColor = optColor(style, "border_color");
                button.textColor = optColor(style, "text_color");
                button.activeTextColor = optColor(style, "active_text_color");
                button.widthScale = (float) style.optDouble("width_scale", 0.0);
                button.heightScale = (float) style.optDouble("height_scale", 0.0);
            }
            return button;
        } catch (Exception e) {
            return null;
        }
    }

    private static int optColor(org.json.JSONObject obj, String key) {
        long value = obj.optLong(key, 0L);
        return (int) (value & 0xFFFFFFFFL);
    }

    public static native Object[] nativeGetDrawCommands();

    public static class DrawCommand {
        public static final int TYPE_TEXT = 0;
        public static final int TYPE_RECT = 1;
        public static final int TYPE_LINE = 2;
        public static final int TYPE_RECT_FILLED = 3;
        public static final int TYPE_CIRCLE_FILLED = 4;
        public static final int TYPE_TRIANGLE_FILLED = 5;
        public static final int TYPE_IMAGE = 6;

        public int type;
        public float x, y, w, h;
        public float x3, y3;
        public int color;
        public float size;
        public String text;
        public String moduleId;
        public String fontId;
        public String imageId;
    }

    private static final DrawCommand[] EMPTY_COMMANDS = new DrawCommand[0];
    private static volatile boolean drawCommandsAvailable = true;

    private static Object[] readDrawArrays() {
        if (!drawCommandsAvailable || !ModManager.ensurePreloaderLoaded()) return null;
        try {
            return nativeGetDrawCommands();
        } catch (UnsatisfiedLinkError error) {
            // Older preloaders may not export this method. Do not allocate and log an error every poll.
            drawCommandsAvailable = false;
            Log.w(TAG, "nativeGetDrawCommands not available", error);
            return null;
        }
    }

    public static DrawCommand[] getDrawCommands() {
        DrawSnapshot snapshot = new DrawSnapshot();
        snapshot.refresh();
        return snapshot.getCommands();
    }

    /** Caller-owned buffer. Refresh, draw and hit-test it on the same thread. */
    public static final class DrawSnapshot {
        private DrawCommand[] commands = EMPTY_COMMANDS;

        public DrawCommand[] getCommands() { return commands; }

        public boolean clear() {
            if (commands.length == 0) return false;
            commands = EMPTY_COMMANDS;
            return true;
        }

        public boolean refresh() { return update(readDrawArrays()); }

        boolean update(Object[] arrays) {
            if (arrays == null || arrays.length < 8
                    || !(arrays[0] instanceof int[] types) || !(arrays[1] instanceof float[] rects)
                    || !(arrays[2] instanceof int[] colors) || !(arrays[3] instanceof float[] sizes)) {
                return clear();
            }
            int n = types.length;
            if (n == 0 || rects.length / 6 < n || colors.length < n || sizes.length < n
                    || !validStrings(arrays[4], n) || !validStrings(arrays[5], n)
                    || !validStrings(arrays[6], n) || !validStrings(arrays[7], n)) {
                return clear();
            }
            String[] texts = (String[]) arrays[4];
            String[] moduleIds = (String[]) arrays[5];
            String[] fontIds = (String[]) arrays[6];
            String[] imageIds = (String[]) arrays[7];

            boolean resized = n != commands.length;
            if (resized) {
                DrawCommand[] next = new DrawCommand[n];
                int retained = Math.min(n, commands.length);
                System.arraycopy(commands, 0, next, 0, retained);
                for (int i = retained; i < n; i++) next[i] = new DrawCommand();
                commands = next;
            }
            boolean changed = resized;
            for (int i = 0; i < n; i++) {
                DrawCommand cmd = commands[i];
                int r = i * 6;
                String text = texts == null ? null : texts[i];
                String module = moduleIds == null ? null : moduleIds[i];
                String font = fontIds == null ? null : fontIds[i];
                String image = imageIds == null ? null : imageIds[i];
                if (!changed) {
                    changed = cmd.type != types[i] || cmd.color != colors[i]
                            || bitsDiffer(cmd.x, rects[r]) || bitsDiffer(cmd.y, rects[r + 1])
                            || bitsDiffer(cmd.w, rects[r + 2]) || bitsDiffer(cmd.h, rects[r + 3])
                            || bitsDiffer(cmd.x3, rects[r + 4]) || bitsDiffer(cmd.y3, rects[r + 5])
                            || bitsDiffer(cmd.size, sizes[i]) || !Objects.equals(cmd.text, text)
                            || !Objects.equals(cmd.moduleId, module) || !Objects.equals(cmd.fontId, font)
                            || !Objects.equals(cmd.imageId, image);
                    if (!changed) continue;
                }
                cmd.type = types[i];
                cmd.x = rects[r];
                cmd.y = rects[r + 1];
                cmd.w = rects[r + 2];
                cmd.h = rects[r + 3];
                cmd.x3 = rects[r + 4];
                cmd.y3 = rects[r + 5];
                cmd.color = colors[i];
                cmd.size = sizes[i];
                cmd.text = text;
                cmd.moduleId = module;
                cmd.fontId = font;
                cmd.imageId = image;
            }
            return changed;
        }

        private static boolean validStrings(Object value, int size) {
            return value == null || (value instanceof String[] strings && strings.length >= size);
        }

        private static boolean bitsDiffer(float a, float b) {
            // x3 can carry packed ARGB, including floats with different NaN bit patterns.
            return Float.floatToRawIntBits(a) != Float.floatToRawIntBits(b);
        }
    }
}

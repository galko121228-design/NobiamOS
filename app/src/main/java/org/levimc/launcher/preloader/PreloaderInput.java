package org.levimc.launcher.preloader;

import java.io.File;
import java.util.concurrent.CopyOnWriteArrayList;

public class PreloaderInput {
    public static native boolean nativeOnTouch(int action, int pointerId, float x, float y);
    public static native boolean nativeOnKeyEvent(int keyCode, int unicodeChar, boolean isKeyDown);
    public static native boolean nativeOnTextInput(String text);
    public static native boolean nativeOnMouse(int button, boolean isDown);
    public static native void nativeSetActivity(Object activity);
    public static native void nativeClearActivity();
    public static native boolean nativeIsPauseMenuOpen();
    public static native boolean nativeIsHudScreenOpen();
    public static native boolean nativeIsShowingMenu();
    public static native boolean nativeShouldForceGlobalModMenu();
    public static native void nativeConfigureSignatureRules(String rulesPath, String minecraftVersion);
    public static native boolean nativeIsAttackHookAvailable();
    public static native void nativeRegisterAttackCallback();
    public static native void nativeUnregisterAttackCallback();

    private static final CopyOnWriteArrayList<Runnable> attackCallbacks = new CopyOnWriteArrayList<>();

    public static void configureSignatureRules(File rulesFile, String minecraftVersion) {
        try {
            nativeConfigureSignatureRules(
                    rulesFile == null ? "" : rulesFile.getAbsolutePath(),
                    minecraftVersion == null ? "" : minecraftVersion
            );
        } catch (UnsatisfiedLinkError e) {
        }
    }

    public static boolean isPauseMenuOpen() {
        try {
            return nativeIsPauseMenuOpen();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean isHudScreenOpen() {
        try {
            return nativeIsHudScreenOpen();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean isShowingMenu() {
        try {
            return nativeIsShowingMenu();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean shouldForceGlobalModMenu() {
        try {
            return nativeShouldForceGlobalModMenu();
        } catch (UnsatisfiedLinkError e) {
            return true;
        }
    }

    public static boolean onTouch(int action, int pointerId, float x, float y) {
        try {
            return nativeOnTouch(action, pointerId, x, y);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean onKeyEvent(int keyCode, int unicodeChar, boolean isKeyDown) {
        try {
            return nativeOnKeyEvent(keyCode, unicodeChar, isKeyDown);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean onTextInput(CharSequence text) {
        if (text == null || text.length() == 0) {
            return false;
        }
        try {
            return nativeOnTextInput(text.toString());
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean onMouse(int button, boolean isDown) {
        try {
            return nativeOnMouse(button, isDown);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static void setActivity(Object activity) {
        try {
            nativeSetActivity(activity);
        } catch (UnsatisfiedLinkError e) {
        }
    }

    public static void clearActivity() {
        try {
            nativeClearActivity();
        } catch (UnsatisfiedLinkError e) {
        }
    }

    public static boolean isAttackHookAvailable() {
        try {
            return nativeIsAttackHookAvailable();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static void registerAttackCallback(Runnable callback) {
        if (callback == null) return;
        synchronized (PreloaderInput.class) {
            if (!attackCallbacks.addIfAbsent(callback) || attackCallbacks.size() != 1) return;
            try {
                nativeRegisterAttackCallback();
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
    }

    public static void unregisterAttackCallback(Runnable callback) {
        if (callback == null) return;
        synchronized (PreloaderInput.class) {
            if (!attackCallbacks.remove(callback) || !attackCallbacks.isEmpty()) return;
            try {
                nativeUnregisterAttackCallback();
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
    }

    /** Compatibility method: unregister every listener. Prefer the listener overload. */
    public static void unregisterAttackCallback() {
        synchronized (PreloaderInput.class) {
            attackCallbacks.clear();
            try {
                nativeUnregisterAttackCallback();
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
    }

    /** Called from native code (LocalPlayer::swing hook). */
    public static void onNativeAttack() {
        for (Runnable callback : attackCallbacks) {
            try {
                callback.run();
            } catch (RuntimeException ignored) {
            }
        }
    }
}

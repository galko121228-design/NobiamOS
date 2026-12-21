package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Native camera perspective cycling for the Quick Perspective overlay button.
 *
 * Instead of injecting synthetic F5 key events (which made Android treat the device as having
 * a hardware keyboard attached and broke the chat soft keyboard), the native side hooks the
 * {@code VanillaCameraAPI} perspective getter and returns a forced option: 0 = first person,
 * 1 = third person back, 2 = third person front. The hook and vtable slot were verified against
 * Minecraft 1.21.80 only, so {@link #init()} refuses to install anything on any other build.
 */
public final class CameraPerspectiveMod {
    private static final String TAG = "LeviCameraPerspective";
    public static final int PERSPECTIVE_FIRST_PERSON = 0;
    public static final int PERSPECTIVE_THIRD_PERSON_BACK = 1;
    public static final int PERSPECTIVE_THIRD_PERSON_FRONT = 2;

    private CameraPerspectiveMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasCameraPerspectiveProfile();
    }

    /** Installs the shared VanillaCameraAPI hook synchronously; call from a worker thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "native camera perspective is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    public static boolean isInitialized() {
        return InbuiltModsNative.isLoaded() && nativeIsInitialized();
    }

    public static native boolean nativeInit();

    public static native boolean nativeIsInitialized();

    /** Advances the forced perspective 0 -> 1 -> 2 -> 0; returns the new option or -1. */
    public static native int nativeCycle();

    /** Returns the camera to the game's own perspective option. */
    public static native void nativeReset();

    /**
     * Freelook: true forces third person (back) so the camera can orbit the player,
     * false hands the view back to the game's own option (and to a Quick Perspective
     * override, if one was set).
     */
    public static native void nativeSetFreelookView(boolean enabled);
}

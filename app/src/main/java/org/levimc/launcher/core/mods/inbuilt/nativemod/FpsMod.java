package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.view.Surface;

public class FpsMod {
    // All calls are from the activity/overlay UI thread; seed dimensions even if the library
    // is first loaded when the player enables the FPS counter after the surface was created.
    private static Surface surface;
    private static int width;
    private static int height;

    public static void setGameSurface(Surface gameSurface, int w, int h) {
        surface = gameSurface != null && gameSurface.isValid() ? gameSurface : null;
        width = w;
        height = h;
        if (InbuiltModsNative.isLoaded()) nativeSetGameSurface(surface, w, h);
    }

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        nativeSetGameSurface(surface, width, height);
        return nativeInit();
    }

    /** Installs the swap-interval / frame-rate hooks used by FPS unlock (does not turn the unlock on). */
    public static boolean initUnlock() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        nativeSetGameSurface(surface, width, height);
        return nativeInitUnlock();
    }

    private static native void nativeSetGameSurface(Surface surface, int width, int height);
    public static native boolean nativeInit();
    /** Game surface submission FPS, or -1 when a fresh sample is unavailable. */
    public static native int nativeGetFps();
    public static native void nativeSetCounterEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();

    public static native boolean nativeInitUnlock();
    public static native void nativeSetUnlock(boolean enabled);
    public static native boolean nativeIsUnlockActive();
}

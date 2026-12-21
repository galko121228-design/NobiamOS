package org.levimc.launcher.core.mods.inbuilt.nativemod;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

public class ZoomMod {

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        // true = verified 1.21.80 CameraAPI::tryGetFOV slot 6 (std::optional<float> ABI).
        // false = legacy 1.26.52 slot 7 (Q32.32 ABI), unchanged.
        return nativeInit(MinecraftVersionCompatibility.hasCameraFovProfile());
    }

    public static native boolean nativeInit(boolean verifyV1_21_80Profile);
    public static native void nativeOnKeyDown();
    public static native void nativeOnKeyUp();
    public static native void nativeOnScroll(float delta);

    public static native void nativeSetZoomLevel(long level);
    public static native void nativeSetTransitionDuration(int duration);
}

package org.levimc.launcher.core.mods.inbuilt.nativemod;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

public class FreelookMod {

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        // Freelook is verified only for the 1.21.80 render-camera profile.
        return nativeInit(MinecraftVersionCompatibility.hasFreelookProfile());
    }

    public static native boolean nativeInit(boolean verifyV1_21_80Profile);
    public static native void nativeOnKeyDown();
    public static native void nativeOnKeyUp();
    public static native void nativeAddDelta(float yawDelta, float pitchDelta);
    public static native void nativeResetDelta();
    public static native boolean nativeIsActive();
    public static native boolean nativeIsInitialized();
}

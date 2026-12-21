package org.levimc.launcher.core.mods.inbuilt.nativemod;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

public class SnaplookMod {

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        // true = verify the 1.21.80 VanillaCameraAPI slot 7 perspective thunk bytes
        // inside the native hook; false = legacy 1.26.52 unconditional profile.
        return nativeInit(MinecraftVersionCompatibility.hasCameraPerspectiveProfile());
    }

    public static native boolean nativeInit(boolean verifyV1_21_80Profile);
    public static native void nativeOnKeyDown();
    public static native void nativeOnKeyUp();
    /** 1 = вид сзади, 2 = вид спереди. */
    public static native void nativeSetPerspective(int perspective);
}

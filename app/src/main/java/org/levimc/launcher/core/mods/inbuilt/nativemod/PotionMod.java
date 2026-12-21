package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Active potion-effect readout for the local player.
 *
 * The native side hooks {@code HudMobEffectsRenderer::render}, mirrors the vanilla display filter
 * and copies the active effects once per 100 ms; nothing is rendered by the game and no game
 * function is called from Java. The hook and the offsets it uses were verified against
 * Minecraft 1.21.80 only, so {@link #init()} refuses to install anything on any other build.
 */
public class PotionMod {
    private static final String TAG = "LeviPotion";

    /** Bedrock 1.21.80 registers effect ids 1..36. */
    public static final int MAX_EFFECTS = 36;
    /** One effect is five ints, see the indices below. */
    public static final int INTS_PER_EFFECT = 5;
    public static final int IDX_ID = 0;
    /** Remaining duration in ticks, or -1 for an infinite effect. */
    public static final int IDX_DURATION = 1;
    /** 0-based amplifier (the HUD shows amplifier + 1). */
    public static final int IDX_AMPLIFIER = 2;
    /** 0xFFRRGGBB when {@link #FLAG_COLOR_VALID} is set, otherwise 0. */
    public static final int IDX_COLOR = 3;
    public static final int IDX_FLAGS = 4;
    public static final int FLAG_INFINITE = 1;
    public static final int FLAG_COLOR_VALID = 2;
    public static final int STATS_SIZE = MAX_EFFECTS * INTS_PER_EFFECT;

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasPotionHudProfile();
    }

    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "potion HUD is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /** True once the hook is installed; it stays installed for the life of the process. */
    public static boolean isInitialized() {
        return InbuiltModsNative.isLoaded() && nativeIsInitialized();
    }

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();

    /**
     * Fills {@code out} (length {@link #STATS_SIZE}) with five ints per active effect.
     *
     * @return the number of active effects, or -1 when the module is off or the snapshot is stale.
     */
    public static native int nativeFillEffects(int[] out);
}

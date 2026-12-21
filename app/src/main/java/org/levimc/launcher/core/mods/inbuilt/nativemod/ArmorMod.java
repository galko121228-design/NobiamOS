package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Armor durability readout for the local player.
 *
 * The native side hooks {@code HudArmorRenderer::update} and copies the four armor stacks once per
 * 100 ms; nothing is rendered by the game and no game function is called from Java. The hook and
 * the offsets it uses were verified against Minecraft 1.21.80 only, so {@link #init()} refuses to
 * install anything on any other build.
 */
public class ArmorMod {
    private static final String TAG = "LeviArmor";

    public static final int SLOT_HEAD = 0;
    public static final int SLOT_CHEST = 1;
    public static final int SLOT_LEGS = 2;
    public static final int SLOT_FEET = 3;
    /** Fifth equipment slot (mount body armor); read for completeness, not shown for the player. */
    public static final int SLOT_BODY = 4;
    public static final int SLOT_COUNT = 5;

    /** One slot is four floats, see the indices below. */
    public static final int FLOATS_PER_SLOT = 4;
    public static final int IDX_PRESENT = 0;
    public static final int IDX_DAMAGE = 1;
    public static final int IDX_MAX_DAMAGE = 2;
    public static final int IDX_REMAINING = 3;
    /** Value of the {@link #IDX_PRESENT} float for a chainmail piece (other pieces report 1). */
    public static final int PRESENT_CHAINMAIL = 2;
    public static final int STATS_SIZE = SLOT_COUNT * FLOATS_PER_SLOT;

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasArmorDurabilityProfile();
    }

    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "armor durability HUD is only verified for Minecraft 1.21.80, current is "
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
     * Fills {@code out} (length {@link #STATS_SIZE}) with four floats per slot.
     *
     * @return the number of equipped pieces, or -1 when the module is off or the snapshot is stale.
     */
    public static native int nativeFillStats(float[] out);
}

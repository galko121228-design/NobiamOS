package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Tab list: the names the server publishes through {@code PlayerListPacket} add/remove entries.
 *
 * The native side hooks {@code PlayerListPacket_handler} and mirrors the players into a small
 * snapshot; nothing is rendered by the game and no game function is called from Java.
 * {@code nativeFillPlayers} only copies cached UTF-8 names in join order. The handler prologue,
 * packet layout and pattern were verified against Minecraft 1.21.80 only, so {@link #init()}
 * refuses to install anything on any other build.
 */
public final class TabListMod {
    private static final String TAG = "LeviTabList";

    /** Native player list capacity (matches tablist.cpp). */
    public static final int MAX_PLAYERS = 128;
    /** Fixed NUL-padded UTF-8 slot per player name (matches tablist.cpp). */
    public static final int NAME_BYTES = 24;
    /** Length of the byte array passed to {@link #nativeFillPlayers(byte[])}. */
    public static final int BUFFER_SIZE = MAX_PLAYERS * NAME_BYTES;
    /** Maximum PNG skin size per player (matches tablist.cpp). */
    public static final int MAX_SKIN_BYTES = 65536;

    private TabListMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasTabListProfile();
    }

    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "tab list is only verified for Minecraft 1.21.80, current is "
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

    /** Drops every cached player, e.g. after leaving the world. */
    public static native void nativeClear();

    /**
     * Fills {@code out} (length {@link #BUFFER_SIZE}) with {@link #MAX_PLAYERS} fixed
     * {@link #NAME_BYTES}-byte slots of NUL-padded UTF-8 names in join order.
     *
     * @return the number of players, or -1 while the module is off, not initialized or no
     *         list has been received yet.
     */
    public static native int nativeFillPlayers(byte[] out);

    /**
     * Returns a non-zero fingerprint of the cached skin of the player at the native index,
     * or 0 when that player has no usable skin.
     */
    public static native int nativeSkinStamp(int index);

    /**
     * Copies the cached PNG skin bytes of the player at the native index into {@code out}
     * (length {@link #MAX_SKIN_BYTES}).
     *
     * @return the PNG byte count, or -1 when the index or skin is unavailable.
     */
    public static native int nativeFillSkin(int index, byte[] out);
}

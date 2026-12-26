package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

import java.util.List;

/**
 * Friends: highlights the chosen players on the HUD overlay (green frame,
 * nickname and FRIEND badge). Works on its own, without ESP.
 *
 * The native side (friends.cpp) has its own hook on
 * {@code HudNameTagRenderer::render} (verified on Minecraft 1.21.80 only). The
 * game performs the world-to-screen projection itself, so the hook only reads
 * the screen rectangle and the player's nickname; only remote players (RTTI
 * "6Player") whose nickname is on the friends list are published. The Java
 * overlay draws them. On any other build the hook refuses to install.
 */
public final class FriendsMod {
    private static final String TAG = "LeviFriends";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Maximum friend entries published per frame. */
    public static final int MAX_ENTRIES = 24;
    /** NUL-terminated UTF-8 name buffers, stride per entry. */
    public static final int NAME_STRIDE = 48;

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    /** Last friends list pushed from Java; native side normalizes it into keys. */
    private static volatile String[] friendNames = new String[0];
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private FriendsMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasEspProfile();
    }

    /** Installs the hook synchronously. Scans the game library: never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "Friends is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        final boolean installed = nativeInit();
        if (installed) {
            nativeSetFriends(friendNames);
        }
        return installed;
    }

    /**
     * Replaces the friends list (display nicknames). Safe to call at any time;
     * the native side turns each nickname into a comparison key.
     */
    public static void setFriends(List<String> friends) {
        String[] copy;
        if (friends == null || friends.isEmpty()) {
            copy = new String[0];
        } else {
            copy = friends.toArray(new String[0]);
        }
        friendNames = copy;
        if (InbuiltModsNative.isLoaded()) {
            nativeSetFriends(copy);
        }
    }

    /**
     * Enables or disables the Friends highlight without blocking the caller.
     * Once the hook exists (it stays installed for the whole process)
     * switching is instant; the first enable installs it on a worker thread
     * and retries a few times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "Friends is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(FriendsMod::apply);
        }
        return true;
    }

    private static void apply() {
        if (!wanted) {
            if (InbuiltModsNative.isLoaded()) {
                nativeSetEnabled(false);
            }
            return;
        }
        if (isInitialized()) {
            nativeSetFriends(friendNames);
            nativeSetEnabled(true);
            return;
        }
        // A fresh request gets a full set of retries, even after an earlier one gave up.
        if (!installQueued) attempts = 0;
        scheduleInstall(0L);
    }

    private static void scheduleInstall(long delayMs) {
        if (installQueued) return;
        installQueued = true;
        final Runnable attempt = () -> {
            if (!wanted) {
                installQueued = false;
                return;
            }
            NativeInitWorker.run(() -> {
                final boolean installed = init();
                MAIN.post(() -> {
                    installQueued = false;
                    if (installed) {
                        attempts = 0;
                        // The player may have switched it off while the hook was installing.
                        nativeSetFriends(friendNames);
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "Friends hook did not install after "
                                    + (RETRY_DELAYS_MS.length + 1) + " attempts");
                        }
                    }
                });
            });
        };
        if (delayMs <= 0L) {
            attempt.run();
        } else {
            MAIN.postDelayed(attempt, delayMs);
        }
    }

    public static boolean isInitialized() {
        return InbuiltModsNative.isLoaded() && nativeIsInitialized();
    }

    /**
     * Fills the arrays with the current friend entries (left, right, top,
     * bottom per entry in HUD pixels and NUL-terminated UTF-8 names at
     * {@link #NAME_STRIDE} stride). Returns the entry count, 0 while the
     * module is off or no friend is on screen.
     */
    public static native int nativeFillFriends(float[] rects, byte[] names);

    /** Replaces the native comparison keys (nicknames are normalized natively). */
    public static native void nativeSetFriends(String[] names);

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
}

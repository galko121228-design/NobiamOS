package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Auto Totem: refills the offhand with a Totem of Undying after the local player's own totem
 * activates (ActorEvent 0x41).
 *
 * The native side hooks {@code LocalPlayer::handleActorEvent} (trigger) and
 * {@code LocalPlayer::tick} (refill) and sends a vanilla ItemStackRequest (Place when the
 * offhand is empty, Swap when it holds something else, e.g. a shield); it never edits
 * inventory memory directly and no game function is called from Java. The hook and the
 * offsets it uses were verified against Minecraft 1.21.80 only, so {@link #init()} refuses to
 * install anything on any other build.
 */
public final class AutoTotemMod {
    private static final String TAG = "LeviAutoTotem";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private AutoTotemMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasAutoTotemProfile();
    }

    /** Installs the hook synchronously. Scans the game library: never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "auto totem: unsupported version " + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            Log.w(TAG, "auto totem: failed to load inbuiltmods library");
            return false;
        }
        return nativeInit();
    }

    /**
     * Enables or disables the offhand swap without blocking the caller. Once the hook exists
     * (it stays installed for the whole process) switching is instant; the first enable installs
     * it on a worker thread and retries a few times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "setEnabled: unsupported version " + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(AutoTotemMod::apply);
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
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "auto totem hook did not install after "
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

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
}

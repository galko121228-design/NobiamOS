package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * DeathPoint: remembers where the local player last died and publishes the
 * death position together with the live player position and head yaw, so the
 * overlay can draw a death marker with the distance in blocks and a direction
 * arrow.
 *
 * The native side hooks {@code LocalPlayer::tick} (samples position and head
 * yaw) and {@code LocalPlayer::handleActorEvent} (records the death point on
 * ActorEvent ID 3), verified on Minecraft 1.21.80 only. {@link #init()}
 * refuses to install anything on any other build.
 */
public final class DeathPointMod {
    private static final String TAG = "LeviDeathPoint";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Number of floats filled by {@link #nativeFillState(float[])}. */
    public static final int STATE_SIZE = 9;

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private DeathPointMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasDeathPointProfile();
    }

    /** Installs the hooks synchronously. Scans the game library: never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "DeathPoint is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /**
     * Enables or disables DeathPoint without blocking the caller. Once the
     * hooks exist (they stay installed for the whole process) switching is
     * instant; the first enable installs them on a worker thread and retries a
     * few times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "DeathPoint is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(DeathPointMod::apply);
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
                        // The player may have switched it off while the hooks were installing.
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "DeathPoint hooks did not install after "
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
     * Fills {@code out[0..8]} with the current snapshot and returns 1 when the
     * module is on and the local player sample is fresh, 0 otherwise:
     * player xyz, head yaw (degrees), death xyz, hasDeath flag, death sequence.
     */
    public static native int nativeFillState(float[] out);

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
}

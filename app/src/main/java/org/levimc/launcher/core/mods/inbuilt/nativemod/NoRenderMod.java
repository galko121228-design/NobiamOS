package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * NoRender: removes the visual fog and the screen effects of Blindness,
 * Darkness and Nausea.
 *
 * The native side hooks the fog render pass (early return while enabled) and
 * the effect queries Mob::hasEffect / Mob::getEffect (ids 9/15/30 answer
 * "no effect" while enabled). On 1.21.80: fog RVA 0x7459ea4, hasEffect
 * 0xaf65ca4 / getEffect 0xaf65d1c. On 1.26.60: fog SetupFogPlayer 0xb7bf714
 * (LevelRendererPlayer vtable slot 20), hasEffect 0xfd98d48 / getEffect
 * 0xfdad7e8 (int id), plus the render passes particles 0xb05e91c, clouds
 * 0xb7f6414, fire 0xab4e9f4, weather 0xb767fb0 and overlay 0xb7fef24.
 * When the module is switched off every detour forwards to the original
 * function unchanged. The hooks and entry prefixes were verified against
 * Minecraft 1.21.80 and 1.26.60 only, so {@link #init()} refuses to install
 * anything on any other build.
 */
public final class NoRenderMod {
    private static final String TAG = "NoRenderMod";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private NoRenderMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasNoRenderProfile();
    }

    /** Installs the hooks synchronously. Never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "NoRender is only verified for Minecraft 1.21.80 / 1.26.60, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /**
     * Enables or disables NoRender without blocking the caller. Once the hooks
     * exist (they stay installed for the whole process) switching is instant;
     * the first enable installs them on a worker thread and retries a few
     * times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "NoRender is only verified for Minecraft 1.21.80 / 1.26.60, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(NoRenderMod::apply);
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
                            Log.w(TAG, "NoRender hooks did not install after "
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

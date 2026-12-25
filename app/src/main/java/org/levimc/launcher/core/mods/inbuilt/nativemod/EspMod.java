package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * ESP: draws the nickname, the armor and a body box of every other player the
 * client knows about, on an overlay above the game surface.
 *
 * The native side hooks {@code HudNameTagRenderer::render} (the same slot the
 * nametag icon module uses; verified on Minecraft 1.21.80 only). The game
 * performs the projection itself, so the hook only copies the screen
 * rectangle, the formatted name and the actor pointer; the armor comes from
 * {@code ActorEquipmentComponent::getItem}. Only remote players
 * (RTTI "6Player") are published. {@link #init()} refuses to install anything
 * on any other build.
 */
public final class EspMod {
    private static final String TAG = "LeviEsp";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Maximum remote players published per frame. */
    public static final int MAX_ENTRIES = 24;
    /** NUL-terminated UTF-8 name buffers, stride per entry. */
    public static final int NAME_STRIDE = 48;

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private EspMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasEspProfile();
    }

    /** Installs the hook synchronously. Scans the game library: never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "ESP is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /**
     * Enables or disables ESP without blocking the caller. Once the hook
     * exists (it stays installed for the whole process) switching is instant;
     * the first enable installs it on a worker thread and retries a few times
     * if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "ESP is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(EspMod::apply);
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
                            Log.w(TAG, "ESP hook did not install after "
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
     * Fills the arrays with the current ESP entries (left, right, top, bottom
     * per entry in HUD pixels, four armor material codes per entry and
     * NUL-terminated UTF-8 names at {@link #NAME_STRIDE} stride). Returns the
     * entry count, 0 while the module is off or has no data.
     */
    public static native int nativeFillEsp(float[] rects, int[] armor, byte[] names);

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
}

package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

/**
 * Nametag icon: draws a client icon to the left of the local player's own name tag.
 *
 * The native side hooks {@code HudNameTagRenderer::render} and copies the name tag's HUD-pixel
 * rectangle once per frame when it is the local player's tag. The hook and the offsets it uses
 * were verified against Minecraft 1.21.80 only, so {@link #init()} refuses to install anything
 * on any other build. The icon is always on by default and is not listed in the mod menu.
 */
public final class NametagMod {
    private static final String TAG = "LeviNametag";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean wanted;
    private static boolean installQueued;
    private static int attempts;

    private NametagMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasNametagProfile();
    }

    /** Installs the hook synchronously. Scans the game library: never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "nametag icon is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /**
     * Turns the icon on. Once the hook exists (it stays installed for the whole process) enabling
     * is instant; the first enable installs it on a worker thread and retries a few times if the
     * game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "nametag icon is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(NametagMod::apply);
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
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "nametag hook did not install after "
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

    /**
     * Fills {@code out} (length >= 4) with the own name tag rectangle in HUD pixels:
     * [left, right, top, bottom].
     *
     * @return true while the snapshot is fresh (the tag is currently being rendered) and the
     *         module is enabled.
     */
    public static native boolean nativeFillRect(float[] out);
}

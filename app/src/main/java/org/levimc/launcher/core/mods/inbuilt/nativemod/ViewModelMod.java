package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;

/**
 * View Model: moves, tilts and scales the first-person hand and held item on
 * the local screen only. Nothing about the player, the world or the packets
 * sent to the server changes.
 *
 * The native side (viewmodel.cpp) hooks the first-person renderer
 * (ItemInHandRenderer::renderFirstPerson and its hand/item branches, verified
 * on Minecraft 1.21.80 only) and transforms the top matrix stack entry for the
 * duration of the vanilla call. All parameters are persisted as fixed-point
 * integers in {@link InbuiltModManager} and pushed into native atomics; the
 * render thread only reads them lock-free.
 */
public final class ViewModelMod {
    private static final String TAG = "LeviViewModel";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // Last parameters pushed from Java (percent for position/scale, degrees for rotation).
    private static volatile float posXPercent;
    private static volatile float posYPercent;
    private static volatile float posZPercent;
    private static volatile float rotPitchDeg;
    private static volatile float rotYawDeg;
    private static volatile float rotRollDeg;
    private static volatile float handScalePercent = InbuiltModManager.VIEW_MODEL_SCALE_DEFAULT;
    private static volatile float itemScalePercent = InbuiltModManager.VIEW_MODEL_SCALE_DEFAULT;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private ViewModelMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasViewModelProfile();
    }

    /** Installs the hooks synchronously. Never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "View Model is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        final boolean installed = nativeInit(true);
        if (installed) {
            pushParams();
        }
        return installed;
    }

    /**
     * Enables or disables the View Model transform without blocking the caller.
     * Once the hooks exist (they stay installed for the whole process)
     * switching is instant; the first enable installs them on a worker thread
     * and retries a few times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "View Model is only verified for Minecraft 1.21.80, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(ViewModelMod::apply);
        }
        return true;
    }

    /**
     * Pushes the persisted sliders into the native atomics. Safe to call from
     * the UI thread at any time; changing a slider updates the view instantly.
     */
    public static void syncParams(InbuiltModManager manager) {
        if (manager == null) return;
        posXPercent = (float) manager.getViewModelPosX();
        posYPercent = (float) manager.getViewModelPosY();
        posZPercent = (float) manager.getViewModelPosZ();
        rotPitchDeg = (float) manager.getViewModelRotPitch();
        rotYawDeg = (float) manager.getViewModelRotYaw();
        rotRollDeg = (float) manager.getViewModelRotRoll();
        handScalePercent = (float) manager.getViewModelHandScale();
        itemScalePercent = (float) manager.getViewModelItemScale();
        if (InbuiltModsNative.isLoaded()) {
            pushParams();
        }
    }

    private static void pushParams() {
        try {
            nativeSetParams(
                    posXPercent / 100.0f,
                    posYPercent / 100.0f,
                    posZPercent / 100.0f,
                    rotPitchDeg,
                    rotYawDeg,
                    rotRollDeg,
                    handScalePercent / 100.0f,
                    itemScalePercent / 100.0f);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "setParams unavailable: " + e.getMessage());
        }
    }

    private static void apply() {
        if (!wanted) {
            if (InbuiltModsNative.isLoaded()) {
                nativeSetEnabled(false);
            }
            return;
        }
        if (isInitialized()) {
            pushParams();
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
                        pushParams();
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "View Model hooks did not install after "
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

    public static native boolean nativeInit(boolean verifyV1_21_80Profile);
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
    public static native void nativeSetParams(
            float posX, float posY, float posZ,
            float rotPitch, float rotYaw, float rotRoll,
            float handScale, float itemScale);
    public static native void nativeResetParams();
}

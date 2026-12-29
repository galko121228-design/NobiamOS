package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;

/**
 * Chunk Borders: draws chunk border lines around the player on the local
 * screen only. Nothing about the world, the player or the packets sent to the
 * server changes.
 *
 * The native side (chunkborders.cpp) hooks the in-game screen world pass
 * helper (RVA 0x747c2f0, verified on Minecraft 1.21.80) or
 * LevelRendererPlayer::renderLevel (RVA 0xb7b2b50, verified on Minecraft
 * 1.26.60), appends line
 * geometry to the game's tessellator and flushes it through the vanilla
 * selection box material before the original helper runs. All parameters are
 * persisted in {@link InbuiltModManager} and pushed into native atomics; the
 * render thread only reads them lock-free.
 */
public final class ChunkBordersMod {
    private static final String TAG = "LeviChunkBorders";
    /** Later install attempts back off while the game library may still be loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** What the player asked for; the install below catches up with it. */
    private static volatile boolean wanted;
    // Last parameters pushed from Java (blocks / chunks / ARGB colors).
    private static volatile int radius = InbuiltModManager.CHUNK_BORDERS_RADIUS_DEFAULT;
    private static volatile int vertSpacing = InbuiltModManager.CHUNK_BORDERS_VERT_SPACING_DEFAULT;
    private static volatile int horizSpacing = InbuiltModManager.CHUNK_BORDERS_HORIZ_SPACING_DEFAULT;
    private static volatile int thickness = InbuiltModManager.CHUNK_BORDERS_THICKNESS_DEFAULT;
    private static volatile int colorMain = InbuiltModManager.CHUNK_BORDERS_COLOR_MAIN_DEFAULT;
    private static volatile int colorGrid = InbuiltModManager.CHUNK_BORDERS_COLOR_GRID_DEFAULT;
    private static volatile int colorAdj = InbuiltModManager.CHUNK_BORDERS_COLOR_ADJ_DEFAULT;
    // The two fields below are only touched on the main thread.
    private static boolean installQueued;
    private static int attempts;

    private ChunkBordersMod() {
    }

    public static boolean isSupportedVersion() {
        return MinecraftVersionCompatibility.hasChunkBordersProfile();
    }

    /** Installs the hook synchronously. Never call it on the UI thread. */
    public static boolean init() {
        if (!isSupportedVersion()) {
            Log.w(TAG, "Chunk Borders is only verified for Minecraft 1.21.80/1.26.60, current is "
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
     * Enables or disables Chunk Borders without blocking the caller. Once the
     * hook exists (it stays installed for the whole process) switching is
     * instant; the first enable installs it on a worker thread and retries a
     * few times if the game is not ready yet.
     *
     * @return false only when this Minecraft build is not supported.
     */
    public static boolean setEnabled(boolean enabled) {
        wanted = enabled;
        if (enabled && !isSupportedVersion()) {
            Log.w(TAG, "Chunk Borders is only verified for Minecraft 1.21.80/1.26.60, current is "
                    + MinecraftVersionCompatibility.getCurrentVersion());
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply();
        } else {
            MAIN.post(ChunkBordersMod::apply);
        }
        return true;
    }

    /**
     * Pushes the persisted settings into the native atomics. Safe to call from
     * the UI thread at any time; changing a slider updates the view instantly.
     */
    public static void syncParams(InbuiltModManager manager) {
        if (manager == null) return;
        radius = manager.getChunkBordersRadius();
        vertSpacing = manager.getChunkBordersVertSpacing();
        horizSpacing = manager.getChunkBordersHorizSpacing();
        thickness = manager.getChunkBordersThickness();
        colorMain = manager.getChunkBordersColorMain();
        colorGrid = manager.getChunkBordersColorGrid();
        colorAdj = manager.getChunkBordersColorAdj();
        if (InbuiltModsNative.isLoaded()) {
            pushParams();
        }
    }

    private static void pushParams() {
        try {
            nativeSetParams(radius, vertSpacing, horizSpacing, thickness,
                    colorMain, colorGrid, colorAdj);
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
                        // The player may have switched it off while the hook was installing.
                        pushParams();
                        nativeSetEnabled(wanted);
                    } else if (wanted && isSupportedVersion()) {
                        if (attempts < RETRY_DELAYS_MS.length) {
                            scheduleInstall(RETRY_DELAYS_MS[attempts++]);
                        } else {
                            Log.w(TAG, "Chunk Borders hook did not install after "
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
            int radius, int vertSpacing, int horizSpacing, int thickness,
            int colorMain, int colorGrid, int colorAdj);
    public static native void nativeResetParams();
}

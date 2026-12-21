package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import org.levimc.launcher.R;
import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.CameraPerspectiveMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NativeInitWorker;

/**
 * Quick Perspective button.
 *
 * On Minecraft 1.21.80 the button cycles the camera perspective through the native
 * {@code VanillaCameraAPI} getter hook (0 = first person, 1 = third person back, 2 = third
 * person front) instead of injecting synthetic F5 key events. Those key events carried
 * {@code SOURCE_KEYBOARD} and made Android treat the device as having a hardware keyboard
 * attached, which stopped the soft keyboard from opening in chat. Other builds keep the old
 * key-event fallback because the native profile is verified for 1.21.80 only.
 */
public class CameraPerspectiveOverlay extends BaseOverlayButton {
    private static final String TAG = "CameraPerspectiveOverlay";
    /** The first attempt starts at once; later ones back off while the game is still loading. */
    private static final long[] RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L};
    private static final int MAX_INIT_ATTEMPTS = RETRY_DELAYS_MS.length + 1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean initialized;
    private boolean initQueued;
    private int initAttempts;
    private boolean pendingCycle;
    private boolean unsupportedLogged;

    public CameraPerspectiveOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.CAMERA_PERSPECTIVE;
    }

    @Override
    protected int getIconResource() {
        return R.drawable.ic_camera;
    }

    @Override
    public void show(int startX, int startY) {
        if (usesNativePerspective()) {
            initializeNative();
        } else {
            logUnsupportedOnce();
        }
        super.show(startX, startY);
    }

    private static boolean usesNativePerspective() {
        return MinecraftVersionCompatibility.hasCameraPerspectiveProfile();
    }

    private void logUnsupportedOnce() {
        if (unsupportedLogged) return;
        unsupportedLogged = true;
        Log.w(TAG, "native camera perspective is not verified for Minecraft "
                + MinecraftVersionCompatibility.getCurrentVersion()
                + "; using the key-event fallback");
    }

    @Override
    protected void onButtonClick() {
        if (!usesNativePerspective()) {
            // Unverified builds keep the previous behaviour (synthetic F5).
            sendKey(KeyEvent.KEYCODE_F5);
            return;
        }
        if (initialized) {
            CameraPerspectiveMod.nativeCycle();
            return;
        }
        // The hook is still installing: remember the tap and apply it as soon as it is ready.
        pendingCycle = true;
        if (initAttempts >= MAX_INIT_ATTEMPTS) {
            initAttempts = 0;
        }
        initializeNative();
    }

    private void initializeNative() {
        if (initialized || initQueued) return;
        if (!usesNativePerspective()) {
            logUnsupportedOnce();
            return;
        }
        if (CameraPerspectiveMod.isInitialized()) {
            onNativeReady();
            return;
        }
        if (initAttempts >= MAX_INIT_ATTEMPTS) {
            Log.w(TAG, "perspective hook did not install after " + MAX_INIT_ATTEMPTS
                    + " attempts");
            return;
        }
        initQueued = true;
        final long delay = initAttempts == 0 ? 0L : RETRY_DELAYS_MS[initAttempts - 1];
        initAttempts++;
        final Runnable attempt = () -> NativeInitWorker.run(() -> {
            final boolean installed = CameraPerspectiveMod.init()
                    || CameraPerspectiveMod.isInitialized();
            handler.post(() -> {
                initQueued = false;
                if (installed) {
                    onNativeReady();
                } else if (usesNativePerspective()
                        && !activity.isFinishing() && !activity.isDestroyed()
                        && initAttempts < MAX_INIT_ATTEMPTS) {
                    initializeNative();
                }
            });
        });
        if (delay == 0L) {
            attempt.run();
        } else {
            handler.postDelayed(attempt, delay);
        }
    }

    private void onNativeReady() {
        if (initialized) {
            if (pendingCycle) {
                pendingCycle = false;
                CameraPerspectiveMod.nativeCycle();
            }
            return;
        }
        initialized = true;
        initAttempts = 0;
        Log.i(TAG, "native camera perspective initialized");
        if (pendingCycle) {
            pendingCycle = false;
            CameraPerspectiveMod.nativeCycle();
        }
    }

    @Override
    public void hide() {
        pendingCycle = false;
        if (initialized) {
            // Do not leave the player stuck in a forced perspective after the mod is switched off.
            CameraPerspectiveMod.nativeReset();
        }
        super.hide();
    }
}

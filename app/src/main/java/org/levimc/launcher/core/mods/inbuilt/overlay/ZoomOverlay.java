package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageButton;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ZoomMod;

public class ZoomOverlay extends BaseOverlayButton {
    private static final String TAG = "ZoomOverlay";
    private boolean isZooming = false;
    private boolean initialized = false;
    private boolean compatibilityWarningLogged = false;
    private boolean touchHeld = false;
    private boolean keyboardHeld = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    public ZoomOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.ZOOM;
    }

    @Override
    protected int getIconResource() {
        return isZooming ? R.drawable.ic_zoom_enabled : R.drawable.ic_zoom_disabled;
    }

    @Override
    public void show(int startX, int startY) {
        if (!initialized) {
            initializeNative();
        }
        super.show(startX, startY);
    }

    public void initializeForKeyboard() {
        if (!initialized) {
            initializeNative();
        }
    }

    private boolean initScheduled = false;
    private int initAttempts = 0;

    private void initializeNative() {
        if (initScheduled || initialized) return;
        if (!MinecraftVersionCompatibility.hasCurrentCameraApiVtableProfile()) {
            if (!compatibilityWarningLogged) {
                compatibilityWarningLogged = true;
                Log.w(TAG, "CameraAPI vtable profile is not available for Minecraft "
                        + MinecraftVersionCompatibility.getCurrentVersion()
                        + "; native zoom initialization was skipped to avoid an unsafe hook");
            }
            return;
        }
        initScheduled = true;
        handler.postDelayed(() -> {
            initScheduled = false;
            if (initialized) return;
            initAttempts++;
            if (ZoomMod.init()) {
                initialized = true;
                applyZoomLevel();
                Log.i(TAG, "Zoom native initialized successfully");
                updateHeldState();
            } else {
                Log.e(TAG, "Failed to initialize zoom native, attempt " + initAttempts);
                if (initAttempts < 8) {
                    initializeNative(); // игра могла ещё не догрузить libminecraftpe
                }
            }
        }, initAttempts == 0 ? 1000 : 3000);
    }

    private void applyZoomLevel() {
        int zoomPercent = Math.max(-20, Math.min(100,
                InbuiltModManager.getInstance(activity).getZoomLevel()));
        // CameraAPI FOV is a Q32.32 fixed-point radian value. Map 0..100%
        // to 1x..4x zoom; negative values provide a small zoom-out range.
        long normalFov = 5360000000L;
        double fovMultiplier = 1.0 - (zoomPercent * 0.0075);
        long zoomLevel = Math.round(normalFov * fovMultiplier);
        ZoomMod.nativeSetZoomLevel(zoomLevel);
        
        int transitionDuration = InbuiltModManager.getInstance(activity).getZoomTransitionDuration();
        ZoomMod.nativeSetTransitionDuration(transitionDuration);
    }

    @Override
    protected boolean isHoldButton() {
        return true;
    }

    @Override
    protected void onButtonPressStart() {
        touchHeld = true;
        updateHeldState();
    }

    @Override
    protected void onButtonPressEnd() {
        touchHeld = false;
        updateHeldState();
    }

    @Override
    protected void onButtonClick() {
        // зум работает только пока кнопка удерживается
    }

    public void onKeyDown() {
        keyboardHeld = true;
        updateHeldState();
    }

    public void onKeyUp() {
        keyboardHeld = false;
        updateHeldState();
    }

    private void updateHeldState() {
        boolean shouldBeZooming = touchHeld || keyboardHeld;
        if (!initialized) {
            if (shouldBeZooming) {
                Log.w(TAG, "Zoom is still initializing; keeping the press pending");
                initializeNative();
            }
            return;
        }
        if (shouldBeZooming == isZooming) return;

        isZooming = shouldBeZooming;
        if (isZooming) {
            applyZoomLevel();
            ZoomMod.nativeOnKeyDown();
        } else {
            ZoomMod.nativeOnKeyUp();
        }
        updateButtonState(isZooming);
    }

    private void updateButtonState(boolean active) {
        if (overlayView instanceof ImageButton) {
            ImageButton btn = (ImageButton) overlayView;
            float userOpacity = getButtonOpacity();
            btn.setAlpha(userOpacity);
            btn.setImageResource(active ? R.drawable.ic_zoom_enabled : R.drawable.ic_zoom_disabled);
        }
    }

    public void onScroll(float delta) {
        if (initialized && isZooming) {
            ZoomMod.nativeOnScroll(delta);
        }
    }

    @Override
    public void hide() {
        touchHeld = false;
        keyboardHeld = false;
        if (isZooming && initialized) {
            ZoomMod.nativeOnKeyUp();
            isZooming = false;
            updateButtonState(false);
        }
        super.hide();
    }

    public boolean isZooming() {
        return isZooming;
    }

    @Override
    public void applyConfigurationChanges() {
        super.applyConfigurationChanges();
        if (initialized) {
            applyZoomLevel();
        }
    }

    public boolean isInitialized() {
        return initialized;
    }
}

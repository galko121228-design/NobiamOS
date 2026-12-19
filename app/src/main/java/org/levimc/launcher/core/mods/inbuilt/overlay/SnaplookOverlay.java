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
import org.levimc.launcher.core.mods.inbuilt.nativemod.SnaplookMod;

public class SnaplookOverlay extends BaseOverlayButton {
    private static final String TAG = "SnaplookOverlay";
    private boolean isActive = false;
    private boolean initialized = false;
    private boolean compatibilityWarningLogged = false;
    private boolean touchHeld = false;
    private boolean keyboardHeld = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    public SnaplookOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.SNAPLOOK;
    }

    @Override
    protected int getIconResource() {
        return isActive ? R.drawable.ic_snaplook_enabled : R.drawable.ic_snaplook_disabled;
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
                Log.w(TAG, "VanillaCameraAPI vtable profile is not available for Minecraft "
                        + MinecraftVersionCompatibility.getCurrentVersion()
                        + "; native snaplook initialization was skipped to avoid an unsafe hook");
            }
            return;
        }
        initScheduled = true;
        handler.postDelayed(() -> {
            initScheduled = false;
            if (initialized) return;
            initAttempts++;
            if (SnaplookMod.init()) {
                initialized = true;
                SnaplookMod.nativeSetPerspective(
                        InbuiltModManager.getInstance(activity).getSnaplookPerspective());
                Log.i(TAG, "Snaplook native initialized successfully");
                updateHeldState();
            } else {
                Log.e(TAG, "Failed to initialize snaplook native, attempt " + initAttempts);
                if (initAttempts < 8) {
                    initializeNative();
                }
            }
        }, initAttempts == 0 ? 1000 : 3000);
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
        // быстрый взгляд работает только пока кнопка удерживается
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
        boolean shouldBeActive = touchHeld || keyboardHeld;
        if (!initialized) {
            if (shouldBeActive) {
                Log.w(TAG, "Snaplook is still initializing; keeping the press pending");
                initializeNative();
            }
            return;
        }

        if (shouldBeActive == isActive) return;
        isActive = shouldBeActive;
        if (isActive) {
            SnaplookMod.nativeOnKeyDown();
        } else {
            SnaplookMod.nativeOnKeyUp();
        }
        updateButtonState(isActive);
    }

    private void updateButtonState(boolean active) {
        if (overlayView instanceof ImageButton) {
            ImageButton btn = (ImageButton) overlayView;
            float userOpacity = getButtonOpacity();
            btn.setAlpha(userOpacity);
            btn.setImageResource(active ? R.drawable.ic_snaplook_enabled : R.drawable.ic_snaplook_disabled);
        }
    }

    @Override
    public void hide() {
        touchHeld = false;
        keyboardHeld = false;
        if (isActive && initialized) {
            SnaplookMod.nativeOnKeyUp();
            isActive = false;
            updateButtonState(false);
        }
        super.hide();
    }

    public boolean isActive() {
        return isActive;
    }

    public boolean isInitialized() {
        return initialized;
    }

    @Override
    public void applyConfigurationChanges() {
        super.applyConfigurationChanges();
        if (initialized) {
            SnaplookMod.nativeSetPerspective(
                    InbuiltModManager.getInstance(activity).getSnaplookPerspective());
        }
    }
}

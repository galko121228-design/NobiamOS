package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.widget.ImageButton;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod;

/**
 * Auto Clicker toggle button.
 *
 * One tap flips the mod's persistent on/off state (the same switch the mod menu
 * shows): on - the native attack clicks run with the configured min/max CPS
 * ramp, off - they stop immediately. The button itself stays visible in both
 * states and reflects them through its icon.
 */
public class AutoClickerOverlay extends BaseOverlayButton {
    private boolean lastRenderedActive = false;

    public AutoClickerOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.AUTO_CLICKER;
    }

    @Override
    protected int getIconResource() {
        return isModActive() ? R.drawable.ic_autoclicker_enabled
                : R.drawable.ic_autoclicker_disabled;
    }

    @Override
    protected void onButtonClick() {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        boolean newState = !manager.resolveInbuiltModEnabled(ModIds.AUTO_CLICKER, false);
        manager.setInbuiltModEnabled(ModIds.AUTO_CLICKER, newState);

        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            // Applies the runtime state without touching the button overlay
            // (the button must stay visible in both states).
            overlayManager.applyAutoClickerState(newState);
        } else {
            AutoClickerMod.syncRange(manager);
            AutoClickerMod.setEnabled(newState);
        }
        updateButtonState(newState);
    }

    private boolean isModActive() {
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        return overlayManager != null && overlayManager.isModActive(ModIds.AUTO_CLICKER);
    }

    private void updateButtonState(boolean active) {
        lastRenderedActive = active;
        if (overlayView != null) {
            ImageButton btn = overlayView.findViewById(R.id.mod_overlay_button);
            if (btn != null) {
                btn.setImageResource(active ? R.drawable.ic_autoclicker_enabled
                        : R.drawable.ic_autoclicker_disabled);
                btn.setAlpha(getButtonOpacity());
            }
        }
    }

    @Override
    public void tick() {
        // Follow state changes made from the mod menu (or a fresh process).
        boolean active = isModActive();
        if (active != lastRenderedActive) {
            updateButtonState(active);
        }
    }
}

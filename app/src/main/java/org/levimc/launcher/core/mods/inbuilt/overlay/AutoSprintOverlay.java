package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.widget.ImageButton;

import org.levimc.launcher.R;

import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

public class AutoSprintOverlay extends BaseOverlayButton {
    private boolean isActive = false;
    private int sprintKey;

    public AutoSprintOverlay(Activity activity, int sprintKey) {
        super(activity);
        this.sprintKey = sprintKey;
    }

    @Override
    protected String getModId() {
        return ModIds.AUTO_SPRINT;
    }

    @Override
    protected int getIconResource() {
        return isActive ? R.drawable.ic_sprint_enabled : R.drawable.ic_sprint_disabled;
    }

    @Override
    protected void onButtonClick() {
        if (isActive) {
            stopSprint();
        } else {
            isActive = true;
            sendKeyDown(sprintKey);
            updateButtonState(true);
        }
    }

    private void updateButtonState(boolean active) {
        if (overlayView != null) {
            ImageButton btn = overlayView.findViewById(R.id.mod_overlay_button);
            if (btn != null) {
                float userOpacity = getButtonOpacity();
                btn.setAlpha(userOpacity);
                btn.setImageResource(active ? R.drawable.ic_sprint_enabled : R.drawable.ic_sprint_disabled);
            }
        }
    }

    private void stopSprint() {
        if (!isActive) return;
        isActive = false;
        sendKeyUp(sprintKey);
        updateButtonState(false);
    }

    @Override
    public void hide() {
        stopSprint();
        super.hide();
    }

    @Override
    public void applyConfigurationChanges() {
        int nextKey = InbuiltModManager.getInstance(activity).getAutoSprintKeybind();
        if (nextKey != sprintKey) {
            stopSprint(); // Release the key actually pressed, not the replacement binding.
            sprintKey = nextKey;
        }
        super.applyConfigurationChanges();
    }

    @Override
    public void setVisibility(int visibility) {
        if (visibility != android.view.View.VISIBLE) stopSprint();
        super.setVisibility(visibility);
    }

    @Override
    public void setHudEditorMode(boolean enabled) {
        if (enabled) stopSprint();
        super.setHudEditorMode(enabled);
    }
}

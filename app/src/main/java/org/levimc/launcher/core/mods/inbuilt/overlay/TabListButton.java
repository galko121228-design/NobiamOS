package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

/**
 * The Tab button: a rounded square on the screen. Turning the module on only shows this button;
 * the player list opens while the button is held and closes as soon as it is released.
 *
 * Everything else (dragging in the HUD editor, size, opacity, lock, visibility rules) comes from
 * {@link BaseOverlayButton}, exactly like the other hold buttons such as Snaplook.
 */
public final class TabListButton extends BaseOverlayButton {
    private final TabListOverlay panel;

    public TabListButton(Activity activity) {
        super(activity);
        this.panel = new TabListOverlay(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.TAB_LIST;
    }

    @Override
    protected int getIconResource() {
        return R.drawable.ic_mod_tab_list;
    }

    @Override
    public void show(int startX, int startY) {
        panel.prepare();
        super.show(startX, startY);
    }

    @Override
    protected boolean isHoldButton() {
        return true;
    }

    @Override
    protected void onButtonPressStart() {
        panel.setOpen(true);
    }

    @Override
    protected void onButtonPressEnd() {
        panel.setOpen(false);
    }

    @Override
    protected void onButtonClick() {
        // Hold button: the list is open only while the finger is down.
    }

    @Override
    public void hide() {
        super.hide();
        panel.release();
    }
}

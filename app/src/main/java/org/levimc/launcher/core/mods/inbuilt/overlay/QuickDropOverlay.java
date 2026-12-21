package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.View;

import org.levimc.launcher.R;

import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

public class QuickDropOverlay extends BaseOverlayButton {
    public QuickDropOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.QUICK_DROP;
    }

    @Override
    protected int getIconResource() {
        return R.drawable.ic_quick_drop;
    }

    @Override
    protected void configureOverlayView(View view) {
        super.configureOverlayView(view);
        view.setVisibility(View.GONE); // Do not accept input before the first gameplay visibility check.
    }

    @Override
    protected boolean canTap() {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        return manager != null && manager.canQuickDrop();
    }

    @Override
    protected void onButtonClick() {
        // No second posted callback that could inject Q after a menu opens or the game pauses.
        dispatchKeyTap(KeyEvent.KEYCODE_Q);
    }
}
package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.widget.ImageButton;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod;
import org.levimc.launcher.util.PersonalizationManager;

/**
 * Auto Clicker floating toggle.
 *
 * The button exists while the module switch in the mod menu is on. A tap on
 * the button arms/disarms the native click scheduler (a runtime state, not
 * persisted: it always starts OFF, and it is force-disarmed when the module
 * is switched off or the game is paused). While armed the button is
 * highlighted with the launcher accent color; a drag moves the button (the
 * tap detector keeps drags from toggling) and a long press opens the regular
 * size/opacity/lock settings.
 */
public class AutoClickerOverlay extends BaseOverlayButton {
    private boolean lastRenderedArmed = false;

    public AutoClickerOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.AUTO_CLICKER;
    }

    @Override
    protected int getIconResource() {
        return lastRenderedArmed ? R.drawable.ic_autoclicker_enabled
                : R.drawable.ic_autoclicker_disabled;
    }

    /** A tap toggles the runtime armed state; the module switch stays untouched. */
    @Override
    protected void onButtonClick() {
        setArmedInternal(!AutoClickerMod.isArmed());
    }

    @Override
    protected boolean isHoldButton() {
        return false;
    }

    /** The toggle can be repositioned directly in gameplay by dragging it. */
    @Override
    protected boolean isFreeDragEnabled() {
        return true;
    }

    @Override
    public void tick() {
        // Follow state changes made outside this button (disarm on pause/module off).
        boolean armed = AutoClickerMod.isArmed();
        if (armed != lastRenderedArmed) {
            applyArmedState(armed);
        }
    }

    private void setArmedInternal(boolean armed) {
        AutoClickerMod.setArmed(armed);
        applyArmedState(armed);
    }

    private void applyArmedState(boolean armed) {
        lastRenderedArmed = armed;
        if (overlayView == null) return;
        ImageButton btn = overlayView.findViewById(R.id.mod_overlay_button);
        if (btn == null) return;
        btn.setImageResource(armed ? R.drawable.ic_autoclicker_enabled
                : R.drawable.ic_autoclicker_disabled);
        if (armed) {
            // ON: accent highlight (app accent fill + on-accent icon tint).
            PersonalizationManager pm = new PersonalizationManager(activity);
            int accent = pm.getAccentColor(activity);
            float density = activity.getResources().getDisplayMetrics().density;
            GradientDrawable armedBackground = new GradientDrawable();
            armedBackground.setShape(GradientDrawable.RECTANGLE);
            armedBackground.setCornerRadius(12f * density);
            armedBackground.setColor(accent);
            btn.setBackground(armedBackground);
            btn.setColorFilter(pm.getOnAccentColor(accent, activity), PorterDuff.Mode.SRC_IN);
        } else {
            btn.setBackgroundResource(R.drawable.bg_overlay_button);
            btn.clearColorFilter();
        }
        btn.setAlpha(getButtonOpacity());
    }
}

package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.model.MacroEntry;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

/** Floating text button carrying one user-defined macro. */
public class MacroOverlay extends BaseOverlayButton {
    private final MacroEntry macro;

    public MacroOverlay(Activity activity, MacroEntry macro) {
        super(activity);
        this.macro = macro;
    }

    static String positionKeyFor(String id) {
        if (id == null) id = "";
        StringBuilder key = new StringBuilder("macro_");
        for (int i = 0; i < id.length() && key.length() < 48; i++) {
            char c = id.charAt(i);
            key.append(Character.isLetterOrDigit(c) || c == '_' || c == '-' ? c : '_');
        }
        return key.toString();
    }

    @Override
    protected String getModId() {
        return ModIds.MACROS;
    }

    @Override
    protected String getPositionKey() {
        return positionKeyFor(macro.id);
    }

    @Override
    protected int getLayoutResource() {
        return R.layout.overlay_macro_button;
    }

    @Override
    protected int getIconResource() {
        return 0;
    }

    @Override
    protected float getWidthScale() {
        return 1.25f;
    }

    @Override
    protected void configureOverlayView(View view) {
        TextView label = view.findViewById(R.id.macro_overlay_label);
        if (label != null) {
            label.setText(macro.label);
            label.setContentDescription(macro.label + ": " + macro.action);
        }
        view.setContentDescription(macro.label);
    }

    @Override
    protected boolean canTap() {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        return manager != null && manager.canRunMacro();
    }

    @Override
    protected void onButtonClick() {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        if (manager != null) {
            manager.runMacro(macro);
        }
    }
}

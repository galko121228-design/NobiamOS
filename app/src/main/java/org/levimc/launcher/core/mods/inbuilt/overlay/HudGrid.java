package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;

import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;

final class HudGrid {
    static int snap(Activity activity, float value) {
        if (!InbuiltModManager.getInstance(activity).isHudSnapEnabled()) return Math.round(value);
        int grid = Math.max(1, Math.round(8f * activity.getResources().getDisplayMetrics().density));
        return Math.round(value / grid) * grid;
    }
}

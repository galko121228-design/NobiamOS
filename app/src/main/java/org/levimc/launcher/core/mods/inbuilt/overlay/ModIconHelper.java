package org.levimc.launcher.core.mods.inbuilt.overlay;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

public class ModIconHelper {
    public static int getModIcon(String modId) {
        return switch (modId) {
            case ModIds.QUICK_DROP -> R.drawable.ic_mod_quick_drop;
            case ModIds.CAMERA_PERSPECTIVE -> R.drawable.ic_mod_camera;
            case ModIds.TOGGLE_HUD -> R.drawable.ic_mod_hide_hud;
            case ModIds.AUTO_SPRINT -> R.drawable.ic_mod_sprint;
            case ModIds.ZOOM -> R.drawable.ic_mod_zoom;
            case ModIds.FPS_DISPLAY -> R.drawable.ic_mod_fps_display;
            case ModIds.CPS_DISPLAY -> R.drawable.ic_mod_cps_display;
            case ModIds.KEYSTROKES -> R.drawable.ic_mod_keystrokes;
            case ModIds.NET_STATS -> R.drawable.ic_mod_net_stats;
            case ModIds.ARMOR_DURABILITY -> R.drawable.ic_mod_armor_durability;
            case ModIds.POTION_HUD -> R.drawable.ic_mod_potion_hud;
            case ModIds.TAB_LIST -> R.drawable.ic_mod_tab_list;
            case ModIds.FULLBRIGHT -> R.drawable.ic_mod_fullbright;
            case ModIds.FPS_UNLOCK -> R.drawable.ic_mod_fps_unlock;
            case ModIds.SNAPLOOK -> R.drawable.ic_mod_snaplook;
            case ModIds.FREELOOK -> R.drawable.ic_mod_freelook;
            case ModIds.VIRTUAL_CURSOR -> R.drawable.ic_mod_virtual_cursor;
            case ModIds.MACROS -> R.drawable.ic_mod_macros;
            case ModIds.FRIENDS -> R.drawable.ic_mod_friends;
            case ModIds.VIEW_MODEL -> R.drawable.ic_mod_viewmodel;
            case ModIds.CHUNK_BORDERS -> R.drawable.ic_mod_chunkborders;
            default -> R.drawable.ic_settings;
        };
    }
}

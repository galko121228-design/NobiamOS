package org.levimc.launcher.core.mods.inbuilt;

import android.app.Activity;
import android.content.Context;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ChunkBordersMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ViewModelMod;
import org.levimc.launcher.core.mods.inbuilt.overlay.InbuiltOverlayManager;

import java.util.ArrayList;
import java.util.List;

public final class InbuiltModuleProvider {
    private static final String GROUP_ID = "inbuilt";
    private static final String MOD_ID = "inbuilt";

    private static final String CFG_OVERLAY_SIZE = "overlay_size";
    private static final String CFG_OVERLAY_OPACITY = "overlay_opacity";
    private static final String CFG_OVERLAY_LOCK = "overlay_lock";
    private static final String CFG_OVERLAY_SHOW_EVERYWHERE = "overlay_show_everywhere";
    private static final String CFG_AUTO_SPRINT_KEYBIND = "auto_sprint_keybind";
    private static final String CFG_CURSOR_SENSITIVITY = "cursor_sensitivity";
    private static final String CFG_ZOOM_LEVEL = "zoom_level";
    private static final String CFG_ZOOM_TRANSITION = "zoom_transition";
    private static final String CFG_ZOOM_KEYBIND = "zoom_keybind";
    private static final String CFG_FREELOOK_SENSITIVITY = "freelook_sensitivity";
    private static final String CFG_AUTO_CLICKER_MIN_CPS = "auto_clicker_min_cps";
    private static final String CFG_AUTO_CLICKER_MAX_CPS = "auto_clicker_max_cps";
    private static final String CFG_MACROS_EDIT = "macros_edit";
    private static final String CFG_FRIENDS_EDIT = "friends_edit";
    private static final String CFG_VIEW_MODEL_POS_X = "view_model_pos_x";
    private static final String CFG_VIEW_MODEL_POS_Y = "view_model_pos_y";
    private static final String CFG_VIEW_MODEL_POS_Z = "view_model_pos_z";
    private static final String CFG_VIEW_MODEL_ROT_PITCH = "view_model_rot_pitch";
    private static final String CFG_VIEW_MODEL_ROT_YAW = "view_model_rot_yaw";
    private static final String CFG_VIEW_MODEL_ROT_ROLL = "view_model_rot_roll";
    private static final String CFG_VIEW_MODEL_HAND_SCALE = "view_model_hand_scale";
    private static final String CFG_VIEW_MODEL_ITEM_SCALE = "view_model_item_scale";
    private static final String CFG_CHUNK_BORDERS_RADIUS = "chunk_borders_radius";
    private static final String CFG_CHUNK_BORDERS_VERT_SPACING = "chunk_borders_vert_spacing";
    private static final String CFG_CHUNK_BORDERS_HORIZ_SPACING = "chunk_borders_horiz_spacing";
    private static final String CFG_CHUNK_BORDERS_THICKNESS = "chunk_borders_thickness";
    private static final String CFG_CHUNK_BORDERS_COLOR_MAIN = "chunk_borders_color_main";
    private static final String CFG_CHUNK_BORDERS_COLOR_GRID = "chunk_borders_color_grid";
    private static final String CFG_CHUNK_BORDERS_COLOR_ADJ = "chunk_borders_color_adj";

    private InbuiltModuleProvider() {
    }

    public static List<UnifiedMod> load(Activity activity) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        String groupName = activity.getString(R.string.mod_menu_group_inbuilt);
        List<UnifiedMod> mods = new ArrayList<>();

        mods.add(create(activity, manager, overlayManager, ModIds.QUICK_DROP,
                R.string.inbuilt_mod_quick_drop, R.string.inbuilt_mod_quick_drop_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.CAMERA_PERSPECTIVE,
                R.string.inbuilt_mod_camera, R.string.inbuilt_mod_camera_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.TOGGLE_HUD,
                R.string.inbuilt_mod_hud, R.string.inbuilt_mod_hud_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.AUTO_SPRINT,
                R.string.inbuilt_mod_autosprint, R.string.inbuilt_mod_autosprint_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.ZOOM,
                R.string.inbuilt_mod_zoom, R.string.inbuilt_mod_zoom_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.FPS_DISPLAY,
                R.string.inbuilt_mod_fps_display, R.string.inbuilt_mod_fps_display_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.CPS_DISPLAY,
                R.string.inbuilt_mod_cps_display, R.string.inbuilt_mod_cps_display_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.KEYSTROKES,
                R.string.inbuilt_mod_keystrokes, R.string.inbuilt_mod_keystrokes_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.NET_STATS,
                R.string.inbuilt_mod_net_stats, R.string.inbuilt_mod_net_stats_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.ARMOR_DURABILITY,
                R.string.inbuilt_mod_armor_durability, R.string.inbuilt_mod_armor_durability_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.POTION_HUD,
                R.string.inbuilt_mod_potion_hud, R.string.inbuilt_mod_potion_hud_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.TAB_LIST,
                R.string.inbuilt_mod_tab_list, R.string.inbuilt_mod_tab_list_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.FULLBRIGHT,
                R.string.inbuilt_mod_fullbright, R.string.inbuilt_mod_fullbright_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.AUTO_TOTEM,
                R.string.inbuilt_mod_auto_totem, R.string.inbuilt_mod_auto_totem_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.AUTO_CLICKER,
                R.string.inbuilt_mod_autoclicker, R.string.inbuilt_mod_autoclicker_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.NO_RENDER,
                R.string.inbuilt_mod_norender, R.string.inbuilt_mod_norender_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.ESP,
                R.string.inbuilt_mod_esp, R.string.inbuilt_mod_esp_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.FRIENDS,
                R.string.inbuilt_mod_friends, R.string.inbuilt_mod_friends_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.DEATH_POINT,
                R.string.inbuilt_mod_death_point, R.string.inbuilt_mod_death_point_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.VIEW_MODEL,
                R.string.inbuilt_mod_view_model, R.string.inbuilt_mod_view_model_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.CHUNK_BORDERS,
                R.string.inbuilt_mod_chunk_borders, R.string.inbuilt_mod_chunk_borders_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.MACROS,
                R.string.inbuilt_mod_macros, R.string.inbuilt_mod_macros_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.FPS_UNLOCK,
                R.string.inbuilt_mod_fps_unlock, R.string.inbuilt_mod_fps_unlock_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.SNAPLOOK,
                R.string.inbuilt_mod_snaplook, R.string.inbuilt_mod_snaplook_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.FREELOOK,
                R.string.inbuilt_mod_freelook, R.string.inbuilt_mod_freelook_desc,
                groupName));
        mods.add(create(activity, manager, overlayManager, ModIds.VIRTUAL_CURSOR,
                R.string.inbuilt_mod_virtual_cursor, R.string.inbuilt_mod_virtual_cursor_desc,
                groupName));

        return mods;
    }

    private static UnifiedMod create(Activity activity, InbuiltModManager manager,
                                     InbuiltOverlayManager overlayManager, String id,
                                     int nameRes, int descRes, String groupName) {
        boolean active = overlayManager != null
                ? overlayManager.isModActive(id)
                : manager.resolveInbuiltModEnabled(id, false);
        return new UnifiedMod(
                id,
                activity.getString(nameRes),
                activity.getString(descRes),
                MOD_ID,
                UnifiedMod.Source.INBUILT,
                active,
                createConfigs(activity, manager, id),
                false,
                GROUP_ID,
                groupName,
                (mod, enabled) -> setEnabled(manager, mod, enabled),
                (mod, config, value) -> setConfig(manager, mod, config, value)
        );
    }

    private static List<UnifiedMod.ConfigEntry> createConfigs(Context context,
                                                              InbuiltModManager manager,
                                                              String modId) {
        List<UnifiedMod.ConfigEntry> configs = new ArrayList<>();
        if (!ModIds.FPS_UNLOCK.equals(modId) && !ModIds.FULLBRIGHT.equals(modId)
                && !ModIds.AUTO_TOTEM.equals(modId) && !ModIds.NO_RENDER.equals(modId)
                && !ModIds.ESP.equals(modId) && !ModIds.FRIENDS.equals(modId)
                && !ModIds.DEATH_POINT.equals(modId) && !ModIds.VIEW_MODEL.equals(modId)
                && !ModIds.CHUNK_BORDERS.equals(modId)) {
            configs.add(config(CFG_OVERLAY_SIZE,
                    context.getString(R.string.mod_config_overlay_button_size_dp),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "56", "20", "100",
                    String.valueOf(manager.getOverlayButtonSize(modId))));
            configs.add(config(CFG_OVERLAY_OPACITY,
                    context.getString(R.string.mod_config_overlay_opacity_percent),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "100", "10", "100",
                    String.valueOf(manager.getOverlayOpacity(modId))));
            configs.add(config(CFG_OVERLAY_LOCK,
                    context.getString(R.string.overlay_button_lock),
                    UnifiedMod.ConfigType.TOGGLE,
                    "false", "", "",
                    String.valueOf(manager.isOverlayLocked(modId))));
            if (!ModIds.QUICK_DROP.equals(modId) && !ModIds.MACROS.equals(modId)) {
                configs.add(config(CFG_OVERLAY_SHOW_EVERYWHERE,
                        context.getString(R.string.mod_config_overlay_show_everywhere),
                        UnifiedMod.ConfigType.TOGGLE,
                        "false", "", "",
                        String.valueOf(manager.isOverlayShowEverywhere(modId))));
            }
        }

        if (ModIds.MACROS.equals(modId)) {
            configs.add(config(CFG_MACROS_EDIT,
                    context.getString(R.string.mod_config_macros_edit),
                    UnifiedMod.ConfigType.BUTTON,
                    "", "", "", ""));
        } else if (ModIds.FRIENDS.equals(modId)) {
            configs.add(config(CFG_FRIENDS_EDIT,
                    context.getString(R.string.mod_config_friends_edit),
                    UnifiedMod.ConfigType.BUTTON,
                    "", "", "", ""));
        } else if (ModIds.AUTO_SPRINT.equals(modId)) {
            configs.add(config(CFG_AUTO_SPRINT_KEYBIND,
                    context.getString(R.string.mod_config_auto_sprint_keybind),
                    UnifiedMod.ConfigType.KEYBIND,
                    "", "", "",
                    String.valueOf(manager.getAutoSprintKeybind())));
        } else if (ModIds.VIRTUAL_CURSOR.equals(modId)) {
            configs.add(config(CFG_CURSOR_SENSITIVITY,
                    context.getString(R.string.mod_config_cursor_sensitivity_percent),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "120", "10", "200",
                    String.valueOf(manager.getCursorSensitivity())));
        } else if (ModIds.ZOOM.equals(modId)) {
            configs.add(config(CFG_ZOOM_LEVEL,
                    context.getString(R.string.mod_config_zoom_level_percent),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "10", "-20", "100",
                    String.valueOf(manager.getZoomLevel())));
            configs.add(config(CFG_ZOOM_TRANSITION,
                    context.getString(R.string.mod_config_zoom_transition),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "150", "0", "1000",
                    String.valueOf(manager.getZoomTransitionDuration())));
            configs.add(config(CFG_ZOOM_KEYBIND,
                    context.getString(R.string.mod_config_zoom_keybind),
                    UnifiedMod.ConfigType.KEYBIND,
                    "", "", "",
                    String.valueOf(manager.getZoomKeybind())));
        } else if (ModIds.FREELOOK.equals(modId)) {
            configs.add(config(CFG_FREELOOK_SENSITIVITY,
                    context.getString(R.string.mod_config_freelook_sensitivity_percent),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    "100", "10", "300",
                    String.valueOf(manager.getFreelookSensitivity())));
        } else if (ModIds.AUTO_CLICKER.equals(modId)) {
            configs.add(config(CFG_AUTO_CLICKER_MIN_CPS,
                    context.getString(R.string.mod_config_auto_clicker_min_cps),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.DEFAULT_AUTO_CLICKER_MIN_CPS),
                    String.valueOf(InbuiltModManager.AUTO_CLICKER_CPS_MIN),
                    String.valueOf(InbuiltModManager.AUTO_CLICKER_CPS_MAX),
                    String.valueOf(manager.getAutoClickerMinCps())));
            configs.add(config(CFG_AUTO_CLICKER_MAX_CPS,
                    context.getString(R.string.mod_config_auto_clicker_max_cps),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.DEFAULT_AUTO_CLICKER_MAX_CPS),
                    String.valueOf(InbuiltModManager.AUTO_CLICKER_CPS_MIN),
                    String.valueOf(InbuiltModManager.AUTO_CLICKER_CPS_MAX),
                    String.valueOf(manager.getAutoClickerMaxCps())));
        } else if (ModIds.VIEW_MODEL.equals(modId)) {
            configs.add(config(CFG_VIEW_MODEL_POS_X,
                    context.getString(R.string.mod_config_view_model_pos_x),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MAX),
                    String.valueOf(manager.getViewModelPosX())));
            configs.add(config(CFG_VIEW_MODEL_POS_Y,
                    context.getString(R.string.mod_config_view_model_pos_y),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MAX),
                    String.valueOf(manager.getViewModelPosY())));
            configs.add(config(CFG_VIEW_MODEL_POS_Z,
                    context.getString(R.string.mod_config_view_model_pos_z),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_POS_MAX),
                    String.valueOf(manager.getViewModelPosZ())));
            configs.add(config(CFG_VIEW_MODEL_ROT_PITCH,
                    context.getString(R.string.mod_config_view_model_rot_pitch),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MAX),
                    String.valueOf(manager.getViewModelRotPitch())));
            configs.add(config(CFG_VIEW_MODEL_ROT_YAW,
                    context.getString(R.string.mod_config_view_model_rot_yaw),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MAX),
                    String.valueOf(manager.getViewModelRotYaw())));
            configs.add(config(CFG_VIEW_MODEL_ROT_ROLL,
                    context.getString(R.string.mod_config_view_model_rot_roll),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_ROT_MAX),
                    String.valueOf(manager.getViewModelRotRoll())));
            configs.add(config(CFG_VIEW_MODEL_HAND_SCALE,
                    context.getString(R.string.mod_config_view_model_hand_scale),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_MAX),
                    String.valueOf(manager.getViewModelHandScale())));
            configs.add(config(CFG_VIEW_MODEL_ITEM_SCALE,
                    context.getString(R.string.mod_config_view_model_item_scale),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_DEFAULT),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_MIN),
                    String.valueOf(InbuiltModManager.VIEW_MODEL_SCALE_MAX),
                    String.valueOf(manager.getViewModelItemScale())));
        } else if (ModIds.CHUNK_BORDERS.equals(modId)) {
            configs.add(config(CFG_CHUNK_BORDERS_RADIUS,
                    context.getString(R.string.mod_config_chunk_borders_radius),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_RADIUS_DEFAULT),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_RADIUS_MIN),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_RADIUS_MAX),
                    String.valueOf(manager.getChunkBordersRadius())));
            configs.add(config(CFG_CHUNK_BORDERS_VERT_SPACING,
                    context.getString(R.string.mod_config_chunk_borders_vert_spacing),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_VERT_SPACING_DEFAULT),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_VERT_SPACING_MIN),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_VERT_SPACING_MAX),
                    String.valueOf(manager.getChunkBordersVertSpacing())));
            configs.add(config(CFG_CHUNK_BORDERS_HORIZ_SPACING,
                    context.getString(R.string.mod_config_chunk_borders_horiz_spacing),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_HORIZ_SPACING_DEFAULT),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_HORIZ_SPACING_MIN),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_HORIZ_SPACING_MAX),
                    String.valueOf(manager.getChunkBordersHorizSpacing())));
            configs.add(config(CFG_CHUNK_BORDERS_THICKNESS,
                    context.getString(R.string.mod_config_chunk_borders_thickness),
                    UnifiedMod.ConfigType.SLIDER_INT,
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_THICKNESS_DEFAULT),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_THICKNESS_MIN),
                    String.valueOf(InbuiltModManager.CHUNK_BORDERS_THICKNESS_MAX),
                    String.valueOf(manager.getChunkBordersThickness())));
            configs.add(config(CFG_CHUNK_BORDERS_COLOR_MAIN,
                    context.getString(R.string.mod_config_chunk_borders_color_main),
                    UnifiedMod.ConfigType.COLOR,
                    InbuiltModManager.formatArgbColor(InbuiltModManager.CHUNK_BORDERS_COLOR_MAIN_DEFAULT),
                    "", "",
                    InbuiltModManager.formatArgbColor(manager.getChunkBordersColorMain())));
            configs.add(config(CFG_CHUNK_BORDERS_COLOR_GRID,
                    context.getString(R.string.mod_config_chunk_borders_color_grid),
                    UnifiedMod.ConfigType.COLOR,
                    InbuiltModManager.formatArgbColor(InbuiltModManager.CHUNK_BORDERS_COLOR_GRID_DEFAULT),
                    "", "",
                    InbuiltModManager.formatArgbColor(manager.getChunkBordersColorGrid())));
            configs.add(config(CFG_CHUNK_BORDERS_COLOR_ADJ,
                    context.getString(R.string.mod_config_chunk_borders_color_adj),
                    UnifiedMod.ConfigType.COLOR,
                    InbuiltModManager.formatArgbColor(InbuiltModManager.CHUNK_BORDERS_COLOR_ADJ_DEFAULT),
                    "", "",
                    InbuiltModManager.formatArgbColor(manager.getChunkBordersColorAdj())));
        }
        return configs;
    }

    private static UnifiedMod.ConfigEntry config(String key, String displayName,
                                                 UnifiedMod.ConfigType type,
                                                 String defaultValue, String minValue,
                                                 String maxValue, String currentValue) {
        return new UnifiedMod.ConfigEntry(
                key, displayName, type, defaultValue, minValue, maxValue,
                currentValue, ""
        );
    }

    private static void setEnabled(InbuiltModManager manager, UnifiedMod mod, boolean enabled) {
        if (ModIds.FPS_UNLOCK.equals(mod.getId())) {
            manager.setFpsUnlockFromMenu(enabled);
        } else if (ModIds.QUICK_DROP.equals(mod.getId())) {
            manager.setQuickDropFromMenu(enabled);
        } else {
            manager.setInbuiltModEnabled(mod.getId(), enabled);
        }
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.handleModToggle(mod.getId(), enabled);
        }
    }

    private static void setConfig(InbuiltModManager manager, UnifiedMod mod, UnifiedMod.ConfigEntry config,
                                  String value) {
        switch (config.key) {
            case CFG_OVERLAY_SIZE:
                manager.setOverlayButtonSize(mod.getId(), parseInt(value, manager.getOverlayButtonSize(mod.getId())));
                break;
            case CFG_OVERLAY_OPACITY:
                manager.setOverlayOpacity(mod.getId(), parseInt(value, manager.getOverlayOpacity(mod.getId())));
                break;
            case CFG_OVERLAY_LOCK:
                manager.setOverlayLocked(mod.getId(), parseBoolean(value));
                break;
            case CFG_OVERLAY_SHOW_EVERYWHERE:
                manager.setOverlayShowEverywhere(mod.getId(), parseBoolean(value));
                break;
            case CFG_AUTO_SPRINT_KEYBIND:
                manager.setAutoSprintKeybind(parseInt(value, manager.getAutoSprintKeybind()));
                break;
            case CFG_CURSOR_SENSITIVITY:
                manager.setCursorSensitivity(parseInt(value, manager.getCursorSensitivity()));
                break;
            case CFG_ZOOM_LEVEL:
                manager.setZoomLevel(parseInt(value, manager.getZoomLevel()));
                break;
            case CFG_ZOOM_TRANSITION:
                manager.setZoomTransitionDuration(parseInt(value, manager.getZoomTransitionDuration()));
                break;
            case CFG_ZOOM_KEYBIND:
                manager.setZoomKeybind(parseInt(value, manager.getZoomKeybind()));
                break;
            case CFG_FREELOOK_SENSITIVITY:
                manager.setFreelookSensitivity(parseInt(value, manager.getFreelookSensitivity()));
                break;
            case CFG_AUTO_CLICKER_MIN_CPS:
                manager.setAutoClickerMinCps(parseInt(value, manager.getAutoClickerMinCps()));
                AutoClickerMod.syncRange(manager);
                break;
            case CFG_AUTO_CLICKER_MAX_CPS:
                manager.setAutoClickerMaxCps(parseInt(value, manager.getAutoClickerMaxCps()));
                AutoClickerMod.syncRange(manager);
                break;
            case CFG_VIEW_MODEL_POS_X:
                manager.setViewModelPosX(parseInt(value, manager.getViewModelPosX()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_POS_Y:
                manager.setViewModelPosY(parseInt(value, manager.getViewModelPosY()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_POS_Z:
                manager.setViewModelPosZ(parseInt(value, manager.getViewModelPosZ()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_ROT_PITCH:
                manager.setViewModelRotPitch(parseInt(value, manager.getViewModelRotPitch()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_ROT_YAW:
                manager.setViewModelRotYaw(parseInt(value, manager.getViewModelRotYaw()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_ROT_ROLL:
                manager.setViewModelRotRoll(parseInt(value, manager.getViewModelRotRoll()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_HAND_SCALE:
                manager.setViewModelHandScale(parseInt(value, manager.getViewModelHandScale()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_VIEW_MODEL_ITEM_SCALE:
                manager.setViewModelItemScale(parseInt(value, manager.getViewModelItemScale()));
                ViewModelMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_RADIUS:
                manager.setChunkBordersRadius(parseInt(value, manager.getChunkBordersRadius()));
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_VERT_SPACING:
                manager.setChunkBordersVertSpacing(parseInt(value, manager.getChunkBordersVertSpacing()));
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_HORIZ_SPACING:
                manager.setChunkBordersHorizSpacing(parseInt(value, manager.getChunkBordersHorizSpacing()));
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_THICKNESS:
                manager.setChunkBordersThickness(parseInt(value, manager.getChunkBordersThickness()));
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_COLOR_MAIN:
                manager.setChunkBordersColorMain(value);
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_COLOR_GRID:
                manager.setChunkBordersColorGrid(value);
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_CHUNK_BORDERS_COLOR_ADJ:
                manager.setChunkBordersColorAdj(value);
                ChunkBordersMod.syncParams(manager);
                break;
            case CFG_MACROS_EDIT: {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.showMacrosEditor();
                break;
            }
            case CFG_FRIENDS_EDIT: {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.showFriendsEditor();
                break;
            }
            default:
                break;
        }
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static boolean parseBoolean(String value) {
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }
}

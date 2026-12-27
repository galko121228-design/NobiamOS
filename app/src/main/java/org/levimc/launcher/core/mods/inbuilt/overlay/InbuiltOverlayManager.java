package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import org.levimc.launcher.core.mods.inbuilt.ExternalModBridge;
import org.levimc.launcher.core.minecraft.MinecraftActivity;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.MacroEntry;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoTotemMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.DeathPointMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.EspMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.FriendsMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.FullbrightMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ChunkBordersMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NoRenderMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ViewModelMod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class InbuiltOverlayManager {
    public interface HudEditorSelectionListener {
        void onHudEditorSelectionChanged(int currentSizeDp);
    }

    private static volatile InbuiltOverlayManager instance;
    private final Activity activity;
    private final Handler hudHandler = new Handler(Looper.getMainLooper());
    private boolean resumed;
    private boolean overlaysEnabled;
    private final Runnable hudTick = new Runnable() {
        @Override public void run() {
            if (!resumed || !overlaysEnabled) return;
            updateHud();
            hudHandler.postDelayed(this, 100L);
        }
    };
    private final List<BaseOverlayButton> overlays = new ArrayList<>();
    private final Map<String, Boolean> modActiveStates = new HashMap<>();
    private final Map<String, BaseOverlayButton> modOverlayMap = new HashMap<>();
    private final List<MacroOverlay> macroOverlays = new ArrayList<>();
    private final Map<String, ExternalButtonOverlay> externalButtonOverlayMap = new HashMap<>();
    private final Map<String, Integer> modPositionMap = new HashMap<>();
    private boolean macroDeliveryInProgress = false;
    private String macroPendingText;
    private long macroStartedAt;
    private final Runnable macroKeyboardPoller = this::pollMacroKeyboard;
    private final Runnable macroSubmitter = this::submitMacroText;
    private ZoomOverlay zoomOverlay;
    private SnaplookOverlay snaplookOverlay;
    private FreelookOverlay freelookOverlay;
    private HudPanelOverlay hudPanelOverlay;
    private KeystrokesOverlay keystrokesOverlay;
    private ArmorHudOverlay armorOverlay;
    private PotionHudOverlay potionOverlay;
    private ModMenuButton modMenuButton;
    private HudOverlay hudOverlay;
    private BaseOverlayButton selectedHudEditorOverlay;
    private String selectedDisplayModId;
    private HudEditorSelectionListener hudEditorSelectionListener;
    private boolean hudEditorMode = false;
    private HudSelectionFrame selectionFrame;
    private java.util.Map<String, Object> layoutSnapshot;
    private volatile boolean launcherControlsHidden = false;
    private boolean hudToggleKeyDown = false;
    private int baseY = 150;
    private static final int SPACING = 70;
    private static final int START_X = 50;
    /** Armor panel geometry, mirrored from ArmorHudOverlay (52 x 62 dp at 1x). */
    private static final float ARMOR_PANEL_HEIGHT_DP = 62f;
    private static final float ARMOR_PANEL_GAP_DP = 18f;
    private static final float ARMOR_PANEL_HALF_WIDTH_DP = 26f;
    /** Potion panel geometry, mirrored from PotionHudOverlay (126 dp wide at 1x). */
    private static final float POTION_PANEL_WIDTH_DP = 126f;
    private static final float POTION_PANEL_RIGHT_GAP_DP = 16f;
    private static final float POTION_PANEL_TOP_DP = 72f;
    /** Tab button first-run position: top-left, below the FPS / ping panel, clear of the crosshair. */
    private static final float TAB_LIST_BUTTON_LEFT_GAP_DP = 16f;
    private static final float TAB_LIST_BUTTON_TOP_DP = 72f;

    public InbuiltOverlayManager(Activity activity) {
        this.activity = activity;
        instance = this;
    }

    public static InbuiltOverlayManager getInstance() {
        return instance;
    }

    public void showEnabledOverlays() {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        if (!manager.isModMenuEnabled() || overlaysEnabled) return;
        overlaysEnabled = true;

        if (hudOverlay == null) {
            hudOverlay = new HudOverlay(activity);
        }
        hudOverlay.show();

        int nextY = baseY;

        modActiveStates.put(ModIds.QUICK_DROP, false);
        modActiveStates.put(ModIds.CAMERA_PERSPECTIVE, false);
        modActiveStates.put(ModIds.TOGGLE_HUD, false);
        modActiveStates.put(ModIds.AUTO_SPRINT, false);
        modActiveStates.put(ModIds.ZOOM, false);
        modActiveStates.put(ModIds.FPS_DISPLAY, false);
        modActiveStates.put(ModIds.CPS_DISPLAY, false);
        modActiveStates.put(ModIds.KEYSTROKES, false);
        modActiveStates.put(ModIds.NET_STATS, false);
        modActiveStates.put(ModIds.ARMOR_DURABILITY, false);
        modActiveStates.put(ModIds.POTION_HUD, false);
        modActiveStates.put(ModIds.TAB_LIST, false);
        modActiveStates.put(ModIds.FULLBRIGHT, false);
        modActiveStates.put(ModIds.AUTO_TOTEM, false);
        modActiveStates.put(ModIds.AUTO_CLICKER, false);
        modActiveStates.put(ModIds.NO_RENDER, false);
        modActiveStates.put(ModIds.ESP, false);
        modActiveStates.put(ModIds.FRIENDS, false);
        modActiveStates.put(ModIds.DEATH_POINT, false);
        modActiveStates.put(ModIds.VIEW_MODEL, false);
        modActiveStates.put(ModIds.CHUNK_BORDERS, false);
        modActiveStates.put(ModIds.MACROS, false);
        modActiveStates.put(ModIds.SNAPLOOK, false);
        modActiveStates.put(ModIds.FREELOOK, false);
        modActiveStates.put(ModIds.VIRTUAL_CURSOR, false);

        modPositionMap.put(ModIds.QUICK_DROP, nextY + SPACING);
        modPositionMap.put(ModIds.CAMERA_PERSPECTIVE, nextY + SPACING * 2);
        modPositionMap.put(ModIds.TOGGLE_HUD, nextY + SPACING * 3);
        modPositionMap.put(ModIds.AUTO_SPRINT, nextY + SPACING * 4);
        modPositionMap.put(ModIds.ZOOM, nextY + SPACING * 5);
        modPositionMap.put(ModIds.FPS_DISPLAY, nextY + SPACING * 6);
        modPositionMap.put(ModIds.CPS_DISPLAY, nextY + SPACING * 7);
        modPositionMap.put(ModIds.KEYSTROKES, nextY + SPACING * 8);
        modPositionMap.put(ModIds.ARMOR_DURABILITY, nextY + SPACING * 8);
        modPositionMap.put(ModIds.POTION_HUD, nextY + SPACING * 8);
        modPositionMap.put(ModIds.TAB_LIST, nextY + SPACING * 8);
        modPositionMap.put(ModIds.SNAPLOOK, nextY + SPACING * 8);
        modPositionMap.put(ModIds.VIRTUAL_CURSOR, nextY + SPACING * 9);
        modPositionMap.put(ModIds.FREELOOK, nextY + SPACING * 10);
        modPositionMap.put(ModIds.AUTO_CLICKER, nextY + SPACING * 11);
        modPositionMap.put(ModIds.MACROS, nextY + SPACING * 12);

        if (zoomOverlay == null) {
            zoomOverlay = new ZoomOverlay(activity);
            zoomOverlay.initializeForKeyboard();
        }

        if (snaplookOverlay == null) {
            snaplookOverlay = new SnaplookOverlay(activity);
            snaplookOverlay.initializeForKeyboard();
        }

        if (freelookOverlay == null) {
            freelookOverlay = new FreelookOverlay(activity);
            freelookOverlay.initializeForKeyboard();
        }

        restorePersistedInbuiltModState(manager, ModIds.QUICK_DROP);
        restorePersistedInbuiltModState(manager, ModIds.CAMERA_PERSPECTIVE);
        restorePersistedInbuiltModState(manager, ModIds.TOGGLE_HUD);
        restorePersistedInbuiltModState(manager, ModIds.AUTO_SPRINT);
        restorePersistedInbuiltModState(manager, ModIds.ZOOM);
        restorePersistedInbuiltModState(manager, ModIds.FPS_DISPLAY);
        restorePersistedInbuiltModState(manager, ModIds.CPS_DISPLAY);
        restorePersistedInbuiltModState(manager, ModIds.KEYSTROKES);
        restorePersistedInbuiltModState(manager, ModIds.NET_STATS);
        restorePersistedInbuiltModState(manager, ModIds.ARMOR_DURABILITY);
        restorePersistedInbuiltModState(manager, ModIds.POTION_HUD);
        restorePersistedInbuiltModState(manager, ModIds.TAB_LIST);
        restorePersistedInbuiltModState(manager, ModIds.FULLBRIGHT);
        restorePersistedInbuiltModState(manager, ModIds.AUTO_TOTEM);
        restorePersistedInbuiltModState(manager, ModIds.AUTO_CLICKER);
        restorePersistedInbuiltModState(manager, ModIds.NO_RENDER);
        restorePersistedInbuiltModState(manager, ModIds.ESP);
        restorePersistedInbuiltModState(manager, ModIds.FRIENDS);
        restorePersistedInbuiltModState(manager, ModIds.DEATH_POINT);
        restorePersistedInbuiltModState(manager, ModIds.VIEW_MODEL);
        restorePersistedInbuiltModState(manager, ModIds.CHUNK_BORDERS);
        restorePersistedInbuiltModState(manager, ModIds.MACROS);
        restorePersistedInbuiltModState(manager, ModIds.SNAPLOOK);
        restorePersistedInbuiltModState(manager, ModIds.FREELOOK);
        restorePersistedInbuiltModState(manager, ModIds.VIRTUAL_CURSOR);

        modMenuButton = new ModMenuButton(activity);
        modMenuButton.show(START_X, nextY);
        refreshExternalButtons();
    }

    private void restorePersistedInbuiltModState(InbuiltModManager manager, String modId) {
        if (manager.resolveInbuiltModEnabled(modId, false)) {
            handleModToggle(modId, true);
        }
    }

    public void handleModToggle(String modId, boolean enabled) {
        if (ModIds.FPS_UNLOCK.equals(modId)) {
            if (activity instanceof MinecraftActivity game) game.applyFpsUnlockPreference();
            return;
        }
        if (ModIds.FULLBRIGHT.equals(modId)) {
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyFullbrightPreference();
            } else {
                FullbrightMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.AUTO_TOTEM.equals(modId)) {
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyAutoTotemPreference();
            } else {
                AutoTotemMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.NO_RENDER.equals(modId)) {
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyNoRenderPreference();
            } else {
                NoRenderMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.ESP.equals(modId)) {
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyEspPreference();
            } else {
                EspMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.FRIENDS.equals(modId)) {
            // Own hook module (FriendsMod + FriendsOverlay): highlights only the
            // listed nicknames and does not depend on ESP.
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyFriendsPreference();
            } else {
                FriendsMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.DEATH_POINT.equals(modId)) {
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyDeathPointPreference();
            } else {
                DeathPointMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.VIEW_MODEL.equals(modId)) {
            // First-person hand / item transform (ViewModelMod -> viewmodel.cpp):
            // local render only, no overlay window.
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyViewModelPreference();
            } else {
                ViewModelMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.CHUNK_BORDERS.equals(modId)) {
            // World-space chunk border lines (ChunkBordersMod -> chunkborders.cpp):
            // local render only, no overlay window.
            modActiveStates.put(modId, enabled);
            if (activity instanceof MinecraftActivity game) {
                game.applyChunkBordersPreference();
            } else {
                ChunkBordersMod.setEnabled(enabled);
            }
            return;
        }
        if (ModIds.AUTO_CLICKER.equals(modId)) {
            // The menu switch only controls whether the floating toggle button
            // exists; the click engine itself is armed by a tap on that button.
            // Disabling the module always force-disarms it (fail closed).
            if (activity instanceof MinecraftActivity game) {
                game.applyAutoClickerPreference();
            } else {
                AutoClickerMod.syncRange(InbuiltModManager.getInstance(activity));
                AutoClickerMod.setArmed(false);
                AutoClickerMod.setGate(false);
            }
        }
        boolean wasEnabled = modActiveStates.getOrDefault(modId, false);
        modActiveStates.put(modId, enabled);
        
        if (enabled && !wasEnabled) {
            showModOverlay(modId);
        } else if (!enabled && wasEnabled) {
            hideModOverlay(modId);
        }
    }

    private void showModOverlay(String modId) {
        if (modOverlayMap.containsKey(modId)) {
            return;
        }
        if (ModIds.MACROS.equals(modId)) {
            showMacroOverlays();
            return;
        }

        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int centerX = metrics.widthPixels / 2 - (int)(26 * metrics.density);
        int centerY = metrics.heightPixels / 2 - (int)(26 * metrics.density);
        if (ModIds.QUICK_DROP.equals(modId)) {
            // Avoid putting a destructive control over the crosshair on first enable.
            centerX = metrics.widthPixels - Math.round(84 * metrics.density);
            centerY = Math.round(72 * metrics.density);
        }
        if (ModIds.KEYSTROKES.equals(modId)) {
            float keystrokesScale = Math.max(0.45f, Math.min(1.8f,
                    manager.getOverlayButtonSize(ModIds.KEYSTROKES) / 56f));
            centerX = metrics.widthPixels / 2 - Math.round(108f * keystrokesScale * metrics.density);
            centerY = metrics.heightPixels / 2 - Math.round(120f * keystrokesScale * metrics.density);
        }
        if (ModIds.ARMOR_DURABILITY.equals(modId)) {
            int[] armorDefault = armorDefaultPosition(metrics);
            centerX = armorDefault[0];
            centerY = armorDefault[1];
        }
        if (ModIds.POTION_HUD.equals(modId)) {
            int[] potionDefault = potionDefaultPosition(metrics);
            centerX = potionDefault[0];
            centerY = potionDefault[1];
        }
        if (ModIds.TAB_LIST.equals(modId)) {
            int[] tabListDefault = tabListDefaultPosition(metrics);
            centerX = tabListDefault[0];
            centerY = tabListDefault[1];
        }

        int savedX = manager.getOverlayPositionX(modId, centerX);
        int savedY = manager.getOverlayPositionY(modId, centerY);

        switch (modId) {
            case ModIds.QUICK_DROP:
                QuickDropOverlay quickDrop = new QuickDropOverlay(activity);
                quickDrop.show(savedX, savedY);
                overlays.add(quickDrop);
                modOverlayMap.put(modId, quickDrop);
                break;
            case ModIds.CAMERA_PERSPECTIVE:
                CameraPerspectiveOverlay camera = new CameraPerspectiveOverlay(activity);
                camera.show(savedX, savedY);
                overlays.add(camera);
                modOverlayMap.put(modId, camera);
                break;
            case ModIds.TOGGLE_HUD:
                ToggleHudOverlay hud = new ToggleHudOverlay(activity);
                hud.show(savedX, savedY);
                overlays.add(hud);
                modOverlayMap.put(modId, hud);
                break;
            case ModIds.AUTO_SPRINT:
                AutoSprintOverlay sprint = new AutoSprintOverlay(activity, manager.getAutoSprintKeybind());
                sprint.show(savedX, savedY);
                overlays.add(sprint);
                modOverlayMap.put(modId, sprint);
                break;
            case ModIds.ZOOM:
                if (zoomOverlay == null) {
                    zoomOverlay = new ZoomOverlay(activity);
                }
                zoomOverlay.show(savedX, savedY);
                overlays.add(zoomOverlay);
                modOverlayMap.put(modId, zoomOverlay);
                break;
            case ModIds.FPS_DISPLAY:
            case ModIds.CPS_DISPLAY:
            case ModIds.NET_STATS:
                showHudPanelCell(manager, modId);
                break;
            case ModIds.KEYSTROKES:
                if (keystrokesOverlay == null) {
                    keystrokesOverlay = new KeystrokesOverlay(activity);
                    keystrokesOverlay.show(savedX, savedY);
                }
                break;
            case ModIds.ARMOR_DURABILITY:
                if (armorOverlay == null) {
                    armorOverlay = new ArmorHudOverlay(activity);
                    armorOverlay.setHudEditorMode(hudEditorMode);
                    armorOverlay.show(savedX, savedY);
                }
                break;
            case ModIds.POTION_HUD:
                if (potionOverlay == null) {
                    potionOverlay = new PotionHudOverlay(activity);
                    potionOverlay.setHudEditorMode(hudEditorMode);
                    potionOverlay.show(savedX, savedY);
                }
                break;
            case ModIds.TAB_LIST:
                // Only the rounded Tab button is shown; the player list opens while it is held.
                TabListButton tabList = new TabListButton(activity);
                tabList.show(savedX, savedY);
                overlays.add(tabList);
                modOverlayMap.put(modId, tabList);
                break;
            case ModIds.SNAPLOOK:
                if (snaplookOverlay == null) {
                    snaplookOverlay = new SnaplookOverlay(activity);
                }
                snaplookOverlay.show(savedX, savedY);
                overlays.add(snaplookOverlay);
                modOverlayMap.put(modId, snaplookOverlay);
                break;
            case ModIds.FREELOOK:
                if (freelookOverlay == null) {
                    freelookOverlay = new FreelookOverlay(activity);
                }
                freelookOverlay.show(savedX, savedY);
                overlays.add(freelookOverlay);
                modOverlayMap.put(modId, freelookOverlay);
                break;
            case ModIds.VIRTUAL_CURSOR:
                VirtualCursorOverlay cursorOverlay = new VirtualCursorOverlay(activity);
                cursorOverlay.show(savedX, savedY);
                overlays.add(cursorOverlay);
                modOverlayMap.put(modId, cursorOverlay);
                break;
            case ModIds.AUTO_CLICKER:
                AutoClickerOverlay autoClicker = new AutoClickerOverlay(activity);
                autoClicker.show(savedX, savedY);
                overlays.add(autoClicker);
                modOverlayMap.put(modId, autoClicker);
                break;
        }
    }

    private static boolean isHudPanelCell(String modId) {
        return ModIds.FPS_DISPLAY.equals(modId) || ModIds.CPS_DISPLAY.equals(modId)
                || ModIds.NET_STATS.equals(modId);
    }

    private void showHudPanelCell(InbuiltModManager manager, String modId) {
        boolean created = hudPanelOverlay == null;
        if (created) hudPanelOverlay = new HudPanelOverlay(activity);
        hudPanelOverlay.setCellEnabled(modId, true);
        if (created) {
            float density = activity.getResources().getDisplayMetrics().density;
            hudPanelOverlay.show(
                    manager.getOverlayPositionX(ModIds.HUD_PANEL, Math.round(16 * density)),
                    manager.getOverlayPositionY(ModIds.HUD_PANEL, Math.round(10 * density)));
        }
    }

    private void hideHudPanelCell(String modId) {
        if (hudPanelOverlay == null) return;
        hudPanelOverlay.setCellEnabled(modId, false);
        if (!hudPanelOverlay.hasEnabledCells()) {
            hudPanelOverlay.hide();
            hudPanelOverlay = null;
            if (ModIds.HUD_PANEL.equals(selectedDisplayModId)) {
                selectedDisplayModId = null;
                notifySelectionListener();
            }
        }
    }

    private boolean isHudPanelShownEverywhere(InbuiltModManager manager) {
        if (hudPanelOverlay == null) return false;
        return (hudPanelOverlay.isCellEnabled(ModIds.FPS_DISPLAY) && manager.isOverlayShowEverywhere(ModIds.FPS_DISPLAY))
                || (hudPanelOverlay.isCellEnabled(ModIds.CPS_DISPLAY) && manager.isOverlayShowEverywhere(ModIds.CPS_DISPLAY))
                || (hudPanelOverlay.isCellEnabled(ModIds.NET_STATS) && manager.isOverlayShowEverywhere(ModIds.NET_STATS));
    }

    private void hideModOverlay(String modId) {
        if (ModIds.MACROS.equals(modId)) {
            hideMacroOverlays();
            return;
        }
        if (modId.equals(ModIds.ZOOM)) {
            if (zoomOverlay != null) {
                if (zoomOverlay == selectedHudEditorOverlay) {
                    selectHudEditorOverlay(null);
                }
                zoomOverlay.hide();
                overlays.remove(zoomOverlay);
                modOverlayMap.remove(modId);
            }
            return;
        }

        if (isHudPanelCell(modId)) {
            hideHudPanelCell(modId);
            return;
        }

        if (modId.equals(ModIds.KEYSTROKES)) {
            if (keystrokesOverlay != null) {
                keystrokesOverlay.hide();
                keystrokesOverlay = null;
            }
            if (ModIds.KEYSTROKES.equals(selectedDisplayModId)) selectHudEditorDisplay(null);
            return;
        }

        if (modId.equals(ModIds.ARMOR_DURABILITY)) {
            if (armorOverlay != null) {
                armorOverlay.hide();
                armorOverlay = null;
            }
            if (ModIds.ARMOR_DURABILITY.equals(selectedDisplayModId)) selectHudEditorDisplay(null);
            return;
        }

        if (modId.equals(ModIds.POTION_HUD)) {
            if (potionOverlay != null) {
                potionOverlay.hide();
                potionOverlay = null;
            }
            if (ModIds.POTION_HUD.equals(selectedDisplayModId)) selectHudEditorDisplay(null);
            return;
        }

        if (modId.equals(ModIds.SNAPLOOK)) {
            if (snaplookOverlay != null) {
                if (snaplookOverlay == selectedHudEditorOverlay) {
                    selectHudEditorOverlay(null);
                }
                snaplookOverlay.hide();
                overlays.remove(snaplookOverlay);
                modOverlayMap.remove(modId);
            }
            return;
        }

        if (modId.equals(ModIds.FREELOOK)) {
            if (freelookOverlay != null) {
                if (freelookOverlay == selectedHudEditorOverlay) {
                    selectHudEditorOverlay(null);
                }
                freelookOverlay.hide();
                overlays.remove(freelookOverlay);
                modOverlayMap.remove(modId);
            }
            return;
        }
        
        BaseOverlayButton overlay = modOverlayMap.get(modId);
        if (overlay != null) {
            if (overlay == selectedHudEditorOverlay) {
                selectHudEditorOverlay(null);
            }
            overlay.hide();
            overlays.remove(overlay);
            modOverlayMap.remove(modId);
        }
    }

    public void handleExternalModuleToggle(String moduleId, boolean enabled) {
        if (enabled) {
            showExternalButtonsForModule(moduleId);
        } else {
            hideExternalButtonsForModule(moduleId);
        }
    }

    private void refreshExternalButtons() {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        java.util.Set<String> enabledModules = new java.util.HashSet<>();
        int extCount = ExternalModBridge.getExternalModCount();
        for (int i = 0; i < extCount; i++) {
            try {
                org.json.JSONObject obj = new org.json.JSONObject(ExternalModBridge.getExternalModInfo(i));
                String moduleId = obj.optString("module_id", "");
                if (moduleId.isEmpty()) continue;

                boolean nativeEnabled = obj.optBoolean("enabled", false);
                boolean enabled = manager.resolveExternalModuleEnabled(moduleId, nativeEnabled);
                if (enabled != nativeEnabled) {
                    ExternalModBridge.toggleExternalMod(moduleId, enabled);
                }
                if (enabled) {
                    enabledModules.add(moduleId);
                }
            } catch (Exception ignored) {}
        }

        for (String moduleId : enabledModules) {
            showExternalButtonsForModule(moduleId);
        }
        java.util.List<ExternalButtonOverlay> stale = new java.util.ArrayList<>();
        for (ExternalButtonOverlay overlay : externalButtonOverlayMap.values()) {
            if (!enabledModules.contains(overlay.getModuleId())) {
                stale.add(overlay);
            }
        }
        for (ExternalButtonOverlay overlay : stale) {
            if (overlay == selectedHudEditorOverlay) {
                selectHudEditorOverlay(null);
            }
            overlay.hide();
            overlays.remove(overlay);
            externalButtonOverlayMap.remove(overlay.getButtonId());
            modOverlayMap.remove(overlay.getModId());
        }
    }

    private void showExternalButtonsForModule(String moduleId) {
        if (moduleId == null || moduleId.isEmpty()) return;

        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int centerX = metrics.widthPixels / 2 - (int)(26 * metrics.density);
        int centerY = metrics.heightPixels / 2 - (int)(26 * metrics.density);

        int buttonCount = ExternalModBridge.getExternalButtonCount();
        for (int i = 0; i < buttonCount; i++) {
            ExternalModBridge.ExternalButton button = ExternalModBridge.getExternalButton(i);
            if (button == null || !moduleId.equals(button.moduleId)) continue;
            if (!button.defaultVisible || !button.moduleEnabled) continue;
            if (externalButtonOverlayMap.containsKey(button.buttonId)) continue;

            int savedX = manager.getOverlayPositionX(button.positionKey(), centerX);
            int savedY = manager.getOverlayPositionY(button.positionKey(), centerY);
            ExternalButtonOverlay overlay = new ExternalButtonOverlay(activity, button);
            overlay.show(savedX, savedY);
            overlays.add(overlay);
            externalButtonOverlayMap.put(button.buttonId, overlay);
            modOverlayMap.put(button.positionKey(), overlay);
        }
    }

    private void hideExternalButtonsForModule(String moduleId) {
        java.util.List<ExternalButtonOverlay> toHide = new java.util.ArrayList<>();
        for (ExternalButtonOverlay overlay : externalButtonOverlayMap.values()) {
            if (moduleId.equals(overlay.getModuleId())) {
                toHide.add(overlay);
            }
        }
        for (ExternalButtonOverlay overlay : toHide) {
            if (overlay == selectedHudEditorOverlay) {
                selectHudEditorOverlay(null);
            }
            overlay.hide();
            overlays.remove(overlay);
            externalButtonOverlayMap.remove(overlay.getButtonId());
            modOverlayMap.remove(overlay.getModId());
        }
    }

    public boolean isModActive(String modId) {
        if (ModIds.FPS_UNLOCK.equals(modId)) {
            return InbuiltModManager.getInstance(activity).resolveInbuiltModEnabled(modId, false);
        }
        return modActiveStates.getOrDefault(modId, false);
    }


    public void hideAllOverlays() {
        setResumed(false);
        cancelMacroDelivery();
        overlaysEnabled = false;
        selectHudEditorOverlay(null);
        for (BaseOverlayButton overlay : overlays) {
            overlay.hide();
        }
        overlays.clear();
        macroOverlays.clear();
        modOverlayMap.clear();
        externalButtonOverlayMap.clear();
        modActiveStates.clear();
        modPositionMap.clear();
        if (zoomOverlay != null) {
            zoomOverlay.hide();
            zoomOverlay = null;
        }
        if (hudPanelOverlay != null) {
            hudPanelOverlay.hide();
            hudPanelOverlay = null;
        }
        if (keystrokesOverlay != null) {
            keystrokesOverlay.hide();
            keystrokesOverlay = null;
        }
        if (armorOverlay != null) {
            armorOverlay.hide();
            armorOverlay = null;
        }
        if (potionOverlay != null) {
            potionOverlay.hide();
            potionOverlay = null;
        }
        if (snaplookOverlay != null) {
            snaplookOverlay.hide();
            snaplookOverlay = null;
        }
        if (freelookOverlay != null) {
            freelookOverlay.hide();
            freelookOverlay = null;
        }
        if (modMenuButton != null) {
            modMenuButton.hide();
            modMenuButton = null;
        }
        if (hudOverlay != null) {
            hudOverlay.hide();
            hudOverlay = null;
        }
        launcherControlsHidden = false;
        hudToggleKeyDown = false;
        instance = null;
    }

    public boolean handleKeyEvent(int keyCode, int action) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        if (keystrokesOverlay != null) {
            keystrokesOverlay.onKeyEvent(keyCode, action);
        }
        
        // F1 hides the Minecraft HUD and all launcher action buttons together.
        // Keep the F1 overlay button visible so touch-only users can restore them.
        if (keyCode == android.view.KeyEvent.KEYCODE_F1) {
            if (action == android.view.KeyEvent.ACTION_DOWN) {
                if (!hudToggleKeyDown) {
                    hudToggleKeyDown = true;
                    launcherControlsHidden = !launcherControlsHidden;
                }
            } else if (action == android.view.KeyEvent.ACTION_UP) {
                hudToggleKeyDown = false;
            }
            return false; // Let the game receive F1 as well.
        }

        boolean zoomEnabled = modActiveStates.getOrDefault(ModIds.ZOOM, false);
        
        int zoomKeybind = manager.getZoomKeybind();
        if (zoomEnabled && keyCode == zoomKeybind) {
            if (zoomOverlay != null) {
                if (action == android.view.KeyEvent.ACTION_DOWN) {
                    zoomOverlay.onKeyDown();
                    return true;
                } else if (action == android.view.KeyEvent.ACTION_UP) {
                    zoomOverlay.onKeyUp();
                    return true;
                }
            }
        }

        boolean snaplookEnabled = modActiveStates.getOrDefault(ModIds.SNAPLOOK, false);

        if (snaplookEnabled && keyCode == android.view.KeyEvent.KEYCODE_X) {
            if (snaplookOverlay != null) {
                if (action == android.view.KeyEvent.ACTION_DOWN) {
                    snaplookOverlay.onKeyDown();
                    return true;
                } else if (action == android.view.KeyEvent.ACTION_UP) {
                    snaplookOverlay.onKeyUp();
                    return true;
                }
            }
        }

        boolean freelookEnabled = modActiveStates.getOrDefault(ModIds.FREELOOK, false);
        if (freelookEnabled && keyCode == android.view.KeyEvent.KEYCODE_V) {
            if (freelookOverlay != null) {
                if (action == android.view.KeyEvent.ACTION_DOWN) {
                    freelookOverlay.onKeyDown();
                    return true;
                } else if (action == android.view.KeyEvent.ACTION_UP) {
                    freelookOverlay.onKeyUp();
                    return true;
                }
            }
        }

        return false;
    }

    public boolean handleScrollEvent(float scrollDelta) {
        for (ExternalButtonOverlay overlay : externalButtonOverlayMap.values()) {
            if (overlay.onScroll(scrollDelta)) {
                return true;
            }
        }
        if (zoomOverlay != null && zoomOverlay.isZooming()) {
            zoomOverlay.onScroll(scrollDelta);
            return true;
        }
        return false;
    }

    public boolean isFreelookActive() {
        return freelookOverlay != null && freelookOverlay.isActive();
    }

    /** Observes raw input edges for the attack CPS tracker without consuming the event. */
    public void observeTouchEvent(MotionEvent event) {
        AttackCpsTracker.onTouchEvent(event);
    }

    public boolean handleTouchEvent(MotionEvent event) {
        if (freelookOverlay != null && freelookOverlay.isActive()
                && freelookOverlay.handleTouchEvent(event)) {
            return true;
        }
        if (hudPanelOverlay != null) {
            hudPanelOverlay.handleTouchEvent(event);
        }
        return false;
    }

    public boolean handleMouseEvent(MotionEvent event) {
        AttackCpsTracker.onMouseEvent(event);
        if (keystrokesOverlay != null) {
            keystrokesOverlay.handleMouseEvent(event);
        }
        if (hudPanelOverlay != null) {
            hudPanelOverlay.handleMouseEvent(event);
        }
        return false;
    }

    public void applyConfigurationChanges(String modId) {
        BaseOverlayButton overlay = modOverlayMap.get(modId);
        if (overlay != null) {
            overlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.MACROS)) {
            for (MacroOverlay macroOverlay : macroOverlays) {
                macroOverlay.applyConfigurationChanges();
            }
        }

        if (modId.equals(ModIds.ZOOM) && zoomOverlay != null) {
            zoomOverlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.SNAPLOOK) && snaplookOverlay != null) {
            snaplookOverlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.FREELOOK) && freelookOverlay != null) {
            freelookOverlay.applyConfigurationChanges();
        }
        if ((isHudPanelCell(modId) || ModIds.HUD_PANEL.equals(modId)) && hudPanelOverlay != null) {
            hudPanelOverlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.KEYSTROKES) && keystrokesOverlay != null) {
            keystrokesOverlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.ARMOR_DURABILITY) && armorOverlay != null) {
            armorOverlay.applyConfigurationChanges();
        }
        if (modId.equals(ModIds.POTION_HUD) && potionOverlay != null) {
            potionOverlay.applyConfigurationChanges();
        }
    }

    public void setHudEditorMode(boolean active) {
        hudEditorMode = active;
        if (active) {
            // HUD editing must always expose the complete editable control set.
            launcherControlsHidden = false;
        }
        for (BaseOverlayButton overlay : overlays) {
            overlay.setHudEditorMode(active);
        }
        if (hudPanelOverlay != null) {
            hudPanelOverlay.setHudEditorMode(active);
        }
        if (keystrokesOverlay != null) {
            keystrokesOverlay.setHudEditorMode(active);
        }
        if (armorOverlay != null) {
            armorOverlay.setHudEditorMode(active);
        }
        if (potionOverlay != null) {
            potionOverlay.setHudEditorMode(active);
        }
        if (hudOverlay != null) {
            hudOverlay.setHudEditorMode(active);
        }

        if (modMenuButton != null) {
            if (active) {
                modMenuButton.setVisibility(android.view.View.GONE);
            } else {
                modMenuButton.setVisibility(android.view.View.VISIBLE);
                int savedX = InbuiltModManager.getInstance(activity).getOverlayPositionX(ModIds.MOD_MENU, START_X);
                int savedY = InbuiltModManager.getInstance(activity).getOverlayPositionY(ModIds.MOD_MENU, baseY);
                modMenuButton.show(savedX, savedY);
            }
        }

        if (active) {
            beginHudEditSession();
            selectFirstHudEditorOverlay();
            if (selectionFrame == null) selectionFrame = new HudSelectionFrame(activity, this::selectedEditorView);
            selectionFrame.attach(activity);
        } else {
            if (selectionFrame != null) selectionFrame.detach();
            layoutSnapshot = null;
            selectedDisplayModId = null;
            selectHudEditorOverlay(null);
        }
    }

    public void setHudEditorSelectionListener(HudEditorSelectionListener listener) {
        hudEditorSelectionListener = listener;
        if (listener != null) {
            listener.onHudEditorSelectionChanged(getSelectedHudEditorButtonSize());
        }
    }

    public void selectHudEditorOverlay(BaseOverlayButton overlay) {
        if (!hudEditorMode && overlay != null) {
            return;
        }
        selectedDisplayModId = null;
        if (selectedHudEditorOverlay == overlay) {
            notifySelectionListener();
            return;
        }
        if (selectedHudEditorOverlay != null) {
            selectedHudEditorOverlay.setHudEditorSelected(false);
        }
        selectedHudEditorOverlay = overlay;
        if (selectedHudEditorOverlay != null) {
            selectedHudEditorOverlay.setHudEditorSelected(true);
        }
        notifySelectionListener();
    }

    public void selectHudEditorDisplay(String modId) {
        if (!hudEditorMode || modId == null) return;
        if (selectedHudEditorOverlay != null) {
            selectedHudEditorOverlay.setHudEditorSelected(false);
            selectedHudEditorOverlay = null;
        }
        selectedDisplayModId = modId;
        notifySelectionListener();
    }

    private void notifySelectionListener() {
        if (hudEditorSelectionListener != null) {
            hudEditorSelectionListener.onHudEditorSelectionChanged(getSelectedHudEditorButtonSize());
        }
    }

    public String getSelectedHudEditorKey() {
        return selectedHudEditorOverlay != null ? selectedHudEditorOverlay.getOverlayConfigKey() : null;
    }

    private String selectedEditorKey() {
        return selectedHudEditorOverlay != null ? selectedHudEditorOverlay.getOverlayConfigKey() : selectedDisplayModId;
    }

    /** Toggles the position lock of the selected HUD editor widget; returns the new state or null if none is selected. */
    public Boolean toggleSelectedHudEditorLock() {
        String key = selectedEditorKey();
        if (key == null) return null;
        boolean locked = !isSelectedHudEditorLocked();
        if (selectedHudEditorOverlay != null) {
            selectedHudEditorOverlay.setOverlayPositionLocked(locked);
        } else {
            InbuiltModManager.getInstance(activity).setOverlayLocked(key, locked);
            if (ModIds.KEYSTROKES.equals(key) && keystrokesOverlay != null) keystrokesOverlay.applyConfigurationChanges();
            if (ModIds.ARMOR_DURABILITY.equals(key) && armorOverlay != null) armorOverlay.applyConfigurationChanges();
            if (ModIds.POTION_HUD.equals(key) && potionOverlay != null) potionOverlay.applyConfigurationChanges();
        }
        return locked;
    }

    public boolean isSelectedHudEditorLocked() {
        String key = selectedEditorKey();
        return key != null && InbuiltModManager.getInstance(activity).isOverlayLocked(key);
    }

    public String getSelectedHudEditorName() {
        String key = selectedEditorKey();
        if (key == null) return "";
        if (ModIds.HUD_PANEL.equals(key)) return "FPS / CPS";
        for (org.levimc.launcher.core.mods.inbuilt.UnifiedMod mod :
                org.levimc.launcher.core.mods.inbuilt.InbuiltModuleProvider.load(activity)) {
            if (key.equals(mod.getId())) return mod.getName();
        }
        return "HUD";
    }

    private View selectedEditorView() {
        if (selectedHudEditorOverlay != null) return selectedHudEditorOverlay.getEditorView();
        if (ModIds.KEYSTROKES.equals(selectedDisplayModId) && keystrokesOverlay != null) {
            return keystrokesOverlay.getEditorView();
        }
        if (ModIds.ARMOR_DURABILITY.equals(selectedDisplayModId) && armorOverlay != null) {
            return armorOverlay.getEditorView();
        }
        if (ModIds.POTION_HUD.equals(selectedDisplayModId) && potionOverlay != null) {
            return potionOverlay.getEditorView();
        }
        if (ModIds.HUD_PANEL.equals(selectedDisplayModId) && hudPanelOverlay != null) {
            return hudPanelOverlay.getEditorView();
        }
        return null;
    }

    private void beginHudEditSession() {
        for (BaseOverlayButton overlay : overlays) overlay.persistEditorPosition();
        if (keystrokesOverlay != null) keystrokesOverlay.persistEditorPosition();
        if (armorOverlay != null) armorOverlay.persistEditorPosition();
        if (potionOverlay != null) potionOverlay.persistEditorPosition();
        if (hudPanelOverlay != null) hudPanelOverlay.persistEditorPosition();
        layoutSnapshot = InbuiltModManager.getInstance(activity).snapshotHudLayout();
    }

    /** Puts every element back where it was when the editor was opened. */
    public void revertHudEditSession() {
        if (layoutSnapshot == null) return;
        InbuiltModManager.getInstance(activity).restoreHudLayout(layoutSnapshot);
        for (BaseOverlayButton overlay : overlays) overlay.reloadFromSettings();
        if (keystrokesOverlay != null) keystrokesOverlay.reloadFromSettings();
        if (armorOverlay != null) armorOverlay.reloadFromSettings();
        if (potionOverlay != null) potionOverlay.reloadFromSettings();
        if (hudPanelOverlay != null) hudPanelOverlay.reloadFromSettings();
    }

    public int countActiveModules() {
        int count = 0;
        try {
            for (org.levimc.launcher.core.mods.inbuilt.UnifiedMod mod :
                    org.levimc.launcher.core.mods.inbuilt.InbuiltModuleProvider.load(activity)) {
                if (mod.isEnabled()) count++;
            }
        } catch (Exception ignored) {}
        return count;
    }

    public int getSelectedHudEditorButtonSize() {
        if (selectedHudEditorOverlay != null) {
            return selectedHudEditorOverlay.getCurrentButtonSizeDp();
        }
        if (selectedDisplayModId != null) {
            return InbuiltModManager.getInstance(activity).getOverlayButtonSize(selectedDisplayModId);
        }
        return 0;
    }

    public void setSelectedHudEditorButtonSize(int sizeDp) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        if (selectedHudEditorOverlay != null) {
            manager.setOverlayButtonSize(selectedHudEditorOverlay.getOverlayConfigKey(), sizeDp);
            selectedHudEditorOverlay.applyConfigurationChanges();
        } else if (selectedDisplayModId != null) {
            manager.setOverlayButtonSize(selectedDisplayModId, sizeDp);
            if (selectedDisplayModId.equals(ModIds.HUD_PANEL) && hudPanelOverlay != null) {
                hudPanelOverlay.applyConfigurationChanges();
            } else if (selectedDisplayModId.equals(ModIds.KEYSTROKES) && keystrokesOverlay != null) {
                keystrokesOverlay.applyConfigurationChanges();
            } else if (selectedDisplayModId.equals(ModIds.ARMOR_DURABILITY) && armorOverlay != null) {
                armorOverlay.applyConfigurationChanges();
            } else if (selectedDisplayModId.equals(ModIds.POTION_HUD) && potionOverlay != null) {
                potionOverlay.applyConfigurationChanges();
            }
        }
    }

    private void selectFirstHudEditorOverlay() {
        if (selectedHudEditorOverlay != null) {
            selectedHudEditorOverlay.setHudEditorSelected(true);
            notifySelectionListener();
            return;
        }
        if (selectedDisplayModId != null) {
            notifySelectionListener();
            return;
        }
        if (!overlays.isEmpty()) {
            selectHudEditorOverlay(overlays.get(0));
        } else {
            selectHudEditorOverlay(null);
        }
    }

    /**
     * First-run and reset position of the armor panel: horizontally centred, with its bottom edge
     * just above the crosshair. Centring it exactly would hide the aiming point until the user
     * drags the panel somewhere else.
     */
    private int[] armorDefaultPosition(android.util.DisplayMetrics metrics) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        float scale = Math.max(0.45f, Math.min(1.8f,
                manager.getOverlayButtonSize(ModIds.ARMOR_DURABILITY) / 56f));
        int x = metrics.widthPixels / 2
                - Math.round(ARMOR_PANEL_HALF_WIDTH_DP * scale * metrics.density);
        int y = metrics.heightPixels / 2
                - Math.round((ARMOR_PANEL_HEIGHT_DP + ARMOR_PANEL_GAP_DP) * scale * metrics.density);
        return new int[]{x, y};
    }

    /**
     * First-run and reset position of the potion panel: top-right corner, the same side Bedrock
     * uses for its own effect readout, so it never covers the crosshair or the armor panel.
     */
    private int[] potionDefaultPosition(android.util.DisplayMetrics metrics) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        float scale = Math.max(0.45f, Math.min(1.8f,
                manager.getOverlayButtonSize(ModIds.POTION_HUD) / 56f));
        int x = metrics.widthPixels
                - Math.round((POTION_PANEL_WIDTH_DP + POTION_PANEL_RIGHT_GAP_DP) * scale * metrics.density);
        int y = Math.round(POTION_PANEL_TOP_DP * scale * metrics.density);
        return new int[]{Math.max(0, x), Math.max(0, y)};
    }

    /**
     * First-run and reset position of the Tab button: top-left corner, so it never covers the
     * crosshair, the armor panel or the potion panel on the opposite side.
     */
    private int[] tabListDefaultPosition(android.util.DisplayMetrics metrics) {
        int x = Math.round(TAB_LIST_BUTTON_LEFT_GAP_DP * metrics.density);
        int y = Math.round(TAB_LIST_BUTTON_TOP_DP * metrics.density);
        return new int[]{Math.max(0, x), Math.max(0, y)};
    }

    public void resetAllPositionsToCenter() {
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        int centerX = metrics.widthPixels / 2 - (int)(26 * metrics.density);
        int centerY = metrics.heightPixels / 2 - (int)(26 * metrics.density);
        float keystrokesScale = Math.max(0.45f, Math.min(1.8f,
                manager.getOverlayButtonSize(ModIds.KEYSTROKES) / 56f));
        int keystrokesCenterX = metrics.widthPixels / 2 - Math.round(108f * keystrokesScale * metrics.density);
        int keystrokesCenterY = metrics.heightPixels / 2 - Math.round(120f * keystrokesScale * metrics.density);
        
        for (java.util.Map.Entry<String, BaseOverlayButton> entry : modOverlayMap.entrySet()) {
            manager.setOverlayPosition(entry.getKey(), centerX, centerY);
            entry.getValue().updatePosition(centerX, centerY);
        }
        for (int i = 0; i < macroOverlays.size(); i++) {
            MacroOverlay macroOverlay = macroOverlays.get(i);
            int[] macroDefault = macroDefaultPosition(metrics, i);
            manager.setOverlayPosition(macroOverlay.getPositionKey(), macroDefault[0], macroDefault[1]);
            macroOverlay.updatePosition(macroDefault[0], macroDefault[1]);
        }
        
        if (hudPanelOverlay != null) {
            int panelX = Math.round(16 * metrics.density);
            int panelY = Math.round(10 * metrics.density);
            manager.setOverlayPosition(ModIds.HUD_PANEL, panelX, panelY);
            hudPanelOverlay.updatePosition(panelX, panelY);
        }
        if (keystrokesOverlay != null) {
            manager.setOverlayPosition(ModIds.KEYSTROKES, keystrokesCenterX, keystrokesCenterY);
            keystrokesOverlay.updatePosition(keystrokesCenterX, keystrokesCenterY);
        }
        if (armorOverlay != null) {
            int[] armorDefault = armorDefaultPosition(metrics);
            manager.setOverlayPosition(ModIds.ARMOR_DURABILITY, armorDefault[0], armorDefault[1]);
            armorOverlay.updatePosition(armorDefault[0], armorDefault[1]);
        }
        if (potionOverlay != null) {
            int[] potionDefault = potionDefaultPosition(metrics);
            manager.setOverlayPosition(ModIds.POTION_HUD, potionDefault[0], potionDefault[1]);
            potionOverlay.updatePosition(potionDefault[0], potionDefault[1]);
        }
        BaseOverlayButton tabListButton = modOverlayMap.get(ModIds.TAB_LIST);
        if (tabListButton != null) {
            // The loop above centred every button; the Tab button goes back to its corner.
            int[] tabListDefault = tabListDefaultPosition(metrics);
            manager.setOverlayPosition(ModIds.TAB_LIST, tabListDefault[0], tabListDefault[1]);
            tabListButton.updatePosition(tabListDefault[0], tabListDefault[1]);
        }
        
        org.levimc.launcher.core.mods.inbuilt.ExternalModBridge.DrawCommand[] cmds = org.levimc.launcher.core.mods.inbuilt.ExternalModBridge.getDrawCommands();
        if (cmds != null) {
            java.util.Set<String> processed = new java.util.HashSet<>();
            for (org.levimc.launcher.core.mods.inbuilt.ExternalModBridge.DrawCommand cmd : cmds) {
                if (cmd.moduleId != null && !processed.contains(cmd.moduleId)) {
                    processed.add(cmd.moduleId);
                    org.levimc.launcher.core.mods.inbuilt.ExternalModBridge.setExternalModConfig(cmd.moduleId, "hudPosX", String.valueOf(centerX));
                    org.levimc.launcher.core.mods.inbuilt.ExternalModBridge.setExternalModConfig(cmd.moduleId, "hudPosY", String.valueOf(centerY));
                }
            }
        }
    }

    /** The UI runs at most 20 times per second, independent of the render/tick thread. */
    public void setResumed(boolean value) {
        if (resumed == value) return;
        resumed = value;
        hudHandler.removeCallbacks(hudTick);
        if (resumed && overlaysEnabled) hudHandler.post(hudTick);
        if (!resumed) {
            cancelMacroDelivery();
            for (MacroOverlay macroOverlay : macroOverlays) {
                macroOverlay.setVisibility(View.GONE);
            }
            BaseOverlayButton quickDrop = modOverlayMap.get(ModIds.QUICK_DROP);
            if (quickDrop != null) quickDrop.setVisibility(View.GONE);
            BaseOverlayButton sprint = modOverlayMap.get(ModIds.AUTO_SPRINT);
            if (sprint != null) sprint.setVisibility(View.GONE);
            if (hudOverlay != null) hudOverlay.setVisibility(View.GONE);
            if (hudPanelOverlay != null) hudPanelOverlay.setVisibility(View.GONE);
            if (keystrokesOverlay != null) keystrokesOverlay.setVisibility(View.GONE);
            if (armorOverlay != null) armorOverlay.setVisibility(View.GONE);
            if (potionOverlay != null) potionOverlay.setVisibility(View.GONE);
            BaseOverlayButton tabListHidden = modOverlayMap.get(ModIds.TAB_LIST);
            if (tabListHidden != null) tabListHidden.setVisibility(View.GONE);
            // No updateHud ticks run while not resumed: the gameplay gate
            // must go down immediately (fail closed).
            lastAutoClickerGateState = -1;
            AutoClickerMod.setGate(false);
        }
    }

    boolean canQuickDrop() {
        return resumed && overlaysEnabled && !hudEditorMode && !launcherControlsHidden
                && isModActive(ModIds.QUICK_DROP) && (modMenuButton == null || !modMenuButton.isMenuShowing())
                && isConfirmedGameplayHud();
    }

    /**
     * Macro buttons only work on the gameplay HUD while the chat is closed, so a tap
     * can safely open chat itself and never overwrites something the player is typing.
     */
    boolean canRunMacro() {
        if (!(resumed && overlaysEnabled && !hudEditorMode && !launcherControlsHidden
                && isModActive(ModIds.MACROS)
                && (modMenuButton == null || !modMenuButton.isMenuShowing())
                && !org.levimc.launcher.preloader.PreloaderInput.isShowingMenu()
                && !org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen()
                && isConfirmedGameplayHud())) {
            return false;
        }
        return !(activity instanceof MinecraftActivity game) || !game.isKeyboardInputActive();
    }

    public void showMacrosEditor() {
        MacroEditorDialog.show(activity, this);
    }

    public void showFriendsEditor() {
        FriendsEditorDialog.show(activity, this);
    }

    /** Pushes the friends list and switch to the native Friends hook. */
    public void onFriendsChanged() {
        if (activity instanceof MinecraftActivity game) {
            game.applyFriendsPreference();
        }
    }

    /** Rebuilds the floating buttons after the macro list changed in the editor. */
    public void refreshMacroOverlays() {
        if (!overlaysEnabled) return;
        hideMacroOverlays();
        if (isModActive(ModIds.MACROS)) {
            showMacroOverlays();
        }
    }

    private void showMacroOverlays() {
        if (!macroOverlays.isEmpty()) return;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        List<MacroEntry> macros = manager.getMacros();
        if (macros.isEmpty()) return;
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        for (int i = 0; i < macros.size(); i++) {
            MacroEntry macro = macros.get(i);
            MacroOverlay overlay = new MacroOverlay(activity, macro);
            int[] defaultPos = macroDefaultPosition(metrics, i);
            int savedX = manager.getOverlayPositionX(overlay.getPositionKey(), defaultPos[0]);
            int savedY = manager.getOverlayPositionY(overlay.getPositionKey(), defaultPos[1]);
            if (hudEditorMode) overlay.setHudEditorMode(true);
            overlay.show(savedX, savedY);
            overlays.add(overlay);
            macroOverlays.add(overlay);
            modOverlayMap.put(overlay.getPositionKey(), overlay);
        }
    }

    private void hideMacroOverlays() {
        cancelMacroDelivery();
        for (MacroOverlay overlay : new ArrayList<>(macroOverlays)) {
            if (overlay == selectedHudEditorOverlay) {
                selectHudEditorOverlay(null);
            }
            overlay.hide();
            overlays.remove(overlay);
            modOverlayMap.remove(overlay.getPositionKey());
        }
        macroOverlays.clear();
    }

    /** First-run layout: a vertical column on the right edge below Quick Drop. */
    private int[] macroDefaultPosition(android.util.DisplayMetrics metrics, int index) {
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        float scale = Math.max(0.5f, Math.min(2.0f,
                manager.getOverlayButtonSize(ModIds.MACROS) / 56f));
        float density = metrics.density;
        int step = Math.max(1, Math.round(68f * scale * density));
        int top = Math.round(132f * density);
        int usable = Math.max(step, metrics.heightPixels - top - Math.round(16f * density));
        int rows = Math.max(1, usable / step);
        int column = index / rows;
        int row = index % rows;
        int x = metrics.widthPixels - Math.round((84f + column * 76f * scale) * density);
        int y = top + row * step;
        return new int[]{Math.max(0, x), Math.max(0, y)};
    }

    void runMacro(MacroEntry macro) {
        if (macro == null || macroDeliveryInProgress || !canRunMacro()) return;
        if (!(activity instanceof MinecraftActivity game)) return;
        String action = MacroEntry.sanitizeAction(macro.action);
        if (action.trim().isEmpty()) return;
        macroDeliveryInProgress = true;
        macroPendingText = action;
        macroStartedAt = SystemClock.uptimeMillis();
        long time = SystemClock.uptimeMillis();
        game.dispatchKeyEvent(new KeyEvent(time, time, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T,
                0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD));
        game.dispatchKeyEvent(new KeyEvent(time, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_T, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD));
        Log.i("LeviMacros", "opening chat for macro '" + macro.label + "'");
        hudHandler.postDelayed(macroKeyboardPoller, 50L);
    }

    private void pollMacroKeyboard() {
        if (!macroDeliveryInProgress) return;
        if (!(activity instanceof MinecraftActivity game) || activity.isFinishing() || activity.isDestroyed()) {
            failMacroDelivery("activity stopped");
            return;
        }
        String action = macroPendingText;
        if (action == null) {
            failMacroDelivery("no macro text");
            return;
        }
        if (game.isTextWidgetActive()) {
            if (!game.injectTextboxText(action)) {
                failMacroDelivery("text box rejected text");
                return;
            }
            if (action.endsWith(" ")) {
                Log.i("LeviMacros", "macro text entered, chat left open for the argument");
                macroDeliveryInProgress = false;
                macroPendingText = null;
                return;
            }
            hudHandler.postDelayed(macroSubmitter, 80L);
            return;
        }
        if (SystemClock.uptimeMillis() - macroStartedAt >= 1500L) {
            failMacroDelivery("chat did not open");
            return;
        }
        hudHandler.postDelayed(macroKeyboardPoller, 50L);
    }

    private void submitMacroText() {
        if (!macroDeliveryInProgress) return;
        if (!(activity instanceof MinecraftActivity game) || activity.isFinishing() || activity.isDestroyed()
                || !game.isTextWidgetActive()) {
            failMacroDelivery("text box closed before submit");
            return;
        }
        boolean submitted = game.submitTextbox();
        if (submitted) {
            Log.i("LeviMacros", "macro sent");
        } else {
            Log.w("LeviMacros", "macro not submitted: text box is not active");
        }
        macroDeliveryInProgress = false;
        macroPendingText = null;
    }

    private void failMacroDelivery(String reason) {
        Log.w("LeviMacros", "macro cancelled: " + reason);
        macroDeliveryInProgress = false;
        macroPendingText = null;
        hudHandler.removeCallbacks(macroKeyboardPoller);
        hudHandler.removeCallbacks(macroSubmitter);
    }

    private void cancelMacroDelivery() {
        macroDeliveryInProgress = false;
        macroPendingText = null;
        hudHandler.removeCallbacks(macroKeyboardPoller);
        hudHandler.removeCallbacks(macroSubmitter);
    }

    /**
     * Where Quick Drop may be offered. With a menu/HUD profile for this Minecraft build the button
     * appears only on the confirmed gameplay HUD. Without one (older builds, or signatures that did
     * not resolve) the game's screen state cannot be observed at all, so the button behaves like
     * every other overlay button instead of staying hidden forever: the user already opted in with
     * its own switch, and it is still hidden while the launcher menu or the HUD editor is open.
     */
    private static boolean isConfirmedGameplayHud() {
        if (org.levimc.launcher.preloader.PreloaderInput.shouldForceGlobalModMenu()) return true;
        return org.levimc.launcher.preloader.PreloaderInput.isHudScreenOpen()
                && !org.levimc.launcher.preloader.PreloaderInput.isShowingMenu()
                && !org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen();
    }

    private int lastQuickDropState = -1;

    /** One logcat line per change (tag QuickDrop) that says why the button is shown or hidden. */
    private void logQuickDropState(boolean visible) {
        boolean global = org.levimc.launcher.preloader.PreloaderInput.shouldForceGlobalModMenu();
        boolean hud = org.levimc.launcher.preloader.PreloaderInput.isHudScreenOpen();
        boolean menu = org.levimc.launcher.preloader.PreloaderInput.isShowingMenu();
        boolean pause = org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen();
        boolean launcherMenu = modMenuButton != null && modMenuButton.isMenuShowing();
        int state = (visible ? 1 : 0) | (global ? 2 : 0) | (hud ? 4 : 0) | (menu ? 8 : 0)
                | (pause ? 16 : 0) | (launcherMenu ? 32 : 0) | (launcherControlsHidden ? 64 : 0)
                | (hudEditorMode ? 128 : 0);
        if (state == lastQuickDropState) return;
        lastQuickDropState = state;
        Log.i("QuickDrop", (visible ? "shown" : "hidden") + ": fallbackNoProfile=" + global
                + " hudScreen=" + hud + " gameMenu=" + menu + " pauseMenu=" + pause
                + " launcherMenu=" + launcherMenu + " controlsHidden=" + launcherControlsHidden
                + " hudEditor=" + hudEditorMode);
    }

    private static int visibility(boolean visible) {
        return visible ? View.VISIBLE : View.GONE;
    }

    /**
     * True only while the confirmed gameplay HUD is open, without the
     * "no screen profile" fallback: without an observable screen state the
     * Auto Clicker must never click (fail closed).
     */
    private static boolean isConfirmedGameplayHudStrict() {
        return org.levimc.launcher.preloader.PreloaderInput.isHudScreenOpen()
                && !org.levimc.launcher.preloader.PreloaderInput.isShowingMenu()
                && !org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen();
    }

    private int lastAutoClickerGateState = -1;

    /**
     * Pushes the gameplay gate for the Auto Clicker (about 10 Hz, on change
     * only). One logcat line per change (tag AutoClickerModGate) explains why
     * the clicks are allowed or refused.
     *
     * The game-side screen state (HUD screen / game menu / pause menu) is only
     * observable when the preloader's screen hooks resolved (the bundled
     * signature rules cover 1.26.30+; on 1.21.80 they do not and
     * shouldForceGlobalModMenu() stays true). When it is observable the strict
     * confirmed-gameplay-HUD requirement applies; when it is not, the gate
     * falls back to the launcher-side checks only (launcher mod menu, chat
     * keyboard, HUD editor, hidden controls, paused activity) - the same
     * fallback QuickDrop already uses for its visibility. The chat keyboard
     * is still caught by isKeyboardInputActive().
     */
    private void updateAutoClickerGate() {
        boolean screenStateObservable =
                !org.levimc.launcher.preloader.PreloaderInput.shouldForceGlobalModMenu();
        boolean screenOk;
        if (screenStateObservable) {
            screenOk = isConfirmedGameplayHudStrict();
        } else {
            screenOk = true;  // unobservable on this build - launcher checks only
        }
        boolean allowed = resumed && overlaysEnabled && !hudEditorMode && !launcherControlsHidden
                && isModActive(ModIds.AUTO_CLICKER)
                && (modMenuButton == null || !modMenuButton.isMenuShowing())
                && screenOk
                && !(activity instanceof MinecraftActivity game && game.isKeyboardInputActive());
        boolean armed = AutoClickerMod.isArmed();
        boolean hud = org.levimc.launcher.preloader.PreloaderInput.isHudScreenOpen();
        boolean menu = org.levimc.launcher.preloader.PreloaderInput.isShowingMenu();
        boolean pause = org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen();
        boolean launcherMenu = modMenuButton != null && modMenuButton.isMenuShowing();
        int state = (allowed ? 1 : 0) | (hud ? 2 : 0) | (menu ? 4 : 0) | (pause ? 8 : 0)
                | (launcherMenu ? 16 : 0) | (launcherControlsHidden ? 32 : 0)
                | (hudEditorMode ? 64 : 0) | (resumed ? 128 : 0) | (armed ? 256 : 0)
                | (screenStateObservable ? 512 : 0);
        if (state == lastAutoClickerGateState) return;
        lastAutoClickerGateState = state;
        AutoClickerMod.setGate(allowed);
        Log.i("AutoClickerModGate", (allowed ? "allowed" : "refused")
                + ": armed=" + armed + " screenObservable=" + screenStateObservable
                + " hudScreen=" + hud + " gameMenu=" + menu + " pauseMenu=" + pause
                + " launcherMenu=" + launcherMenu + " controlsHidden=" + launcherControlsHidden
                + " hudEditor=" + hudEditorMode + " resumed=" + resumed);
    }

    private void updateHud() {
        for (int i = 0; i < overlays.size(); ++i) overlays.get(i).tick();
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        boolean global = org.levimc.launcher.preloader.PreloaderInput.shouldForceGlobalModMenu();
        boolean gameHud = global || (org.levimc.launcher.preloader.PreloaderInput.isHudScreenOpen()
                && !org.levimc.launcher.preloader.PreloaderInput.isShowingMenu());
        boolean inbuiltVisible = hudEditorMode || gameHud;
        boolean controlsVisible = !launcherControlsHidden;

        if (modMenuButton != null) {
            boolean menuVisible = controlsVisible && (global || !manager.isPauseMenuOnly()
                    || org.levimc.launcher.preloader.PreloaderInput.isPauseMenuOpen());
            modMenuButton.setVisibility(visibility(menuVisible));
            if (!menuVisible && modMenuButton.isMenuShowing()) modMenuButton.hideMenu();
        }
        if (hudOverlay != null) hudOverlay.setVisibility(visibility(hudOverlay.isHudEditorMode()
                || (controlsVisible && gameHud)));
        for (int i = 0; i < overlays.size(); ++i) {
            BaseOverlayButton overlay = overlays.get(i);
            if (overlay.overlayView == null) continue;
            boolean visible = controlsVisible ? (inbuiltVisible
                    || manager.isOverlayShowEverywhere(overlay.getOverlayConfigKey()))
                    : overlay instanceof ToggleHudOverlay;
            if (overlay instanceof QuickDropOverlay) {
                visible = controlsVisible && (hudEditorMode || canQuickDrop());
                logQuickDropState(visible);
            } else if (overlay instanceof MacroOverlay) {
                visible = controlsVisible && (hudEditorMode || canRunMacro());
            }
            overlay.setVisibility(visibility(visible));
        }
        if (hudPanelOverlay != null) hudPanelOverlay.setVisibility(visibility(controlsVisible
                && (inbuiltVisible || isHudPanelShownEverywhere(manager))));
        if (keystrokesOverlay != null) keystrokesOverlay.setVisibility(visibility(controlsVisible
                && (inbuiltVisible || manager.isOverlayShowEverywhere(ModIds.KEYSTROKES))));
        if (armorOverlay != null) armorOverlay.setVisibility(visibility(controlsVisible
                && (inbuiltVisible || manager.isOverlayShowEverywhere(ModIds.ARMOR_DURABILITY))));
        if (potionOverlay != null) potionOverlay.setVisibility(visibility(controlsVisible
                && (inbuiltVisible || manager.isOverlayShowEverywhere(ModIds.POTION_HUD))));

        updateAutoClickerGate();
    }
}

package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.InbuiltModuleProvider;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import androidx.core.content.ContextCompat;

public class ModMenuOverlay {
    private enum ModuleFilter { ALL, FAVORITES, ENABLED }
    private enum Section { MODULES, SETTINGS, HUD, CONFIG }

    private static final long SESSION_START = android.os.SystemClock.elapsedRealtime();
    private static final int COLOR_SEG_ON = 0xFFF2F4FA;
    private static final int COLOR_SEG_OFF = 0xFFB5BBCC;
    private static final int COLOR_RAIL_ICON = 0xFF9AA1B5;
    private static final int COLOR_RAIL_COUNT = 0xFF7C8396;
    /** Strength of the glass at 100% menu opacity (scales MenuGlass tint); the rest lets the game show through. */
    private static final float PANEL_MAX_ALPHA = 0.8f;
    /** Below this panel width the left rail collapses to icons only. */
    private static final int RAIL_NARROW_BELOW_DP = 500;
    /** Floating window: share of the screen it takes (the rest is the game around it), clamped by the dp limits below. */
    private static final float PANEL_WIDTH_FRACTION = 0.81f;
    private static final float PANEL_HEIGHT_FRACTION = 0.81f;
    private static final int PANEL_MIN_WIDTH_DP = 520;
    private static final int PANEL_MIN_HEIGHT_DP = 280;
    private static final int PANEL_MAX_WIDTH_DP = 820;
    private static final int PANEL_MAX_HEIGHT_DP = 460;
    /** Never closer to the screen edge than this, whatever the minimum says. */
    private static final int PANEL_EDGE_DP = 12;

    private final Activity activity;
    private View overlayView;
    private WindowManager windowManager;
    private WindowManager.LayoutParams wmParams;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean isShowing = false;

    private RecyclerView modsRecycler;
    private ModMenuAdapter adapter;
    private EditText searchInput;
    private ImageButton clearSearchBtn;
    private View navSettings, navHudEditor, navRail, railFooter, railTimer, searchContainer;
    private View filterAll, filterFavorites, filterEnabled;
    private TextView sectionTitle;
    private Section section = Section.MODULES;
    private TextView moduleCountText, emptyStateText, activeModulesText;
    private View settingsContainer, modulesContainer, filterBar, emptyState;
    private View modInspector;
    private ImageView inspectorIcon;
    private TextView inspectorName, inspectorStatus, inspectorAllOptions;
    private View inspectorTile, inspectorDot;
    private int contentWidthDp = 480;
    private ViewGroup inspectorOptions;
    private Switch notificationsSwitch, pauseMenuOnlySwitch, compactPanelSwitch, hapticsSwitch, lockHandleSwitch;
    private GridLayoutManager gridLayoutManager;
    private int moduleColumns = 2;
    private SeekBar modMenuOpacitySeekBar, modMenuButtonOpacitySeekBar, handleSizeSeekBar;
    private TextView modMenuOpacityText, modMenuButtonOpacityText, handleSizeText, hudButtonSizeText, hudScaleText;
    private ImageButton hudLockButton, hudGridButton;
    private boolean updatingHudButtonSize = false;
    private boolean bindingSettings = false;
    private String selectedKey;

    private List<UnifiedMod> allMods = new ArrayList<>();
    private List<UnifiedMod> filteredMods = new ArrayList<>();
    private final Set<String> favoriteKeys = new HashSet<>();
    private ModuleFilter activeFilter = ModuleFilter.ALL;

    private ModMenuCallback callback;
    private ModNotificationManager notificationManager;
    private MenuMotion motion;
    private View originView;

    private void crossfade(View view) {
        view.setAlpha(0f);
        view.animate()
            .alpha(1f)
            .setDuration(120)
            .setInterpolator(new android.view.animation.DecelerateInterpolator())
            .start();
    }

    /** The logo the menu grows out of and folds back into; null = plain centre bloom. */
    public void setOriginView(View view) {
        this.originView = view;
    }

    private int[] originOnScreen() {
        View v = originView;
        if (v == null || !v.isAttachedToWindow() || v.getWidth() <= 0) return null;
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        return new int[]{at[0] + v.getWidth() / 2, at[1] + v.getHeight() / 2};
    }

    private float originRadius() {
        View v = originView;
        return v == null ? 0f : Math.min(v.getWidth(), v.getHeight()) / 2f;
    }

    /** Called after the menu view is added: bloom from the logo, or the old fade if that fails. */
    private void startOpenMotion() {
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer == null) return;
        try {
            motion.open(overlayView, menuContainer, originOnScreen(), originRadius());
        } catch (RuntimeException e) {
            menuContainer.setVisibility(View.VISIBLE);
            overlayView.setAlpha(0f);
            overlayView.animate().alpha(1f).setDuration(220).start();
            animateMenuEnter(menuContainer);
        }
    }

    private void animateMenuEnter(final View menuContainer) {
        menuContainer.setAlpha(0f);
        menuContainer.setScaleX(0.96f);
        menuContainer.setScaleY(0.96f);

        menuContainer.post(() -> {
            menuContainer.setPivotX(menuContainer.getWidth() / 2f);
            menuContainer.setPivotY(menuContainer.getHeight() / 2f);
            // Menu opacity is applied to the panel background (applyMenuOpacity), so the view itself fades to 1.
            menuContainer.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                .withLayer()
                .start();
        });
    }
    
    private void animateMenuExit(final View menuContainer, Runnable onEnd) {
        menuContainer.setPivotX(menuContainer.getWidth() / 2f);
        menuContainer.setPivotY(menuContainer.getHeight() / 2f);
        
        menuContainer.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(140)
            .setInterpolator(new android.view.animation.AccelerateInterpolator(1.5f))
            .withLayer()
            .setListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    menuContainer.animate().setListener(null);
                    onEnd.run();
                }
            })
            .start();
    }

    private int getAccentColor() {
        return ContextCompat.getColor(activity, R.color.overlay_accent2);
    }

    public interface ModMenuCallback {
        void onModToggled(String modId, boolean enabled);
        void onButtonOpacityChanged(int opacity);
        default void onHandleSettingsChanged() {}
    }

    public ModMenuOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.notificationManager = new ModNotificationManager(activity);
        this.motion = new MenuMotion(activity);
    }

    public void setCallback(ModMenuCallback callback) {
        this.callback = callback;
    }

    public void show() {
        if (isShowing) {
            refreshMods();
            return;
        }
        showInternal();
    }

    /** Opens the menu straight on the full options page of one module. */
    public void showModuleOptions(String stableKey) {
        show();
        if (overlayView == null) return;
        for (UnifiedMod mod : allMods) {
            if (mod.getStableKey().equals(stableKey)) {
                if (mod.hasConfig()) showConfigSection(mod); else selectMod(mod);
                return;
            }
        }
    }

    public int getActiveCount() {
        int count = 0;
        for (UnifiedMod mod : allMods) if (mod.isEnabled()) count++;
        return count;
    }

    private void showInternal() {
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;
        
        try {
            overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu, null);
            MenuGlass.attach(activity, overlayView.findViewById(R.id.mod_menu_container));
            
            int uiOptions = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            overlayView.setSystemUiVisibility(uiOptions);
            
            overlayView.setOnSystemUiVisibilityChangeListener(visibility -> {
                if ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                    if (overlayView != null) {
                        overlayView.setSystemUiVisibility(uiOptions);
                    }
                }
            });
            
            setupViews();
            loadMods();
            motion.prepare(overlayView, overlayView.findViewById(R.id.mod_menu_container));
            
            wmParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_FULLSCREEN
                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            );
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                wmParams.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            wmParams.gravity = Gravity.CENTER;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();
            
            windowManager.addView(overlayView, wmParams);
            isShowing = true;
            startOpenMotion();
        } catch (Exception e) {
            showFallback();
        }
    }
    
    private void showFallback() {
        if (isShowing) return;
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;
        
        overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu, null);
        MenuGlass.attach(activity, overlayView.findViewById(R.id.mod_menu_container));
        setupViews();
        loadMods();
        motion.prepare(overlayView, overlayView.findViewById(R.id.mod_menu_container));
        
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        );
        rootView.addView(overlayView, params);
        isShowing = true;
        wmParams = null;
        startOpenMotion();
    }
    
    private void setupViews() {
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        InbuiltModManager modManager = InbuiltModManager.getInstance(activity);
        ImageButton closeBtn = overlayView.findViewById(R.id.btn_close_menu);
        ImageButton minimizeBtn = overlayView.findViewById(R.id.btn_minimize);
        searchInput = overlayView.findViewById(R.id.search_input);
        clearSearchBtn = overlayView.findViewById(R.id.btn_clear_search);
        modsRecycler = overlayView.findViewById(R.id.mods_grid_recycler);
        navSettings = overlayView.findViewById(R.id.nav_settings);
        navHudEditor = overlayView.findViewById(R.id.nav_hud_editor);
        filterAll = overlayView.findViewById(R.id.filter_all);
        filterFavorites = overlayView.findViewById(R.id.filter_favorites);
        filterEnabled = overlayView.findViewById(R.id.filter_enabled);
        moduleCountText = overlayView.findViewById(R.id.module_count_text);
        activeModulesText = overlayView.findViewById(R.id.active_modules_text);
        filterBar = overlayView.findViewById(R.id.filter_bar);
        navRail = overlayView.findViewById(R.id.nav_rail);
        railFooter = overlayView.findViewById(R.id.rail_footer);
        railTimer = overlayView.findViewById(R.id.rail_timer);
        searchContainer = overlayView.findViewById(R.id.search_container);
        sectionTitle = overlayView.findViewById(R.id.section_title);
        settingsContainer = overlayView.findViewById(R.id.settings_container);
        modulesContainer = overlayView.findViewById(R.id.modules_container);
        emptyState = overlayView.findViewById(R.id.empty_state);
        emptyStateText = overlayView.findViewById(R.id.empty_state_text);
        modInspector = overlayView.findViewById(R.id.mod_inspector);
        inspectorIcon = overlayView.findViewById(R.id.inspector_icon);
        inspectorName = overlayView.findViewById(R.id.inspector_name);
        inspectorStatus = overlayView.findViewById(R.id.inspector_status);
        inspectorOptions = overlayView.findViewById(R.id.inspector_options);
        inspectorAllOptions = overlayView.findViewById(R.id.btn_inspector_all);
        inspectorTile = overlayView.findViewById(R.id.inspector_tile);
        inspectorDot = overlayView.findViewById(R.id.inspector_dot);
        overlayView.findViewById(R.id.btn_inspector_close).setOnClickListener(v -> {
            buzz();
            selectMod(null);
        });
        notificationsSwitch = overlayView.findViewById(R.id.switch_notifications);
        pauseMenuOnlySwitch = overlayView.findViewById(R.id.switch_pause_menu_only);
        compactPanelSwitch = overlayView.findViewById(R.id.switch_compact_panel);
        hapticsSwitch = overlayView.findViewById(R.id.switch_haptics);
        lockHandleSwitch = overlayView.findViewById(R.id.switch_lock_handle);
        modMenuOpacitySeekBar = overlayView.findViewById(R.id.seekbar_mod_menu_opacity);
        modMenuOpacityText = overlayView.findViewById(R.id.text_mod_menu_opacity);
        modMenuButtonOpacitySeekBar = overlayView.findViewById(R.id.seekbar_mod_menu_button_opacity);
        modMenuButtonOpacityText = overlayView.findViewById(R.id.text_mod_menu_button_opacity);
        handleSizeSeekBar = overlayView.findViewById(R.id.seekbar_handle_size);
        handleSizeText = overlayView.findViewById(R.id.text_handle_size);
        hudButtonSizeText = overlayView.findViewById(R.id.text_hud_button_size);
        hudScaleText = overlayView.findViewById(R.id.text_hud_scale);
        hudLockButton = overlayView.findViewById(R.id.btn_hud_lock);
        hudGridButton = overlayView.findViewById(R.id.btn_hud_grid);
        View hudEditorTools = overlayView.findViewById(R.id.hud_editor_tools);

        android.widget.Chronometer sessionTimer = overlayView.findViewById(R.id.session_timer);
        if (sessionTimer != null) {
            sessionTimer.setBase(SESSION_START);
            sessionTimer.start();
        }

        // Quick actions: enable all favorites / disable everything.
        overlayView.findViewById(R.id.btn_enable_favorites)
                .setOnClickListener(v -> setModulesEnabled(true, true));
        overlayView.findViewById(R.id.btn_disable_all)
                .setOnClickListener(v -> new android.app.AlertDialog.Builder(activity)
                        .setTitle(R.string.mod_menu_disable_all_title)
                        .setMessage(R.string.mod_menu_disable_all_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.mod_menu_disable_all_confirm,
                                (dialog, which) -> setModulesEnabled(false, false))
                        .show());

        // Window chrome
        overlayView.setOnClickListener(v -> {
            if (hudEditorTools == null || hudEditorTools.getVisibility() != View.VISIBLE) hide();
        });
        menuContainer.setOnClickListener(v -> {});
        if (hudEditorTools != null) hudEditorTools.setOnClickListener(v -> {});
        closeBtn.setOnClickListener(v -> hide());
        minimizeBtn.setOnClickListener(v -> {
            boolean compact = !modManager.isCompactPanel();
            modManager.setCompactPanel(compact);
            if (compactPanelSwitch != null) compactPanelSwitch.setChecked(compact);
            applyPanelMode();
        });

        // Tabs
        navSettings.setOnClickListener(v -> showSettingsSection());
        navHudEditor.setOnClickListener(v -> enterHudEditorMode(menuContainer, hudEditorTools));
        View back = overlayView.findViewById(R.id.btn_back_to_modules);
        if (back != null) back.setOnClickListener(v -> showModulesSection());

        // Search
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilters();
                clearSearchBtn.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        clearSearchBtn.setOnClickListener(v -> {
            searchInput.setText("");
            clearSearchBtn.setVisibility(View.GONE);
        });
        setupFilterButtons();

        setupSettings(modManager);
        setupHudEditor(menuContainer, hudEditorTools, modManager);

        // Pill grid
        adapter = new ModMenuAdapter();
        gridLayoutManager = new GridLayoutManager(activity, moduleColumns);
        modsRecycler.setLayoutManager(gridLayoutManager);
        modsRecycler.setItemAnimator(null);
        modsRecycler.setHasFixedSize(true);
        modsRecycler.setItemViewCacheSize(8);
        applyPanelMode();
        applyMenuOpacity();
        adapter.setOnModActionListener(new ModMenuAdapter.OnModActionListener() {
            @Override
            public void onToggle(UnifiedMod mod, boolean enabled) {
                mod.applyEnabledFromMenu(enabled);
                buzz();
                if (mod.getStableKey().equals(selectedKey)) updateInspectorHeader(mod);
                updateCounts();
                if (modManager.isNotificationsEnabled()) {
                    notificationManager.show(mod.getName(), mod.getStableKey(), enabled, getActiveCount());
                }
                if (callback != null) callback.onModToggled(mod.getStableKey(), enabled);
                if (activeFilter == ModuleFilter.ENABLED) applyFilters();
            }

            @Override
            public void onConfig(UnifiedMod mod) {
                showConfigSection(mod);
            }

            @Override
            public void onFavoriteChanged(UnifiedMod mod, boolean favorite) {
                modManager.setModFavorite(mod.getStableKey(), favorite);
                if (favorite) favoriteKeys.add(mod.getStableKey()); else favoriteKeys.remove(mod.getStableKey());
                buzz();
                if (callback != null) callback.onHandleSettingsChanged();
                applyFilters();
            }

            @Override
            public void onSelect(UnifiedMod mod) {
                buzz();
                selectMod(mod);
            }
        });
        modsRecycler.setAdapter(adapter);
        inspectorAllOptions.setOnClickListener(v -> {
            UnifiedMod mod = findSelectedMod();
            if (mod != null) showConfigSection(mod);
        });

        showModulesSection();
    }

    // ---------------------------------------------------------------- settings

    private void setupSettings(InbuiltModManager modManager) {
        bindSettingsFromPrefs(modManager);

        notificationsSwitch.setOnCheckedChangeListener((b, c) -> { if (!bindingSettings) modManager.setNotificationsEnabled(c); });
        pauseMenuOnlySwitch.setOnCheckedChangeListener((b, c) -> { if (!bindingSettings) modManager.setPauseMenuOnly(c); });
        compactPanelSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setCompactPanel(c);
            applyPanelMode();
        });
        hapticsSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setHapticsEnabled(c);
            if (c) buzz();
        });
        lockHandleSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setHandleLocked(c);
            if (callback != null) callback.onHandleSettingsChanged();
        });

        ModConfigView.addSteppers(modMenuOpacitySeekBar, 1, progress -> {
                modMenuOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, progress));
                modManager.setModMenuOpacity(progress);
                applyMenuOpacity();
        });
        ModConfigView.addSteppers(modMenuButtonOpacitySeekBar, 1, progress -> {
                modMenuButtonOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, progress));
                modManager.setModMenuButtonOpacity(progress);
                if (callback != null) callback.onButtonOpacityChanged(progress);
        });
        ModConfigView.addSteppers(handleSizeSeekBar, 1, progress -> {
                handleSizeText.setText(progress + " dp");
                modManager.setHandleSize(progress);
                if (callback != null) callback.onHandleSettingsChanged();
        });

        overlayView.findViewById(R.id.setting_notifications).setOnClickListener(v -> notificationsSwitch.toggle());
        overlayView.findViewById(R.id.setting_pause_menu_only).setOnClickListener(v -> pauseMenuOnlySwitch.toggle());
        overlayView.findViewById(R.id.setting_compact_panel).setOnClickListener(v -> compactPanelSwitch.toggle());
        overlayView.findViewById(R.id.setting_haptics).setOnClickListener(v -> hapticsSwitch.toggle());
        overlayView.findViewById(R.id.setting_lock_handle).setOnClickListener(v -> lockHandleSwitch.toggle());

        overlayView.findViewById(R.id.btn_reset_defaults).setOnClickListener(v -> {
            modManager.resetMenuSettingsToDefaults();
            bindSettingsFromPrefs(modManager);
            applyMenuOpacity();
            applyPanelMode();
            if (callback != null) {
                callback.onButtonOpacityChanged(modManager.getModMenuButtonOpacity());
                callback.onHandleSettingsChanged();
            }
            buzz();
        });
    }

    private void bindSettingsFromPrefs(InbuiltModManager modManager) {
        bindingSettings = true;
        notificationsSwitch.setChecked(modManager.isNotificationsEnabled());
        pauseMenuOnlySwitch.setChecked(modManager.isPauseMenuOnly());
        compactPanelSwitch.setChecked(modManager.isCompactPanel());
        hapticsSwitch.setChecked(modManager.isHapticsEnabled());
        lockHandleSwitch.setChecked(modManager.isHandleLocked());
        int menuOpacity = modManager.getModMenuOpacity();
        modMenuOpacitySeekBar.setProgress(menuOpacity);
        modMenuOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, menuOpacity));
        int buttonOpacity = modManager.getModMenuButtonOpacity();
        modMenuButtonOpacitySeekBar.setProgress(buttonOpacity);
        modMenuButtonOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, buttonOpacity));
        handleSizeSeekBar.setProgress(modManager.getHandleSize());
        handleSizeText.setText(modManager.getHandleSize() + " dp");
        bindingSettings = false;
    }

    private abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        abstract void onUser(int progress);
        @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { if (fromUser) onUser(progress); }
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }

    // ------------------------------------------------------------ HUD editor

    private void setupHudEditor(View menuContainer, View hudEditorTools, InbuiltModManager modManager) {
        overlayView.findViewById(R.id.btn_hud_minus).setOnClickListener(v -> stepHudEditorScale(-10));
        overlayView.findViewById(R.id.btn_hud_plus).setOnClickListener(v -> stepHudEditorScale(10));
        overlayView.findViewById(R.id.btn_hud_save).setOnClickListener(v -> exitHudEditorMode(menuContainer, hudEditorTools));
        overlayView.findViewById(R.id.btn_hud_cancel).setOnClickListener(v -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null) manager.revertHudEditSession();
            exitHudEditorMode(menuContainer, hudEditorTools);
        });
        overlayView.findViewById(R.id.btn_hud_reset).setOnClickListener(v -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null) manager.resetAllPositionsToCenter();
        });
        styleHudToggle(hudGridButton, modManager.isHudSnapEnabled());
        hudGridButton.setOnClickListener(v -> {
            boolean on = !modManager.isHudSnapEnabled();
            modManager.setHudSnapEnabled(on);
            styleHudToggle(hudGridButton, on);
        });
        setupHudToolbarSwipe(hudEditorTools);
        hudLockButton.setOnClickListener(v -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null && manager.toggleSelectedHudEditorLock() != null) {
                buzz();
                updateHudLockButton();
            }
        });
        updateHudEditorSizeControls(0);
    }

    private static final int HUD_BASE_SIZE_DP = 56;

    private void stepHudEditorScale(int deltaPercent) {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        if (manager == null) return;
        int size = manager.getSelectedHudEditorButtonSize();
        if (size <= 0) return;
        int percent = Math.round((size * 100f / HUD_BASE_SIZE_DP + deltaPercent) / 10f) * 10;
        int next = Math.max(20, Math.min(100, Math.round(percent * HUD_BASE_SIZE_DP / 100f)));
        manager.setSelectedHudEditorButtonSize(next);
        updateHudEditorSizeControls(next);
    }

    private void updateHudLockButton() {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        styleHudToggle(hudLockButton, manager != null && manager.isSelectedHudEditorLocked());
    }

    private void styleHudToggle(ImageButton button, boolean on) {
        if (button != null) button.setBackgroundResource(on ? R.drawable.bg_hud_tool_on : R.drawable.bg_hud_tool);
    }

    /** Swipe the toolbar up or down to move it out of the way of an element. */
    private void setupHudToolbarSwipe(View tools) {
        if (tools == null) return;
        final float[] startY = new float[1];
        final float threshold = 32f * activity.getResources().getDisplayMetrics().density;
        View bar = tools.findViewById(R.id.hud_editor_bar);
        bar.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                startY[0] = e.getRawY();
            } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                    && wmParams != null && windowManager != null) {
                float dy = e.getRawY() - startY[0];
                if (Math.abs(dy) > threshold) {
                    wmParams.gravity = (dy > 0 ? Gravity.BOTTOM : Gravity.TOP) | Gravity.CENTER_HORIZONTAL;
                    windowManager.updateViewLayout(overlayView, wmParams);
                }
            }
            return true;
        });
    }

    private void enterHudEditorMode(View modMenuContainer, View hudEditorTools) {
        section = Section.HUD;
        updateRail();
        if (modMenuContainer != null) modMenuContainer.setVisibility(View.GONE);
        if (hudEditorTools != null) {
            hudEditorTools.setVisibility(View.VISIBLE);
            final View bar = hudEditorTools;
            bar.animate().cancel();
            bar.setAlpha(0f);
            bar.post(() -> {
                bar.setPivotX(bar.getWidth() / 2f);
                bar.setPivotY(0f);
                bar.setTranslationY(-bar.getHeight());
                bar.setScaleX(0.92f);
                bar.setScaleY(0.92f);
                bar.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(240)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                        .withLayer().start();
            });
        }
        if (overlayView != null) {
            overlayView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            overlayView.setClickable(false);
        }
        if (wmParams != null && windowManager != null) {
            wmParams.width = WindowManager.LayoutParams.WRAP_CONTENT;
            wmParams.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wmParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            windowManager.updateViewLayout(overlayView, wmParams);
        }
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorSelectionListener(size -> {
                updateHudEditorSizeControls(size);
                updateHudLockButton();
            });
            overlayManager.setHudEditorMode(true);
        }
        updateHudLockButton();
    }

    private void exitHudEditorMode(View modMenuContainer, View hudEditorTools) {
        if (hudEditorTools != null) hudEditorTools.setVisibility(View.GONE);
        if (overlayView != null) {
            overlayView.setBackgroundColor(ContextCompat.getColor(activity, R.color.overlay_scrim));
            overlayView.setClickable(true);
        }
        if (wmParams != null && windowManager != null) {
            wmParams.width = WindowManager.LayoutParams.MATCH_PARENT;
            wmParams.height = WindowManager.LayoutParams.MATCH_PARENT;
            wmParams.gravity = Gravity.CENTER;
            windowManager.updateViewLayout(overlayView, wmParams);
        }
        if (modMenuContainer != null) {
            modMenuContainer.setVisibility(View.VISIBLE);
            animateMenuEnter(modMenuContainer);
        }
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorMode(false);
            overlayManager.setHudEditorSelectionListener(null);
        }
        showModulesSection();
    }

    private void updateHudEditorSizeControls(int sizeDp) {
        if (hudScaleText == null) return;
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        boolean has = sizeDp > 0 && manager != null;
        hudScaleText.setText(has ? Math.round(sizeDp * 100f / HUD_BASE_SIZE_DP) + "%" : "—");
        hudButtonSizeText.setText(has ? manager.getSelectedHudEditorName() : "");
    }

    // -------------------------------------------------------------- sections

    private void setSectionChrome(boolean modules, boolean config) {
        if (overlayView == null) return;
        View configHeader = overlayView.findViewById(R.id.config_header);
        View configContainer = overlayView.findViewById(R.id.mod_config_container);
        if (filterBar != null) filterBar.setVisibility(modules ? View.VISIBLE : View.GONE);
        if (searchContainer != null) searchContainer.setVisibility(modules ? View.VISIBLE : View.GONE);
        if (configHeader != null) configHeader.setVisibility(config ? View.VISIBLE : View.GONE);
        if (configContainer != null) configContainer.setVisibility(config ? View.VISIBLE : View.GONE);
        if (config && configContainer != null) crossfade(configContainer);
    }

    private void showModulesSection() {
        applyPanelMode();
        section = Section.MODULES;
        updateFilterButtons();
        settingsContainer.setVisibility(View.GONE);
        if (modulesContainer.getVisibility() != View.VISIBLE) {
            modulesContainer.setVisibility(View.VISIBLE);
            crossfade(modulesContainer);
        }
        setSectionChrome(true, false);
    }

    private void showSettingsSection() {
        applyPanelMode();
        section = Section.SETTINGS;
        updateRail();
        modulesContainer.setVisibility(View.GONE);
        if (settingsContainer.getVisibility() != View.VISIBLE) {
            settingsContainer.setVisibility(View.VISIBLE);
            crossfade(settingsContainer);
        }
        setSectionChrome(false, false);
    }

    private void showConfigSection(UnifiedMod mod) {
        section = Section.CONFIG;
        updateRail();
        modulesContainer.setVisibility(View.GONE);
        settingsContainer.setVisibility(View.GONE);
        setSectionChrome(false, true);
        applySidePanel();
        TextView configTitle = overlayView.findViewById(R.id.config_title);
        Switch enabled = overlayView.findViewById(R.id.switch_config_enabled);
        enabled.setOnCheckedChangeListener(null);
        enabled.setChecked(mod.isEnabled());
        ImageView configIcon = overlayView.findViewById(R.id.config_icon);
        configIcon.setImageResource(ModIconHelper.getModIcon(mod.getStableKey()));
        TextView status = overlayView.findViewById(R.id.config_status);
        java.util.function.Consumer<Boolean> paintStatus = on -> {
            status.setText(on ? R.string.mod_status_on : R.string.mod_status_off);
            status.setTextColor(on ? 0xFFA9D68B : 0xFFA9B0C2);
        };
        paintStatus.accept(mod.isEnabled());
        enabled.setOnCheckedChangeListener((b, on) -> {
            mod.applyEnabledFromMenu(on);
            paintStatus.accept(on);
            buzz();
            updateCounts();
            InbuiltModManager prefs = InbuiltModManager.getInstance(activity);
            if (prefs.isNotificationsEnabled()) {
                notificationManager.show(mod.getName(), mod.getStableKey(), on, getActiveCount());
            }
            if (callback != null) callback.onModToggled(mod.getStableKey(), on);
        });
        overlayView.findViewById(R.id.btn_config_reset).setOnClickListener(v -> {
            ModConfigView.reset(mod);
            showConfigSection(mod);
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null) manager.applyConfigurationChanges(mod.getId());
        });
        ViewGroup content = overlayView.findViewById(R.id.mod_config_content);
        if (configTitle != null) configTitle.setText(mod.getName());
        if (content != null) {
            ModConfigView.render(activity, content, mod, () -> {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.applyConfigurationChanges(mod.getId());
            });
            if (mod.getDescription() != null && !mod.getDescription().trim().isEmpty()) {
                TextView about = new TextView(activity);
                about.setText(mod.getDescription().trim());
                about.setTextColor(0xFFB5BBCC);
                about.setTextSize(11.5f);
                about.setLineSpacing(0f, 1.1f);
                about.setBackgroundResource(R.drawable.bg_hud_card);
                about.setPadding(dpPx(12), dpPx(10), dpPx(12), dpPx(10));
                LinearLayout.LayoutParams aboutLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                aboutLp.topMargin = dpPx(6);
                content.addView(about, 0, aboutLp);
            }
        }
    }

    /** Highlights the rail row that matches the current page (a module's options page counts as Modules). */
    private void updateRail() {
        boolean modules = section == Section.MODULES || section == Section.CONFIG;
        styleRailRow(filterAll, modules && activeFilter == ModuleFilter.ALL);
        styleRailRow(filterFavorites, modules && activeFilter == ModuleFilter.FAVORITES);
        styleRailRow(filterEnabled, modules && activeFilter == ModuleFilter.ENABLED);
        styleRailRow(navHudEditor, section == Section.HUD);
        styleRailRow(navSettings, section == Section.SETTINGS);
    }

    /** Rail row = [icon, label, optional count]; children are looked up by position to keep the view tree flat. */
    private void styleRailRow(View row, boolean selected) {
        if (!(row instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) row;
        int accent = getAccentColor();
        row.setBackgroundResource(selected ? R.drawable.bg_hud_rail_row_on : R.drawable.bg_hud_rail_row);
        View icon = group.getChildAt(0);
        if (icon instanceof ImageView) {
            ((ImageView) icon).setImageTintList(ColorStateList.valueOf(selected ? accent : COLOR_RAIL_ICON));
        }
        View label = group.getChildAt(1);
        if (label instanceof TextView) ((TextView) label).setTextColor(selected ? COLOR_SEG_ON : COLOR_SEG_OFF);
        View count = group.getChildAt(2);
        if (count instanceof TextView) ((TextView) count).setTextColor(selected ? accent : COLOR_RAIL_COUNT);
    }

    private void setRailCount(View row, int value) {
        if (!(row instanceof ViewGroup)) return;
        View count = ((ViewGroup) row).getChildAt(2);
        if (count instanceof TextView) ((TextView) count).setText(String.valueOf(value));
    }

    /** Full rail (icon + label + count) on wide panels, icons only on narrow ones. */
    private void applyRailMode(boolean narrow) {
        if (navRail == null) return;
        float d = activity.getResources().getDisplayMetrics().density;
        ViewGroup.LayoutParams lp = navRail.getLayoutParams();
        int width = (int) ((narrow ? 52 : 156) * d);
        if (lp.width != width) {
            lp.width = width;
            navRail.setLayoutParams(lp);
        }
        int side = (int) ((narrow ? 6 : 8) * d);
        navRail.setPadding(side, navRail.getPaddingTop(), side, navRail.getPaddingBottom());
        View[] rows = { filterAll, filterFavorites, filterEnabled, navHudEditor, navSettings };
        for (View row : rows) {
            if (!(row instanceof LinearLayout)) continue;
            LinearLayout group = (LinearLayout) row;
            int pad = narrow ? 0 : (int) (10 * d);
            group.setPadding(pad, 0, pad, 0);
            group.setGravity(narrow ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            for (int i = 1; i < group.getChildCount(); i++) {
                group.getChildAt(i).setVisibility(narrow ? View.GONE : View.VISIBLE);
            }
        }
        if (railTimer != null) railTimer.setVisibility(narrow ? View.GONE : View.VISIBLE);
        if (railFooter instanceof LinearLayout) {
            ((LinearLayout) railFooter).setGravity(narrow ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        }
    }

    // ------------------------------------------------------------- inspector

    private UnifiedMod findSelectedMod() {
        if (selectedKey == null) return null;
        for (UnifiedMod mod : allMods) if (mod.getStableKey().equals(selectedKey)) return mod;
        return null;
    }

    private void selectMod(UnifiedMod mod) {
        boolean changed = mod == null ? selectedKey != null : !mod.getStableKey().equals(selectedKey);
        selectedKey = mod != null ? mod.getStableKey() : null;
        if (adapter != null) adapter.setSelectedKey(selectedKey);
        if (changed) renderInspectorOptions(mod);
        updateInspectorHeader(mod);
    }

    private void updateInspectorHeader(UnifiedMod mod) {
        if (modInspector == null) return;
        boolean wasVisible = modInspector.getVisibility() == View.VISIBLE;
        if (mod == null) {
            modInspector.setVisibility(View.GONE);
            if (wasVisible) applyGridColumns();
            return;
        }
        modInspector.setVisibility(View.VISIBLE);
        boolean on = mod.isEnabled();
        inspectorName.setText(mod.getName());
        inspectorIcon.setImageResource(mod.getSource() == UnifiedMod.Source.INBUILT
                ? ModIconHelper.getModIcon(mod.getId()) : R.drawable.ic_modules);
        inspectorIcon.setImageTintList(ColorStateList.valueOf(on ? 0xFFA9D68B : 0xFF8A91A3));
        if (inspectorTile != null) inspectorTile.setBackgroundResource(on ? R.drawable.bg_hud_tile_on : R.drawable.bg_hud_icon_tile);
        inspectorStatus.setText(activity.getString(on ? R.string.mod_status_on : R.string.mod_status_off));
        inspectorStatus.setTextColor(on ? 0xFF3EE6A0 : 0xFF8A91A3);
        if (inspectorDot != null) inspectorDot.setBackgroundTintList(ColorStateList.valueOf(on ? 0xFF3EE6A0 : 0xFF6B7285));
        inspectorAllOptions.setVisibility(mod.hasConfig() ? View.VISIBLE : View.GONE);
        if (!wasVisible) applyGridColumns();
    }

    /** The grid shares its row with the quick-options column, so it drops columns while that column is open. */
    private void applyGridColumns() {
        if (gridLayoutManager == null) return;
        boolean inspector = modInspector != null && modInspector.getVisibility() == View.VISIBLE;
        int gridWidthDp = contentWidthDp - (inspector ? 240 : 0);
        int min = inspector ? 1 : 2;
        moduleColumns = Math.max(min, Math.min(4, (gridWidthDp - 16) / 150));
        gridLayoutManager.setSpanCount(moduleColumns);
    }

    private void renderInspectorOptions(UnifiedMod mod) {
        if (inspectorOptions == null) return;
        inspectorOptions.removeAllViews();
        if (mod == null) return;
        if (mod.hasConfig() && !mod.getConfigEntries().isEmpty()) {
            ModConfigView.render(activity, inspectorOptions, mod, true, () -> {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.applyConfigurationChanges(mod.getId());
            });
        } else {
            TextView description = new TextView(activity);
            String text = mod.getDescription();
            description.setText(text != null ? text.trim() : "");
            description.setTextColor(0xFFA9B0C2);
            description.setTextSize(11f);
            description.setPadding(dpPx(6), dpPx(8), dpPx(6), dpPx(8));
            inspectorOptions.addView(description);
        }
    }

    // ------------------------------------------------------ bulk / filtering

    /** Applies a bulk state change through each module's normal handler, so native and
     * inbuilt modules keep using their existing enable/disable paths. */
    private void setModulesEnabled(boolean enabled, boolean favoritesOnly) {
        int matched = 0;
        int changed = 0;
        for (UnifiedMod mod : allMods) {
            if (favoritesOnly && !isFavorite(mod)) continue;
            if (enabled && mod.requiresDirectEnable()) continue;
            matched++;
            if (mod.isEnabled() == enabled) continue;
            mod.applyEnabled(enabled);
            changed++;
            if (callback != null) callback.onModToggled(mod.getStableKey(), enabled);
        }
        if (favoritesOnly && matched == 0) {
            Toast.makeText(activity, R.string.mod_menu_bulk_no_favorites, Toast.LENGTH_SHORT).show();
        } else if (changed == 0) {
            Toast.makeText(activity, R.string.mod_menu_bulk_no_changes, Toast.LENGTH_SHORT).show();
        } else if (favoritesOnly) {
            Toast.makeText(activity, activity.getString(R.string.mod_menu_bulk_favorites_enabled, changed), Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(activity, activity.getString(R.string.mod_menu_bulk_all_disabled, changed), Toast.LENGTH_SHORT).show();
        }
        applyFilters();
        UnifiedMod selected = findSelectedMod();
        if (selected != null) updateInspectorHeader(selected);
    }

    private void setupFilterButtons() {
        filterAll.setOnClickListener(v -> setModuleFilter(ModuleFilter.ALL));
        filterFavorites.setOnClickListener(v -> setModuleFilter(ModuleFilter.FAVORITES));
        filterEnabled.setOnClickListener(v -> setModuleFilter(ModuleFilter.ENABLED));
        updateFilterButtons();
    }

    private void setModuleFilter(ModuleFilter filter) {
        activeFilter = filter;
        if (section != Section.MODULES) {
            showModulesSection();
        } else {
            updateFilterButtons();
        }
        applyFilters();
    }

    private void applyFilters() {
        filteredMods.clear();
        String query = searchInput != null ? searchInput.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        List<UnifiedMod> favorites = new ArrayList<>();
        List<UnifiedMod> others = new ArrayList<>();
        for (UnifiedMod mod : allMods) {
            if (!matchesActiveFilter(mod) || !matchesQuery(mod, query)) continue;
            if (isFavorite(mod)) favorites.add(mod); else others.add(mod);
        }
        java.util.Comparator<UnifiedMod> byName = (l, r) -> l.getName().compareToIgnoreCase(r.getName());
        favorites.sort(byName);
        others.sort(byName);
        filteredMods.addAll(favorites);
        filteredMods.addAll(others);

        if (adapter != null) adapter.updateMods(filteredMods, favoriteKeys);
        updateEmptyState();
        updateCounts();
    }

    private boolean matchesActiveFilter(UnifiedMod mod) {
        switch (activeFilter) {
            case FAVORITES: return isFavorite(mod);
            case ENABLED: return mod.isEnabled();
            case ALL:
            default: return true;
        }
    }

    private boolean matchesQuery(UnifiedMod mod, String query) {
        if (query.isEmpty()) return true;
        String searchText = (safeString(mod.getName()) + " " + safeString(mod.getDescription()) + " "
                + safeString(mod.getId()) + " " + safeString(mod.getModId()) + " "
                + safeString(mod.getGroupName()) + " " + safeString(mod.getGroupId())).toLowerCase(Locale.ROOT);
        return searchText.contains(query);
    }

    private boolean isFavorite(UnifiedMod mod) {
        return favoriteKeys.contains(mod.getStableKey());
    }

    private String safeString(String value) {
        return value != null ? value : "";
    }

    private void updateFilterButtons() {
        updateRail();
        updateSectionTitle();
    }

    private void updateSectionTitle() {
        if (sectionTitle == null) return;
        int res;
        switch (activeFilter) {
            case FAVORITES: res = R.string.mod_menu_favorites; break;
            case ENABLED: res = R.string.mod_menu_filter_enabled; break;
            case ALL:
            default: res = R.string.mod_menu_modules; break;
        }
        sectionTitle.setText(res);
    }


    /** Refreshes the rail counters (all / favorites / enabled) without touching the grid. */
    private void updateCounts() {
        int enabled = 0, fav = 0;
        for (UnifiedMod mod : allMods) {
            if (mod.isEnabled()) enabled++;
            if (isFavorite(mod)) fav++;
        }
        setRailCount(filterAll, allMods.size());
        setRailCount(filterFavorites, fav);
        setRailCount(filterEnabled, enabled);
    }

    private void loadMods() {
        allMods.clear();
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        favoriteKeys.clear();
        favoriteKeys.addAll(manager.getFavoriteModKeys());
        allMods.addAll(InbuiltModuleProvider.load(activity));
        applyFilters();
        UnifiedMod selected = findSelectedMod();
        if (selected == null) selectedKey = null;
        updateInspectorHeader(selected);
    }

    private void updateEmptyState() {
        if (emptyState != null) emptyState.setVisibility(filteredMods.isEmpty() ? View.VISIBLE : View.GONE);
        if (emptyStateText != null) {
            String query = searchInput != null ? searchInput.getText().toString().trim() : "";
            if (!query.isEmpty()) emptyStateText.setText(R.string.mod_menu_no_matches);
            else if (activeFilter == ModuleFilter.FAVORITES) emptyStateText.setText(R.string.mod_menu_no_favorites);
            else emptyStateText.setText(R.string.mod_menu_no_mods);
        }
    }

    public void refreshMods() {
        loadMods();
    }

    private int dpPx(int dp) {
        return Math.round(dp * activity.getResources().getDisplayMetrics().density);
    }

    private void buzz() {
        if (overlayView != null && InbuiltModManager.getInstance(activity).isHapticsEnabled()) {
            overlayView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                    android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        }
    }

    /** Module options sit in a side panel so the game stays visible while tuning. */
    private void applySidePanel() {
        View container = overlayView.findViewById(R.id.mod_menu_container);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) container.getLayoutParams();
        lp.width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.52f);
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.setMargins(dpPx(24), dpPx(8), dpPx(24), dpPx(8));
        lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        container.setLayoutParams(lp);
        applyRailMode(true);
    }

    /** Share of the screen, lifted to a readable minimum, capped at a maximum and kept off the screen edges. */
    private static float fitPanel(float screenDp, float fraction, int minDp, int maxDp) {
        float size = Math.max(screenDp * fraction, minDp);
        size = Math.min(size, maxDp);
        return Math.min(size, screenDp - 2 * PANEL_EDGE_DP);
    }

    /** Floating glass window (default) or a compact side panel that keeps the game visible. */
    private void applyPanelMode() {
        if (overlayView == null) return;
        View container = overlayView.findViewById(R.id.mod_menu_container);
        if (container == null) return;
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        boolean compact = InbuiltModManager.getInstance(activity).isCompactPanel();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) container.getLayoutParams();
        int panelWidthDp;
        if (compact) {
            lp.width = (int) (dm.widthPixels * 0.62f);
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.setMargins(dpPx(24), dpPx(8), dpPx(24), dpPx(8));
            lp.gravity = (InbuiltModManager.getInstance(activity).isHandleOnRight() ? Gravity.END : Gravity.START)
                    | Gravity.CENTER_VERTICAL;
            panelWidthDp = (int) (lp.width / dm.density);
        } else {
            float screenWdp = dm.widthPixels / dm.density;
            float screenHdp = dm.heightPixels / dm.density;
            panelWidthDp = Math.round(fitPanel(screenWdp, PANEL_WIDTH_FRACTION, PANEL_MIN_WIDTH_DP, PANEL_MAX_WIDTH_DP));
            int panelHeightDp = Math.round(fitPanel(screenHdp, PANEL_HEIGHT_FRACTION, PANEL_MIN_HEIGHT_DP, PANEL_MAX_HEIGHT_DP));
            lp.width = dpPx(panelWidthDp);
            lp.height = dpPx(panelHeightDp);
            lp.setMargins(0, 0, 0, 0);
            lp.gravity = Gravity.CENTER;
        }
        container.setLayoutParams(lp);

        boolean narrowRail = panelWidthDp < RAIL_NARROW_BELOW_DP;
        applyRailMode(narrowRail);
        contentWidthDp = panelWidthDp - (narrowRail ? 53 : 157);
        applyGridColumns();
    }

    /** Only the black glass fades; text, icons and controls stay crisp and no offscreen layer is needed. */
    private void applyMenuOpacity() {
        if (overlayView == null) return;
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer == null || menuContainer.getBackground() == null) return;
        int opacity = InbuiltModManager.getInstance(activity).getModMenuOpacity();
        int alpha = Math.round(255f * (opacity / 100f) * PANEL_MAX_ALPHA);
        menuContainer.getBackground().mutate().setAlpha(Math.max(0, Math.min(255, alpha)));
    }

    public void hide() {
        if (!isShowing || overlayView == null) return;

        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorMode(false);
            overlayManager.setHudEditorSelectionListener(null);
        }

        final View viewToRemove = overlayView;
        Runnable performHide = () -> handler.post(() -> {
            try {
                if (wmParams != null && windowManager != null) {
                    windowManager.removeView(viewToRemove);
                } else {
                    ViewGroup rootView = activity.findViewById(android.R.id.content);
                    if (rootView != null) rootView.removeView(viewToRemove);
                }
            } catch (Exception ignored) {}
            if (overlayView == viewToRemove) overlayView = null;
            isShowing = false;
        });

        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer != null && menuContainer.getVisibility() == View.VISIBLE) {
            if (!motion.close(overlayView, menuContainer, originOnScreen(), originRadius(), performHide)) {
                // Could not fold into the logo: plain fade out.
                animateMenuExit(menuContainer, performHide);
                overlayView.animate().alpha(0f).setDuration(180).start();
            }
        } else {
            motion.cancel();
            performHide.run();
            overlayView.animate().alpha(0f).setDuration(180).start();
        }
        if (callback != null) callback.onHandleSettingsChanged();
    }

    public boolean isShowing() {
        return isShowing;
    }
}

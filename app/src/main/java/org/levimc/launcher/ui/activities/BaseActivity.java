package org.levimc.launcher.ui.activities;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import org.levimc.launcher.R;
import org.levimc.launcher.ui.animation.ThemeCrossfade;
import org.levimc.launcher.ui.views.HubScene;
import org.levimc.launcher.ui.views.HubStage;
import org.levimc.launcher.util.PersonalizationManager;
import org.levimc.launcher.util.ThemeManager;

import java.util.Locale;

/** Shared launcher shell: brand header, wallpaper scene and the existing bottom tab bar. */
public class BaseActivity extends AppCompatActivity {
    private int appliedThemeGeneration = -1;
    private int appliedPersonalizationGeneration = -1;
    private boolean shellInjected = false;
    /** Set when onResume decided to rebuild this screen. */
    protected boolean recreating = false;
    private boolean personalizationPreDrawScheduled = false;
    private boolean personalizationAppliedBeforeFirstDraw = false;

    @Override
    protected void attachBaseContext(Context newBase) {
        SharedPreferences prefs = newBase.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String languageCode = prefs.getString("language", Locale.getDefault().toLanguageTag());
        Locale locale = Locale.forLanguageTag(languageCode);
        Locale.setDefault(locale);
        Resources res = newBase.getResources();
        Configuration config = new Configuration(res.getConfiguration());
        config.setLocale(locale);
        super.attachBaseContext(newBase.createConfigurationContext(config));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        ThemeManager themeManager = new ThemeManager(this);
        themeManager.applyTheme();
        appliedThemeGeneration = ThemeManager.getThemeChangeGeneration();
        appliedPersonalizationGeneration = PersonalizationManager.getChangeGeneration();
        super.onCreate(savedInstanceState);
        registerTopLevelBackHandler();
        hideSystemUI();
        getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(
                visibility -> getWindow().getDecorView().post(this::hideSystemUI));
    }

    @Override
    public void setContentView(int layoutResID) {
        View contentView = LayoutInflater.from(this).inflate(layoutResID, null);
        wrapWithAppShell(contentView);
    }

    @Override
    public void setContentView(View view) {
        wrapWithAppShell(view);
    }

    @Override
    public void setContentView(View view, ViewGroup.LayoutParams params) {
        wrapWithAppShell(view);
    }

    private void wrapWithAppShell(View contentView) {
        if (shouldSkipNavBar()) {
            super.setContentView(contentView);
            applyPersonalizationBeforeFirstDraw();
            return;
        }

        View wrapper = LayoutInflater.from(this).inflate(R.layout.nav_bar, null, false);
        FrameLayout hubContent = wrapper.findViewById(R.id.hub_content);
        boolean glassHubScreen = usesGlassHubPanel();
        if (glassHubScreen) {
            HubScene.Glass panel = new HubScene.Glass(this, null);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setClipToPadding(false);
            panel.addView(contentView, new LinearLayout.LayoutParams(-1, -1));
            int inset = dp(16);
            FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(-1, -1);
            panelParams.setMargins(inset, dp(8), inset, dp(8));
            hubContent.addView(panel, panelParams);
        } else {
            hubContent.addView(contentView, new ViewGroup.LayoutParams(-1, -1));
        }

        if (new PersonalizationManager(this).hasBackgroundImage()) {
            wrapper.findViewById(R.id.hub_scene).setVisibility(View.GONE);
        }

        boolean land = this instanceof MainActivity
                || this instanceof InstancesActivity
                || this instanceof SettingsActivity
                || this instanceof AccountsActivity
                || this instanceof AboutActivity;
        boolean grid = land || this instanceof ContentListActivity
                || this instanceof QuickLaunchActivity || this instanceof AboutActivity;
        if (this instanceof MainActivity) {
            wrapper.findViewById(R.id.hub_scene).setTag("home");
        } else if (!land) {
            wrapper.findViewById(R.id.hub_scene).setTag("bare");
        }

        if (!grid) {
            if (glassHubScreen) {
                // Reserve room for the shared header and the unchanged bottom navigation.
                hubContent.setPadding(0, dp(94), 0, dp(100));
            } else {
                hubContent.setPadding(0, dp(52), 0, dp(54));
            }
        }

        wrapper.findViewById(R.id.hub_bg).setOnClickListener(v -> {
            View pick = findViewById(R.id.btn_change_bg);
            if (pick != null) pick.performClick();
            else openTopLevelScreen(SettingsActivity.class);
        });
        wrapper.findViewById(R.id.nav_app_name).setOnClickListener(
                v -> startActivity(new Intent(this, AboutActivity.class)));

        super.setContentView(grid ? new HubStage(this, wrapper) : wrapper);
        shellInjected = true;
        setupBottomNavigation();
        applyPersonalizationBeforeFirstDraw();
    }

    private void applyPersonalizationBeforeFirstDraw() {
        if (personalizationAppliedBeforeFirstDraw) {
            applyPersonalization();
            return;
        }
        if (personalizationPreDrawScheduled) return;

        View root = findViewById(android.R.id.content);
        if (root == null) {
            applyPersonalization();
            return;
        }

        ViewTreeObserver observer = root.getViewTreeObserver();
        if (!observer.isAlive()) {
            applyPersonalization();
            personalizationAppliedBeforeFirstDraw = true;
            return;
        }

        personalizationPreDrawScheduled = true;
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver currentObserver = root.getViewTreeObserver();
                if (currentObserver.isAlive()) currentObserver.removeOnPreDrawListener(this);
                personalizationPreDrawScheduled = false;
                personalizationAppliedBeforeFirstDraw = true;
                if (!isFinishing() && !isDestroyed()) applyPersonalization();
                return true;
            }
        });
    }

    private void applyPersonalization() {
        new PersonalizationManager(this).applyToActivity(this);
    }

    protected boolean shouldSkipNavBar() {
        return false;
    }

    /** Only launcher destinations still using the glass wrapper need an extra glass panel. */
    private boolean usesGlassHubPanel() {
        return this instanceof CustomFlatWorldActivity;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void setupBottomNavigation() {
        bindBottomTab(R.id.nav_tab_launch, MainActivity.class);
        bindBottomTab(R.id.nav_tab_instances, InstancesActivity.class);
        bindBottomTab(R.id.nav_tab_settings, SettingsActivity.class);
        bindBottomTab(R.id.nav_tab_about, AboutActivity.class);
        bindBottomTab(R.id.nav_tab_account, AccountsActivity.class);

        int active = this instanceof InstancesActivity ? R.id.nav_tab_instances
                : this instanceof SettingsActivity ? R.id.nav_tab_settings
                : this instanceof AboutActivity ? R.id.nav_tab_about
                : this instanceof AccountsActivity ? R.id.nav_tab_account
                : R.id.nav_tab_launch;
        View selected = findViewById(active);
        if (selected != null) {
            selected.setBackgroundResource(R.drawable.hub_green);
            if (selected instanceof android.widget.TextView) {
                ((android.widget.TextView) selected).setTextColor(0xFF040E04);
            }
        }
    }

    private void bindBottomTab(int tabId, Class<? extends android.app.Activity> target) {
        View tab = findViewById(tabId);
        if (tab == null) return;
        tab.setOnClickListener(v -> {
            if (target.isInstance(this)) return;
            openTopLevelScreen(target);
            if (!isTopLevelTab()) finish();
        });
    }

    private boolean isTopLevelTab() {
        return this instanceof MainActivity
                || this instanceof InstancesActivity
                || this instanceof SettingsActivity
                || this instanceof AccountsActivity
                || this instanceof AboutActivity;
    }

    private void openTopLevelScreen(Class<? extends android.app.Activity> target) {
        Intent intent = new Intent(this, target);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(intent);
    }

    private void registerTopLevelBackHandler() {
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (shellInjected && isTopLevelTab() && !(BaseActivity.this instanceof MainActivity)) {
                    openTopLevelScreen(MainActivity.class);
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
                setEnabled(true);
            }
        });
    }

    /** Kept for existing screen callers; the bottom bar is highlighted centrally on shell creation. */
    protected void setActiveNavTab(int activeTabId) {
        // Intentionally centralized in setupBottomNavigation().
    }

    /** Runs {@code action} once a view has dimensions, before its first visible frame. */
    protected static void runWhenLaidOut(final View view, final Runnable action) {
        if (androidx.core.view.ViewCompat.isLaidOut(view) && !view.isLayoutRequested()) {
            action.run();
            return;
        }
        view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                      int oldLeft, int oldTop, int oldRight, int oldBottom) {
                v.removeOnLayoutChangeListener(this);
                action.run();
            }
        });
    }

    @Override
    protected void onPostCreate(@Nullable Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        ThemeCrossfade.playIfPending(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        int currentGen = ThemeManager.getThemeChangeGeneration();
        int currentPGen = PersonalizationManager.getChangeGeneration();
        if (appliedThemeGeneration != currentGen) {
            appliedThemeGeneration = currentGen;
            appliedPersonalizationGeneration = currentPGen;
            recreating = true;
            recreate();
            return;
        }
        if (appliedPersonalizationGeneration != currentPGen) {
            appliedPersonalizationGeneration = currentPGen;
            // Recreate rather than repaint: the island scene and the glass panels depend on the wallpaper.
            recreating = true;
            recreate();
            return;
        }
        hideSystemUI();
    }

    @Override
    protected void onPause() {
        hideSystemUI();
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        getDelegate().applyDayNight();
        hideSystemUI();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    protected void hideSystemUI() {
        View decorView = getWindow().getDecorView();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = decorView.getWindowInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        }
        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void noScreenTransition() {
        overridePendingTransition(0, 0);
    }

    @Override
    public void finish() {
        super.finish();
        noScreenTransition();
    }

    @Override
    public void startActivity(Intent intent) {
        super.startActivity(intent);
        noScreenTransition();
    }

    @Override
    public void startActivity(Intent intent, @Nullable Bundle options) {
        super.startActivity(intent, options);
        noScreenTransition();
    }

    @Override
    public void startActivityForResult(Intent intent, int requestCode, @Nullable Bundle options) {
        super.startActivityForResult(intent, requestCode, options);
        noScreenTransition();
    }

    @Override
    public void finishAfterTransition() {
        super.finishAfterTransition();
        noScreenTransition();
    }
}

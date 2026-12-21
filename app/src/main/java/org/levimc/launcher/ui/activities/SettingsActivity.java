package org.levimc.launcher.ui.activities;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.switchmaterial.SwitchMaterial;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import org.levimc.launcher.R;
import org.levimc.launcher.core.crash.CrashReporter;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.animation.PillMotion;
import org.levimc.launcher.ui.views.PillIndicatorView;
import org.levimc.launcher.util.LanguageManager;
import org.levimc.launcher.util.PermissionsHandler;
import org.levimc.launcher.util.PersonalizationManager;
import org.levimc.launcher.util.ThemeManager;

public class SettingsActivity extends BaseActivity {

    private PermissionsHandler permissionsHandler;
    private ActivityResultLauncher<Intent> permissionResultLauncher;

    private PersonalizationManager personalizationManager;
    private LinearLayout colorGridContainer;
    private LinearLayout moreColorsContainer;
    private boolean moreExpanded = false;
    private boolean themeSwitching = false;
    private ValueAnimator themePillAnim;
    private int swatchPopColor = 0;
    private boolean swatchPopPending = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        org.levimc.launcher.ui.views.HubScene.Glass designPanel = findViewById(R.id.section_personalize);
        org.levimc.launcher.ui.views.HubScene.Glass launcherPanel = findViewById(R.id.section_basic);
        if (designPanel != null) designPanel.radius = 44f;
        if (launcherPanel != null) launcherPanel.radius = 44f;
        org.levimc.launcher.util.PersonalizationManager hub = new org.levimc.launcher.util.PersonalizationManager(this);
        androidx.activity.result.ActivityResultLauncher<String[]> picker = registerForActivityResult(
                new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), uri -> {
                    if (uri != null) new Thread(() -> { if (hub.setBackgroundMedia(uri, this)) runOnUiThread(this::recreate); }).start();
                });
        findViewById(R.id.hub_bg_pick).setOnClickListener(v -> picker.launch(new String[]{"image/*", "video/*"}));
        findViewById(R.id.hub_bg_reset).setOnClickListener(v -> { hub.clearBackgroundImage(); recreate(); });
        android.widget.SeekBar dim = findViewById(R.id.hub_dim);
        int dimPercent = Math.max(0, Math.min(dim.getMax(), 100 - hub.getBackgroundImageBrightness()));
        dim.setProgress(dimPercent);
        TextView dimValue = findViewById(R.id.hub_dim_value);
        if (dimValue != null) dimValue.setText(dimPercent + "%");
        dim.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar b, int value, boolean user) {
                if (dimValue != null) dimValue.setText(value + "%");
            }
            public void onStartTrackingTouch(android.widget.SeekBar b) {}
            public void onStopTrackingTouch(android.widget.SeekBar b) {
                hub.setBackgroundImageBrightness(100 - b.getProgress());
                recreate();
            }
        });

        DynamicAnim.applyPressScaleRecursively(findViewById(android.R.id.content));

        setupNavBar();

        personalizationManager = new PersonalizationManager(this);

        permissionsHandler = PermissionsHandler.getInstance();
        permissionResultLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (permissionsHandler != null) {
                        permissionsHandler.onActivityResult(result.getResultCode(), result.getData());
                    }
                }
        );
        permissionsHandler.setActivity(this, permissionResultLauncher);

        setupBasicSection();
        setupPersonalizeSection();
        View aboutRow = findViewById(R.id.about_nobiam_row);
        if (aboutRow != null) {
            aboutRow.setOnClickListener(v -> startActivity(new Intent(this, AboutActivity.class)));
        }
    }

    private void setupBasicSection() {
        LanguageManager languageManager = new LanguageManager(this);
        FeatureSettings fs = FeatureSettings.getInstance();

        String[] languageOptions = {
                getString(R.string.english),
                getString(R.string.chinese),
                getString(R.string.russian),
                getString(R.string.indonesian),
                getString(R.string.spanish),
                getString(R.string.portuguese),
                getString(R.string.french),
                getString(R.string.japanese),
                getString(R.string.hindi),
                getString(R.string.turkish),
                getString(R.string.vietnamese)
        };

        String currentCode = languageManager.getCurrentLanguage();
        int defaultIdx = switch (currentCode) {
            case "zh", "zh-CN" -> 1;
            case "ru" -> 2;
            case "idn" -> 3;
            case "es" -> 4;
            case "pt" -> 5;
            case "fr" -> 6;
            case "ja" -> 7;
            case "hi" -> 8;
            case "tr", "tr-TR" -> 9;
            case "vi" -> 10;
            default -> 0;
        };

        Spinner languageSpinner = findViewById(R.id.language_spinner);
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(this, R.layout.spinner_hub_item, languageOptions);
        langAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        languageSpinner.setAdapter(langAdapter);
        languageSpinner.setPopupBackgroundResource(R.drawable.bg_popup_menu_rounded);
        languageSpinner.setSelection(defaultIdx);
        languageSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String code = switch (position) {
                    case 1 -> "zh-CN";
                    case 2 -> "ru";
                    case 3 -> "idn";
                    case 4 -> "es";
                    case 5 -> "pt";
                    case 6 -> "fr";
                    case 7 -> "ja";
                    case 8 -> "hi";
                    case 9 -> "tr";
                    case 10 -> "vi";
                    default -> "en";
                };
                if (!code.equals(languageManager.getCurrentLanguage())) {
                    languageManager.setAppLanguage(code);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        SwitchMaterial switchCrashUpload = findViewById(R.id.switch_crash_upload);
        switchCrashUpload.setChecked(fs.isCrashUploadEnabled());
        switchCrashUpload.setOnCheckedChangeListener((btn, checked) -> {
            fs.setCrashUploadEnabled(checked);
            CrashReporter.refreshCrashlyticsCollection(this);
        });

        SwitchMaterial switchManagedLogin = findViewById(R.id.switch_managed_login);
        switchManagedLogin.setChecked(fs.isLauncherManagedMcLoginEnabled());
        switchManagedLogin.setOnCheckedChangeListener((btn, checked) -> fs.setLauncherManagedMcLoginEnabled(checked));

        SwitchMaterial switchGameLanguage = findViewById(R.id.switch_game_language_ru);
        switchGameLanguage.setChecked(fs.isGameLanguageRussianEnabled());
        switchGameLanguage.setOnCheckedChangeListener((btn, checked) -> fs.setGameLanguageRussianEnabled(checked));

        tintLauncherSwitches(new PersonalizationManager(this).getAccentColor());
    }

    private void setupPersonalizeSection() {
        ThemeManager themeManager = new ThemeManager(this);

        View itemSystem = findViewById(R.id.theme_item_system);
        View itemLight = findViewById(R.id.theme_item_light);
        View itemDark = findViewById(R.id.theme_item_dark);

        refreshThemeSelectionUI();

        if (itemSystem != null && itemLight != null && itemDark != null) {
            itemSystem.setOnClickListener(v -> onThemeOptionClicked(ThemeManager.MODE_FOLLOW_SYSTEM));
            itemLight.setOnClickListener(v -> onThemeOptionClicked(ThemeManager.MODE_LIGHT));
            itemDark.setOnClickListener(v -> onThemeOptionClicked(ThemeManager.MODE_DARK));
        }

        setupColorPicker();
    }

    private View[] themeItems() {
        return new View[]{findViewById(R.id.theme_item_system),
                findViewById(R.id.theme_item_light), findViewById(R.id.theme_item_dark)};
    }

    private TextView[] themeTexts() {
        return new TextView[]{findViewById(R.id.theme_text_system),
                findViewById(R.id.theme_text_light), findViewById(R.id.theme_text_dark)};
    }

    private ImageView[] themeIcons() {
        return new ImageView[]{findViewById(R.id.theme_icon_system),
                findViewById(R.id.theme_icon_light), findViewById(R.id.theme_icon_dark)};
    }

    private void refreshThemeSelectionUI() {
        // "Follow system" has no button of its own here and looks like dark glass.
        boolean light = new ThemeManager(this).getCurrentMode() == ThemeManager.MODE_LIGHT;
        styleGlassOption(findViewById(R.id.theme_item_dark), findViewById(R.id.theme_text_dark), !light);
        styleGlassOption(findViewById(R.id.theme_item_light), findViewById(R.id.theme_text_light), light);
    }

    private void styleGlassOption(View item, TextView text, boolean selected) {
        if (item == null || text == null) return;
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(200);
        int accent = new PersonalizationManager(this).getAccentColor();
        pill.setColor(selected ? accent : 0x00000000);
        if (selected) pill.setStroke(1, Color.argb(80, Color.red(accent), Color.green(accent), Color.blue(accent)));
        item.setBackground(pill);
        text.setTextColor(selected ? new PersonalizationManager(this).getOnAccentColor(accent) : Color.WHITE);
        text.setTypeface(null, android.graphics.Typeface.BOLD);
    }


    /** Glides the pill to the tapped option, then applies the theme (which recreates the screen). */
    private void onThemeOptionClicked(int mode) {
        ThemeManager themeManager = new ThemeManager(this);
        if (mode == themeManager.getCurrentMode()) return;
        themeManager.setThemeMode(mode);
        recreate();
    }

    private void setupColorPicker() {
        LinearLayout row = findViewById(R.id.color_preset_grid);
        if (row == null) return;
        row.removeAllViews();
        row.setOrientation(LinearLayout.HORIZONTAL);
        int current = personalizationManager.hasCustomAccent()
                ? personalizationManager.getAccentColor() : PersonalizationManager.PRESET_COLORS[0];
        for (int color : PersonalizationManager.PRESET_COLORS) {
            View swatch = new View(this);
            android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(color);
            circle.setStroke(color == current ? 4 : 2, color == current ? Color.WHITE : 0x80FFFFFF);
            swatch.setBackground(circle);
            swatch.setContentDescription(String.format("#%06X", color & 0xFFFFFF));
            swatch.setOnClickListener(v -> {
                if (color == PersonalizationManager.PRESET_COLORS[0]) personalizationManager.clearAccentColor();
                else personalizationManager.setAccentColor(color);
                recreate();
            });
            // Sizes are in the 1610x720 design grid, like the XML layouts.
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(56, 56);
            size.setMarginStart(9);
            row.addView(swatch, size);
        }
    }


    /** Square cell whose height follows its (weighted) width, so swatches stay round at any screen size. */
    private static final class SquareCell extends FrameLayout {
        SquareCell(android.content.Context c) { super(c); }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int exact = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            super.onMeasure(exact, exact);
        }
    }

    private void setupMoreColorsToggle(int currentAccent) {
        View toggle = findViewById(R.id.more_colors_toggle);
        ImageView chevron = findViewById(R.id.more_colors_chevron);
        if (toggle == null || moreColorsContainer == null) return;

        boolean inMore = false;
        for (int c : PersonalizationManager.MORE_COLORS) if (c == currentAccent) { inMore = true; break; }
        if (inMore && !moreExpanded) moreExpanded = true;

        moreColorsContainer.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
        if (chevron != null) chevron.setRotation(moreExpanded ? 180f : 0f);

        toggle.setOnClickListener(v -> {
            moreExpanded = !moreExpanded;
            View panel = findViewById(R.id.section_personalize);
            if (panel instanceof ViewGroup) {
                android.transition.TransitionManager.beginDelayedTransition((ViewGroup) panel,
                        new android.transition.AutoTransition().setDuration(220));
            }
            moreColorsContainer.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
            if (chevron != null) chevron.animate().rotation(moreExpanded ? 180f : 0f).setDuration(180).start();
        });
    }

    private void buildColorGrid(LinearLayout container, int[] colors, int selectedColor) {
        container.removeAllViews();

        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (4 * density);
        int checkSize = (int) (16 * density);
        int columns = 8;

        for (int index = 0; index < colors.length; ) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setWeightSum(columns);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            for (int col = 0; col < columns && index < colors.length; col++, index++) {
                final int color = colors[index];
                boolean selected = color == selectedColor;

                SquareCell cell = new SquareCell(this);
                cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                cell.setPadding(pad, pad, pad, pad);

                View swatch = new View(this);
                swatch.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                GradientDrawable fill = new GradientDrawable();
                fill.setShape(GradientDrawable.OVAL);
                fill.setColor(color);
                if (selected) {
                    // Ring + gap + fill: reads as "selected" without a heavy outline.
                    GradientDrawable ring = new GradientDrawable();
                    ring.setShape(GradientDrawable.OVAL);
                    ring.setColor(Color.TRANSPARENT);
                    ring.setStroke((int) (2 * density), color);
                    LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{ring, fill});
                    int gap = (int) (4 * density);
                    layers.setLayerInset(1, gap, gap, gap, gap);
                    swatch.setBackground(layers);
                } else {
                    swatch.setBackground(fill);
                }
                cell.addView(swatch);

                if (selected) {
                    ImageView check = new ImageView(this);
                    FrameLayout.LayoutParams checkParams = new FrameLayout.LayoutParams(checkSize, checkSize);
                    checkParams.gravity = Gravity.CENTER;
                    check.setLayoutParams(checkParams);
                    check.setImageResource(R.drawable.ic_check);
                    check.setColorFilter(personalizationManager.getOnAccentColor(color));
                    cell.addView(check);
                    if (swatchPopPending && color == swatchPopColor) {
                        // The freshly chosen colour swells into place and its tick draws in after it.
                        cell.setScaleX(0.55f);
                        cell.setScaleY(0.55f);
                        cell.animate().scaleX(1f).scaleY(1f).setDuration(420)
                                .setInterpolator(new OvershootInterpolator(3f)).start();
                        check.setAlpha(0f);
                        check.setScaleX(0.3f);
                        check.setScaleY(0.3f);
                        check.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(110).setDuration(260)
                                .setInterpolator(new OvershootInterpolator(2.4f)).start();
                    }
                }

                cell.setClickable(true);
                cell.setFocusable(true);
                cell.setContentDescription(String.format("#%06X", color & 0xFFFFFF));
                cell.setOnClickListener(v -> {
                    swatchPopColor = color;
                    swatchPopPending = true;
                    personalizationManager.setAccentColor(color);
                    refreshColorPickerInPlace();
                });
                DynamicAnim.applyPressScale(cell);

                row.addView(cell);
            }
            // Keep the last, partial row aligned with the grid above it.
            container.addView(row);
        }
    }

    private void refreshColorPickerInPlace() {
        setupColorPicker();
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();

        pm.applyToActivity(this);

        refreshThemeSelectionUI();


        tintLauncherSwitches(accent);

        TextView navAppName = findViewById(R.id.nav_app_name);
        if (navAppName != null && accent != 0) {
            pm.applySolidAccentText(navAppName, accent);
        }

    }


    /** Keep the launcher toggles aligned with the selected accent and the reference switch treatment. */
    private void tintLauncherSwitches(int accent) {
        if (accent == 0) accent = PersonalizationManager.PRESET_COLORS[0];
        int[][] states = {{android.R.attr.state_checked}, {}};
        int checkedTrack = accent;
        int uncheckedTrack = 0xFF5B7084;
        int checkedThumb = 0xFF10220E;
        int uncheckedThumb = 0xFFF1F5F8;

        for (int id : new int[]{R.id.switch_game_language_ru, R.id.switch_managed_login, R.id.switch_crash_upload}) {
            SwitchMaterial toggle = findViewById(id);
            if (toggle != null) {
                toggle.setUseMaterialThemeColors(false);
                toggle.setThumbTintList(new ColorStateList(states, new int[]{checkedThumb, uncheckedThumb}));
                toggle.setTrackTintList(new ColorStateList(states, new int[]{checkedTrack, uncheckedTrack}));
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        setActiveNavTab(R.id.nav_tab_settings);
    }
    private void setupNavBar() {
        setActiveNavTab(R.id.nav_tab_settings);
        findViewById(R.id.nav_tab_settings).setOnClickListener(v -> {});
    }
}

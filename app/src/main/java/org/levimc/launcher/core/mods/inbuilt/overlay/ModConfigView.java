package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import java.util.function.IntConsumer;

import androidx.appcompat.app.AlertDialog;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;

import java.util.List;
import androidx.core.content.ContextCompat;

public class ModConfigView {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] SWATCHES = {0xFFFFFF, 0x7DB85A, 0x3EA6FF, 0x3EE6A0, 0xFFC857, 0xFF5A52, 0xFF6FD8, 0x000000};

    public static void render(Context c, ViewGroup container, UnifiedMod mod, Runnable onChanged) {
        render(c, container, mod, false, onChanged);
    }

    /** compact = the narrow quick-options column; the full options page uses the roomy variant. */
    public static void render(Context c, ViewGroup container, UnifiedMod mod, boolean compact, Runnable onChanged) {
        container.removeAllViews();
        List<UnifiedMod.ConfigEntry> configs = mod.getConfigEntries();
        java.util.Map<UnifiedMod.ConfigEntry, View> cards = new java.util.LinkedHashMap<>();
        Runnable dependencies = () -> {
            for (UnifiedMod.ConfigEntry cfg : cards.keySet()) {
                UnifiedMod.ConfigEntry parent = find(configs, cfg.dependsOn);
                if (parent != null) cards.get(cfg).setVisibility(isOn(parent.currentValue) ? View.VISIBLE : View.GONE);
            }
        };
        int[] titles = {R.string.mod_config_group_look, R.string.mod_config_group_behavior, R.string.mod_config_group_keys};
        boolean firstGroup = true;
        for (int group = 0; group < titles.length; group++) {
            LinearLayout panel = null;
            for (UnifiedMod.ConfigEntry cfg : configs) {
                // A dependent option stays in its parent's group.
                UnifiedMod.ConfigEntry parent = find(configs, cfg.dependsOn);
                if (groupOf(parent != null ? parent : cfg) != group) continue;
                if (panel == null) {
                    TextView title = text(c, c.getString(titles[group]).toUpperCase(java.util.Locale.getDefault()), 9, 0xFFA9B0C2);
                    title.setLetterSpacing(0.1f);
                    title.setPadding(dp(c, 4), dp(c, firstGroup ? (compact ? 6 : 10) : 14), 0, dp(c, 6));
                    container.addView(title);
                    firstGroup = false;
                    panel = new LinearLayout(c);
                    panel.setOrientation(LinearLayout.VERTICAL);
                    panel.setBackgroundResource(R.drawable.bg_hud_card);
                    panel.setDividerDrawable(ContextCompat.getDrawable(c, R.drawable.bg_hud_divider));
                    panel.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
                    container.addView(panel, new LinearLayout.LayoutParams(-1, -2));
                }
                LinearLayout card = new LinearLayout(c);
                card.setOrientation(LinearLayout.VERTICAL);
                int padX = dp(c, compact ? 10 : 14);
                int padY = dp(c, compact ? 5 : 7);
                card.setPadding(padX, padY, padX, padY);
                panel.addView(card, new LinearLayout.LayoutParams(-1, -2));
                cards.put(cfg, card);
                fill(c, card, mod, cfg, compact, () -> {
                    dependencies.run();
                    onChanged.run();
                });
            }
        }
        dependencies.run();
    }

    static void reset(UnifiedMod mod) {
        for (UnifiedMod.ConfigEntry cfg : mod.getConfigEntries()) {
            if (cfg.type != UnifiedMod.ConfigType.BUTTON && cfg.defaultValue != null && !cfg.defaultValue.isEmpty()) {
                mod.updateConfig(cfg, cfg.defaultValue);
            }
        }
    }

    private static void fill(Context c, LinearLayout card, UnifiedMod mod, UnifiedMod.ConfigEntry cfg, boolean compact, Runnable changed) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, compact ? 30 : 36));
        row.addView(text(c, cfg.displayName, compact ? 12 : 12.5f, 0xFFF2F4FA), new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(row);
        String value = cfg.currentValue.isEmpty() && cfg.defaultValue != null ? cfg.defaultValue : cfg.currentValue;
        java.util.function.Consumer<String> save = v -> {
            mod.updateConfig(cfg, v);
            changed.run();
        };
        switch (cfg.type) {
            case TOGGLE: {
                Switch toggle = new Switch(c);
                toggle.setChecked(isOn(value));
                toggle.setOnCheckedChangeListener((b, on) -> save.accept(on ? "true" : "false"));
                toggle.setThumbTintList(ContextCompat.getColorStateList(c, R.color.hud_switch_thumb));
                toggle.setTrackTintList(ContextCompat.getColorStateList(c, R.color.hud_switch_track));
                row.addView(toggle);
                card.setOnClickListener(v -> toggle.toggle());
                break;
            }
            case SLIDER_INT:
            case SLIDER_FLOAT: {
                boolean real = cfg.type == UnifiedMod.ConfigType.SLIDER_FLOAT;
                float min = parseFloatSafe(cfg.minValue, 0f);
                float max = parseFloatSafe(cfg.maxValue, real ? 1f : 100f);
                int steps = real ? 100 : Math.round(max - min);
                float current = parseFloatSafe(value, min);
                int start = real ? Math.round((current - min) / (max - min) * steps) : Math.round(current - min);
                TextView shown = text(c, "", compact ? 11 : 12, 0xFFA9D68B);
                shown.setBackgroundResource(R.drawable.bg_hud_chip);
                shown.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
                row.addView(shown);
                SeekBar bar = new SeekBar(c);
                bar.setMax(steps);
                bar.setProgress(start);
                IntConsumer label = p -> shown.setText(real
                        ? String.format("%.2f", min + (max - min) * p / steps) : String.valueOf(Math.round(min) + p));
                label.accept(bar.getProgress());
                // Preview at most 10 times a second; the last value is always applied.
                final boolean[] queued = {false};
                Runnable apply = () -> {
                    queued[0] = false;
                    int p = bar.getProgress();
                    save.accept(real ? String.valueOf(min + (max - min) * p / steps) : String.valueOf(Math.round(min) + p));
                };
                card.addView(bar);
                addSteppers(bar, 1, compact ? 30 : 34, p -> {
                    label.accept(p);
                    if (!queued[0]) {
                        queued[0] = true;
                        MAIN.postDelayed(apply, 100);
                    }
                });
                break;
            }
            case RADIO: {
                String[] options = cfg.minValue != null ? cfg.minValue.split(",") : new String[0];
                LinearLayout segments = new LinearLayout(c);
                boolean vertical = options.length > 4 || (compact && options.length > 2);
                segments.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
                segments.setBackgroundResource(R.drawable.bg_hud_segment_track);
                segments.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
                Runnable paint = () -> {
                    int selected = parseIntSafe(cfg.currentValue, parseIntSafe(cfg.defaultValue, 0));
                    for (int i = 0; i < segments.getChildCount(); i++) {
                        TextView item = (TextView) segments.getChildAt(i);
                        item.setBackgroundResource(i == selected ? R.drawable.bg_hud_segment_selected : 0);
                        item.setTextColor(i == selected ? 0xFFA9D68B : 0xFFB5BBCC);
                    }
                };
                for (int i = 0; i < options.length; i++) {
                    final String index = String.valueOf(i);
                    TextView item = text(c, options[i], compact ? 11 : 12, 0xFFB5BBCC);
                    item.setGravity(android.view.Gravity.CENTER);
                    item.setSingleLine(true);
                    item.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    item.setOnClickListener(v -> {
                        save.accept(index);
                        paint.run();
                    });
                    LinearLayout.LayoutParams lp = vertical
                            ? new LinearLayout.LayoutParams(-1, dp(c, 32)) : new LinearLayout.LayoutParams(0, dp(c, 32), 1);
                    segments.addView(item, lp);
                }
                paint.run();
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-1, -2);
                segLp.topMargin = dp(c, 4);
                card.addView(segments, segLp);
                break;
            }
            case COLOR: {
                int parsed = Color.WHITE;
                try { parsed = Color.parseColor(value); } catch (Exception ignored) {}
                final int[] color = {parsed};
                EditText hex = new EditText(c);
                hex.setSingleLine(true);
                hex.setTextSize(12);
                hex.setTextColor(0xFFF2F4FA);
                hex.setText(String.format("#%08X", parsed));
                hex.setBackgroundResource(R.drawable.bg_hud_search);
                hex.setPadding(dp(c, 8), dp(c, 5), dp(c, 8), dp(c, 5));
                hex.setTypeface(android.graphics.Typeface.MONOSPACE);
                row.addView(hex, new LinearLayout.LayoutParams(dp(c, compact ? 96 : 110), -2));
                IntConsumer pick = next -> {
                    color[0] = next;
                    save.accept(String.format("#%08X", next));
                };
                LinearLayout swatches = new LinearLayout(c);
                for (int rgb : SWATCHES) {
                    View dot = new View(c);
                    android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
                    circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                    circle.setColor(0xFF000000 | rgb);
                    circle.setStroke(dp(c, 1), 0x66FFFFFF);
                    dot.setBackground(circle);
                    dot.setOnClickListener(v -> {
                        pick.accept((color[0] & 0xFF000000) | rgb);
                        hex.setText(String.format("#%08X", color[0]));
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(c, compact ? 20 : 24), 1);
                    lp.setMargins(dp(c, 3), dp(c, 4), dp(c, 3), dp(c, 4));
                    swatches.addView(dot, lp);
                }
                card.addView(swatches);
                hex.setOnEditorActionListener((v, action, event) -> {
                    try { pick.accept(Color.parseColor(hex.getText().toString().trim())); } catch (Exception ignored) {}
                    return false;
                });
                card.addView(text(c, c.getString(R.string.mod_config_opacity), 10.5f, 0xFFA9B0C2));
                SeekBar alpha = new SeekBar(c);
                alpha.setMax(255);
                alpha.setProgress(Color.alpha(parsed));
                card.addView(alpha);
                addSteppers(alpha, 5, compact ? 30 : 34, p -> {
                    pick.accept((color[0] & 0x00FFFFFF) | (p << 24));
                    hex.setText(String.format("#%08X", color[0]));
                });
                break;
            }
            case KEYBIND: {
                TextView key = button(c, getKeyName(c, parseIntSafe(value, 0)));
                key.setOnClickListener(v -> {
                    AlertDialog dialog = new AlertDialog.Builder(c, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                            .setTitle(cfg.displayName).setMessage(R.string.mod_config_press_any_key)
                            .setNegativeButton(R.string.cancel, null).create();
                    dialog.setOnKeyListener((d, code, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (code != KeyEvent.KEYCODE_BACK) {
                            key.setText(getKeyName(c, code));
                            save.accept(String.valueOf(code));
                        }
                        dialog.dismiss();
                        return true;
                    });
                    dialog.show();
                    if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawableResource(R.drawable.bg_hud_popup);
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFFA9D68B);
                });
                row.addView(key, new LinearLayout.LayoutParams(-2, dp(c, 40)));
                break;
            }
            case TEXT: {
                EditText input = new EditText(c);
                input.setText(value);
                input.setTextSize(12.5f);
                input.setTextColor(0xFFF2F4FA);
                input.setBackgroundResource(R.drawable.bg_hud_search);
                input.setPadding(dp(c, 10), dp(c, 7), dp(c, 10), dp(c, 7));
                final Runnable[] pending = {null};
                input.addTextChangedListener(new android.text.TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
                    @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
                    @Override public void afterTextChanged(android.text.Editable s) {
                        if (pending[0] != null) MAIN.removeCallbacks(pending[0]);
                        String typed = s.toString();
                        pending[0] = () -> save.accept(typed);
                        MAIN.postDelayed(pending[0], 300);
                    }
                });
                card.addView(input);
                break;
            }
            case BUTTON: {
                row.removeAllViews();
                TextView action = button(c, cfg.displayName);
                action.setBackgroundResource(R.drawable.bg_hud_pill_on);
                action.setTextColor(0xFFA9D68B);
                action.setOnClickListener(v -> save.accept("true"));
                row.addView(action, new LinearLayout.LayoutParams(-1, dp(c, 36)));
                break;
            }
        }
    }

    /** Wraps a SeekBar as [−][bar][+]; the callback gets every change made by the user. */
    static void addSteppers(SeekBar bar, int step, IntConsumer onUser) {
        addSteppers(bar, step, 36, onUser);
    }

    static void addSteppers(SeekBar bar, int step, int sizeDp, IntConsumer onUser) {
        Context c = bar.getContext();
        ViewGroup parent = (ViewGroup) bar.getParent();
        int at = parent.indexOfChild(bar);
        parent.removeViewAt(at);
        bar.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        bar.setProgressTintList(ColorStateList.valueOf(0xFF7DB85A));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFA9D68B));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x40FFFFFF));
        LinearLayout row = new LinearLayout(c);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        for (int sign : new int[]{-1, 1}) {
            TextView key = button(c, sign < 0 ? "−" : "+");
            key.setPadding(0, 0, 0, 0);
            key.setOnClickListener(v -> {
                bar.setProgress(bar.getProgress() + sign * step);
                onUser.accept(bar.getProgress());
            });
            row.addView(key, new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        }
        row.addView(bar, 1, new LinearLayout.LayoutParams(0, -2, 1));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { if (fromUser) onUser.accept(p); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(row, at, new LinearLayout.LayoutParams(-1, -2));
    }

    private static int groupOf(UnifiedMod.ConfigEntry cfg) {
        switch (cfg.type) {
            case SLIDER_INT: case SLIDER_FLOAT: case COLOR: return 0;
            case KEYBIND: return 2;
            default: return 1;
        }
    }

    private static UnifiedMod.ConfigEntry find(List<UnifiedMod.ConfigEntry> list, String key) {
        if (key == null || key.isEmpty()) return null;
        for (UnifiedMod.ConfigEntry e : list) if (e.key.equals(key)) return e;
        return null;
    }

    private static boolean isOn(String v) { return "true".equalsIgnoreCase(v) || "1".equals(v); }

    private static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    private static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    private static TextView button(Context c, String s) {
        TextView t = text(c, s, 12, 0xFFF2F4FA);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        t.setBackgroundResource(R.drawable.bg_hud_btn);
        return t;
    }

    private static String getKeyName(Context context, int keyCode) {
        String keyLabel = KeyEvent.keyCodeToString(keyCode);
        if (keyLabel != null && keyLabel.startsWith("KEYCODE_")) {
            keyLabel = keyLabel.substring(8);
        }
        return keyLabel != null ? keyLabel : context.getString(R.string.mod_config_key_unknown);
    }

    private static int parseIntSafe(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return fallback; }
    }

    private static float parseFloatSafe(String s, float fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try { return Float.parseFloat(s); } catch (NumberFormatException e) { return fallback; }
    }

}

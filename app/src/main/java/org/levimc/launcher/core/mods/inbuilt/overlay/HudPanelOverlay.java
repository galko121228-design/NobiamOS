package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import org.levimc.launcher.R;
import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.minecraft.MinecraftLauncher;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.FpsMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NetStatsMod;
import org.levimc.launcher.preloader.PreloaderInput;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;

/**
 * One liquid-glass HUD panel: player head + nickname | ping | FPS | CPS.
 *
 * It replaces the three separate chips. The old mods keep their toggles: each of
 * {@link ModIds#NET_STATS}, {@link ModIds#FPS_DISPLAY} and {@link ModIds#CPS_DISPLAY} now shows or
 * hides its own cell, and the panel disappears when none of them is on. Position, size and opacity
 * are stored under {@link ModIds#HUD_PANEL}.
 */
public class HudPanelOverlay {
    private static final String TAG = "HudPanelOverlay";
    private static final int TICK_MS = 100;          // CPS refresh
    private static final int SLOW_EVERY = 5;         // FPS / ping refresh = every 5th tick
    private static final long CPS_WINDOW_MS = 1000L;
    private static final float DRAG_THRESHOLD = 10f;
    private static final int ICON_COLOR = 0xFFEBF2FF;
    private static final int MUTED = 0xFF96A0B8;

    private static final class Cell {
        final String modId;
        boolean enabled;
        View group;
        ImageView icon;
        TextView value;
        String lastText;
        int lastColor;

        Cell(String modId) {
            this.modId = modId;
        }
    }

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;
    private final Cell ping = new Cell(ModIds.NET_STATS);
    private final Cell fps = new Cell(ModIds.FPS_DISPLAY);
    private final Cell cps = new Cell(ModIds.CPS_DISPLAY);
    private final float[] netStats = new float[NetStatsMod.STATS_SIZE];
    private final ArrayDeque<Long> clickTimes = new ArrayDeque<>();

    private LinearLayout overlayView;
    private LiquidGlassDrawable glass;
    private TextView nickView;
    private GlassBackdrop backdrop;
    private WindowManager.LayoutParams wmParams;
    private boolean isShowing;
    private boolean visible;
    private boolean isHudEditorMode;
    private Runnable pendingShowRunnable;
    private int tickCount;

    private boolean fpsReady, fpsInitQueued, netReady, netInitQueued;

    private float initialX, initialY, initialTouchX, initialTouchY;
    private boolean isDragging;

    private int lastButtonState;
    private long nextNativeHookCheck;
    private boolean nativeAttackHookAvailable;
    private boolean nativeCallbackRegistered;
    private final Runnable nativeAttackListener = this::onNativeAttack;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing || !visible) return;
            tick();
            // Fast ticks are only needed for CPS.
            handler.postDelayed(this, cps.enabled ? TICK_MS : TICK_MS * SLOW_EVERY);
        }
    };

    public HudPanelOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------ cells

    public void setCellEnabled(String modId, boolean enabled) {
        Cell cell = cellFor(modId);
        if (cell == null || cell.enabled == enabled) return;
        cell.enabled = enabled;
        if (cell == cps && !enabled) resetCps();
        if (overlayView != null) {
            applyCellVisibility();
            overlayView.post(() -> clampCurrentPosition(false));
        }
        ensureNative();
        syncNative();
        if (overlayView != null && visible) {
            tickCount = 0;
            tick();
        }
    }

    public boolean hasEnabledCells() {
        return ping.enabled || fps.enabled || cps.enabled;
    }

    public boolean isCellEnabled(String modId) {
        Cell cell = cellFor(modId);
        return cell != null && cell.enabled;
    }

    private Cell cellFor(String modId) {
        if (ModIds.NET_STATS.equals(modId)) return ping;
        if (ModIds.FPS_DISPLAY.equals(modId)) return fps;
        if (ModIds.CPS_DISPLAY.equals(modId)) return cps;
        return null;
    }

    // ------------------------------------------------------------------ lifecycle

    public void show(int startX, int startY) {
        if (isShowing) return;
        if (pendingShowRunnable != null) handler.removeCallbacks(pendingShowRunnable);
        pendingShowRunnable = () -> showInternal(startX, startY);
        handler.postDelayed(pendingShowRunnable, 500);
    }

    private void showInternal(int startX, int startY) {
        pendingShowRunnable = null;
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;

        overlayView = buildPanel();
        try {
            wmParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            wmParams.gravity = Gravity.TOP | Gravity.START;
            wmParams.x = startX;
            wmParams.y = startY;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();
            overlayView.setOnTouchListener(this::handleTouch);
            windowManager.addView(overlayView, wmParams);
        } catch (Exception e) {
            ViewGroup root = activity.findViewById(android.R.id.content);
            if (root == null) {
                overlayView = null;
                return;
            }
            wmParams = null;
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.leftMargin = startX;
            params.topMargin = startY;
            overlayView.setOnTouchListener(this::handleTouch);
            root.addView(overlayView, params);
        }
        isShowing = true;
        backdrop = new GlassBackdrop(activity, overlayView, () -> glass);
        if (visible) backdrop.start();
        overlayView.setVisibility(visible ? View.VISIBLE : View.GONE);
        glass.setEditorMode(isHudEditorMode);
        applyOpacity();
        ensureNative();
        syncNative();
        if (visible) {
            tickCount = 0;
            handler.post(tickRunnable);
            refreshNativeHook();
        }
        moveTo(curX(), curY(), false);
    }

    public void hide() {
        if (pendingShowRunnable != null) {
            handler.removeCallbacks(pendingShowRunnable);
            pendingShowRunnable = null;
        }
        if (!isShowing) return;
        isShowing = false;
        visible = false;
        handler.removeCallbacksAndMessages(null);
        if (backdrop != null) backdrop.stop();
        backdrop = null;
        fpsInitQueued = false;
        netInitQueued = false;
        syncNative();
        try {
            if (wmParams != null && windowManager != null) {
                windowManager.removeView(overlayView);
            } else {
                ViewGroup root = activity.findViewById(android.R.id.content);
                if (root != null) root.removeView(overlayView);
            }
        } catch (Exception ignored) {
        }
        overlayView = null;
        glass = null;
        nickView = null;
        ping.group = fps.group = cps.group = null;
        ping.lastText = fps.lastText = cps.lastText = null;
        if (nativeCallbackRegistered) {
            PreloaderInput.unregisterAttackCallback(nativeAttackListener);
            nativeCallbackRegistered = false;
        }
        resetCps();
    }

    public void setVisibility(int visibility) {
        boolean next = visibility == View.VISIBLE;
        if (visible == next) return;
        visible = next;
        handler.removeCallbacks(tickRunnable);
        if (overlayView != null) overlayView.setVisibility(visibility);
        if (backdrop != null) {
            if (visible) backdrop.start();
            else backdrop.stop();
        }
        if (!visible) {
            if (nativeCallbackRegistered) {
                PreloaderInput.unregisterAttackCallback(nativeAttackListener);
                nativeCallbackRegistered = false;
            }
            resetCps();
            lastButtonState = 0;
        } else if (isShowing) {
            refreshNativeHook();
            tickCount = 0;
            handler.post(tickRunnable);
        }
        syncNative();
    }

    public void applyConfigurationChanges() {
        if (!isShowing || overlayView == null) return;
        applyOpacity();
        rebuildContent();
    }

    public void setHudEditorMode(boolean active) {
        isHudEditorMode = active;
        if (glass != null) glass.setEditorMode(active);
    }

    // ------------------------------------------------------------------ view

    private float scale() {
        int size = InbuiltModManager.getInstance(activity).getOverlayButtonSize(ModIds.HUD_PANEL);
        return Math.max(0.6f, Math.min(2.2f, size / 56f));
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private LinearLayout buildPanel() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        fillPanel(root);
        return root;
    }

    private void fillPanel(LinearLayout root) {
        float sc = scale();
        root.removeAllViews();
        glass = new LiquidGlassDrawable(dp(9 * sc), density);
        glass.setEditorMode(isHudEditorMode);
        root.setBackground(glass);
        root.setPadding(dp(6 * sc), dp(6 * sc), dp(6 * sc), dp(6 * sc));

        ImageView head = new ImageView(activity);
        head.setImageResource(R.drawable.hud_player_head);
        head.setScaleType(ImageView.ScaleType.FIT_XY);
        final int headRadius = dp(6 * sc);
        head.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), headRadius);
            }
        });
        head.setClipToOutline(true);
        root.addView(head, new LinearLayout.LayoutParams(dp(30 * sc), dp(30 * sc)));

        nickView = new TextView(activity);
        nickView.setText(resolveNick());
        nickView.setTextColor(Color.WHITE);
        nickView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15 * sc);
        nickView.setTypeface(Typeface.DEFAULT_BOLD);
        nickView.setSingleLine(true);
        nickView.setEllipsize(TextUtils.TruncateAt.END);
        nickView.setMaxWidth(dp(130 * sc));
        nickView.setIncludeFontPadding(false);
        nickView.setShadowLayer(dp(2), 0, dp(1), 0x66000A20);
        LinearLayout.LayoutParams nickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nickLp.setMarginStart(dp(10 * sc));
        nickLp.setMarginEnd(dp(4 * sc));
        root.addView(nickView, nickLp);

        buildCell(root, ping, R.drawable.ic_hud_panel_ping, 17, sc);
        buildCell(root, fps, R.drawable.ic_hud_panel_fps, 19, sc);
        buildCell(root, cps, R.drawable.ic_hud_panel_cps, 21, sc);
        applyCellVisibility();
    }

    private void buildCell(LinearLayout root, Cell cell, int iconRes, int iconDp, float sc) {
        LinearLayout group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.CENTER_VERTICAL);
        group.setPadding(dp(7 * sc), dp(4 * sc), dp(9 * sc), dp(4 * sc));
        android.graphics.drawable.GradientDrawable chip = new android.graphics.drawable.GradientDrawable();
        chip.setColor(0x80000000);
        chip.setCornerRadius(dp(6 * sc));
        group.setBackground(chip);

        FrameLayout slot = new FrameLayout(activity);
        cell.icon = new ImageView(activity);
        cell.icon.setImageResource(iconRes);
        cell.icon.setColorFilter(ICON_COLOR);
        slot.addView(cell.icon, new FrameLayout.LayoutParams(dp(iconDp * sc), dp(iconDp * sc), Gravity.CENTER));
        LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(dp(22 * sc), dp(22 * sc));
        slotLp.setMarginEnd(dp(4 * sc));
        group.addView(slot, slotLp);

        cell.value = new TextView(activity);
        cell.value.setTextColor(Color.WHITE);
        cell.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16 * sc);
        cell.value.setTypeface(Typeface.DEFAULT_BOLD);
        cell.value.setSingleLine(true);
        cell.value.setIncludeFontPadding(false);
        cell.value.setShadowLayer(dp(2), 0, dp(1), 0x66000A20);
        cell.value.setMinWidth(dp(14 * sc));
        group.addView(cell.value, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        cell.group = group;
        cell.lastText = null;
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        groupLp.setMarginStart(dp(5 * sc));
        root.addView(group, groupLp);
    }

    private void applyCellVisibility() {
        for (Cell c : new Cell[]{ping, fps, cps}) {
            if (c.group != null) c.group.setVisibility(c.enabled ? View.VISIBLE : View.GONE);
        }
        // The last visible cell keeps its trailing padding, so the panel needs no extra right padding.
    }

    private void rebuildContent() {
        if (overlayView == null) return;
        fillPanel(overlayView);
        applyOpacity();
        tickCount = 0;
        if (visible) tick();
        overlayView.post(() -> clampCurrentPosition(true));
    }

    private void applyOpacity() {
        if (overlayView == null) return;
        int opacity = InbuiltModManager.getInstance(activity).getOverlayOpacity(ModIds.HUD_PANEL);
        overlayView.setAlpha(Math.max(0.25f, Math.min(1f, opacity / 100f)));
    }

    /** Nickname of the account the launcher is signed in with; falls back to a neutral label. */
    private String resolveNick() {
        try {
            List<MsftAccountStore.MsftAccount> accounts = MsftAccountStore.list(activity);
            MsftAccountStore.MsftAccount chosen = null;
            for (MsftAccountStore.MsftAccount a : accounts) {
                if (a.active) {
                    chosen = a;
                    break;
                }
            }
            if (chosen == null && !accounts.isEmpty()) chosen = accounts.get(0);
            if (chosen != null) {
                if (chosen.minecraftUsername != null && !chosen.minecraftUsername.isEmpty()) {
                    return chosen.minecraftUsername;
                }
                if (chosen.xboxGamertag != null && !chosen.xboxGamertag.isEmpty()) {
                    return chosen.xboxGamertag;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "nickname lookup failed", e);
        }
        String local = localNick();
        return local != null ? local : "Player";
    }

    /** Offline players: the name the game itself keeps in options.txt. */
    private String localNick() {
        String[] roots = {
                activity.getIntent().getStringExtra(MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR),
                activity.getIntent().getStringExtra(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR)
        };
        for (String root : roots) {
            if (root == null || root.isEmpty()) continue;
            File options = new File(root, "games/com.mojang/minecraftpe/options.txt");
            if (!options.isFile()) continue;
            try (BufferedReader reader = new BufferedReader(new FileReader(options))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("mp_username:")) {
                        String name = line.substring("mp_username:".length()).trim();
                        if (!name.isEmpty()) return name;
                    }
                }
            } catch (IOException e) {
                Log.w(TAG, "options.txt read failed", e);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ data

    private void tick() {
        if (overlayView == null) return;
        boolean changed = false;
        if (cps.enabled) {
            refreshNativeHook();
            changed |= setValue(cps, String.valueOf(getCps()), false, ICON_COLOR);
        }
        if (tickCount++ % (cps.enabled ? SLOW_EVERY : 1) == 0) {
            if (fps.enabled) {
                int v = fpsReady ? FpsMod.nativeGetFps() : -1;
                changed |= setValue(fps, v >= 0 ? String.valueOf(v) : "--", false, ICON_COLOR);
            }
            if (ping.enabled) changed |= updatePing();
        }
        if (changed) overlayView.post(() -> clampCurrentPosition(false));
    }

    private boolean updatePing() {
        int state = netReady ? NetStatsMod.nativeFillStats(netStats) : -1;
        float ms = netStats[NetStatsMod.IDX_PING];
        int good = ContextCompat.getColor(activity, R.color.net_good);
        int warn = ContextCompat.getColor(activity, R.color.net_warn);
        int bad = ContextCompat.getColor(activity, R.color.net_bad);
        if (state == NetStatsMod.STATE_STALLED || state == NetStatsMod.STATE_LOST) {
            float secs = netStats[NetStatsMod.IDX_MS_SINCE_RECV] / 1000f;
            return setValue(ping, Math.round(secs) + "s", false, state == NetStatsMod.STATE_LOST ? bad : warn);
        }
        if (state != NetStatsMod.STATE_CONNECTED || ms < 0f) {
            return setValue(ping, "--", false, MUTED);
        }
        return setValue(ping, String.valueOf(Math.round(ms)), true, ms < 80f ? good : (ms < 150f ? warn : bad));
    }

    private boolean setValue(Cell cell, String text, boolean withUnit, int iconColor) {
        if (cell.value == null) return false;
        String key = withUnit ? text + "ms" : text;
        if (key.equals(cell.lastText) && iconColor == cell.lastColor) return false;
        boolean textChanged = !key.equals(cell.lastText);
        cell.lastText = key;
        cell.lastColor = iconColor;
        if (cell.icon != null) cell.icon.setColorFilter(iconColor);
        if (!textChanged) return false;
        if (withUnit) {
            SpannableStringBuilder sb = new SpannableStringBuilder(text);
            int start = sb.length();
            sb.append(" ms");
            sb.setSpan(new RelativeSizeSpan(0.68f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(0xC8E1ECFF), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            cell.value.setText(sb);
        } else {
            cell.value.setText(text);
        }
        return true;
    }

    // ------------------------------------------------------------------ native

    private void ensureNative() {
        if (!isShowing && overlayView == null && pendingShowRunnable == null) return;
        if (fps.enabled && !fpsReady && !fpsInitQueued) {
            fpsInitQueued = true;
            handler.postDelayed(() -> {
                fpsInitQueued = false;
                if (!isShowing) return;
                if (FpsMod.init()) {
                    fpsReady = true;
                    syncNative();
                } else {
                    Log.e(TAG, "Failed to initialize FPS native");
                }
            }, 1000);
        }
        if (ping.enabled && !netReady && !netInitQueued) {
            netInitQueued = true;
            handler.postDelayed(() -> {
                netInitQueued = false;
                if (!isShowing) return;
                if (NetStatsMod.init()) {
                    netReady = true;
                    syncNative();
                } else {
                    Log.e(TAG, "Failed to initialize net stats native");
                }
            }, 1000);
        }
    }

    private void syncNative() {
        if (fpsReady) FpsMod.nativeSetCounterEnabled(isShowing && visible && fps.enabled);
        if (netReady) NetStatsMod.nativeSetEnabled(isShowing && ping.enabled);
    }

    // ------------------------------------------------------------------ CPS

    private void resetCps() {
        synchronized (clickTimes) {
            clickTimes.clear();
        }
    }

    private void trimClicks(long now) {
        while (!clickTimes.isEmpty() && now - clickTimes.peekFirst() > CPS_WINDOW_MS) clickTimes.removeFirst();
    }

    private int getCps() {
        synchronized (clickTimes) {
            trimClicks(SystemClock.uptimeMillis());
            return clickTimes.size();
        }
    }

    private boolean counting() {
        return isShowing && visible && cps.enabled;
    }

    public void registerClick() {
        synchronized (clickTimes) {
            if (!counting()) return;
            long now = SystemClock.uptimeMillis();
            trimClicks(now);
            clickTimes.addLast(now);
        }
    }

    /** Native swing hook (when installed) counts every swing; touch/mouse counting is the fallback. */
    private boolean refreshNativeHook() {
        if (!cps.enabled) return false;
        if (!nativeAttackHookAvailable && SystemClock.uptimeMillis() >= nextNativeHookCheck) {
            nextNativeHookCheck = SystemClock.uptimeMillis() + 500L;
            nativeAttackHookAvailable = PreloaderInput.isAttackHookAvailable();
        }
        if (nativeAttackHookAvailable && !nativeCallbackRegistered) {
            PreloaderInput.registerAttackCallback(nativeAttackListener);
            nativeCallbackRegistered = true;
        }
        return nativeAttackHookAvailable;
    }

    public void onNativeAttack() {
        registerClick();
    }

    public boolean handleTouchEvent(MotionEvent event) {
        if (!counting()) return false;
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) return false;
        if (refreshNativeHook()) return false;
        if (event.getButtonState() == 0) {
            registerClick();
            return true;
        }
        return false;
    }

    public boolean handleMouseEvent(MotionEvent event) {
        if (!counting()) return false;
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_BUTTON_PRESS && action != MotionEvent.ACTION_BUTTON_RELEASE
                && action != MotionEvent.ACTION_DOWN) return false;
        boolean nativeCounts = refreshNativeHook();
        int buttonState = event.getButtonState();
        if (action == MotionEvent.ACTION_BUTTON_PRESS) {
            boolean primary = (buttonState & MotionEvent.BUTTON_PRIMARY) != 0
                    && (lastButtonState & MotionEvent.BUTTON_PRIMARY) == 0;
            boolean secondary = (buttonState & MotionEvent.BUTTON_SECONDARY) != 0
                    && (lastButtonState & MotionEvent.BUTTON_SECONDARY) == 0;
            if ((primary || secondary) && !nativeCounts) registerClick();
            lastButtonState = buttonState;
            return true;
        } else if (action == MotionEvent.ACTION_BUTTON_RELEASE) {
            lastButtonState = buttonState;
            return true;
        }
        if (buttonState != 0 && (buttonState & MotionEvent.BUTTON_PRIMARY) != 0
                && (lastButtonState & MotionEvent.BUTTON_PRIMARY) == 0) {
            if (!nativeCounts) registerClick();
            lastButtonState = buttonState;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ position / drag

    private int curX() {
        if (wmParams != null) return wmParams.x;
        ViewGroup.LayoutParams lp = overlayView != null ? overlayView.getLayoutParams() : null;
        return lp instanceof FrameLayout.LayoutParams ? ((FrameLayout.LayoutParams) lp).leftMargin : 0;
    }

    private int curY() {
        if (wmParams != null) return wmParams.y;
        ViewGroup.LayoutParams lp = overlayView != null ? overlayView.getLayoutParams() : null;
        return lp instanceof FrameLayout.LayoutParams ? ((FrameLayout.LayoutParams) lp).topMargin : 0;
    }

    private void moveTo(int x, int y, boolean save) {
        if (overlayView == null || !isShowing) return;
        OverlayBounds.Position p = OverlayBounds.clampPosition(activity, overlayView, x, y);
        if (wmParams != null && windowManager != null) {
            if (p.x == wmParams.x && p.y == wmParams.y) return;
            wmParams.x = p.x;
            wmParams.y = p.y;
            try {
                windowManager.updateViewLayout(overlayView, wmParams);
            } catch (Exception ignored) {
                return;
            }
        } else {
            ViewGroup.LayoutParams lp = overlayView.getLayoutParams();
            if (!(lp instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            if (p.x == flp.leftMargin && p.y == flp.topMargin) return;
            flp.leftMargin = p.x;
            flp.topMargin = p.y;
            overlayView.setLayoutParams(flp);
        }
        if (save) savePosition(p.x, p.y);
    }

    public void updatePosition(int x, int y) {
        moveTo(x, y, false);
    }

    private void clampCurrentPosition(boolean save) {
        moveTo(curX(), curY(), save);
    }

    private void savePosition(int x, int y) {
        InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.HUD_PANEL, x, y);
    }

    private boolean handleTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (isHudEditorMode) {
                    InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
                    if (manager != null) manager.selectHudEditorDisplay(ModIds.HUD_PANEL);
                }
                initialX = curX();
                initialY = curY();
                initialTouchX = event.getRawX();
                initialTouchY = event.getRawY();
                isDragging = false;
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(isHudEditorMode);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - initialTouchX;
                float dy = event.getRawY() - initialTouchY;
                if (isHudEditorMode && !InbuiltModManager.getInstance(activity).isOverlayLocked(ModIds.HUD_PANEL)
                        && (Math.abs(dx) > DRAG_THRESHOLD || Math.abs(dy) > DRAG_THRESHOLD)) {
                    isDragging = true;
                }
                if (isDragging && isHudEditorMode) moveTo(HudGrid.snap(activity, initialX + dx), HudGrid.snap(activity, initialY + dy), false);
                return isHudEditorMode || !isDragging;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isDragging && isHudEditorMode) savePosition(curX(), curY());
                isDragging = false;
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return false;
    }

    View getEditorView() {
        return overlayView;
    }

    void persistEditorPosition() {
        if (isShowing && wmParams != null) {
            InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.HUD_PANEL, wmParams.x, wmParams.y);
        }
    }

    void reloadFromSettings() {
        applyConfigurationChanges();
        if (overlayView == null || wmParams == null) return;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        int x = manager.getOverlayPositionX(ModIds.HUD_PANEL, wmParams.x);
        int y = manager.getOverlayPositionY(ModIds.HUD_PANEL, wmParams.y);
        overlayView.post(() -> updatePosition(x, y));
    }
}

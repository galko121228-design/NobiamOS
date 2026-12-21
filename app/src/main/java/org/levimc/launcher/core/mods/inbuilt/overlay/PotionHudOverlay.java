package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.PotionMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NativeInitWorker;
import org.levimc.launcher.preloader.PreloaderInput;

import java.util.Arrays;
import java.util.Locale;

/**
 * Compact active potion effect list for the local player, drawn without any panel or header:
 * per effect a round badge (effect colour + glyph) wrapped in a ring that drains with the
 * remaining time, and to its left the localised name with the amplifier in Roman numerals above
 * the remaining time. Text is right-aligned against the badge and carries a soft shadow, the same
 * look as the armor HUD. The end of an effect is announced in three steps: under 30 s the ring
 * and time turn amber; under 10 s (where the vanilla HUD starts blinking) they turn red, the badge
 * glows and a red capsule breathes behind the text; under 3 s the pulse runs twice as fast.
 *
 * The values come from {@link PotionMod}, which mirrors the game's own effect read path once per
 * 100 ms. The panel itself never touches game memory; when the native side is unavailable (other
 * Minecraft version, hook mismatch) or the snapshot is stale it says so instead of guessing.
 *
 * Like the armor panel this is not a {@code BaseOverlayButton}: it is a plain draggable HUD view
 * that is edited through the same HUD editor selection frame.
 */
public final class PotionHudOverlay {
    private static final String TAG = "LeviPotion";
    private static final long REFRESH_INTERVAL_MS = 100L;
    /**
     * The game stops calling the native hook for a moment while a full-screen menu is open or the
     * world is loading. Keep showing the last known values that long instead of flashing an empty
     * panel; after it the panel clears, so a world you left never leaves old data on screen.
     */
    private static final long STALE_GRACE_MS = 3000L;
    /** The first attempt starts at once; later ones back off while the game is still loading. */
    private static final long[] NATIVE_RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    /** First attempt plus the retries above; after that the game side is assumed incompatible. */
    private static final int NATIVE_INIT_MAX_ATTEMPTS = NATIVE_RETRY_DELAYS_MS.length + 1;
    private static final float DRAG_THRESHOLD_DP = 6f;

    /** Panel geometry in density-independent units at scale 1. Mirrored by InbuiltOverlayManager. */
    private static final float BASE_WIDTH_DP = 126f;
    private static final float PAD_DP = 4f;
    private static final float ICON_BOX_DP = 22f;
    private static final float ROW_HEIGHT_DP = 22f;
    private static final float ROW_PITCH_DP = 25f;
    private static final float EMPTY_BODY_DP = 22f;
    private static final float MORE_ROW_DP = 11f;
    private static final float ICON_TEXT_GAP_DP = 5f;
    /** Badge: filled disc plus a 2 dp ring that drains clockwise from 12 o'clock. */
    private static final float RING_RADIUS_DP = 10.1f;
    private static final float RING_WIDTH_DP = 2f;
    private static final float FILL_RADIUS_DP = 9.1f;
    private static final float GLYPH_SIZE_DP = 10.6f;
    /** Pixel-art effect icons (18x18 source) are drawn into a square of this size, centred in the disc. */
    private static final float ICON_SIZE_DP = 13f;
    private static final float RING_CENTER_X_DP = BASE_WIDTH_DP - PAD_DP - ICON_BOX_DP / 2f;
    private static final float TEXT_RIGHT_DP = BASE_WIDTH_DP - PAD_DP - ICON_BOX_DP - ICON_TEXT_GAP_DP;
    private static final int MAX_VISIBLE_ROWS = 10;
    /** Vanilla HudMobEffectsRenderer starts its expire pulse below 200 ticks (10 seconds). */
    private static final int EXPIRE_PULSE_TICKS = 200;
    /** Escalating "this effect is about to end" stages, in ticks (20 per second). */
    private static final int WARN_TICKS = 600;       // 30 s: amber ring and time
    private static final int CRITICAL_TICKS = 60;    // 3 s: the red pulse doubles in speed

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int[] stats = new int[PotionMod.STATS_SIZE];

    private volatile PotionView overlayView;
    private WindowManager.LayoutParams wmParams;
    private FrameLayout fallbackRoot;
    private boolean isShowing;
    private volatile boolean visible;
    private boolean isHudEditorMode;
    private boolean isLocked;
    private boolean isDragging;
    private boolean nativeReady;
    private boolean nativeInitQueued;
    private int nativeInitAttempts;
    private boolean nativeUnsupported;
    private boolean nativeUnavailableLogged;
    private int initialX;
    private int initialY;
    private float initialTouchX;
    private float initialTouchY;
    private final float density;
    private float scale = 1f;
    private int opacity = 100;
    private Runnable pendingShowRunnable;
    private long lastGoodDataMs;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing || !visible || overlayView == null) return;
            if (nativeReady && isOutOfWorld()) {
                lastGoodDataMs = 0L;
                overlayView.setEffects(null, -1);
            } else if (nativeReady) {
                int count = PotionMod.nativeFillEffects(stats);
                long now = SystemClock.uptimeMillis();
                if (count >= 0) {
                    lastGoodDataMs = now;
                    overlayView.setEffects(stats, count);
                } else if (now - lastGoodDataMs > STALE_GRACE_MS) {
                    overlayView.setEffects(null, count);
                }
            } else {
                ensureNative();
            }
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    public PotionHudOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public void show(int startX, int startY) {
        if (isShowing) return;
        if (pendingShowRunnable != null) handler.removeCallbacks(pendingShowRunnable);
        pendingShowRunnable = () -> showInternal(startX, startY);
        // At game start the window may not be attached yet; after that, show at once.
        boolean windowReady = activity.getWindow() != null
                && activity.getWindow().getDecorView().isAttachedToWindow();
        handler.postDelayed(pendingShowRunnable, windowReady ? 0L : 250L);
    }

    private void showInternal(int startX, int startY) {
        pendingShowRunnable = null;
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;

        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        applySavedConfiguration(manager);
        overlayView = new PotionView(activity);
        overlayView.setOnTouchListener(this::handleTouch);
        overlayView.setContentDescription(activity.getString(R.string.inbuilt_mod_potion_hud));
        overlayView.setNativeUnavailable(nativeUnsupported);
        overlayView.setEffects(null, -1);

        try {
            wmParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | (isHudEditorMode ? 0
                                    : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
                    PixelFormat.TRANSLUCENT);
            wmParams.gravity = Gravity.TOP | Gravity.START;
            wmParams.x = startX;
            wmParams.y = startY;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();
            windowManager.addView(overlayView, wmParams);
            isShowing = true;
            clampCurrentPosition(true);
        } catch (Exception windowError) {
            showFallback(startX, startY);
        }

        if (isShowing) {
            overlayView.setVisibility(visible ? View.VISIBLE : View.GONE);
            updateVisualConfiguration();
            if (visible) {
                handler.post(refreshRunnable);
                syncNative();
            }
        }
    }

    private void showFallback(int startX, int startY) {
        View root = activity.findViewById(android.R.id.content);
        if (!(root instanceof FrameLayout) || overlayView == null) {
            overlayView = null;
            wmParams = null;
            return;
        }
        fallbackRoot = (FrameLayout) root;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.TOP | Gravity.START;
        OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, startX, startY);
        params.leftMargin = position.x;
        params.topMargin = position.y;
        try {
            fallbackRoot.addView(overlayView, params);
            wmParams = null;
            isShowing = true;
        } catch (Exception ignored) {
            overlayView = null;
            fallbackRoot = null;
            wmParams = null;
        }
    }

    private void applySavedConfiguration(InbuiltModManager manager) {
        if (manager == null) return;
        int sizeDp = manager.getOverlayButtonSize(ModIds.POTION_HUD);
        scale = Math.max(0.45f, Math.min(1.8f, sizeDp / 56f));
        opacity = manager.getOverlayOpacity(ModIds.POTION_HUD);
        isLocked = manager.isOverlayLocked(ModIds.POTION_HUD);
    }

    // ------------------------------------------------------------------ native

    private void ensureNative() {
        if (nativeReady || nativeUnsupported || nativeInitQueued || !isShowing) return;
        if (!PotionMod.isSupportedVersion()) {
            markUnavailable("potion HUD is only verified for Minecraft 1.21.80");
            return;
        }
        // The hook stays installed for the whole process, so turning the HUD off and on again
        // only has to flip the native flag: no waiting, no scanning.
        if (PotionMod.isInitialized()) {
            onNativeReady();
            return;
        }
        if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
            markUnavailable("the potion HUD hook did not install after "
                    + NATIVE_INIT_MAX_ATTEMPTS + " attempts");
            return;
        }

        nativeInitQueued = true;
        final long delay = nativeInitAttempts == 0
                ? 0L : NATIVE_RETRY_DELAYS_MS[nativeInitAttempts - 1];
        nativeInitAttempts++;
        // Installing scans the game library, so it runs on a worker thread, never on the UI thread.
        final Runnable attempt = () -> NativeInitWorker.run(() -> {
            final boolean installed = PotionMod.init();
            handler.post(() -> {
                nativeInitQueued = false;
                if (!isShowing) return;
                if (installed) {
                    onNativeReady();
                } else if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
                    markUnavailable("the potion HUD hook did not install");
                }
            });
        });
        if (delay == 0L) {
            attempt.run();
        } else {
            handler.postDelayed(attempt, delay);
        }
    }

    private void onNativeReady() {
        nativeReady = true;
        nativeUnsupported = false;
        syncNative();
        PotionView view = overlayView;
        if (view != null) view.setNativeUnavailable(false);
    }

    private void markUnavailable(String reason) {
        nativeUnsupported = true;
        if (!nativeUnavailableLogged) {
            nativeUnavailableLogged = true;
            Log.w(TAG, reason);
        }
        PotionView view = overlayView;
        if (view != null) view.setNativeUnavailable(true);
    }

    private void syncNative() {
        if (!nativeReady) return;
        PotionMod.nativeSetEnabled(isShowing && visible);
    }

    // ------------------------------------------------------------------ editor / placement

    public void setHudEditorMode(boolean active) {
        isHudEditorMode = active;
        if (overlayView != null) {
            overlayView.invalidate();
            updateVisualConfiguration();
        }
        // Outside the HUD editor the panel is passive: without this flag its window would swallow
        // every touch in its rectangle while the player is aiming or looking around.
        if (wmParams != null && windowManager != null && overlayView != null) {
            if (active) {
                wmParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            } else {
                wmParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            }
            try { windowManager.updateViewLayout(overlayView, wmParams); } catch (Exception ignored) {}
        }
    }

    public void updatePosition(int x, int y) {
        if (overlayView == null || !isShowing) return;
        if (wmParams != null && windowManager != null) {
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, x, y);
            wmParams.x = position.x;
            wmParams.y = position.y;
            try { windowManager.updateViewLayout(overlayView, wmParams); } catch (Exception ignored) {}
        } else if (overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, x, y);
            params.leftMargin = position.x;
            params.topMargin = position.y;
            overlayView.setLayoutParams(params);
        }
    }

    private void clampCurrentPosition(boolean save) {
        if (overlayView == null || !isShowing) return;
        if (wmParams != null && windowManager != null) {
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, wmParams.x, wmParams.y);
            wmParams.x = position.x;
            wmParams.y = position.y;
            try { windowManager.updateViewLayout(overlayView, wmParams); } catch (Exception ignored) {}
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.POTION_HUD, wmParams.x, wmParams.y);
        } else if (overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, params.leftMargin, params.topMargin);
            params.leftMargin = position.x;
            params.topMargin = position.y;
            overlayView.setLayoutParams(params);
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.POTION_HUD, position.x, position.y);
        }
    }

    private boolean handleTouch(View view, MotionEvent event) {
        if (!isHudEditorMode) return false;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.selectHudEditorDisplay(ModIds.POTION_HUD);
                if (wmParams != null) {
                    initialX = wmParams.x;
                    initialY = wmParams.y;
                } else if (view.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
                    initialX = params.leftMargin;
                    initialY = params.topMargin;
                }
                initialTouchX = event.getRawX();
                initialTouchY = event.getRawY();
                isDragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - initialTouchX;
                float dy = event.getRawY() - initialTouchY;
                float threshold = DRAG_THRESHOLD_DP * density;
                if (!isLocked && (Math.abs(dx) > threshold || Math.abs(dy) > threshold)) {
                    isDragging = true;
                }
                if (isDragging && manager != null) {
                    updatePosition(HudGrid.snap(activity, initialX + dx), HudGrid.snap(activity, initialY + dy));
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isDragging && manager != null) {
                    int x = wmParams != null ? wmParams.x : getFallbackX();
                    int y = wmParams != null ? wmParams.y : getFallbackY();
                    manager.setOverlayPosition(ModIds.POTION_HUD, x, y);
                }
                isDragging = false;
                return true;
            default:
                return true;
        }
    }

    private int getFallbackX() {
        if (overlayView != null && overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            return ((FrameLayout.LayoutParams) overlayView.getLayoutParams()).leftMargin;
        }
        return 0;
    }

    private int getFallbackY() {
        if (overlayView != null && overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            return ((FrameLayout.LayoutParams) overlayView.getLayoutParams()).topMargin;
        }
        return 0;
    }

    public void applyConfigurationChanges() {
        if (!isShowing || overlayView == null) return;
        applySavedConfiguration(InbuiltModManager.getInstance(activity));
        updateVisualConfiguration();
        if (wmParams != null && windowManager != null) {
            overlayView.requestLayout();
            try { windowManager.updateViewLayout(overlayView, wmParams); } catch (Exception ignored) {}
        } else {
            overlayView.requestLayout();
        }
        clampCurrentPosition(false);
    }

    private void updateVisualConfiguration() {
        if (overlayView == null) return;
        overlayView.setAlpha(isHudEditorMode ? 1f : Math.max(0.10f, Math.min(1f, opacity / 100f)));
        overlayView.invalidate();
    }

    // ------------------------------------------------------------------ visibility

    /**
     * True when the game's own HUD screen is known to be gone (main menu, world left). When the
     * build has no menu profile the state cannot be observed, and the stale grace period alone
     * clears the panel.
     */
    private static boolean isOutOfWorld() {
        return !PreloaderInput.shouldForceGlobalModMenu() && !PreloaderInput.isHudScreenOpen();
    }

    public void setVisibility(int visibility) {
        boolean next = visibility == View.VISIBLE;
        if (visible == next) return;
        visible = next;
        // Never show data from another world: drop it when the game's HUD is gone, and when
        // the panel comes back after longer than the grace period.
        if (overlayView != null && (next
                ? SystemClock.uptimeMillis() - lastGoodDataMs > STALE_GRACE_MS
                : isOutOfWorld())) {
            lastGoodDataMs = 0L;
            overlayView.setEffects(null, -1);
        }
        handler.removeCallbacks(refreshRunnable);
        if (overlayView != null) overlayView.setVisibility(visibility);
        syncNative();
        if (visible && isShowing) {
            handler.post(refreshRunnable);
            ensureNative();
        }
    }

    public void hide() {
        if (pendingShowRunnable != null) {
            handler.removeCallbacks(pendingShowRunnable);
            pendingShowRunnable = null;
        }
        if (!isShowing) return;
        setVisibility(View.GONE);
        isShowing = false;
        handler.removeCallbacks(refreshRunnable);
        syncNative();
        try {
            if (wmParams != null && windowManager != null) {
                windowManager.removeView(overlayView);
            } else if (fallbackRoot != null && overlayView != null) {
                fallbackRoot.removeView(overlayView);
            }
        } catch (Exception ignored) {}
        overlayView = null;
        fallbackRoot = null;
        wmParams = null;
    }

    View getEditorView() {
        return overlayView;
    }

    void persistEditorPosition() {
        if (isShowing && wmParams != null) {
            InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.POTION_HUD, wmParams.x, wmParams.y);
        }
    }

    void reloadFromSettings() {
        applyConfigurationChanges();
        if (overlayView == null || wmParams == null) return;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        int x = manager.getOverlayPositionX(ModIds.POTION_HUD, wmParams.x);
        int y = manager.getOverlayPositionY(ModIds.POTION_HUD, wmParams.y);
        overlayView.post(() -> updatePosition(x, y));
    }

    // ------------------------------------------------------------------ drawing

    private final class PotionView extends View {
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path glyphPath = new Path();
        /** No bilinear filtering and no AA: keeps the pixel art crisp when the canvas is scaled. */
        private final Paint iconPaint = new Paint();
        private final SparseArray<Bitmap> iconCache = new SparseArray<>();
        private final Typeface boldTypeface = Typeface.create("sans-serif", Typeface.BOLD);
        private final Typeface mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Typeface regularTypeface = Typeface.create("sans-serif", Typeface.NORMAL);
        private final String infiniteText;
        private final String[] nameCache = new String[PotionMod.MAX_EFFECTS + 1];
        private final boolean[] present = new boolean[PotionMod.MAX_EFFECTS + 1];
        private final boolean[] emitted = new boolean[PotionMod.MAX_EFFECTS + 1];
        private final int[] maxDuration = new int[PotionMod.MAX_EFFECTS + 1];
        private final int[] rowId = new int[MAX_VISIBLE_ROWS];
        private final int[] rowAccent = new int[MAX_VISIBLE_ROWS];
        private final int[] rowBadge = new int[MAX_VISIBLE_ROWS];
        private final boolean[] rowInfinite = new boolean[MAX_VISIBLE_ROWS];
        /** 0 normal, 1 under 30 s, 2 under 10 s, 3 under 3 s. */
        private final int[] rowUrgency = new int[MAX_VISIBLE_ROWS];
        private final float[] rowFraction = new float[MAX_VISIBLE_ROWS];
        private final String[] rowName = new String[MAX_VISIBLE_ROWS];
        private final String[] rowLevel = new String[MAX_VISIBLE_ROWS];
        private final String[] rowTime = new String[MAX_VISIBLE_ROWS];
        private boolean nativeUnavailable;
        private boolean hasData;
        private int totalEffects;
        private int visibleRows;
        private int extraCount;
        private String extraText = "";
        private float layoutHeightDp;
        private final float d = density;

        PotionView(Activity context) {
            super(context);
            paint.setSubpixelText(true);
            setWillNotDraw(false);
            infiniteText = "∞";
            layoutHeightDp = targetHeightDp();
        }

        void setNativeUnavailable(boolean unavailable) {
            if (nativeUnavailable == unavailable) {
                invalidate();
                return;
            }
            nativeUnavailable = unavailable;
            if (unavailable) {
                visibleRows = 0;
                extraCount = 0;
                totalEffects = 0;
                hasData = false;
            }
            syncLayoutHeight();
            invalidate();
        }

        void setEffects(int[] values, int count) {
            Arrays.fill(present, false);
            Arrays.fill(emitted, false);

            int total = 0;
            final int validCount = values == null ? 0 : Math.max(0, Math.min(count, PotionMod.MAX_EFFECTS));
            for (int i = 0; i < validCount; ++i) {
                int base = i * PotionMod.INTS_PER_EFFECT;
                if (base + PotionMod.INTS_PER_EFFECT > values.length) break;
                int id = values[base + PotionMod.IDX_ID];
                if (id < 1 || id > PotionMod.MAX_EFFECTS || present[id]) continue;
                present[id] = true;
                total++;
                int flags = values[base + PotionMod.IDX_FLAGS];
                int duration = values[base + PotionMod.IDX_DURATION];
                boolean infinite = (flags & PotionMod.FLAG_INFINITE) != 0;
                if (!infinite && duration > maxDuration[id]) maxDuration[id] = duration;
            }
            for (int id = 1; id <= PotionMod.MAX_EFFECTS; ++id) {
                if (!present[id]) maxDuration[id] = 0;
            }

            int shown = 0;
            for (int i = 0; i < validCount; ++i) {
                int base = i * PotionMod.INTS_PER_EFFECT;
                if (base + PotionMod.INTS_PER_EFFECT > values.length) break;
                int id = values[base + PotionMod.IDX_ID];
                if (id < 1 || id > PotionMod.MAX_EFFECTS || emitted[id]) continue;
                emitted[id] = true;
                if (shown >= MAX_VISIBLE_ROWS) continue;

                int duration = values[base + PotionMod.IDX_DURATION];
                int flags = values[base + PotionMod.IDX_FLAGS];
                boolean infinite = (flags & PotionMod.FLAG_INFINITE) != 0;
                int amplifier = Math.max(0, Math.min(255, values[base + PotionMod.IDX_AMPLIFIER]));
                int argb = values[base + PotionMod.IDX_COLOR];
                boolean colorValid = (flags & PotionMod.FLAG_COLOR_VALID) != 0 && (argb >>> 24) != 0;
                int baseColor = colorValid ? (argb | 0xFF000000) : PotionEffectStyle.fallbackColor(id);

                rowId[shown] = id;
                rowInfinite[shown] = infinite;
                rowUrgency[shown] = urgencyFor(infinite, duration);
                rowAccent[shown] = PotionEffectStyle.accent(baseColor);
                rowBadge[shown] = PotionEffectStyle.badge(baseColor);
                rowName[shown] = effectName(id);
                rowLevel[shown] = amplifier > 0 ? roman(amplifier + 1) : "";
                if (infinite) {
                    rowTime[shown] = infiniteText;
                    rowFraction[shown] = 1f;
                } else {
                    int safeDuration = Math.max(0, duration);
                    int max = Math.max(maxDuration[id], Math.max(safeDuration, 1));
                    rowFraction[shown] = Math.max(0f, Math.min(1f, safeDuration / (float) max));
                    rowTime[shown] = formatDuration(safeDuration);
                }
                shown++;
            }

            visibleRows = shown;
            totalEffects = total;
            extraCount = Math.max(0, total - shown);
            extraText = extraCount > 0
                    ? activity.getString(R.string.potion_hud_more, extraCount) : "";
            hasData = values != null && count >= 0;
            syncLayoutHeight();
            invalidate();
        }

        private int urgencyFor(boolean infinite, int duration) {
            if (infinite || duration < 0) return 0;
            if (duration < CRITICAL_TICKS) return 3;
            if (duration < EXPIRE_PULSE_TICKS) return 2;
            if (duration < WARN_TICKS) return 1;
            return 0;
        }

        private String effectName(int id) {
            String cached = nameCache[id];
            if (cached == null) {
                cached = activity.getString(PotionEffectStyle.nameRes(id));
                nameCache[id] = cached;
            }
            return cached;
        }

        private void syncLayoutHeight() {
            float next = targetHeightDp();
            if (Math.abs(next - layoutHeightDp) > 0.05f) {
                layoutHeightDp = next;
                requestLayout();
            }
        }

        private float targetHeightDp() {
            float body;
            if (visibleRows <= 0) {
                body = EMPTY_BODY_DP;
            } else {
                body = (visibleRows - 1) * ROW_PITCH_DP + ROW_HEIGHT_DP
                        + (extraCount > 0 ? MORE_ROW_DP : 0f);
            }
            return PAD_DP + body + PAD_DP;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = Math.round(BASE_WIDTH_DP * scale * d);
            int height = Math.round(targetHeightDp() * scale * d);
            setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float s = scale * d;
            if (getWidth() <= 0 || getHeight() <= 0) return;
            float heightDp = targetHeightDp();

            canvas.save();
            canvas.scale(s, s);
            if (isHudEditorMode) drawEditorFrame(canvas, heightDp);
            boolean anyExpiring = false;
            if (nativeUnavailable) {
                // No game data: a dashed white ring where the first badge would be, no text.
                drawDashedRing(canvas, ringCenterY(0), 0xFF);
            } else if (!hasData || visibleRows <= 0) {
                // Nothing to show. In game the HUD stays invisible; the editor gets a faint ring
                // so there is still something to grab.
                if (isHudEditorMode) drawDashedRing(canvas, ringCenterY(0), 0x99);
            } else {
                for (int i = 0; i < visibleRows; ++i) {
                    drawRow(canvas, i);
                    anyExpiring |= rowUrgency[i] >= 2;
                }
                if (extraCount > 0) {
                    float moreTop = PAD_DP + (visibleRows - 1) * ROW_PITCH_DP + ROW_HEIGHT_DP;
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTypeface(mediumTypeface);
                    paint.setTextAlign(Paint.Align.RIGHT);
                    paint.setTextSize(7.6f);
                    paint.setColor(0xFF8B93A7);
                    paint.setShadowLayer(1.6f, 0f, 0.8f, 0xCC000000);
                    canvas.drawText(extraText, BASE_WIDTH_DP - PAD_DP, moreTop + 8.2f, paint);
                    paint.clearShadowLayer();
                }
            }
            canvas.restore();

            if (anyExpiring && !isHudEditorMode) {
                postInvalidateOnAnimation();
            }
        }

        private float ringCenterY(int index) {
            return PAD_DP + ICON_BOX_DP / 2f + index * ROW_PITCH_DP;
        }

        /** Decoded once per effect id; null when the effect has no pixel icon (vector glyph is used). */
        private Bitmap iconFor(int id) {
            final int idx = iconCache.indexOfKey(id);
            if (idx >= 0) return iconCache.valueAt(idx);
            Bitmap bmp = null;
            final int res = PotionEffectStyle.iconRes(id);
            if (res != 0) {
                try {
                    final BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inScaled = false;
                    bmp = BitmapFactory.decodeResource(activity.getResources(), res, opts);
                } catch (Throwable t) {
                    Log.w(TAG, "Potion icon decode failed for effect " + id, t);
                }
            }
            iconCache.put(id, bmp);
            return bmp;
        }

        /** Faint frame shown only in the HUD editor so the borderless list can be found and grabbed. */
        private void drawEditorFrame(Canvas canvas, float heightDp) {
            rect.set(1f, 1f, BASE_WIDTH_DP - 1f, heightDp - 1f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x26FFFFFF);
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(0x55FFFFFF);
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        /** Twelve 18 degree dashes on the badge ring: "no data" / "nothing here". */
        private void drawDashedRing(Canvas canvas, float cy, int alpha) {
            rect.set(RING_CENTER_X_DP - RING_RADIUS_DP, cy - RING_RADIUS_DP,
                    RING_CENTER_X_DP + RING_RADIUS_DP, cy + RING_RADIUS_DP);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth(0.9f);
            paint.setColor((alpha << 24) | 0x00FFFFFF);
            for (int i = 0; i < 12; ++i) {
                canvas.drawArc(rect, -90f + i * 30f - 9f, 18f, false, paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawRow(Canvas canvas, int index) {
            final float cx = RING_CENTER_X_DP;
            final float cy = ringCenterY(index);
            final int urgency = rowUrgency[index];
            final boolean hot = urgency >= 2;
            final boolean warn = urgency == 1;
            final float pulse = 0.5f + 0.5f * (float) Math.sin(
                    SystemClock.uptimeMillis() / (urgency == 3 ? 65.0 : 130.0));

            // Text content first: the red capsule behind it is sized to the text.
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTypeface(hot || warn ? boldTypeface : mediumTypeface);
            paint.setTextSize(hot || warn ? 9.0f : 8.6f);
            final float timeWidth = paint.measureText(rowTime[index]);
            String levelText = rowLevel[index];
            float levelWidth = 0f;
            if (!levelText.isEmpty()) {
                paint.setTypeface(boldTypeface);
                paint.setTextSize(8.0f);
                levelWidth = paint.measureText(levelText) + 3.2f;
            }
            final float nameMax = TEXT_RIGHT_DP - PAD_DP - levelWidth;
            String drawName = "";
            float nameBlock = 0f;
            if (nameMax >= 12f) {
                paint.setTypeface(boldTypeface);
                paint.setTextSize(9.0f);
                drawName = TextUtils.ellipsize(rowName[index], paint, nameMax,
                        TextUtils.TruncateAt.END).toString();
                nameBlock = paint.measureText(drawName) + levelWidth;
            } else {
                levelText = "";
            }

            if (hot) {
                // Soft red glow around the badge and a capsule behind the text that breathes.
                final float amp = 0.35f + 0.65f * pulse;
                paint.setStyle(Paint.Style.FILL);
                for (int j = 4; j >= 1; --j) {
                    int a = Math.round((0x44 - (j - 1) * 0x10) * amp);
                    paint.setColor((a << 24) | 0x00FF5D5D);
                    canvas.drawCircle(cx, cy, RING_RADIUS_DP + RING_WIDTH_DP / 2f + j, paint);
                }
                int capsuleAlpha = Math.round((0x26 + 0x30 * pulse) * (urgency == 3 ? 1.35f : 1f));
                float left = TEXT_RIGHT_DP - Math.max(nameBlock, timeWidth) - 7f;
                rect.set(left, cy - 9f, cx, cy + 9f);
                paint.setColor((capsuleAlpha << 24) | 0x00FF5D5D);
                canvas.drawRoundRect(rect, 9f, 9f, paint);
            }

            // Badge: dark track, effect-coloured disc (reddened while ending), glyph, ring on top.
            final int disc = hot
                    ? PotionEffectStyle.mix(rowBadge[index], 0xFF8A1F1F, 0.25f + 0.35f * pulse) | 0xFF000000
                    : rowBadge[index];
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth(RING_WIDTH_DP);
            paint.setColor(0x66000000);
            canvas.drawCircle(cx, cy, RING_RADIUS_DP, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(disc);
            canvas.drawCircle(cx, cy, FILL_RADIUS_DP, paint);
            final Bitmap icon = iconFor(rowId[index]);
            if (icon != null) {
                final float half = ICON_SIZE_DP / 2f;
                rect.set(cx - half, cy - half, cx + half, cy + half);
                canvas.drawBitmap(icon, null, rect, iconPaint);
            } else {
                PotionEffectStyle.drawGlyph(canvas, rowId[index], cx, cy, GLYPH_SIZE_DP, paint,
                        glyphPath, disc);
            }

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth(RING_WIDTH_DP);
            if (rowInfinite[index]) {
                paint.setColor((rowAccent[index] & 0x00FFFFFF) | 0x80000000);
                canvas.drawCircle(cx, cy, RING_RADIUS_DP, paint);
            } else if (rowFraction[index] > 0f) {
                int ringColor;
                if (hot) ringColor = PotionEffectStyle.mix(0xFFFF5D5D, 0xFFFFC7C7, pulse * 0.6f) | 0xFF000000;
                else if (warn) ringColor = 0xFFFFC857;
                else ringColor = rowAccent[index];
                paint.setColor(ringColor);
                rect.set(cx - RING_RADIUS_DP, cy - RING_RADIUS_DP,
                        cx + RING_RADIUS_DP, cy + RING_RADIUS_DP);
                canvas.drawArc(rect, -90f, 360f * rowFraction[index], false, paint);
            }
            paint.setStyle(Paint.Style.FILL);

            // Text, right-aligned against the badge with a soft shadow.
            paint.setShadowLayer(1.6f, 0f, 0.8f, 0xCC000000);
            paint.setTextAlign(Paint.Align.RIGHT);

            int timeColor;
            if (hot) {
                timeColor = PotionEffectStyle.mix(0xFFFF5D5D, 0xFFFFD9D9, pulse * 0.65f) | 0xFF000000;
            } else if (warn) {
                timeColor = 0xFFFFC857;
            } else if (rowInfinite[index]) {
                timeColor = rowAccent[index];
            } else {
                timeColor = 0xFFE1E5F0;
            }
            paint.setTypeface(hot || warn ? boldTypeface : mediumTypeface);
            paint.setTextSize(hot || warn ? 9.0f : 8.6f);
            paint.setColor(timeColor);
            canvas.drawText(rowTime[index], TEXT_RIGHT_DP, cy + 7.8f, paint);

            if (!levelText.isEmpty()) {
                paint.setTypeface(boldTypeface);
                paint.setTextSize(8.0f);
                paint.setColor(hot ? 0xFFFFB3B3 : (warn ? 0xFFFFC857 : rowAccent[index]));
                canvas.drawText(levelText, TEXT_RIGHT_DP, cy - 1.2f, paint);
            }
            if (!drawName.isEmpty()) {
                paint.setTypeface(boldTypeface);
                paint.setTextSize(9.0f);
                paint.setColor(hot ? 0xFFFFE3E3 : 0xFFF2F4FA);
                canvas.drawText(drawName, TEXT_RIGHT_DP - levelWidth, cy - 1.2f, paint);
            }
            paint.clearShadowLayer();
            paint.setTextAlign(Paint.Align.LEFT);
        }
    }

    private static String formatDuration(int ticks) {
        long totalSeconds = (Math.max(0, ticks) + 19L) / 20L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    private static String roman(int value) {
        if (value <= 0) return "";
        if (value > 39) return String.valueOf(value);
        String[] ones = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        String[] tens = {"", "X", "XX", "XXX"};
        return tens[value / 10] + ones[value % 10];
    }
}

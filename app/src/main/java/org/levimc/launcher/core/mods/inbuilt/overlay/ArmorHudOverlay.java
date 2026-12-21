package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.core.content.ContextCompat;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.ArmorMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NativeInitWorker;
import org.levimc.launcher.preloader.PreloaderInput;

/**
 * Armor HUD: a compact, background-less readout for the local player with one row per armor slot -
 * the piece icon and the remaining durability in percent next to it, coloured by wear.
 *
 * The values come from {@link ArmorMod}, which mirrors the game's own armor read path once per
 * 100 ms. The panel itself never touches game memory; when the native side is unavailable (other
 * Minecraft version, hook mismatch) it says so instead of guessing.
 *
 * Like the keystrokes panel this is not a {@code BaseOverlayButton}: it is a plain draggable HUD
 * view that is edited through the same HUD editor selection frame.
 */
public final class ArmorHudOverlay {
    private static final String TAG = "LeviArmor";
    private static final long REFRESH_INTERVAL_MS = 50L;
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
    /** Keep in sync with the ARMOR_PANEL_* constants in InbuiltOverlayManager. */
    private static final float BASE_WIDTH_DP = 52f;
    private static final float BASE_HEIGHT_DP = 62f;
    /** The player wears four pieces; the fifth (body) slot belongs to tamed mobs. */
    private static final int PLAYER_SLOTS = 4;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float[] stats = new float[ArmorMod.STATS_SIZE];

    private volatile ArmorView overlayView;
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
                overlayView.setStats(null);
            } else if (nativeReady) {
                int equipped = ArmorMod.nativeFillStats(stats);
                long now = SystemClock.uptimeMillis();
                if (equipped >= 0) {
                    lastGoodDataMs = now;
                    overlayView.setStats(stats);
                } else if (now - lastGoodDataMs > STALE_GRACE_MS) {
                    overlayView.setStats(null);
                }
            } else {
                ensureNative();
            }
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    public ArmorHudOverlay(Activity activity) {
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
        overlayView = new ArmorView(activity);
        overlayView.setOnTouchListener(this::handleTouch);
        overlayView.setContentDescription(activity.getString(R.string.inbuilt_mod_armor_durability));
        overlayView.setNativeUnavailable(nativeUnsupported);
        overlayView.setStats(null);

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
        int sizeDp = manager.getOverlayButtonSize(ModIds.ARMOR_DURABILITY);
        scale = Math.max(0.45f, Math.min(1.8f, sizeDp / 56f));
        opacity = manager.getOverlayOpacity(ModIds.ARMOR_DURABILITY);
        isLocked = manager.isOverlayLocked(ModIds.ARMOR_DURABILITY);
    }

    // ------------------------------------------------------------------ native

    private void ensureNative() {
        if (nativeReady || nativeUnsupported || nativeInitQueued || !isShowing) return;
        if (!ArmorMod.isSupportedVersion()) {
            markUnavailable("armor durability HUD is only verified for Minecraft 1.21.80");
            return;
        }
        // The hook stays installed for the whole process, so turning the HUD off and on again
        // only has to flip the native flag: no waiting, no scanning.
        if (ArmorMod.isInitialized()) {
            onNativeReady();
            return;
        }
        if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
            markUnavailable("the armor durability HUD hook did not install after "
                    + NATIVE_INIT_MAX_ATTEMPTS + " attempts");
            return;
        }

        nativeInitQueued = true;
        final long delay = nativeInitAttempts == 0
                ? 0L : NATIVE_RETRY_DELAYS_MS[nativeInitAttempts - 1];
        nativeInitAttempts++;
        // Installing scans the game library, so it runs on a worker thread, never on the UI thread.
        final Runnable attempt = () -> NativeInitWorker.run(() -> {
            final boolean installed = ArmorMod.init();
            handler.post(() -> {
                nativeInitQueued = false;
                if (!isShowing) return;
                if (installed) {
                    onNativeReady();
                } else if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
                    markUnavailable("the armor durability HUD hook did not install");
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
        ArmorView view = overlayView;
        if (view != null) view.setNativeUnavailable(false);
    }

    private void markUnavailable(String reason) {
        nativeUnsupported = true;
        if (!nativeUnavailableLogged) {
            nativeUnavailableLogged = true;
            Log.w(TAG, reason);
        }
        ArmorView view = overlayView;
        if (view != null) view.setNativeUnavailable(true);
    }

    private void syncNative() {
        if (!nativeReady) return;
        ArmorMod.nativeSetEnabled(isShowing && visible);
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
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.ARMOR_DURABILITY, wmParams.x, wmParams.y);
        } else if (overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, params.leftMargin, params.topMargin);
            params.leftMargin = position.x;
            params.topMargin = position.y;
            overlayView.setLayoutParams(params);
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.ARMOR_DURABILITY, position.x, position.y);
        }
    }

    private boolean handleTouch(View view, MotionEvent event) {
        if (!isHudEditorMode) return false;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.selectHudEditorDisplay(ModIds.ARMOR_DURABILITY);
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
                    manager.setOverlayPosition(ModIds.ARMOR_DURABILITY, x, y);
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
            overlayView.setStats(null);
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
            InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.ARMOR_DURABILITY, wmParams.x, wmParams.y);
        }
    }

    void reloadFromSettings() {
        applyConfigurationChanges();
        if (overlayView == null || wmParams == null) return;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        int x = manager.getOverlayPositionX(ModIds.ARMOR_DURABILITY, wmParams.x);
        int y = manager.getOverlayPositionY(ModIds.ARMOR_DURABILITY, wmParams.y);
        overlayView.post(() -> updatePosition(x, y));
    }

    // ------------------------------------------------------------------ drawing

    private static final int[] SLOT_ICONS = {
            R.drawable.ic_armor_helmet,
            R.drawable.ic_armor_chestplate,
            R.drawable.ic_armor_leggings,
            R.drawable.ic_armor_boots
    };

    private static final int[] DIAMOND_ICONS = {
            R.drawable.ic_armor_diamond_helmet,
            R.drawable.ic_armor_diamond_chestplate,
            R.drawable.ic_armor_diamond_leggings,
            R.drawable.ic_armor_diamond_boots
    };

    private static final int[] IRON_ICONS = {
            R.drawable.ic_armor_iron_helmet,
            R.drawable.ic_armor_iron_chestplate,
            R.drawable.ic_armor_iron_leggings,
            R.drawable.ic_armor_iron_boots
    };

    private static final int[] GOLD_ICONS = {
            R.drawable.ic_armor_gold_helmet,
            R.drawable.ic_armor_gold_chestplate,
            R.drawable.ic_armor_gold_leggings,
            R.drawable.ic_armor_gold_boots
    };

    private static final int[] LEATHER_ICONS = {
            R.drawable.ic_armor_leather_helmet,
            R.drawable.ic_armor_leather_chestplate,
            R.drawable.ic_armor_leather_leggings,
            R.drawable.ic_armor_leather_boots
    };

    private static final int[] CHAINMAIL_ICONS = {
            R.drawable.ic_armor_chainmail_helmet,
            R.drawable.ic_armor_chainmail_chestplate,
            R.drawable.ic_armor_chainmail_leggings,
            R.drawable.ic_armor_chainmail_boots
    };

    /** Rows of MATERIAL_ICONS. Chainmail has no durability row, the native side flags it. */
    private static final int MATERIAL_IRON = 1;
    private static final int MATERIAL_CHAINMAIL = 4;
    private static final int[][] MATERIAL_ICONS = {DIAMOND_ICONS, IRON_ICONS, GOLD_ICONS, LEATHER_ICONS, CHAINMAIL_ICONS};

    /**
     * Max durability per material and slot. The native side does not report the material, so this
     * is how a piece is recognised. One point above is accepted too, because published tables
     * differ by one.
     */
    private static final int[][] MATERIAL_MAX_DAMAGE = {
            {363, 528, 495, 429}, // diamond
            {165, 240, 225, 195}, // iron
            {77, 112, 105, 91},   // gold
            {55, 80, 75, 65}      // leather
    };

    /** Index into the material tables, or -1 for any other piece. */
    private static int materialOf(int slot, float maxDamage) {
        int max = Math.round(maxDamage);
        for (int m = 0; m < MATERIAL_MAX_DAMAGE.length; ++m) {
            int base = MATERIAL_MAX_DAMAGE[m][slot];
            if (max == base || max == base + 1) return m;
        }
        return -1;
    }

    /**
     * Dashed outline of each sprite for the "armor data unavailable" state, on the sprite's own
     * 16 x 16 grid (1 cell = 1 dp at scale 1). Every dash is a polyline x0, y0, x1, y1, ...
     * following the exact silhouette edge. Dashes are 2 dp long with an L-shaped dash on every
     * corner, and the ~1 dp gaps on each straight edge are spread evenly (edges too short for a
     * gap stay solid).
     */
    private static final float[][][] SLOT_DASHES = {
            new float[][]{
                {3.0f, 6.0f, 3.0f, 5.0f, 4.0f, 5.0f, 4.0f, 4.0f, 5.0f, 4.0f, 5.0f, 3.0f, 6.0f, 3.0f},
                {7.0f, 3.0f, 9.0f, 3.0f},
                {10.0f, 3.0f, 11.0f, 3.0f, 11.0f, 4.0f, 12.0f, 4.0f, 12.0f, 5.0f, 13.0f, 5.0f, 13.0f, 6.0f},
                {13.0f, 7.0f, 13.0f, 9.0f},
                {13.0f, 10.0f, 13.0f, 11.0f, 12.0f, 11.0f, 12.0f, 12.0f, 10.0f, 12.0f, 10.0f, 11.0f, 9.0f, 11.0f},
                {7.0f, 11.0f, 6.0f, 11.0f, 6.0f, 12.0f, 4.0f, 12.0f, 4.0f, 11.0f, 3.0f, 11.0f, 3.0f, 10.0f},
                {3.0f, 9.0f, 3.0f, 7.0f}
            },
            new float[][]{
                {1.0f, 3.0f, 1.0f, 2.0f, 2.0f, 2.0f},
                {5.0f, 2.0f, 6.0f, 2.0f, 6.0f, 4.0f, 7.0f, 4.0f, 7.0f, 5.0f, 9.0f, 5.0f, 9.0f, 4.0f, 10.0f, 4.0f, 10.0f, 2.0f, 11.0f, 2.0f},
                {14.0f, 2.0f, 15.0f, 2.0f, 15.0f, 3.0f},
                {15.0f, 4.0f, 15.0f, 6.0f},
                {15.0f, 7.0f, 15.0f, 8.0f, 13.0f, 8.0f, 13.0f, 9.0f},
                {13.0f, 12.0f, 13.0f, 13.0f, 12.0f, 13.0f, 12.0f, 14.0f, 11.0f, 14.0f, 11.0f, 15.0f, 10.0f, 15.0f},
                {9.0f, 15.0f, 7.0f, 15.0f},
                {6.0f, 15.0f, 5.0f, 15.0f, 5.0f, 14.0f, 4.0f, 14.0f, 4.0f, 13.0f, 3.0f, 13.0f, 3.0f, 12.0f},
                {3.0f, 9.0f, 3.0f, 8.0f, 1.0f, 8.0f, 1.0f, 7.0f},
                {1.0f, 6.0f, 1.0f, 4.0f}
            },
            new float[][]{
                {3.0f, 4.0f, 3.0f, 3.0f, 4.0f, 3.0f, 4.0f, 2.0f, 5.0f, 2.0f},
                {7.0f, 2.0f, 9.0f, 2.0f},
                {11.0f, 2.0f, 12.0f, 2.0f, 12.0f, 3.0f, 13.0f, 3.0f, 13.0f, 4.0f},
                {13.0f, 5.6667f, 13.0f, 7.6667f},
                {13.0f, 9.3333f, 13.0f, 11.3333f},
                {13.0f, 13.0f, 13.0f, 14.0f, 12.0f, 14.0f},
                {10.0f, 14.0f, 9.0f, 14.0f, 9.0f, 13.0f},
                {9.0f, 11.5f, 9.0f, 9.5f},
                {9.0f, 8.0f, 9.0f, 7.0f, 7.0f, 7.0f, 7.0f, 8.0f},
                {7.0f, 9.5f, 7.0f, 11.5f},
                {7.0f, 13.0f, 7.0f, 14.0f, 6.0f, 14.0f},
                {4.0f, 14.0f, 3.0f, 14.0f, 3.0f, 13.0f},
                {3.0f, 11.3333f, 3.0f, 9.3333f},
                {3.0f, 7.6667f, 3.0f, 5.6667f}
            },
            new float[][]{
                {3.0f, 4.0f, 3.0f, 3.0f, 5.0f, 3.0f, 5.0f, 4.0f, 6.0f, 4.0f, 6.0f, 6.0f, 7.0f, 6.0f, 7.0f, 7.0f},
                {7.0f, 8.0f, 7.0f, 10.0f},
                {7.0f, 11.0f, 7.0f, 12.0f, 5.0f, 12.0f, 5.0f, 13.0f, 4.0f, 13.0f},
                {2.0f, 13.0f, 1.0f, 13.0f, 1.0f, 12.0f},
                {1.0f, 11.0f, 1.0f, 10.0f, 2.0f, 10.0f, 2.0f, 9.0f, 3.0f, 9.0f, 3.0f, 8.0f},
                {3.0f, 7.0f, 3.0f, 5.0f},
                {9.0f, 7.0f, 9.0f, 6.0f, 10.0f, 6.0f, 10.0f, 4.0f, 11.0f, 4.0f, 11.0f, 3.0f, 13.0f, 3.0f, 13.0f, 4.0f},
                {13.0f, 5.0f, 13.0f, 7.0f},
                {13.0f, 8.0f, 13.0f, 9.0f, 14.0f, 9.0f, 14.0f, 10.0f, 15.0f, 10.0f, 15.0f, 11.0f},
                {15.0f, 12.0f, 15.0f, 13.0f, 14.0f, 13.0f},
                {12.0f, 13.0f, 11.0f, 13.0f, 11.0f, 12.0f, 9.0f, 12.0f, 9.0f, 11.0f},
                {9.0f, 10.0f, 9.0f, 8.0f}
            }
    };

    private final class ArmorView extends View {
        private static final float PAD_X = 4f;
        private static final float PAD_Y = 3f;
        private static final float ROW_H = 15f;
        private static final float ICON_SIZE = 16f;
        /** The helmet sprite is shorter than the other pieces; pull the rows below it up by this much. */
        private static final float HELMET_PULL = 2f;
        /** Same for the boots: their sprite is short, so tuck them closer to the leggings. */
        private static final float BOOTS_PULL = 2f;
        /** Percent column on the left (right-aligned, fits "100%"), icon column on the right. */
        private static final float TEXT_RIGHT = PAD_X + 25f;
        private static final float ICON_X = TEXT_RIGHT + 3f;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF rect = new RectF();
        private final Rect iconSrc = new Rect();
        private final RectF iconDst = new RectF();
        private final Typeface boldTypeface = Typeface.create("sans-serif-medium", Typeface.BOLD);
        private final Typeface regularTypeface = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Bitmap[] icons = new Bitmap[PLAYER_SLOTS];
        private final Bitmap[][] materialIcons = new Bitmap[MATERIAL_ICONS.length][PLAYER_SLOTS];
        private final float[] data = new float[ArmorMod.STATS_SIZE];
        private final Path[] outlinePaths = new Path[PLAYER_SLOTS];
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int goodColor;
        private final int warnColor;
        private final int badColor;
        private boolean nativeUnavailable;
        private final float d = density;

        ArmorView(Activity context) {
            super(context);
            paint.setSubpixelText(true);
            iconPaint.setDither(true);
            setWillNotDraw(false);
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setColor(0xFFFFFFFF);
            outlinePaint.setStrokeWidth(0.7f);
            outlinePaint.setStrokeCap(Paint.Cap.BUTT);
            outlinePaint.setStrokeJoin(Paint.Join.MITER);
            for (int i = 0; i < PLAYER_SLOTS; ++i) {
                Path path = new Path();
                for (float[] dash : SLOT_DASHES[i]) {
                    path.moveTo(dash[0], dash[1]);
                    for (int k = 2; k + 1 < dash.length; k += 2) path.lineTo(dash[k], dash[k + 1]);
                }
                outlinePaths[i] = path;
            }
            goodColor = ContextCompat.getColor(context, R.color.net_good);
            warnColor = ContextCompat.getColor(context, R.color.net_warn);
            badColor = ContextCompat.getColor(context, R.color.net_bad);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            for (int i = 0; i < PLAYER_SLOTS; ++i) {
                icons[i] = BitmapFactory.decodeResource(context.getResources(), SLOT_ICONS[i], options);
                for (int m = 0; m < MATERIAL_ICONS.length; ++m) {
                    materialIcons[m][i] = BitmapFactory.decodeResource(
                            context.getResources(), MATERIAL_ICONS[m][i], options);
                }
            }
        }

        void setStats(float[] values) {
            boolean changed = false;
            if (values == null) {
                for (int i = 0; i < data.length; ++i) {
                    if (data[i] != 0f) { data[i] = 0f; changed = true; }
                }
            } else {
                int n = Math.min(values.length, data.length);
                for (int i = 0; i < n; ++i) {
                    if (data[i] != values[i]) { data[i] = values[i]; changed = true; }
                }
            }
            // The refresh runs every 100 ms; only redraw when a number actually changed.
            if (changed) invalidate();
        }

        void setNativeUnavailable(boolean unavailable) {
            nativeUnavailable = unavailable;
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = Math.round(BASE_WIDTH_DP * scale * d);
            int height = Math.round(BASE_HEIGHT_DP * scale * d);
            setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float s = scale * d;
            if (getWidth() <= 0 || getHeight() <= 0) return;

            canvas.save();
            canvas.scale(s, s);
            drawPanel(canvas);
            for (int slot = 0; slot < PLAYER_SLOTS; ++slot) {
                if (nativeUnavailable) drawUnavailableSlot(canvas, slot);
                else drawSlot(canvas, slot);
            }
            canvas.restore();
        }

        /** No background in play; the HUD editor only gets a faint frame so the panel can be grabbed. */
        private void drawPanel(Canvas canvas) {
            if (!isHudEditorMode) return;
            rect.set(1f, 1f, BASE_WIDTH_DP - 1f, BASE_HEIGHT_DP - 1f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x26FFFFFF);
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(0x55FFFFFF);
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private float slotCenterY(int slot) {
            return PAD_Y + ROW_H / 2f + slot * ROW_H
                    - (slot > 0 ? HELMET_PULL : 0f) - (slot == 3 ? BOOTS_PULL : 0f);
        }

        /** No game data: a dashed white outline of the piece, no percentage. */
        private void drawUnavailableSlot(Canvas canvas, int slot) {
            canvas.save();
            canvas.translate(ICON_X, slotCenterY(slot) - ICON_SIZE / 2f);
            canvas.drawPath(outlinePaths[slot], outlinePaint);
            canvas.restore();
        }

        private void drawSlot(Canvas canvas, int slot) {
            int base = slot * ArmorMod.FLOATS_PER_SLOT;
            boolean present = data[base + ArmorMod.IDX_PRESENT] > 0.5f;
            float max = data[base + ArmorMod.IDX_MAX_DAMAGE];
            float remaining = data[base + ArmorMod.IDX_REMAINING];
            boolean durable = present && max > 0f;
            float fraction = durable ? Math.max(0f, Math.min(1f, remaining / max)) : 0f;

            float centerY = slotCenterY(slot);

            // Icon: transparent PNG, drawn as is. An empty slot is only dimmed.
            int material = present ? materialOf(slot, max) : -1;
            if (material == MATERIAL_IRON
                    && Math.round(data[base + ArmorMod.IDX_PRESENT]) == ArmorMod.PRESENT_CHAINMAIL) {
                material = MATERIAL_CHAINMAIL;
            }
            Bitmap icon = material >= 0 ? materialIcons[material][slot] : icons[slot];
            if (icon != null) {
                iconPaint.setAlpha(present ? 255 : 70);
                iconSrc.set(0, 0, icon.getWidth(), icon.getHeight());
                iconDst.set(ICON_X, centerY - ICON_SIZE / 2f, ICON_X + ICON_SIZE, centerY + ICON_SIZE / 2f);
                canvas.drawBitmap(icon, iconSrc, iconDst, iconPaint);
            }

            int statusColor = fraction >= 0.5f ? goodColor : (fraction >= 0.2f ? warnColor : badColor);

            // Percent right next to the icon, coloured by wear. The shadow keeps it readable
            // now that there is no panel behind it.
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTextSize(10f);
            paint.setShadowLayer(1.6f, 0f, 0.8f, 0xCC000000);
            if (durable) {
                paint.setTypeface(boldTypeface);
                paint.setColor(statusColor);
                canvas.drawText(percentText(remaining, max), TEXT_RIGHT, centerY + 3.6f, paint);
            } else {
                paint.setTypeface(regularTypeface);
                paint.setColor(0xFF8A90A0);
                canvas.drawText("\u2014", TEXT_RIGHT, centerY + 3.6f, paint);
            }
            paint.clearShadowLayer();
        }

        /** Whole percent; a piece that still has any durability never shows 0%. */
        private String percentText(float remaining, float max) {
            int percent = Math.round(Math.max(0f, Math.min(remaining, max)) * 100f / max);
            if (percent == 0 && remaining > 0f) percent = 1;
            return percent + "%";
        }

        private void drawCenteredText(Canvas canvas, String text, float centerX, float centerY, Paint textPaint) {
            Paint.FontMetrics metrics = textPaint.getFontMetrics();
            float baseline = centerY - (metrics.ascent + metrics.descent) / 2f;
            canvas.drawText(text, centerX, baseline, textPaint);
        }
    }
}

package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.Locale;
import java.util.function.BooleanSupplier;

import org.levimc.launcher.core.mods.inbuilt.nativemod.DeathPointMod;
import org.levimc.launcher.preloader.PreloaderInput;

/**
 * DeathPoint overlay: a transparent, passive full-screen window above the game
 * surface. Shows a marker for the place of the last death: a pixel skull icon,
 * the exact distance in blocks below it in a Minecraft-style pixel font, and
 * an arrow pointing towards the death point relative to the player's view.
 *
 * The marker is pinned near the screen border in the direction of the death
 * point (compass style), so it always stays readable without covering the
 * crosshair. The native side (see {@code DeathPointMod}) publishes the live
 * player position / head yaw and the recorded death position.
 */
public final class DeathPointOverlay {
    private static final String TAG = "LeviDeathPoint";

    /** Safe margin from the screen edges (dp) for the marker centre. */
    private static final float EDGE_MARGIN_X_DP = 34f;
    private static final float EDGE_MARGIN_Y_DP = 46f;
    /** Smoothing factor of the direction arrow per frame (0..1). */
    private static final float YAW_SMOOTHING = 0.35f;

    /** 8x8 pixel skull; bit 7 = leftmost column. 1 = bone pixel. */
    private static final int[] SKULL = {
            0x3C, 0x7E, 0xFF, 0x99, 0x99, 0xFF, 0x7E, 0x5A
    };

    /** 5x7 pixel glyphs, row-major bitmaps (bit 4 = leftmost column). */
    private static final int[][] DIGITS = {
            {0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E}, // 0
            {0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E}, // 1
            {0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F}, // 2
            {0x0E, 0x11, 0x01, 0x06, 0x01, 0x11, 0x0E}, // 3
            {0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02}, // 4
            {0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E}, // 5
            {0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E}, // 6
            {0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08}, // 7
            {0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E}, // 8
            {0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C}, // 9
    };
    private static final int[] GLYPH_PERIOD = {0x00, 0x00, 0x00, 0x00, 0x00, 0x18, 0x18}; // .
    private static final int[] GLYPH_M = {0x00, 0x00, 0x1A, 0x15, 0x15, 0x15, 0x15}; // m
    private static final int[] GLYPH_MINUS = {0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00}; // -
    private static final int GLYPH_COLS = 5;
    private static final int GLYPH_ROWS = 7;
    private static final int GLYPH_GAP = 1;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BooleanSupplier inputActive;

    private final float[] state = new float[DeathPointMod.STATE_SIZE];
    private boolean hasData;
    private float distance;
    private float displayedRel;
    private float lastSeq = -1f;

    private volatile DeathPointView overlayView;
    private WindowManager.LayoutParams wmParams;
    private FrameLayout fallbackRoot;
    private boolean isShowing;
    private boolean wanted;
    private boolean active;
    private boolean frameScheduled;
    private View gameSurface;

    private Runnable pendingShowRunnable;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!active) {
                return;
            }
            if (inputActive.getAsBoolean()) {
                suspendForInput();
                postFrame();
                return;
            }
            if (!wanted) {
                return;
            }
            if (!isShowing) {
                if (pendingShowRunnable == null) {
                    showInternal();
                }
                return;
            }
            if (overlayView == null) {
                return;
            }
            poll();
            postFrame();
        }
    };

    private void postFrame() {
        if (frameScheduled || !active) return;
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void cancelFrame() {
        if (!frameScheduled) return;
        frameScheduled = false;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
    }

    public DeathPointOverlay(Activity activity, View gameSurface) {
        this(activity, gameSurface, () -> false);
    }

    public DeathPointOverlay(Activity activity, View gameSurface, BooleanSupplier inputActive) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.gameSurface = gameSurface;
        this.inputActive = inputActive != null ? inputActive : () -> false;
    }

    public void setGameSurface(View surface) {
        this.gameSurface = surface;
    }

    public void show() {
        wanted = true;
        if (inputActive.getAsBoolean()) {
            cancelPendingShow();
            if (isShowing) detachView();
            postFrame();
            return;
        }
        if (isShowing) return;
        cancelPendingShow();
        pendingShowRunnable = this::showInternal;
        boolean windowReady = activity.getWindow() != null
                && activity.getWindow().getDecorView().isAttachedToWindow();
        handler.postDelayed(pendingShowRunnable, windowReady ? 0L : 250L);
    }

    private void cancelPendingShow() {
        if (pendingShowRunnable == null) return;
        handler.removeCallbacks(pendingShowRunnable);
        pendingShowRunnable = null;
    }

    /**
     * While a text field expects input, remove the window instead of covering
     * the keyboard; the frame loop re-attaches it once input goes away.
     */
    private void suspendForInput() {
        cancelPendingShow();
        if (isShowing) detachView();
    }

    private void showInternal() {
        pendingShowRunnable = null;
        if (isShowing || !wanted || activity.isFinishing() || activity.isDestroyed()) return;
        if (inputActive.getAsBoolean()) {
            postFrame();
            return;
        }

        overlayView = new DeathPointView(activity);
        overlayView.setContentDescription("death point overlay");

        try {
            wmParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wmParams.gravity = Gravity.TOP | Gravity.START;
            wmParams.x = 0;
            wmParams.y = 0;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();
            windowManager.addView(overlayView, wmParams);
            isShowing = true;
        } catch (Exception windowError) {
            showFallback();
        }

        if (isShowing) {
            overlayView.setVisibility(View.VISIBLE);
            postFrame();
        }
    }

    private void showFallback() {
        View root = activity.findViewById(android.R.id.content);
        if (!(root instanceof FrameLayout) || overlayView == null) {
            overlayView = null;
            wmParams = null;
            return;
        }
        fallbackRoot = (FrameLayout) root;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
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

    /** Starts/stops the per-frame poll and redraw (pause/resume). */
    public void setActive(boolean enabled) {
        if (active == enabled) return;
        active = enabled;
        if (!enabled) {
            cancelFrame();
            clearData();
            return;
        }
        postFrame();
    }

    private void clearData() {
        hasData = false;
        lastSeq = -1f;
        DeathPointView view = overlayView;
        if (view != null) view.invalidate();
    }

    private void poll() {
        DeathPointView view = overlayView;
        if (view == null) return;

        final boolean menuOpen = PreloaderInput.isShowingMenu()
                || PreloaderInput.isPauseMenuOpen();
        final boolean hadData = hasData;
        hasData = false;
        if (!menuOpen && DeathPointMod.isInitialized()) {
            final int ok = DeathPointMod.nativeFillState(state);
            if (ok == 1 && state[7] > 0.5f) {
                final float dx = state[4] - state[0];
                final float dy = state[5] - state[1];
                final float dz = state[6] - state[2];
                final float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                final float targetYaw =
                        (float) Math.toDegrees(Math.atan2(-dx, dz));
                final float rel = normalizeDeg(targetYaw - state[3]);
                if (Float.isFinite(dist) && Float.isFinite(rel)) {
                    final float seq = state[8];
                    if (!hadData || seq != lastSeq) {
                        displayedRel = rel;
                        lastSeq = seq;
                    } else {
                        displayedRel += normalizeDeg(rel - displayedRel) * YAW_SMOOTHING;
                    }
                    distance = dist;
                    hasData = true;
                }
            }
        }
        if (!hasData) {
            lastSeq = -1f;
        }
        view.invalidate();
    }

    /** Normalises an angle in degrees to (-180, 180]. */
    private static float normalizeDeg(float angle) {
        angle = angle % 360f;
        if (angle > 180f) angle -= 360f;
        if (angle <= -180f) angle += 360f;
        return angle;
    }

    public void hide() {
        wanted = false;
        cancelPendingShow();
        active = false;
        cancelFrame();
        detachView();
    }

    private void detachView() {
        if (!isShowing) {
            clearData();
            return;
        }
        isShowing = false;
        try {
            if (wmParams != null && windowManager != null && overlayView != null) {
                windowManager.removeView(overlayView);
            } else if (fallbackRoot != null && overlayView != null) {
                fallbackRoot.removeView(overlayView);
            }
        } catch (Exception ignored) {
        }
        overlayView = null;
        fallbackRoot = null;
        wmParams = null;
        clearData();
    }

    public boolean isShowing() {
        return isShowing;
    }

    private static int[] glyph(char c) {
        if (c >= '0' && c <= '9') return DIGITS[c - '0'];
        if (c == '.') return GLYPH_PERIOD;
        if (c == 'm') return GLYPH_M;
        if (c == '-') return GLYPH_MINUS;
        return null;
    }

    private final class DeathPointView extends View {
        private final Paint platePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pixelPaint = new Paint();
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrowPath = new Path();
        private final int[] surfaceLoc = new int[2];
        private final int[] selfLoc = new int[2];

        DeathPointView(Activity activity) {
            super(activity);
            setWillNotDraw(false);
            pixelPaint.setAntiAlias(false);
            pixelPaint.setStyle(Paint.Style.FILL);
            platePaint.setStyle(Paint.Style.FILL);
            ringPaint.setStyle(Paint.Style.STROKE);
            arrowPaint.setStyle(Paint.Style.FILL);
            arrowStroke.setStyle(Paint.Style.STROKE);
            arrowStroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!hasData) return;

            final int sw;
            final int sh;
            if (gameSurface != null && gameSurface.getWidth() > 0 && gameSurface.getHeight() > 0) {
                sw = gameSurface.getWidth();
                sh = gameSurface.getHeight();
                gameSurface.getLocationOnScreen(surfaceLoc);
            } else {
                sw = getWidth();
                sh = getHeight();
                surfaceLoc[0] = 0;
                surfaceLoc[1] = 0;
            }
            if (sw <= 0 || sh <= 0) return;

            getLocationOnScreen(selfLoc);
            final float offX = surfaceLoc[0] - selfLoc[0];
            final float offY = surfaceLoc[1] - selfLoc[1];
            final float density = getResources().getDisplayMetrics().density;

            final float cx = offX + sw * 0.5f;
            final float cy = offY + sh * 0.5f;
            final float iconCell = Math.max(2f, 4.2f * density);
            final float iconR = iconCell * 4.5f;
            final float marginX = iconR + EDGE_MARGIN_X_DP * density;
            final float marginY = iconR + EDGE_MARGIN_Y_DP * density;
            final float halfW = Math.max(1f, sw * 0.5f - marginX);
            final float halfH = Math.max(1f, sh * 0.5f - marginY);

            // Direction from the player's view to the death point:
            // displayedRel > 0 is to the right, 0 is straight ahead.
            final double rad = Math.toRadians(displayedRel);
            final float ux = (float) Math.sin(rad);
            final float uy = (float) -Math.cos(rad);
            final float tx = Math.abs(ux) > 1e-4f ? halfW / Math.abs(ux) : Float.MAX_VALUE;
            final float ty = Math.abs(uy) > 1e-4f ? halfH / Math.abs(uy) : Float.MAX_VALUE;
            final float t = Math.min(tx, ty);
            final float mx = cx + ux * t;
            final float my = cy + uy * t;

            // Distance text: one decimal + "m" in a 5x7 pixel font.
            final String text = String.format(Locale.US, "%.1f", distance) + "m";
            final float px = Math.max(2f, Math.round(2f * density));
            final int textCols = measureColumns(text);
            final float textW = textCols * px;
            final float textH = GLYPH_ROWS * px;
            final float gap = 4f * density;
            final float textTop = my + iconR + gap;
            float textLeft = mx - textW * 0.5f;
            textLeft = Math.max(offX + 4f * density,
                    Math.min(offX + sw - 4f * density - textW, textLeft));

            // Arrow beyond the icon; when pointing down it is pushed past the text.
            final float arrowGap = 3f * density;
            final float extraDown = uy > 0.2f ? textH + gap : 0f;
            final float baseDist = iconR + arrowGap + extraDown;
            final float arrowLen = 11f * density;
            final float arrowHalfW = 8f * density;
            final float bx = mx + ux * baseDist;
            final float by = my + uy * baseDist;
            final float tipX = bx + ux * arrowLen;
            final float tipY = by + uy * arrowLen;
            final float perpX = -uy;
            final float perpY = ux;
            arrowPath.reset();
            arrowPath.moveTo(tipX, tipY);
            arrowPath.lineTo(bx + perpX * arrowHalfW, by + perpY * arrowHalfW);
            arrowPath.lineTo(bx - perpX * arrowHalfW, by - perpY * arrowHalfW);
            arrowPath.close();
            arrowPaint.setColor(0xFFE53935);
            canvas.drawPath(arrowPath, arrowPaint);
            arrowStroke.setStrokeWidth(Math.max(1.5f, 1.4f * density));
            arrowStroke.setColor(0xFF1A1A1A);
            canvas.drawPath(arrowPath, arrowStroke);

            // Dark backing plate + red ring behind the skull.
            platePaint.setColor(0xB3000000);
            canvas.drawCircle(mx, my, iconR, platePaint);
            ringPaint.setStrokeWidth(Math.max(1.5f, 1.5f * density));
            ringPaint.setColor(0xFFE53935);
            canvas.drawCircle(mx, my, iconR, ringPaint);

            // Pixel skull.
            final float skullLeft = Math.round(mx - iconCell * 4f);
            final float skullTop = Math.round(my - iconCell * 4f);
            pixelPaint.setColor(0xFFF5F1E6);
            for (int row = 0; row < SKULL.length; row++) {
                final int bits = SKULL[row];
                for (int col = 0; col < 8; col++) {
                    if ((bits & (0x80 >> col)) == 0) continue;
                    final float x = skullLeft + col * iconCell;
                    final float y = skullTop + row * iconCell;
                    canvas.drawRect(x, y, x + iconCell + 0.5f, y + iconCell + 0.5f, pixelPaint);
                }
            }

            // Distance text with a Minecraft-style drop shadow (grey, 1 pixel down-right).
            drawPixelText(canvas, text, textLeft, textTop, px, 0xFF3F3F3F, px, px);
            drawPixelText(canvas, text, textLeft, textTop, px, 0xFFFFFFFF, 0f, 0f);
        }

        private void drawPixelText(Canvas canvas, String text, float left, float top,
                                   float px, int color, float shadowDx, float shadowDy) {
            pixelPaint.setColor(color);
            float cursor = Math.round(left + shadowDx);
            final float y0 = Math.round(top + shadowDy);
            for (int i = 0; i < text.length(); i++) {
                final int[] rows = glyph(text.charAt(i));
                if (rows != null) {
                    for (int row = 0; row < GLYPH_ROWS; row++) {
                        final int bits = rows[row];
                        for (int col = 0; col < GLYPH_COLS; col++) {
                            if ((bits & (0x10 >> col)) == 0) continue;
                            final float x = cursor + col * px;
                            final float y = y0 + row * px;
                            canvas.drawRect(x, y, x + px + 0.5f, y + px + 0.5f, pixelPaint);
                        }
                    }
                }
                cursor += (GLYPH_COLS + GLYPH_GAP) * px;
            }
        }

        private int measureColumns(String text) {
            int cols = 0;
            for (int i = 0; i < text.length(); i++) {
                cols += GLYPH_COLS;
                if (i + 1 < text.length()) cols += GLYPH_GAP;
            }
            return cols;
        }
    }
}

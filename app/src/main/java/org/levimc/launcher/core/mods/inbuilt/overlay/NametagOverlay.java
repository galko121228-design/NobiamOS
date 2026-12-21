package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.function.BooleanSupplier;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NametagMod;
import org.levimc.launcher.preloader.PreloaderInput;

/**
 * Nametag icon: a transparent, passive full-screen overlay that draws a custom client icon to
 * the left of the local player's own name tag.
 *
 * The native side publishes the name tag's rectangle in HUD pixels (top-left origin, y down;
 * see {@link NametagMod}); this view maps it to pixels of the game surface, scales the icon
 * with the name tag height, vertically centers it on the tag and puts it to the left of the
 * tag. When the tag is not being rendered (sneak, first person, world unload, a menu covers
 * it) the snapshot goes stale and the icon disappears.
 */
public final class NametagOverlay {
    private static final String TAG = "LeviNametag";
    /** Icon side relative to the name tag background height. */
    private static final float ICON_SCALE = 1.05f;
    /** Vertical gap between the tag top edge and the icon, relative to the tag height. */
    private static final float ICON_GAP_SCALE = 0.30f;
    /** Below this on-screen height the icon is too small to draw. */
    private static final float MIN_DRAW_SIZE_PX = 2f;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BooleanSupplier inputActive;

    private final float[] rect = new float[4];
    private final float[] prevRect = new float[4];
    private boolean haveRect;

    private volatile NametagIconView overlayView;
    private WindowManager.LayoutParams wmParams;
    private FrameLayout fallbackRoot;
    private boolean isShowing;
    private boolean wanted;
    private boolean active;
    private boolean frameScheduled;
    private boolean bitmapUnavailable;
    private boolean bitmapUnavailableLogged;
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

    public NametagOverlay(Activity activity, View gameSurface) {
        this(activity, gameSurface, () -> false);
    }

    public NametagOverlay(Activity activity, View gameSurface, BooleanSupplier inputActive) {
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
     * A full-screen NOT_TOUCHABLE child window (alpha 1) with FLAG_NOT_FOCUSABLE is layered
     * above the IME and counts as an obscuring window for Android 12+ untrusted-touch checks.
     * While a text field expects input, remove the window instead of covering the keyboard;
     * the frame loop re-attaches it once the text input goes away.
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

        overlayView = new NametagIconView(activity);
        overlayView.setContentDescription("nametag icon");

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
            clearRect();
            return;
        }
        postFrame();
    }

    private void clearRectState() {
        haveRect = false;
        prevRect[0] = prevRect[1] = prevRect[2] = prevRect[3] = 0f;
    }

    private void clearRect() {
        clearRectState();
        NametagIconView view = overlayView;
        if (view != null) view.invalidate();
    }

    private void poll() {
        NametagIconView view = overlayView;
        if (view == null) return;

        boolean hudVisible = PreloaderInput.shouldForceGlobalModMenu()
                || (PreloaderInput.isHudScreenOpen() && !PreloaderInput.isShowingMenu());
        hudVisible = hudVisible && !PreloaderInput.isPauseMenuOpen();

        boolean fresh = hudVisible && NametagMod.isInitialized() && NametagMod.nativeFillRect(rect);

        boolean changed = fresh != haveRect;
        if (fresh && !changed) {
            changed = rect[0] != prevRect[0] || rect[1] != prevRect[1]
                    || rect[2] != prevRect[2] || rect[3] != prevRect[3];
        }
        haveRect = fresh;
        if (fresh) {
            System.arraycopy(rect, 0, prevRect, 0, 4);
        }
        if (changed) {
            view.invalidate();
        }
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
            clearRectState();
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
        clearRectState();
    }

    public boolean isShowing() {
        return isShowing;
    }

    private final class NametagIconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF dest = new RectF();
        private final int[] surfaceLoc = new int[2];
        private final int[] selfLoc = new int[2];
        private Bitmap bitmap;

        NametagIconView(Activity activity) {
            super(activity);
            setWillNotDraw(false);
            bitmap = loadBitmap();
        }

        private Bitmap loadBitmap() {
            if (bitmapUnavailable) return null;
            try {
                Bitmap decoded = BitmapFactory.decodeResource(
                        getResources(), R.drawable.ic_nobiam_nametag);
                if (decoded == null && !bitmapUnavailableLogged) {
                    bitmapUnavailableLogged = true;
                    Log.w(TAG, "ic_nobiam_nametag could not be decoded; icon disabled");
                }
                return decoded;
            } catch (Exception e) {
                if (!bitmapUnavailableLogged) {
                    bitmapUnavailableLogged = true;
                    Log.w(TAG, "ic_nobiam_nametag missing; icon disabled", e);
                }
                bitmapUnavailable = true;
                return null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!haveRect || bitmap == null) return;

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

            final float left = rect[0];
            final float right = rect[1];
            final float top = rect[2];
            final float bottom = rect[3];

            final float nameTagHeight = bottom - top;
            if (nameTagHeight <= 0f) return;

            final float target = nameTagHeight * ICON_SCALE;
            if (target < MIN_DRAW_SIZE_PX) return;

            final float offX = surfaceLoc[0] - selfLoc[0];
            final float offY = surfaceLoc[1] - selfLoc[1];
            final float tagLeftPx = offX + left;
            final float centerYPx = offY + (top + bottom) * 0.5f;
            final float gap = nameTagHeight * ICON_GAP_SCALE;

            final int bw = bitmap.getWidth();
            final int bh = bitmap.getHeight();
            if (bw <= 0 || bh <= 0) return;
            final float scale = target / Math.max(bw, bh);
            final float drawW = bw * scale;
            final float drawH = bh * scale;

            // Left of the name tag, vertically centered on it.
            final float rightPx = tagLeftPx - gap;
            final float leftPx = rightPx - drawW;
            final float topPx = centerYPx - drawH * 0.5f;

            dest.set(leftPx, topPx, rightPx, topPx + drawH);
            canvas.drawBitmap(bitmap, null, dest, paint);
        }
    }
}

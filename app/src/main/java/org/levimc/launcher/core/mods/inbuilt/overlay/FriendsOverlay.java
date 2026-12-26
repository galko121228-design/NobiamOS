package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.nativemod.FriendsMod;
import org.levimc.launcher.preloader.PreloaderInput;

/**
 * Friends overlay: a transparent, passive full-screen window above the game
 * surface that draws a green frame, the nickname and a FRIEND badge for the
 * players whose nickname is on the friends list. Own module, independent of
 * ESP: the native Friends hook (friends.cpp) publishes only friend entries.
 */
public final class FriendsOverlay {
    private static final String TAG = "LeviFriends";

    /** Body box height relative to the on-screen name-tag height. */
    private static final float BOX_HEIGHT_SCALE = 6.2f;
    /** Body box width relative to its own height (player ~0.6m wide, ~1.9m tall). */
    private static final float BOX_WIDTH_RATIO = 0.42f;
    /** Text size relative to the name-tag height. */
    private static final float TEXT_SCALE = 0.95f;
    private static final float MIN_TEXT_SIZE = 8f;
    private static final float MAX_TEXT_SIZE = 26f;
    /** Below this on-screen tag height the entry is too far away to draw. */
    private static final float MIN_TAG_HEIGHT = 2f;
    private static final float BADGE_SCALE = 0.7f;
    /** Friend highlight palette. */
    private static final int FRIEND_COLOR = 0xFF5CF06A;
    private static final int FRIEND_FILL = 0x2A5CF06A;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BooleanSupplier inputActive;

    private final float[] rects = new float[FriendsMod.MAX_ENTRIES * 4];
    private final byte[] names = new byte[FriendsMod.MAX_ENTRIES * FriendsMod.NAME_STRIDE];
    private final String[] nameStrings = new String[FriendsMod.MAX_ENTRIES];
    private int entryCount;

    private volatile FriendsView overlayView;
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

    public FriendsOverlay(Activity activity, View gameSurface) {
        this(activity, gameSurface, () -> false);
    }

    public FriendsOverlay(Activity activity, View gameSurface, BooleanSupplier inputActive) {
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

        overlayView = new FriendsView(activity);
        overlayView.setContentDescription("friends overlay");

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
            clearEntries();
            return;
        }
        postFrame();
    }

    private void clearEntries() {
        entryCount = 0;
        FriendsView view = overlayView;
        if (view != null) view.invalidate();
    }

    private void poll() {
        FriendsView view = overlayView;
        if (view == null) return;

        boolean hudVisible = PreloaderInput.shouldForceGlobalModMenu()
                || (PreloaderInput.isHudScreenOpen() && !PreloaderInput.isShowingMenu());
        hudVisible = hudVisible && !PreloaderInput.isPauseMenuOpen();

        entryCount = 0;
        if (hudVisible && FriendsMod.isInitialized()) {
            final int count = FriendsMod.nativeFillFriends(rects, names);
            if (count > 0) {
                for (int i = 0; i < count && i < FriendsMod.MAX_ENTRIES; i++) {
                    int end = i * FriendsMod.NAME_STRIDE;
                    int start = end;
                    final int limit = end + FriendsMod.NAME_STRIDE;
                    while (end < limit && names[end] != 0) end++;
                    nameStrings[i] = start == end
                            ? ""
                            : new String(names, start, end - start, StandardCharsets.UTF_8);
                }
                entryCount = Math.min(count, FriendsMod.MAX_ENTRIES);
            }
        }
        // Positions change every frame, so always redraw while entries exist.
        view.invalidate();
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
            clearEntries();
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
        clearEntries();
    }

    public boolean isShowing() {
        return isShowing;
    }

    private final class FriendsView extends View {
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF boxRect = new RectF();
        private final int[] surfaceLoc = new int[2];
        private final int[] selfLoc = new int[2];
        private final String badge;

        FriendsView(Activity activity) {
            super(activity);
            setWillNotDraw(false);
            badge = activity.getString(R.string.esp_friend_tag);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (entryCount <= 0) return;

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

            for (int i = 0; i < entryCount; i++) {
                final int base = i * 4;
                final float left = offX + rects[base + 0];
                final float right = offX + rects[base + 1];
                final float top = offY + rects[base + 2];
                final float bottom = offY + rects[base + 3];

                final float tagHeight = bottom - top;
                if (tagHeight < MIN_TAG_HEIGHT) continue;
                final float centerX = (left + right) * 0.5f;

                final float textSize =
                        Math.max(MIN_TEXT_SIZE, Math.min(MAX_TEXT_SIZE, tagHeight * TEXT_SCALE));

                // Body box right below the tag: the player's head is just
                // under the name tag, so the silhouette starts there. It is
                // visible through walls because this window is composited
                // above the whole game surface.
                final float boxHeight = tagHeight * BOX_HEIGHT_SCALE;
                final float boxWidth = boxHeight * BOX_WIDTH_RATIO;
                final float boxTop = bottom + tagHeight * 0.25f;
                boxRect.set(centerX - boxWidth * 0.5f, boxTop,
                        centerX + boxWidth * 0.5f, boxTop + boxHeight);
                boxPaint.setStyle(Paint.Style.FILL);
                boxPaint.setColor(FRIEND_FILL);
                canvas.drawRoundRect(boxRect, 3f, 3f, boxPaint);
                boxPaint.setStyle(Paint.Style.STROKE);
                boxPaint.setStrokeWidth(2.5f);
                boxPaint.setColor(FRIEND_COLOR);
                canvas.drawRoundRect(boxRect, 3f, 3f, boxPaint);

                final String name = nameStrings[i];
                textPaint.setTextSize(textSize);
                textPaint.setColor(FRIEND_COLOR);
                textPaint.setShadowLayer(3f, 0f, 0f, Color.BLACK);
                if (name != null && !name.isEmpty()) {
                    canvas.drawText(name, centerX - textPaint.measureText(name) * 0.5f,
                            boxTop + textSize, textPaint);
                }

                if (badge != null && !badge.isEmpty()) {
                    final float badgeSize = Math.max(9f, Math.min(20f, textSize * BADGE_SCALE));
                    textPaint.setTextSize(badgeSize);
                    textPaint.setColor(FRIEND_COLOR);
                    textPaint.setFakeBoldText(true);
                    final float badgeY = boxTop + boxHeight + badgeSize * 1.1f + 2f;
                    canvas.drawText(badge, centerX - textPaint.measureText(badge) * 0.5f,
                            badgeY, textPaint);
                    textPaint.setFakeBoldText(false);
                }
            }
        }
    }
}

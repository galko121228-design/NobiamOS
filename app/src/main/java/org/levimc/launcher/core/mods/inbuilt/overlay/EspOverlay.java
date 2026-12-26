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
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.model.FriendNames;
import org.levimc.launcher.core.mods.inbuilt.nativemod.EspMod;
import org.levimc.launcher.preloader.PreloaderInput;

/**
 * ESP overlay: a transparent, passive full-screen window above the game
 * surface that draws the nickname, the armor and a body box of every other
 * player the client knows about.
 *
 * The native side publishes each player's name-tag rectangle in HUD pixels
 * (top-left origin, y down) once per frame while the game renders that tag;
 * the game performs the projection and the interpolation, so the labels track
 * the players smoothly. The box is derived from the tag height (the game
 * scales the tag down with distance, so everything shrinks with distance).
 */
public final class EspOverlay {
    private static final String TAG = "LeviEsp";

    /** Body box height relative to the on-screen name-tag height. */
    private static final float BOX_HEIGHT_SCALE = 6.2f;
    /** Body box width relative to its own height (player ~0.6m wide, ~1.9m tall). */
    private static final float BOX_WIDTH_RATIO = 0.42f;
    /** Text size relative to the name-tag height. */
    private static final float TEXT_SCALE = 0.95f;
    /** Armor squares size relative to the text size. */
    private static final float ARMOR_SCALE = 0.8f;
    private static final float MIN_TEXT_SIZE = 8f;
    private static final float MAX_TEXT_SIZE = 26f;
    /** Below this on-screen tag height the entry is too far away to draw. */
    private static final float MIN_TAG_HEIGHT = 2f;
    /** Colors used while the Friends module is on. */
    private static final int FRIEND_COLOR = 0xFF5CF06A;
    private static final int FRIEND_FILL = 0x2A5CF06A;
    private static final int ESP_FILL = 0x141A1A1A;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BooleanSupplier inputActive;

    private final float[] rects = new float[EspMod.MAX_ENTRIES * 4];
    private final int[] armor = new int[EspMod.MAX_ENTRIES * 4];
    private final byte[] names = new byte[EspMod.MAX_ENTRIES * EspMod.NAME_STRIDE];
    private final String[] nameStrings = new String[EspMod.MAX_ENTRIES];
    private int entryCount;
    /**
     * Module state. ESP shows every other player in the classic white look.
     * Friends is independent of ESP: it only marks the players on the friends
     * list (green frame, name and FRIEND badge). With both on, friends are
     * green and everyone else keeps the classic white ESP look.
     */
    private volatile boolean espEnabled;
    private volatile boolean friendsEnabled;
    private volatile Set<String> friendKeys = Collections.emptySet();

    private volatile EspView overlayView;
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

    public EspOverlay(Activity activity, View gameSurface) {
        this(activity, gameSurface, () -> false);
    }

    public EspOverlay(Activity activity, View gameSurface, BooleanSupplier inputActive) {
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

        overlayView = new EspView(activity);
        overlayView.setContentDescription("esp overlay");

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

    /**
     * Applies the ESP and Friends module state. Either module can run on its
     * own: ESP draws all known players in white, Friends draws only the listed
     * players in green with a FRIEND badge.
     */
    public void updateModules(boolean espEnabled, boolean friendsEnabled, List<String> friends) {
        Set<String> keys = new HashSet<>();
        if (friends != null) {
            for (String friend : friends) {
                String key = FriendNames.key(friend);
                if (!key.isEmpty()) keys.add(key);
            }
        }
        friendKeys = keys;
        this.friendsEnabled = friendsEnabled;
        this.espEnabled = espEnabled;
        EspView view = overlayView;
        if (view != null) view.invalidate();
    }

    private void clearEntries() {
        entryCount = 0;
        EspView view = overlayView;
        if (view != null) view.invalidate();
    }

    private void poll() {
        EspView view = overlayView;
        if (view == null) return;

        boolean hudVisible = PreloaderInput.shouldForceGlobalModMenu()
                || (PreloaderInput.isHudScreenOpen() && !PreloaderInput.isShowingMenu());
        hudVisible = hudVisible && !PreloaderInput.isPauseMenuOpen();

        entryCount = 0;
        if (hudVisible && EspMod.isInitialized()) {
            final int count = EspMod.nativeFillEsp(rects, armor, names);
            if (count > 0) {
                for (int i = 0; i < count && i < EspMod.MAX_ENTRIES; i++) {
                    int end = i * EspMod.NAME_STRIDE;
                    int start = end;
                    final int limit = end + EspMod.NAME_STRIDE;
                    while (end < limit && names[end] != 0) end++;
                    nameStrings[i] = start == end
                            ? ""
                            : new String(names, start, end - start, StandardCharsets.UTF_8);
                }
                entryCount = Math.min(count, EspMod.MAX_ENTRIES);
            }
        }
        // Friends only: nothing to draw when neither module is on.
        if (!espEnabled && !friendsEnabled) entryCount = 0;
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

    private final class EspView extends View {
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint armorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF boxRect = new RectF();
        private final int[] surfaceLoc = new int[2];
        private final int[] selfLoc = new int[2];
        private final String friendTag;

        EspView(Activity activity) {
            super(activity);
            setWillNotDraw(false);
            friendTag = activity.getString(R.string.esp_friend_tag);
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

                final String name = nameStrings[i];
                final boolean esp = espEnabled;
                final boolean isFriend = friendsEnabled && FriendNames.matches(name, friendKeys);
                // ESP draws every player; Friends draws only the listed players.
                if (!esp && !isFriend) continue;
                final int boxColor = isFriend ? FRIEND_COLOR : Color.WHITE;
                final int fillColor = isFriend ? FRIEND_FILL : ESP_FILL;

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
                boxPaint.setColor(fillColor);
                canvas.drawRoundRect(boxRect, 3f, 3f, boxPaint);
                boxPaint.setStyle(Paint.Style.STROKE);
                boxPaint.setStrokeWidth(isFriend ? 2.5f : 2f);
                boxPaint.setColor(boxColor);
                canvas.drawRoundRect(boxRect, 3f, 3f, boxPaint);

                // The name goes on top of the box, the armor row inside it.
                textPaint.setTextSize(textSize);
                textPaint.setColor(boxColor);
                textPaint.setShadowLayer(3f, 0f, 0f, Color.BLACK);

                if (name != null && !name.isEmpty()) {
                    canvas.drawText(name, centerX, boxTop + textSize, textPaint);
                }

                if (isFriend && friendTag != null && !friendTag.isEmpty()) {
                    // Small FRIEND badge right under the box so a friend stays
                    // recognizable even in a crowded fight.
                    final float tagSize = Math.max(9f, Math.min(20f, textSize * 0.7f));
                    textPaint.setTextSize(tagSize);
                    textPaint.setColor(FRIEND_COLOR);
                    textPaint.setFakeBoldText(true);
                    final float tagY = boxTop + boxHeight + tagSize * 1.1f + 2f;
                    canvas.drawText(friendTag, centerX - textPaint.measureText(friendTag) * 0.5f,
                            tagY, textPaint);
                    textPaint.setFakeBoldText(false);
                    textPaint.setTextSize(textSize);
                    textPaint.setColor(boxColor);
                }

                if (!esp) continue;  // armor belongs to ESP; Friends only highlights
                final float square = Math.max(4f, textSize * ARMOR_SCALE);
                final float armorY = boxTop + boxHeight - square * 1.6f;
                int drawn = 0;
                int present = 0;
                for (int slot = 0; slot < 4; slot++) {
                    if (armor[base + slot] != 0) present++;
                }
                for (int slot = 0; slot < 4; slot++) {
                    final int material = armor[base + slot];
                    if (material == 0) continue;
                    armorPaint.setColor(armorColor(material));
                    final float rowWidth = present * (square + 2f) - 2f;
                    final float x = centerX - rowWidth * 0.5f + drawn * (square + 2f);
                    boxRect.set(x, armorY, x + square, armorY + square);
                    canvas.drawRoundRect(boxRect, square * 0.25f, square * 0.25f, armorPaint);
                    drawn++;
                }
            }
        }

        private int armorColor(int material) {
            switch (material) {
                case 1: return 0xFFA06540;  // leather
                case 2: return 0xFFE5C545;  // golden
                case 3: return 0xFF9AA0A6;  // chainmail
                case 4: return 0xFFD8D8D8;  // iron
                case 5: return 0xFF4AEDD9;  // diamond
                case 6: return 0xFF7A5C6E;  // netherite
                case 7: return 0xFF2F7F4F;  // turtle
                case 8: return 0xFFDCDCE0;  // elytra
                default: return 0xFF777777; // other
            }
        }
    }
}

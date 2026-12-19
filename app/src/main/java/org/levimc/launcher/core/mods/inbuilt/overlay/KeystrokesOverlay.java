package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.preloader.PreloaderInput;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Compact, low-overhead keyboard and mouse HUD.
 * Key states are fed by MinecraftActivity.dispatchKeyEvent and mouse events by
 * MinecraftActivity.dispatchGenericMotionEvent. It intentionally does not guess
 * touchscreen joystick directions from raw screen coordinates.
 */
public final class KeystrokesOverlay {
    private static final long REFRESH_INTERVAL_MS = 40L;
    private static final long CPS_WINDOW_MS = 1000L;
    private static final float DRAG_THRESHOLD_DP = 6f;
    private static final float BASE_WIDTH_DP = 216f;
    private static final float BASE_HEIGHT_DP = 240f;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> heldKeys = new HashSet<>();
    private final ArrayDeque<Long> leftClicks = new ArrayDeque<>();
    private final ArrayDeque<Long> rightClicks = new ArrayDeque<>();
    private final Object clickLock = new Object();

    private volatile KeystrokesView overlayView;
    private WindowManager.LayoutParams wmParams;
    private FrameLayout fallbackRoot;
    private boolean isShowing;
    private volatile boolean visible;
    private boolean isHudEditorMode;
    private boolean isLocked;
    private boolean leftMouseDown;
    private boolean rightMouseDown;
    private boolean isDragging;
    private volatile boolean nativeAttackHookAvailable;
    private boolean nativeCallbackRegistered;
    private long lastNativeHookCheckAt;
    private volatile long nativeLeftClickPulseUntil;
    private final Runnable nativeAttackListener = this::onNativeAttack;
    private int initialX;
    private int initialY;
    private float initialTouchX;
    private float initialTouchY;
    private float density;
    private float scale = 1f;
    private int opacity = 100;
    private Runnable pendingShowRunnable;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing || !visible || overlayView == null) return;
            refreshNativeHook();
            if (nativeLeftClickPulseUntil != 0 || clicksNeedRefresh() || overlayView.animatingKeys) {
                if (SystemClock.uptimeMillis() >= nativeLeftClickPulseUntil) nativeLeftClickPulseUntil = 0;
                overlayView.invalidate();
            }
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    public KeystrokesOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public void show(int startX, int startY) {
        if (isShowing) return;
        if (pendingShowRunnable != null) handler.removeCallbacks(pendingShowRunnable);
        pendingShowRunnable = () -> showInternal(startX, startY);
        handler.postDelayed(pendingShowRunnable, 250L);
    }

    private void showInternal(int startX, int startY) {
        pendingShowRunnable = null;
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;

        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        applySavedConfiguration(manager);
        overlayView = new KeystrokesView(activity);
        overlayView.setOnTouchListener(this::handleTouch);
        overlayView.setContentDescription(activity.getString(R.string.inbuilt_mod_keystrokes));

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
            windowManager.addView(overlayView, wmParams);
            isShowing = true;
            clampCurrentPosition(true);
        } catch (Exception windowError) {
            showFallback(startX, startY);
        }

        if (isShowing) {
            overlayView.setVisibility(visible ? View.VISIBLE : View.GONE);
            updateVisualConfiguration();
            if (visible) handler.post(refreshRunnable);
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
        int sizeDp = manager.getOverlayButtonSize(ModIds.KEYSTROKES);
        scale = Math.max(0.45f, Math.min(1.8f, sizeDp / 56f));
        opacity = manager.getOverlayOpacity(ModIds.KEYSTROKES);
        isLocked = manager.isOverlayLocked(ModIds.KEYSTROKES);
    }

    public void onKeyEvent(int keyCode, int action) {
        if (!isShowing || !visible || overlayView == null) return;
        boolean changed = action == KeyEvent.ACTION_DOWN ? heldKeys.add(keyCode)
                : action == KeyEvent.ACTION_UP && heldKeys.remove(keyCode);
        if (changed) overlayView.invalidate();
    }

    /** Updates physical mouse state and per-button CPS without consuming the game event. */
    public boolean handleMouseEvent(MotionEvent event) {
        if (!isShowing || !visible || event == null) return false;
        refreshNativeHook();
        int action = event.getActionMasked();
        long now = SystemClock.uptimeMillis();

        boolean mouseDown = action == MotionEvent.ACTION_DOWN
                && event.isFromSource(android.view.InputDevice.SOURCE_MOUSE);
        boolean mouseUp = action == MotionEvent.ACTION_UP
                && event.isFromSource(android.view.InputDevice.SOURCE_MOUSE);
        boolean primaryPressed = (action == MotionEvent.ACTION_BUTTON_PRESS
                && event.getActionButton() == MotionEvent.BUTTON_PRIMARY)
                || (mouseDown && (event.getButtonState() & MotionEvent.BUTTON_PRIMARY) != 0);
        boolean secondaryPressed = (action == MotionEvent.ACTION_BUTTON_PRESS
                && event.getActionButton() == MotionEvent.BUTTON_SECONDARY)
                || (mouseDown && (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0);
        boolean primaryReleased = (action == MotionEvent.ACTION_BUTTON_RELEASE
                && event.getActionButton() == MotionEvent.BUTTON_PRIMARY) || mouseUp;
        boolean secondaryReleased = (action == MotionEvent.ACTION_BUTTON_RELEASE
                && event.getActionButton() == MotionEvent.BUTTON_SECONDARY) || mouseUp;

        if (primaryPressed) {
            leftMouseDown = true;
            if (!nativeAttackHookAvailable) recordClick(leftClicks, now);
            if (overlayView != null) overlayView.invalidate();
        }
        if (secondaryPressed) {
            rightMouseDown = true;
            recordClick(rightClicks, now);
            if (overlayView != null) overlayView.invalidate();
        }
        if (primaryReleased) {
            leftMouseDown = false;
            if (overlayView != null) overlayView.invalidate();
        }
        if (secondaryReleased) {
            rightMouseDown = false;
            if (overlayView != null) overlayView.invalidate();
        }
        return false;
    }

    private boolean refreshNativeHook() {
        if (nativeCallbackRegistered) return true;
        long now = SystemClock.uptimeMillis();
        if (now - lastNativeHookCheckAt < 500L) return nativeAttackHookAvailable;
        lastNativeHookCheckAt = now;
        if (PreloaderInput.isAttackHookAvailable()) {
            nativeAttackHookAvailable = true;
            PreloaderInput.registerAttackCallback(nativeAttackListener);
            nativeCallbackRegistered = true;
        }
        return nativeAttackHookAvailable;
    }

    private void onNativeAttack() {
        KeystrokesView target = overlayView;
        if (!visible || target == null) return;
        long now = SystemClock.uptimeMillis();
        recordClick(leftClicks, now);
        nativeLeftClickPulseUntil = now + 120L;
        target.postInvalidate();
    }

    private void recordClick(ArrayDeque<Long> clicks, long now) {
        synchronized (clickLock) {
            if (!visible) return;
            clicks.addLast(now);
            trimClicksLocked(now);
        }
    }

    private boolean clicksNeedRefresh() {
        synchronized (clickLock) {
            long cutoff = SystemClock.uptimeMillis() - CPS_WINDOW_MS;
            return (!leftClicks.isEmpty() && leftClicks.peekFirst() < cutoff)
                    || (!rightClicks.isEmpty() && rightClicks.peekFirst() < cutoff);
        }
    }

    private void trimClicks(long now) {
        synchronized (clickLock) {
            trimClicksLocked(now);
        }
    }

    private void trimClicksLocked(long now) {
        long cutoff = now - CPS_WINDOW_MS;
        while (!leftClicks.isEmpty() && leftClicks.peekFirst() < cutoff) leftClicks.removeFirst();
        while (!rightClicks.isEmpty() && rightClicks.peekFirst() < cutoff) rightClicks.removeFirst();
    }

    private int leftCps() {
        long now = SystemClock.uptimeMillis();
        trimClicks(now);
        synchronized (clickLock) { return leftClicks.size(); }
    }

    private int rightCps() {
        long now = SystemClock.uptimeMillis();
        trimClicks(now);
        synchronized (clickLock) { return rightClicks.size(); }
    }

    private boolean isW() { return heldKeys.contains(KeyEvent.KEYCODE_W) || heldKeys.contains(KeyEvent.KEYCODE_DPAD_UP); }
    private boolean isA() { return heldKeys.contains(KeyEvent.KEYCODE_A) || heldKeys.contains(KeyEvent.KEYCODE_DPAD_LEFT); }
    private boolean isS() { return heldKeys.contains(KeyEvent.KEYCODE_S) || heldKeys.contains(KeyEvent.KEYCODE_DPAD_DOWN); }
    private boolean isD() { return heldKeys.contains(KeyEvent.KEYCODE_D) || heldKeys.contains(KeyEvent.KEYCODE_DPAD_RIGHT); }
    private boolean isJump() { return heldKeys.contains(KeyEvent.KEYCODE_SPACE); }
    private boolean isSneak() { return heldKeys.contains(KeyEvent.KEYCODE_SHIFT_LEFT) || heldKeys.contains(KeyEvent.KEYCODE_SHIFT_RIGHT); }

    private boolean handleTouch(View view, MotionEvent event) {
        if (!isHudEditorMode) return false;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.selectHudEditorDisplay(ModIds.KEYSTROKES);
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
                    manager.setOverlayPosition(ModIds.KEYSTROKES, x, y);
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

    public void setHudEditorMode(boolean active) {
        isHudEditorMode = active;
        if (overlayView != null) {
            overlayView.invalidate();
            updateVisualConfiguration();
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
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.KEYSTROKES, wmParams.x, wmParams.y);
        } else if (overlayView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlayView.getLayoutParams();
            OverlayBounds.Position position = OverlayBounds.clampPosition(activity, overlayView, params.leftMargin, params.topMargin);
            params.leftMargin = position.x;
            params.topMargin = position.y;
            overlayView.setLayoutParams(params);
            if (save) InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.KEYSTROKES, position.x, position.y);
        }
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

    public void setVisibility(int visibility) {
        boolean next = visibility == View.VISIBLE;
        if (visible == next) return;
        visible = next;
        handler.removeCallbacks(refreshRunnable);
        if (overlayView != null) overlayView.setVisibility(visibility);
        if (!visible) {
            if (nativeCallbackRegistered) {
                PreloaderInput.unregisterAttackCallback(nativeAttackListener);
                nativeCallbackRegistered = false;
            }
            nativeAttackHookAvailable = false;
            lastNativeHookCheckAt = 0L;
            clearInputState();
        } else if (isShowing) {
            handler.post(refreshRunnable);
        }
    }

    private void clearInputState() {
        heldKeys.clear();
        leftMouseDown = false;
        rightMouseDown = false;
        synchronized (clickLock) {
            leftClicks.clear();
            rightClicks.clear();
        }
        nativeLeftClickPulseUntil = 0L;
        if (overlayView != null) overlayView.invalidate();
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
        if (nativeCallbackRegistered) {
            PreloaderInput.unregisterAttackCallback(nativeAttackListener);
            nativeCallbackRegistered = false;
        }
        nativeAttackHookAvailable = false;
        clearInputState();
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

    private final class KeystrokesView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF rect = new RectF();
        private final float[] progress = new float[8];
        private final android.graphics.Typeface boldTypeface = android.graphics.Typeface.create(
                "sans-serif", android.graphics.Typeface.BOLD);
        private final android.graphics.Typeface mediumTypeface = android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL);
        private final android.graphics.Typeface regularTypeface = android.graphics.Typeface.create(
                "sans-serif", android.graphics.Typeface.NORMAL);
        private boolean animatingKeys;
        private long lastFrameTime = SystemClock.uptimeMillis();
        private final float d = density;

        KeystrokesView(Activity context) {
            super(context);
            paint.setSubpixelText(true);
            setWillNotDraw(false);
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
            float frameWidth = Math.min(getWidth(), BASE_WIDTH_DP * s);
            float frameHeight = Math.min(getHeight(), BASE_HEIGHT_DP * s);
            if (frameWidth <= 0 || frameHeight <= 0) return;

            long now = SystemClock.uptimeMillis();
            float dt = Math.max(0.008f, Math.min(0.08f, (now - lastFrameTime) / 1000f));
            lastFrameTime = now;
            float speed = Math.min(1f, dt * 13f);
            animatingKeys = false;
            updateProgress(0, isW(), speed);
            updateProgress(1, isA(), speed);
            updateProgress(2, isS(), speed);
            updateProgress(3, isD(), speed);
            updateProgress(4, isJump(), speed);
            updateProgress(5, isSneak(), speed);
            updateProgress(6, leftMouseDown || now < nativeLeftClickPulseUntil, speed);
            updateProgress(7, rightMouseDown, speed);

            canvas.save();
            canvas.scale(s, s);
            drawPanel(canvas);
            drawHeader(canvas);

            drawKey(canvas, 86, 34, 44, 44, "W", progress[0]);
            drawKey(canvas, 36, 84, 44, 44, "A", progress[1]);
            drawKey(canvas, 86, 84, 44, 44, "S", progress[2]);
            drawKey(canvas, 136, 84, 44, 44, "D", progress[3]);

            drawMouseCard(canvas, 12, 142, 93, 39, "LMB", leftCps(), progress[6]);
            drawMouseCard(canvas, 111, 142, 93, 39, "RMB", rightCps(), progress[7]);
            drawActionKey(canvas, 12, 191, 93, 34, "SPACE", progress[4]);
            drawActionKey(canvas, 111, 191, 93, 34, "SHIFT", progress[5]);
            canvas.restore();
        }

        private void updateProgress(int index, boolean pressed, float speed) {
            float target = pressed ? 1f : 0f;
            progress[index] += (target - progress[index]) * speed;
            if (Math.abs(target - progress[index]) < 0.012f) progress[index] = target;
            else animatingKeys = true;
        }

        private void drawPanel(Canvas canvas) {
            rect.set(1.2f, 1.2f, BASE_WIDTH_DP - 1.2f, BASE_HEIGHT_DP - 1.2f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x8C07090D);
            paint.setShadowLayer(9f, 0f, 3f, 0x55000000);
            canvas.drawRoundRect(rect, 15f, 15f, paint);
            paint.clearShadowLayer();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.15f);
            paint.setColor(isHudEditorMode ? 0x55FFFFFF : 0x2EFFFFFF);
            canvas.drawRoundRect(rect, 15f, 15f, paint);
            paint.setStyle(Paint.Style.FILL);
            if (isHudEditorMode) {
                paint.setColor(0x26FFFFFF);
                canvas.drawRoundRect(rect, 15f, 15f, paint);
            }
        }

        private void drawHeader(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(isHudEditorMode ? 0xFFFFFFFF : 0xFF3EE6A0);
            canvas.drawCircle(15f, 17f, 3f, paint);
            paint.setTypeface(boldTypeface);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTextSize(9.5f);
            paint.setColor(0xFFF2F4FA);
            canvas.drawText("KEYSTROKES", 24f, 20.5f, paint);
            paint.setTypeface(mediumTypeface);
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTextSize(7f);
            paint.setColor(isHudEditorMode ? 0xFFF2F4FA : 0xFF7C8396);
            canvas.drawText(isHudEditorMode ? "DRAG TO MOVE" : "LIVE INPUT", 202f, 20f, paint);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(0x26FFFFFF);
            canvas.drawRect(12f, 27f, 204f, 27.7f, paint);
        }

        private void drawKey(Canvas canvas, float x, float y, float width, float height,
                             String label, float amount) {
            float inset = amount * 1.2f;
            rect.set(x + inset, y + inset, x + width - inset, y + height - inset);
            int idle = 0xB3101319;
            int pressed = 0x80FFFFFF;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(blend(idle, pressed, amount));
            canvas.drawRoundRect(rect, 9f, 9f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(blend(0x33FFFFFF, 0xFFFFFFFF, amount));
            canvas.drawRoundRect(rect, 9f, 9f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(boldTypeface);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(17f);
            paint.setColor(0xFFF2F4FA);
            drawCenteredText(canvas, label, rect.centerX(), rect.centerY() + 0.5f, paint);
        }

        private void drawMouseCard(Canvas canvas, float x, float y, float width, float height,
                                   String label, int cps, float amount) {
            rect.set(x, y, x + width, y + height);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(blend(0xB3101319, 0x80FFFFFF, amount));
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.9f);
            paint.setColor(blend(0x33FFFFFF, 0xFFFFFFFF, amount));
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(mediumTypeface);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTextSize(9f);
            paint.setColor(0xFFB5BBCC);
            canvas.drawText(label, x + 9f, y + 14f, paint);
            paint.setTypeface(boldTypeface);
            paint.setTextSize(15f);
            paint.setColor(0xFFF2F4FA);
            canvas.drawText(String.valueOf(cps), x + 9f, y + 31f, paint);
            paint.setTypeface(regularTypeface);
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTextSize(7f);
            paint.setColor(0xFF7C8396);
            canvas.drawText("CPS", x + width - 8f, y + 29f, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private void drawActionKey(Canvas canvas, float x, float y, float width, float height,
                                   String label, float amount) {
            rect.set(x, y, x + width, y + height);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(blend(0xB3101319, 0x80FFFFFF, amount));
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.9f);
            paint.setColor(blend(0x33FFFFFF, 0xFFFFFFFF, amount));
            canvas.drawRoundRect(rect, 8f, 8f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(boldTypeface);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(9f);
            paint.setColor(0xFFF2F4FA);
            drawCenteredText(canvas, label, rect.centerX(), rect.centerY(), paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private void drawCenteredText(Canvas canvas, String text, float centerX, float centerY, Paint textPaint) {
            Paint.FontMetrics metrics = textPaint.getFontMetrics();
            float baseline = centerY - (metrics.ascent + metrics.descent) / 2f;
            canvas.drawText(text, centerX, baseline, textPaint);
        }

        private int blend(int from, int to, float t) {
            t = Math.max(0f, Math.min(1f, t));
            int a = Math.round(((from >>> 24) & 0xFF) + ((((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * t));
            int r = Math.round(((from >>> 16) & 0xFF) + ((((to >>> 16) & 0xFF) - ((from >>> 16) & 0xFF)) * t));
            int g = Math.round(((from >>> 8) & 0xFF) + ((((to >>> 8) & 0xFF) - ((from >>> 8) & 0xFF)) * t));
            int b = Math.round((from & 0xFF) + (((to & 0xFF) - (from & 0xFF)) * t));
            return (a << 24) | (r << 16) | (g << 8) | b;
        }
    }

    View getEditorView() {
        return overlayView;
    }

    void persistEditorPosition() {
        if (isShowing && wmParams != null) {
            InbuiltModManager.getInstance(activity).setOverlayPosition(ModIds.KEYSTROKES, wmParams.x, wmParams.y);
        }
    }

    void reloadFromSettings() {
        applyConfigurationChanges();
        if (overlayView == null || wmParams == null) return;
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        int x = manager.getOverlayPositionX(ModIds.KEYSTROKES, wmParams.x);
        int y = manager.getOverlayPositionY(ModIds.KEYSTROKES, wmParams.y);
        overlayView.post(() -> updatePosition(x, y));
    }
}

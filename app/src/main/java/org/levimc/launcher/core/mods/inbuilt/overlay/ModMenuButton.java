package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;


/**
 * Floating app-logo button of the HUD: a rounded square that can be dragged anywhere on screen.
 * Tap opens or closes the full mod menu; dragging moves the logo.
 */
public class ModMenuButton {

    private static final long TAP_TIMEOUT = 220;
    private static final float DRAG_THRESHOLD = 10f;
    private static final int EDGE_MARGIN_DP = 8;
    /** Corner radius of the logo as a fraction of its side, so it stays a squircle at every size. */
    private static final float CORNER_FRACTION = 0.26f;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private OverlayWindow logoWindow;
    private View logoView;
    private boolean isShowing = false;
    private boolean visible = true;

    private float touchStartRawX, touchStartRawY, logoStartX, logoStartY;
    private boolean dragging = false;
    private long touchDownTime = 0;

    private ModMenuOverlay menuOverlay;

    public ModMenuButton(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    // -------------------------------------------------------------------- logo

    public void show(int startX, int startY) {
        if (isShowing) return;
        handler.postDelayed(() -> showInternal(startY), 500);
    }

    private void showInternal(int startY) {
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;
        logoView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu_button, null);
        logoView.setOnTouchListener(this::handleTouch);

        logoWindow = new OverlayWindow(logoView, true);
        int size = logoSizePx();
        logoWindow.lp.width = size;
        logoWindow.lp.height = size;
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        float fx = mgr.getHandleXFraction();
        float fy = mgr.getHandleYFraction();
        logoWindow.lp.x = fx >= 0 ? (int) (fx * screenWidth()) - size / 2
                : screenWidth() - size - (int) (EDGE_MARGIN_DP * density);
        logoWindow.lp.y = fy >= 0 ? (int) (fy * screenHeight()) : startY;
        clampPosition();
        styleLogo(size);
        if (!logoWindow.add()) return;
        isShowing = true;
        applyOpacity();
        logoView.post(this::clampPosition);
    }

    private int logoSizePx() {
        return (int) (InbuiltModManager.getInstance(activity).getHandleSize() * density);
    }

    private int screenWidth() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        View decor = activity.getWindow().getDecorView();
        return decor.getWidth() > 0 ? decor.getWidth() : dm.widthPixels;
    }

    private int screenHeight() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        View decor = activity.getWindow().getDecorView();
        return decor.getHeight() > 0 ? decor.getHeight() : dm.heightPixels;
    }

    /** Keeps the logo fully on screen. */
    private void clampPosition() {
        if (logoWindow == null) return;
        int maxX = Math.max(0, screenWidth() - logoWindow.lp.width);
        int maxY = Math.max(0, screenHeight() - logoWindow.lp.height);
        logoWindow.lp.x = Math.max(0, Math.min(maxX, logoWindow.lp.x));
        logoWindow.lp.y = Math.max(0, Math.min(maxY, logoWindow.lp.y));
        logoWindow.update();
    }

    private void savePosition() {
        if (logoWindow == null) return;
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        mgr.setHandleXFraction((logoWindow.lp.x + logoWindow.lp.width / 2f) / (float) Math.max(1, screenWidth()));
        mgr.setHandleYFraction(logoWindow.lp.y / (float) Math.max(1, screenHeight()));
    }

    /** Re-applies size and opacity after settings changes, keeping the logo's centre where it was. */
    public void applyLogoSettings() {
        if (logoView == null || logoWindow == null) return;
        int size = logoSizePx();
        int cx = logoWindow.lp.x + logoWindow.lp.width / 2;
        int cy = logoWindow.lp.y + logoWindow.lp.height / 2;
        logoWindow.lp.width = size;
        logoWindow.lp.height = size;
        logoWindow.lp.x = cx - size / 2;
        logoWindow.lp.y = cy - size / 2;
        styleLogo(size);
        applyOpacity();
        clampPosition();
        savePosition();
    }

    /** Rounded-square clip plus a hairline border, both scaled with the logo size. */
    private void styleLogo(int size) {
        if (logoView == null) return;
        final float radius = size * CORNER_FRACTION;
        logoView.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        logoView.setClipToOutline(true);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setCornerRadius(radius);
        border.setStroke(Math.max(1, Math.round(density)), 0x38FFFFFF);
        ((FrameLayout) logoView).setForeground(border);
        logoView.invalidateOutline();
    }

    private void applyOpacity() {
        if (logoView != null) {
            logoView.setAlpha(InbuiltModManager.getInstance(activity).getModMenuButtonOpacity() / 100f);
        }
    }

    private void applyButtonOpacity() {
        applyOpacity();
    }

    private boolean handleTouch(View v, MotionEvent e) {
        InbuiltModManager mgr = InbuiltModManager.getInstance(activity);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchStartRawX = e.getRawX();
                touchStartRawY = e.getRawY();
                logoStartX = logoWindow.lp.x;
                logoStartY = logoWindow.lp.y;
                dragging = false;
                touchDownTime = SystemClock.uptimeMillis();
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - touchStartRawX;
                float dy = e.getRawY() - touchStartRawY;
                if (!dragging && !mgr.isHandleLocked() && Math.hypot(dx, dy) > DRAG_THRESHOLD) {
                    dragging = true;
                }
                if (dragging) {
                    logoWindow.lp.x = (int) (logoStartX + dx);
                    logoWindow.lp.y = (int) (logoStartY + dy);
                    clampPosition();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                if (dragging) {
                    savePosition();
                } else if (SystemClock.uptimeMillis() - touchDownTime < TAP_TIMEOUT + 80) {
                    if (mgr.isHapticsEnabled()) v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                    handler.post(() -> openMenu());
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                dragging = false;
                return true;
        }
        return false;
    }

    // --------------------------------------------------------------- full menu

    private void ensureMenu() {
        if (menuOverlay != null) return;
        menuOverlay = new ModMenuOverlay(activity);
        menuOverlay.setCallback(new ModMenuOverlay.ModMenuCallback() {
            @Override
            public void onModToggled(String modId, boolean enabled) {
                // The logo no longer shows a counter, nothing to refresh.
            }

            @Override
            public void onButtonOpacityChanged(int opacity) {
                applyButtonOpacity();
            }

            @Override
            public void onHandleSettingsChanged() {
                applyLogoSettings();
            }
        });
    }

    private void openMenu() {
        ensureMenu();
        menuOverlay.setOriginView(logoView);
        if (menuOverlay.isShowing()) {
            menuOverlay.hide();
        } else {
            menuOverlay.show();
        }
    }

    public void hide() {
        handler.removeCallbacksAndMessages(null);
        if (menuOverlay != null) {
            menuOverlay.hide();
            menuOverlay = null;
        }
        if (!isShowing) return;
        final OverlayWindow window = logoWindow;
        handler.post(() -> {
            if (window != null) window.remove();
            logoView = null;
            logoWindow = null;
            isShowing = false;
        });
    }

    public void setVisibility(int visibility) {
        boolean next = visibility == View.VISIBLE;
        if (visible == next && (logoView == null || logoView.getVisibility() == visibility)) return;
        visible = next;
        if (logoView != null) logoView.setVisibility(visibility);
    }

    public boolean isShowing() {
        return isShowing;
    }

    public boolean isMenuShowing() {
        return menuOverlay != null && menuOverlay.isShowing();
    }

    public void hideMenu() {
        if (menuOverlay != null && menuOverlay.isShowing()) menuOverlay.hide();
    }

    // ----------------------------------------------------------------- helpers

    /** A positioned overlay window with a root-view fallback when the window token is unavailable. */
    private class OverlayWindow {
        final View view;
        final WindowManager.LayoutParams lp;
        boolean attached = false;
        boolean fallback = false;
        int measuredW, measuredH;

        OverlayWindow(View view, boolean handle) {
            this.view = view;
            lp = new WindowManager.LayoutParams(
                    handle ? WindowManager.LayoutParams.WRAP_CONTENT : WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.token = activity.getWindow().getDecorView().getWindowToken();
        }

        boolean add() {
            try {
                windowManager.addView(view, lp);
                attached = true;
                return true;
            } catch (Exception e) {
                ViewGroup root = activity.findViewById(android.R.id.content);
                if (root == null) return false;
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                        lp.width, lp.height, Gravity.TOP | Gravity.START);
                p.leftMargin = lp.x;
                p.topMargin = lp.y;
                root.addView(view, p);
                fallback = true;
                attached = true;
                return true;
            }
        }

        void update() {
            if (!attached) return;
            try {
                if (!fallback) {
                    windowManager.updateViewLayout(view, lp);
                } else {
                    FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) view.getLayoutParams();
                    p.leftMargin = lp.x;
                    p.topMargin = lp.y;
                    p.width = lp.width;
                    p.height = lp.height;
                    view.setLayoutParams(p);
                }
            } catch (Exception ignored) {}
        }

        void remove() {
            if (!attached) return;
            attached = false;
            try {
                if (!fallback) {
                    windowManager.removeView(view);
                } else {
                    ViewGroup root = activity.findViewById(android.R.id.content);
                    if (root != null) root.removeView(view);
                }
            } catch (Exception ignored) {}
        }
    }
}

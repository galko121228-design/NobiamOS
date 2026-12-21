package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import org.levimc.launcher.R;

/** Single black-glass toast in the bottom-right corner: "Zoom | Enabled | 7 ACTIVE" with a countdown bar. A new toast replaces the old one. */
public class ModNotificationManager {
    private static final int DISPLAY_DURATION = 2200;
    private static final int ANIM_DURATION = 200;
    private static final int EDGE_MARGIN_DP = 6;
    private static final int SLIDE_DP = 28;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WindowManager windowManager;
    private final float density;
    private View current;
    private Runnable dismissRunnable;

    public ModNotificationManager(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public void show(String modName, String modId) {
        show(modName, modId, true, -1);
    }

    public void show(String modName, String modId, boolean enabled, int activeCount) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        handler.post(() -> showInternal(modName, modId, enabled, activeCount));
    }

    private void showInternal(String modName, String modId, boolean enabled, int activeCount) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        removeCurrent();
        try {
            View view = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_notification, null);
            ImageView icon = view.findViewById(R.id.notification_icon);
            TextView title = view.findViewById(R.id.notification_title);
            TextView message = view.findViewById(R.id.notification_message);
            TextView count = view.findViewById(R.id.notification_count);
            View dot = view.findViewById(R.id.notification_dot);
            View timer = view.findViewById(R.id.notification_timer);
            int accent = enabled ? 0xFFA9D68B : 0xFF8A91A3;
            icon.setImageResource(ModIconHelper.getModIcon(modId));
            icon.setImageTintList(ColorStateList.valueOf(accent));
            title.setText(modName);
            view.findViewById(R.id.notification_tile).setBackgroundResource(
                    enabled ? R.drawable.bg_hud_tile_on : R.drawable.bg_hud_icon_tile);
            message.setText(activity.getString(enabled ? R.string.mod_status_on : R.string.mod_status_off));
            message.setTextColor(enabled ? 0xFF3EE6A0 : 0xFF8A91A3);
            dot.setBackgroundTintList(ColorStateList.valueOf(enabled ? 0xFF3EE6A0 : 0xFF6B7285));
            count.setVisibility(View.GONE);
            timer.setBackgroundTintList(ColorStateList.valueOf(enabled ? 0xFF7DB85A : 0x66FFFFFF));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.x = (int) (EDGE_MARGIN_DP * density);
            lp.y = (int) (EDGE_MARGIN_DP * density);
            lp.token = activity.getWindow().getDecorView().getWindowToken();

            windowManager.addView(view, lp);
            current = view;
            view.setAlpha(0f);
            view.setTranslationX(SLIDE_DP * density);
            view.animate().alpha(1f).translationX(0f).setDuration(ANIM_DURATION)
                    .setInterpolator(new DecelerateInterpolator()).start();
            // The bar drains from right to left over the display time.
            timer.setPivotX(0f);
            timer.animate().scaleX(0f).setDuration(DISPLAY_DURATION)
                    .setInterpolator(new LinearInterpolator()).start();

            dismissRunnable = this::dismissCurrent;
            handler.postDelayed(dismissRunnable, DISPLAY_DURATION);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void dismissCurrent() {
        final View view = current;
        if (view == null) return;
        view.animate().alpha(0f).translationX(SLIDE_DP * density).setDuration(ANIM_DURATION)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    if (current == view) removeCurrent();
                }).start();
    }

    private void removeCurrent() {
        if (dismissRunnable != null) {
            handler.removeCallbacks(dismissRunnable);
            dismissRunnable = null;
        }
        if (current != null) {
            try {
                current.animate().cancel();
                windowManager.removeView(current);
            } catch (Exception ignored) {}
            current = null;
        }
    }

    public void hideAll() {
        handler.post(this::removeCurrent);
    }
}

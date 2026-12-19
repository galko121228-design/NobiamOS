package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.view.View;
import android.view.WindowManager;

/** White outline with corner dots around the element selected in the HUD editor. Never takes touches. */
final class HudSelectionFrame extends View {
    interface Target { View get(); }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int[] self = new int[2];
    private final int[] other = new int[2];
    private final float d;
    private final Target target;
    private final WindowManager windowManager;
    private boolean attached;

    private final Runnable follow = new Runnable() {
        @Override public void run() {
            if (!attached) return;
            View v = target.get();
            float l = 0, t = 0, r = 0, b = 0;
            if (v != null && v.isShown() && v.getWidth() > 0) {
                v.getLocationOnScreen(other);
                getLocationOnScreen(self);
                l = other[0] - self[0];
                t = other[1] - self[1];
                r = l + v.getWidth();
                b = t + v.getHeight();
            }
            if (l != rect.left || t != rect.top || r != rect.right || b != rect.bottom) {
                rect.set(l, t, r, b);
                invalidate();
            }
            postOnAnimation(this);
        }
    };

    HudSelectionFrame(Activity activity, Target target) {
        super(activity);
        this.target = target;
        this.d = activity.getResources().getDisplayMetrics().density;
        this.windowManager = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
    }

    void attach(Activity activity) {
        if (attached) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.token = activity.getWindow().getDecorView().getWindowToken();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try {
            windowManager.addView(this, p);
            attached = true;
            postOnAnimation(follow);
        } catch (Exception ignored) {
            // The editor still works without the outline.
        }
    }

    void detach() {
        if (!attached) return;
        attached = false;
        removeCallbacks(follow);
        try { windowManager.removeView(this); } catch (Exception ignored) {}
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (rect.isEmpty()) return;
        float radius = 14f * d;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f * d);
        paint.setColor(0xFFFFFFFF);
        canvas.drawRoundRect(rect, radius, radius, paint);
        float[][] corners = {{rect.left, rect.top}, {rect.right, rect.top},
                {rect.left, rect.bottom}, {rect.right, rect.bottom}};
        for (float[] c : corners) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            canvas.drawCircle(c[0], c[1], 3.5f * d, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(d);
            paint.setColor(0x66000000);
            canvas.drawCircle(c[0], c[1], 3.5f * d, paint);
        }
    }
}

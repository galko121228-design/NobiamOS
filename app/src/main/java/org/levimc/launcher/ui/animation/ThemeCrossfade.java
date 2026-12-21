package org.levimc.launcher.ui.animation;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Switching light/dark recreates the activity, which normally flips the whole screen in one frame.
 * Right before that happens we keep a picture of the old look; the recreated screen lays it over
 * itself and fades it out, so the new theme melts in instead of snapping.
 */
public final class ThemeCrossfade {
    private ThemeCrossfade() {}

    private static final long MAX_AGE_MS = 2500L;
    private static final long FADE_MS = 380L;

    private static Bitmap sSnapshot;
    private static long sTakenAt;

    /** Call just before the theme changes and the activity is recreated. */
    public static void capture(Activity activity) {
        discard();
        try {
            View decor = activity.getWindow().getDecorView();
            int w = decor.getWidth();
            int h = decor.getHeight();
            if (w <= 0 || h <= 0) return;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            decor.draw(new Canvas(bmp));
            sSnapshot = bmp;
            sTakenAt = SystemClock.uptimeMillis();
        } catch (Throwable t) {
            // A missing fade is fine; never let it break the theme switch.
            sSnapshot = null;
        }
    }

    /** Call once the new activity has its content, before it draws its first frame. */
    public static void playIfPending(Activity activity) {
        final Bitmap bmp = sSnapshot;
        sSnapshot = null;
        if (bmp == null) return;

        View decor = activity.getWindow().getDecorView();
        boolean stale = SystemClock.uptimeMillis() - sTakenAt > MAX_AGE_MS;
        if (stale || activity.isFinishing() || !(decor instanceof ViewGroup)) {
            bmp.recycle();
            return;
        }

        final ViewGroup root = (ViewGroup) decor;
        final ImageView overlay = new ImageView(activity);
        overlay.setImageBitmap(bmp);
        overlay.setScaleType(ImageView.ScaleType.FIT_XY);
        overlay.setClickable(true); // swallow touches while the old look fades away
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay.animate()
                .alpha(0f)
                .setStartDelay(80L)
                .setDuration(FADE_MS)
                .setInterpolator(new LinearInterpolator())
                .withEndAction(() -> {
                    root.removeView(overlay);
                    overlay.setImageDrawable(null);
                    bmp.recycle();
                })
                .start();
    }

    private static void discard() {
        if (sSnapshot != null) {
            sSnapshot.recycle();
            sSnapshot = null;
        }
    }
}

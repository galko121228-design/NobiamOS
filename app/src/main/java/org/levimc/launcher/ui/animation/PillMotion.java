package org.levimc.launcher.ui.animation;

import android.animation.ValueAnimator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.annotation.NonNull;

import org.levimc.launcher.ui.views.PillIndicatorView;

/**
 * One motion for every accent pill in the app (rail destinations, theme switcher): the edge that
 * leads the move races ahead with a touch of overshoot while the trailing edge catches up, so the
 * pill stretches in flight and settles like liquid.
 */
public final class PillMotion {
    private PillMotion() {}

    public static final long SLIDE_MS = 380L;
    public static final long POP_MS = 260L;

    /** Called on every frame with eased progress (0..1) for anything that should follow the pill. */
    public interface Tick {
        void onTick(float progress);
    }

    /** Smoothstep: gentle in, gentle out. Good for colour hand-offs that trail the pill. */
    public static float smooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3f - 2f * t);
    }

    /** Glide the pill from span [fromStart, fromEnd] to [toStart, toEnd]. */
    public static ValueAnimator slide(@NonNull final PillIndicatorView pill,
                                      final float fromStart, final float fromEnd,
                                      final float toStart, final float toEnd,
                                      @NonNull final Tick tick) {
        final boolean forward = (toStart + toEnd) >= (fromStart + fromEnd);
        final Interpolator lead = new OvershootInterpolator(1.1f);
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(SLIDE_MS);
        va.setInterpolator(new LinearInterpolator());
        va.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            float leadE = lead.getInterpolation(t);
            // The trailing edge leaves a beat later and arrives without overshoot.
            float tt = Math.max(0f, (t - 0.14f) / 0.86f);
            float trailE = 1f - (1f - tt) * (1f - tt) * (1f - tt);
            float eStart = forward ? trailE : leadE;
            float eEnd = forward ? leadE : trailE;
            pill.setPopScale(1f);
            pill.setSpan(fromStart + (toStart - fromStart) * eStart,
                    fromEnd + (toEnd - fromEnd) * eEnd);
            tick.onTick(t);
        });
        return va;
    }

    /** The pill grows out of nothing at its destination. */
    public static ValueAnimator popIn(@NonNull final PillIndicatorView pill,
                                      final float start, final float end,
                                      @NonNull final Tick tick) {
        final Interpolator grow = new OvershootInterpolator(2f);
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(POP_MS);
        va.setInterpolator(new LinearInterpolator());
        va.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            pill.setSpan(start, end);
            pill.setAlpha(Math.min(1f, t * 2.5f));
            pill.setPopScale(0.45f + 0.55f * grow.getInterpolation(t));
            tick.onTick(t);
        });
        return va;
    }

    /** The pill shrinks away where it stands. */
    public static ValueAnimator popOut(@NonNull final PillIndicatorView pill,
                                       final float start, final float end,
                                       @NonNull final Tick tick) {
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(POP_MS - 60L);
        va.setInterpolator(new LinearInterpolator());
        va.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            pill.setSpan(start, end);
            pill.setAlpha(1f - t);
            pill.setPopScale(1f - 0.4f * smooth(t));
            tick.onTick(t);
        });
        return va;
    }
}

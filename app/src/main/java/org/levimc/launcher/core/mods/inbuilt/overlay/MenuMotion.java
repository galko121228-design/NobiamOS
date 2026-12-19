package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewAnimationUtils;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;

import java.util.ArrayList;
import java.util.List;

/**
 * "Bloom" motion of the mod menu. The panel grows out of the Nobiam logo that was tapped, as a
 * circular reveal that is centred on the logo, while the panel itself settles from 90% to 100%
 * around the same point. A thin accent ring leaves the logo, then the rail, the section header
 * and the module tiles arrive in a short diagonal wave. Closing runs the reveal backwards and
 * folds the panel into the logo again.
 *
 * Only transforms, a circular clip and the scrim colour are animated: no blur, no layers for
 * the whole panel, so it stays cheap on top of the running game.
 */
final class MenuMotion {
    static final int OPEN_MS = 200;
    static final int CLOSE_MS = 140;
    private static final int RING_MS = 520;
    /** Content appears when the circle passes it: delay = WAVE_START + distance-from-logo * WAVE_SPREAD. */
    private static final int WAVE_START_MS = 60;
    private static final int WAVE_SPREAD_MS = 240;
    private static final int RING_COLOR = 0xFFA9D68B;

    private static final int[] RAIL_ROWS = {
            R.id.filter_all, R.id.filter_favorites, R.id.filter_enabled, R.id.nav_hud_editor, R.id.nav_settings
    };

    private final Context context;
    private final float density;
    private final Interpolator settle = new PathInterpolator(0.3f, 0.25f, 0.2f, 1f);
    private final Interpolator rise = new DecelerateInterpolator(1.6f);
    private final List<View> touched = new ArrayList<>();
    private AnimatorSet running;
    private View ring;
    private Runnable pendingEnd;

    MenuMotion(Context context) {
        this.context = context;
        this.density = context.getResources().getDisplayMetrics().density;
    }

    /** Hides the panel and the scrim until the opening animation has measured everything. */
    void prepare(View root, View shell) {
        shell.setVisibility(View.INVISIBLE);
        Drawable scrim = root.getBackground();
        if (scrim != null) scrim.mutate().setAlpha(0);
    }

    /**
     * Starts the opening animation just before the first frame is drawn, so the panel never
     * flashes at full size. origin is the logo centre in screen pixels (or null).
     */
    void open(final View root, final View shell, final int[] origin, final float originRadiusPx) {
        cancel();
        final ViewTreeObserver observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver current = root.getViewTreeObserver();
                if (current.isAlive()) current.removeOnPreDrawListener(this);
                try {
                    start(root, shell, origin, originRadiusPx);
                } catch (RuntimeException e) {
                    restore(root, shell);
                }
                return false; // redraw once with the initial animation state applied
            }
        });
        // Safety net: never leave the menu invisible if the animation could not start.
        root.postDelayed(() -> {
            if (shell.getVisibility() == View.INVISIBLE && running == null) restore(root, shell);
        }, 900);
    }

    private void start(View root, View shell, int[] origin, float originRadiusPx) {
        int w = shell.getWidth();
        int h = shell.getHeight();
        if (w <= 0 || h <= 0) {
            restore(root, shell);
            return;
        }
        // One hardware layer, scale + fade from the logo: no per-tile animators, no clipping.
        float[] c = revealCenter(shell, origin, w, h);
        touched.clear();
        touched.add(shell);
        shell.setPivotX(c[0]);
        shell.setPivotY(c[1]);
        shell.setAlpha(0f);
        shell.setScaleX(0.9f);
        shell.setScaleY(0.9f);
        shell.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        List<Animator> all = new ArrayList<>();
        ObjectAnimator grow = ObjectAnimator.ofPropertyValuesHolder(shell,
                PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.9f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.9f, 1f));
        grow.setDuration(OPEN_MS);
        grow.setInterpolator(rise);
        all.add(grow);
        Animator scrim = scrimAnimator(root, 0, 255, OPEN_MS);
        if (scrim != null) all.add(scrim);
        shell.setVisibility(View.VISIBLE);
        AnimatorSet set = new AnimatorSet();
        set.playTogether(all);
        set.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                shell.setLayerType(View.LAYER_TYPE_NONE, null);
                resetTouched();
                if (running == animation) running = null;
            }
        });
        running = set;
        set.start();
    }

    /**
     * Runs the reveal backwards: the panel folds into the logo. Returns false when the
     * animation cannot run, in which case the caller falls back to a plain fade.
     */
    boolean close(final View root, final View shell, int[] origin, float originRadiusPx, final Runnable end) {
        int w = shell.getWidth();
        int h = shell.getHeight();
        if (w <= 0 || h <= 0 || !shell.isAttachedToWindow()) return false;
        try {
            cancel();
            float[] c = revealCenter(shell, origin, w, h);
            float startRadius = origin != null ? Math.max(originRadiusPx, 8 * density) : 24 * density;
            float endRadius = (float) Math.hypot(Math.max(c[0], w - c[0]), Math.max(c[1], h - c[1]));
            touched.clear();
            touched.add(shell);
            shell.setPivotX(c[0]);
            shell.setPivotY(c[1]);

            List<Animator> all = new ArrayList<>();
            ObjectAnimator shrink = ObjectAnimator.ofPropertyValuesHolder(shell,
                    PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0f),
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.92f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.92f));
            shrink.setDuration(CLOSE_MS);
            shrink.setInterpolator(new AccelerateInterpolator(1.3f));
            all.add(shrink);
            Animator scrim = scrimAnimator(root, 255, 0, CLOSE_MS);
            if (scrim != null) all.add(scrim);

            pendingEnd = end;
            AnimatorSet set = new AnimatorSet();
            set.playTogether(all);
            set.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    shell.setVisibility(View.INVISIBLE);
                    resetTouched();
                    if (running == animation) running = null;
                    runPendingEnd();
                }
            });
            running = set;
            set.start();
            return true;
        } catch (RuntimeException e) {
            pendingEnd = null;
            return false;
        }
    }

    void cancel() {
        AnimatorSet current = running;
        running = null;
        if (current != null) current.cancel();
        resetTouched();
        removeRing();
    }

    private void runPendingEnd() {
        Runnable end = pendingEnd;
        pendingEnd = null;
        if (end != null) end.run();
    }

    private Animator scrimAnimator(View root, int from, int to, long duration) {
        final Drawable scrim = root.getBackground();
        if (scrim == null) return null;
        scrim.mutate();
        ValueAnimator a = ValueAnimator.ofInt(from, to);
        a.setDuration(duration);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(animation -> scrim.setAlpha((Integer) animation.getAnimatedValue()));
        return a;
    }

    /** Reveal centre in the panel's own coordinates: the logo centre, clamped to the panel. */
    private float[] revealCenter(View shell, int[] origin, int w, int h) {
        if (origin == null) return new float[]{w / 2f, h / 2f};
        int[] at = new int[2];
        shell.getLocationOnScreen(at);
        float x = Math.max(0, Math.min(w, origin[0] - at[0]));
        float y = Math.max(0, Math.min(h, origin[1] - at[1]));
        return new float[]{x, y};
    }

    private void resetTouched() {
        for (View v : touched) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            v.setTranslationY(0f);
            v.setScaleX(1f);
            v.setScaleY(1f);
        }
        touched.clear();
    }

    private void removeRing() {
        View v = ring;
        ring = null;
        if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    private void restore(View root, View shell) {
        shell.setVisibility(View.VISIBLE);
        shell.setScaleX(1f);
        shell.setScaleY(1f);
        Drawable scrim = root.getBackground();
        if (scrim != null) scrim.mutate().setAlpha(255);
    }
}

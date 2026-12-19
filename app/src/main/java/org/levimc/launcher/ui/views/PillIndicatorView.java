package org.levimc.launcher.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * The moving accent behind the selected item of a segmented control (the theme switcher) or the
 * navigation rail. The view fills the whole strip and draws one rounded pill between
 * {@link #setSpan start} and {@code end} along its axis, so the pill can stretch and glide without
 * relayout and without squashing its corners the way a scaled drawable would.
 */
public final class PillIndicatorView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean vertical;
    private float start;
    private float end;
    private float radius;
    private float popScale = 1f;

    public PillIndicatorView(Context context) {
        this(context, null);
    }

    public PillIndicatorView(Context context, AttributeSet attrs) {
        super(context, attrs);
        radius = 16f * context.getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
    }

    /** Vertical strips (the rail) move along Y; horizontal ones (the theme switcher) along X. */
    public void setVertical(boolean vertical) {
        this.vertical = vertical;
        invalidate();
    }

    public void setCornerRadiusPx(float radiusPx) {
        this.radius = radiusPx;
        invalidate();
    }

    public void setPillColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    /** Pill extent along the axis, in pixels from the view's origin. */
    public void setSpan(float start, float end) {
        this.start = start;
        this.end = end;
        invalidate();
    }

    /** Uniform scale around the pill's own centre; used for appear / disappear. */
    public void setPopScale(float scale) {
        this.popScale = scale;
        invalidate();
    }

    /**
     * The pill is a pure backdrop: it must never decide how big its parent is. A plain View answers
     * "as big as you'll let me" to an AT_MOST spec, so inside a wrap_content FrameLayout (the rail
     * capsule) a match_parent pill used to swell to the whole screen height/width and drag the
     * capsule with it. Reporting 0 for AT_MOST/UNSPECIFIED lets the tabs size the capsule, while an
     * EXACTLY spec (FrameLayout's second pass for match_parent children) still fills it.
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (end <= start) return;
        if (vertical) {
            rect.set(0f, start, getWidth(), end);
        } else {
            rect.set(start, 0f, end, getHeight());
        }
        int saved = canvas.save();
        if (popScale != 1f) {
            canvas.scale(popScale, popScale, rect.centerX(), rect.centerY());
        }
        float r = Math.min(radius, Math.min(rect.width(), rect.height()) / 2f);
        canvas.drawRoundRect(rect, r, r, paint);
        canvas.restoreToCount(saved);
    }
}

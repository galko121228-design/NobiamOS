package org.levimc.launcher.ui.views;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
/** Lays screens out on a 1610x720 pixel grid and scales it to the device. */
public class HubStage extends ViewGroup {
    public HubStage(Context c, View child) { super(c); addView(child); }
    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        float s = Math.min(w / 1610f, h / 720f);
        getChildAt(0).measure(MeasureSpec.makeMeasureSpec(Math.round(w / s), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.round(h / s), MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        View v = getChildAt(0);
        float s = Math.min(getWidth() / 1610f, getHeight() / 720f);
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
        v.setPivotX(0); v.setPivotY(0); v.setScaleX(s); v.setScaleY(s);
    }
}

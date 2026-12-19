package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Black "liquid glass" plate for the HUD panel. Pure Canvas work (gradients and strokes, no blur
 * or offscreen buffers), so it costs next to nothing per frame:
 * translucent dark body, soft glow along the inner bezel, top sheen, and a specular rim that is
 * bright at the top-left / bottom-right corners and dim in between.
 */
final class LiquidGlassDrawable extends Drawable {
    private final float radius;
    private final float density;
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimInner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editor = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF tmp = new RectF();
    private final Path clip = new Path();
    private boolean editorMode;
    private static final int COLS = 24, ROWS = 8;
    private final float[] mesh = new float[(COLS + 1) * (ROWS + 1) * 2];
    private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap backdrop;
    private int alpha = 255;

    LiquidGlassDrawable(float radiusPx, float density) {
        this.radius = radiusPx;
        this.density = density;
        glow.setStyle(Paint.Style.STROKE);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.4f * density);
        rimInner.setStyle(Paint.Style.STROKE);
        rimInner.setStrokeWidth(1f * density);
        editor.setStyle(Paint.Style.STROKE);
        editor.setStrokeWidth(2f * density);
        editor.setColor(0xFFA9D68B);
        editorFill.setColor(0x26A9D68B);
        ColorMatrix saturation = new ColorMatrix();
        saturation.setSaturation(1.2f);
        backdropPaint.setColorFilter(new ColorMatrixColorFilter(saturation));
    }

    void setBackdrop(Bitmap bitmap) {
        backdrop = bitmap;
        invalidateSelf();
    }

    /** Where a source coordinate lands: identity in the middle, squeezed (lens-like) at both edges. */
    private static float bend(float s, float size, float pad, float band) {
        if (s > size / 2f) return size - bend(size - s, size, pad, band);
        if (s >= band) return s;
        float t = (s + pad) / (band + pad);
        float m0 = 0.3f, m1 = (band + pad) / band;
        return band * (m0 * t * (1 - t) * (1 - t) + t * t * (3 - 2 * t) + m1 * t * t * (t - 1));
    }

    private void buildMesh(float w, float h) {
        float pad = GlassBackdrop.PAD_DP * density;
        float bandX = Math.min(18f * density, w / 3f);
        float bandY = Math.min(12f * density, h / 3f);
        int i = 0;
        for (int y = 0; y <= ROWS; y++) {
            float sy = -pad + (h + 2 * pad) * y / ROWS;
            for (int x = 0; x <= COLS; x++) {
                float sx = -pad + (w + 2 * pad) * x / COLS;
                mesh[i++] = bend(sx, w, pad, bandX);
                mesh[i++] = bend(sy, h, pad, bandY);
            }
        }
    }

    void setEditorMode(boolean active) {
        if (editorMode == active) return;
        editorMode = active;
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        float w = bounds.width();
        float h = bounds.height();
        rect.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        buildMesh(w, h);

        body.setColor(0xD9000000);
        // Black glass only: darker towards the bottom, a soft dark bezel and a black edge.
        sheen.setShader(new LinearGradient(0, 0, 0, h, 0x00000000, 0x66000000, Shader.TileMode.CLAMP));
        glow.setColor(0x59000000);
        glow.setStrokeWidth(6f * density);
        rim.setColor(0xF2000000);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (rect.isEmpty()) return;
        int save = canvas.save();
        canvas.clipPath(clip);
        if (backdrop != null) {
            backdropPaint.setAlpha(alpha);
            canvas.drawBitmapMesh(backdrop, COLS, ROWS, mesh, 0, null, 0, backdropPaint);
            canvas.drawColor((alpha * 0x99 / 255) << 24);
        } else {
            body.setAlpha(alpha * 0xD9 / 255);
            canvas.drawRect(rect, body);
        }
        canvas.drawRect(rect, sheen);
        canvas.drawRoundRect(rect, radius, radius, glow);
        if (editorMode) canvas.drawRect(rect, editorFill);
        canvas.restoreToCount(save);
        float half = rim.getStrokeWidth() / 2f;
        tmp.set(half, half, rect.width() - half, rect.height() - half);
        canvas.drawRoundRect(tmp, radius - half, radius - half, editorMode ? editor : rim);
    }

    @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
    @Override public void setColorFilter(@Nullable ColorFilter colorFilter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

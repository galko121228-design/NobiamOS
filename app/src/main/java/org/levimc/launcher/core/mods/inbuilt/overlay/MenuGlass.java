package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;

/**
 * Dark frosted-glass background of the mod menu: the live game frame behind the panel, barely blurred
 * (logo and buttons of the game stay readable through it), natural colours, a near-black cold tint
 * (about half-transparent at the default opacity) and a hairline rim.
 * The frame is read at 1 sample per dp, five times a second, and only while the menu is on screen.
 */
final class MenuGlass extends Drawable implements View.OnAttachStateChangeListener, Runnable {
    /** While true the HUD panel stops its own capture: the menu covers it anyway. */
    static volatile boolean active;
    private static final int FRAME_MS = 200;
    /** Interval once the picture behind the menu has stopped changing. */
    private static final int STILL_FRAME_MS = 500;
    private static final int STILL_AFTER = 3;
    private static final float DP_PER_SAMPLE = 1.5f;
    static final float RADIUS_DP = 16f;
    /** Near-black cold tint of the glass; its alpha follows the menu-opacity slider. */
    private static final int TINT_R = 16, TINT_G = 20, TINT_B = 24;
    /** Tint alpha = FILL_BASE + slider * FILL_SPAN / 255: about 53% at the default menu opacity. */
    private static final int FILL_BASE = 0x30, FILL_SPAN = 0x78;

    private final Activity activity;
    private final View view;
    private final float density;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private final Bitmap[] out = new Bitmap[2];
    private Bitmap raw, backdrop;
    private int[] pixels, temp;
    private HandlerThread thread;
    private Handler worker;
    private SurfaceView surface;
    private int index, generation, lastHash;
    private volatile int still;
    private int alpha = 230;

    static void attach(Activity activity, View view) {
        if (view == null) return;
        MenuGlass glass = new MenuGlass(activity, view);
        view.setBackground(glass);
        view.addOnAttachStateChangeListener(glass);
        if (view.isAttachedToWindow()) glass.onViewAttachedToWindow(view);
    }

    private MenuGlass(Activity activity, View view) {
        this.activity = activity;
        this.view = view;
        this.density = activity.getResources().getDisplayMetrics().density;
        ColorMatrix saturation = new ColorMatrix();
        saturation.setSaturation(1.0f);
        image.setColorFilter(new ColorMatrixColorFilter(saturation));
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1f * density);
    }

    @Override
    public void onViewAttachedToWindow(@NonNull View v) {
        if (thread != null) return;
        // Background priority: the blur must never compete with the game's own threads.
        thread = new HandlerThread("menu-glass", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        worker = new Handler(thread.getLooper());
        main.post(this);
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull View v) {
        generation++;
        active = false;
        main.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        thread = null;
        raw = backdrop = out[0] = out[1] = null;
        still = 0;
    }

    private void again() {
        again(FRAME_MS);
    }

    private void again(long delayMs) {
        main.postDelayed(this, delayMs);
    }

    @Override
    public void run() {
        if (thread == null) return;
        active = view.isShown();
        if (surface == null || !surface.isAttachedToWindow()) {
            surface = GlassBackdrop.find(activity.getWindow().getDecorView());
        }
        if (!active || surface == null || !surface.getHolder().getSurface().isValid()
                || view.getWidth() == 0 || surface.getWidth() == 0 || surface.getHeight() == 0) {
            again();
            return;
        }
        int[] p = new int[2];
        int[] s = new int[2];
        view.getLocationOnScreen(p);
        surface.getLocationOnScreen(s);
        Rect frame = surface.getHolder().getSurfaceFrame();
        float kx = frame.width() / (float) surface.getWidth();
        float ky = frame.height() / (float) surface.getHeight();
        int w = Math.min(view.getWidth(), surface.getWidth());
        int h = Math.min(view.getHeight(), surface.getHeight());
        int x = Math.max(0, Math.min(surface.getWidth() - w, p[0] - s[0]));
        int y = Math.max(0, Math.min(surface.getHeight() - h, p[1] - s[1]));
        Rect src = new Rect(Math.round(x * kx), Math.round(y * ky),
                Math.round((x + w) * kx), Math.round((y + h) * ky));
        int bw = Math.max(8, Math.round(w / (density * DP_PER_SAMPLE)));
        int bh = Math.max(8, Math.round(h / (density * DP_PER_SAMPLE)));
        if (raw == null || raw.getWidth() != bw || raw.getHeight() != bh) {
            raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            pixels = new int[bw * bh];
            temp = new int[bw * bh];
            out[0] = out[1] = null;
            lastHash = 0;
        }
        final Bitmap source = raw;
        final int[] a = pixels, b = temp;
        final int current = generation;
        try {
            PixelCopy.request(surface, src, source, result -> {
                Bitmap fresh = null;
                long next = FRAME_MS;
                if (result == PixelCopy.SUCCESS && current == generation) {
                    source.getPixels(a, 0, bw, 0, 0, bw, bh);
                    int hash = Arrays.hashCode(a);
                    still = hash == lastHash ? Math.min(still + 1, STILL_AFTER) : 0;
                    if (still >= STILL_AFTER) next = STILL_FRAME_MS;
                    if (hash != lastHash) {
                        lastHash = hash;
                        fresh = out[index];
                        if (fresh == null) {
                            fresh = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                            out[index] = fresh;
                        }
                        GlassBackdrop.blurSoft(a, b, fresh);
                    }
                }
                final Bitmap ready = fresh;
                final long delay = next;
                main.post(() -> {
                    if (current != generation) return;
                    if (ready != null) {
                        backdrop = ready;
                        index ^= 1;
                        invalidateSelf();
                    }
                    again(delay);
                });
            }, worker);
        } catch (IllegalArgumentException e) {
            again();
        }
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        rect.set(bounds);
        clip.reset();
        clip.addRoundRect(rect, RADIUS_DP * density, RADIUS_DP * density, Path.Direction.CW);
        sheen.setShader(new LinearGradient(0, rect.top, 0, rect.top + rect.height() * 0.22f,
                0x08FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        rim.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                new int[]{0x38FFFFFF, 0x1CFFFFFF, 0x16FFFFFF, 0x26FFFFFF},
                new float[]{0f, 0.3f, 0.72f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        float radius = RADIUS_DP * density;
        int save = canvas.save();
        canvas.clipPath(clip);
        if (backdrop != null) {
            canvas.drawBitmap(backdrop, null, rect, image);
            // The menu opacity slider changes how dark the glass is, never how sharp the game is.
            fill.setColor(Color.argb(FILL_BASE + alpha * FILL_SPAN / 255, TINT_R, TINT_G, TINT_B));
        } else {
            fill.setColor(Color.argb(Math.min(255, alpha + 40), 12, 18, 22));
        }
        canvas.drawRect(rect, fill);
        canvas.drawRect(rect, sheen);
        canvas.restoreToCount(save);
        float half = rim.getStrokeWidth() / 2f;
        canvas.drawRoundRect(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half,
                radius - half, radius - half, rim);
    }

    @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
    @Override public void setColorFilter(@Nullable ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

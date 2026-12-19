package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

import java.util.Arrays;
import java.util.function.Supplier;

/** Feeds {@link LiquidGlassDrawable} with a blurred copy of the game frame behind the panel. */
final class GlassBackdrop {
    /** Capture interval while the picture behind the panel is moving. */
    private static final int FRAME_MS = 100;      // ~10 fps: the backdrop is blurred, this is not visible
    /** Capture interval once the picture has stopped changing (pause menu, standing still). */
    private static final int STILL_FRAME_MS = 400;
    private static final int STILL_AFTER = 3;     // identical captures in a row before slowing down
    static final float PAD_DP = 10f;              // extra area around the panel, used by refraction
    private static final float DP_PER_SAMPLE = 2f;

    private final Activity activity;
    private final View panel;
    private final Supplier<LiquidGlassDrawable> glass;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Bitmap[] out = new Bitmap[2];
    private Bitmap raw;
    private int[] pixels, temp;
    private int lastHash;
    private volatile int still;
    private HandlerThread thread;
    private Handler worker;
    private SurfaceView surface;
    private int index;
    private int generation;
    private LiquidGlassDrawable lastDrawable;

    GlassBackdrop(Activity activity, View panel, Supplier<LiquidGlassDrawable> glass) {
        this.activity = activity;
        this.panel = panel;
        this.glass = glass;
    }

    void start() {
        if (thread != null) return;
        // Background priority: the blur must never compete with the game's own threads.
        thread = new HandlerThread("hud-glass", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        worker = new Handler(thread.getLooper());
        main.post(this::capture);
    }

    void stop() {
        generation++;
        main.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        thread = null;
        worker = null;
        raw = null;
        out[0] = out[1] = null;
        lastDrawable = null;
        still = 0;
    }

    private void again() {
        again(FRAME_MS);
    }

    private void again(long delayMs) {
        main.postDelayed(this::capture, delayMs);
    }

    private void capture() {
        if (thread == null) return;
        if (MenuGlass.active) {
            again();
            return;
        }
        if (surface == null || !surface.isAttachedToWindow()) {
            surface = find(activity.getWindow().getDecorView());
        }
        if (surface == null || !surface.getHolder().getSurface().isValid()
                || panel.getWidth() == 0 || surface.getWidth() == 0 || surface.getHeight() == 0) {
            again();
            return;
        }
        if (glass.get() != lastDrawable) {
            lastDrawable = glass.get();
            lastHash = 0;
        }
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(PAD_DP * density);
        int[] p = new int[2];
        int[] s = new int[2];
        panel.getLocationOnScreen(p);
        surface.getLocationOnScreen(s);
        Rect frame = surface.getHolder().getSurfaceFrame();
        float kx = frame.width() / (float) surface.getWidth();
        float ky = frame.height() / (float) surface.getHeight();
        int w = panel.getWidth() + 2 * pad;
        int h = panel.getHeight() + 2 * pad;
        // Shift (not shrink) the area back inside the screen so the picture is never stretched.
        int x = Math.max(0, Math.min(surface.getWidth() - w, p[0] - s[0] - pad));
        int y = Math.max(0, Math.min(surface.getHeight() - h, p[1] - s[1] - pad));
        Rect src = new Rect(Math.round(x * kx), Math.round(y * ky),
                Math.round((x + w) * kx), Math.round((y + h) * ky));

        int bw = Math.max(8, Math.round(w / (density * DP_PER_SAMPLE)));
        int bh = Math.max(8, Math.round(h / (density * DP_PER_SAMPLE)));
        if (raw == null || raw.getWidth() != bw || raw.getHeight() != bh) {
            raw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            out[0] = out[1] = null;
            pixels = new int[bw * bh];
            temp = new int[bw * bh];
            lastHash = 0;
        }
        final int[] a = pixels, b = temp;
        final Bitmap source = raw;
        final int current = generation;
        try {
            PixelCopy.request(surface, src, source, result -> {
                Bitmap blurred = null;
                int hash = 0;
                if (result == PixelCopy.SUCCESS && current == generation) {
                    source.getPixels(a, 0, bw, 0, 0, bw, bh);
                    hash = Arrays.hashCode(a);
                }
                // The next capture is scheduled later while the picture stays the same.
                still = hash != 0 && hash == lastHash ? Math.min(still + 1, STILL_AFTER) : 0;
                final long delay = still >= STILL_AFTER ? STILL_FRAME_MS : FRAME_MS;
                // A still picture (paused game, menus) is neither blurred nor redrawn.
                if (hash != 0 && hash != lastHash) {
                    lastHash = hash;
                    blurred = out[index];
                    if (blurred == null) {
                        blurred = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                        out[index] = blurred;
                    }
                    blur(a, b, blurred);
                }
                final Bitmap ready = blurred;
                main.post(() -> {
                    if (current != generation) return;
                    LiquidGlassDrawable drawable = glass.get();
                    if (ready != null && drawable != null) {
                        drawable.setBackdrop(ready);
                        index ^= 1;
                    }
                    again(delay);
                });
            }, worker);
        } catch (IllegalArgumentException e) {
            again();
        }
    }

    /** Two passes of a 5x5 box blur; the bitmap is tiny, so this is cheap. */
    static void blur(int[] a, int[] b, Bitmap to) {
        blur(a, b, to, 2, 2);
    }

    /** One pass of a 3x3 box blur: only takes the edge off, the game texture stays sharp and readable. */
    static void blurSoft(int[] a, int[] b, Bitmap to) {
        blur(a, b, to, 1, 1);
    }

    private static void blur(int[] a, int[] b, Bitmap to, int passes, int radius) {
        int w = to.getWidth(), h = to.getHeight();
        for (int pass = 0; pass < passes; pass++) {
            line(a, b, w, h, 1, w, radius);
            line(b, a, h, w, w, 1, radius);
        }
        to.setPixels(a, 0, w, 0, 0, w, h);
    }

    /**
     * Box blur of one pass over every line. A running sum instead of re-reading all taps for each
     * pixel: the same clamped window and the same integer division, so the output is identical.
     */
    private static void line(int[] in, int[] res, int length, int lines, int step, int lineStep, int radius) {
        final int taps = radius * 2 + 1;
        final int last = length - 1;
        for (int l = 0; l < lines; l++) {
            final int base = l * lineStep;
            int r = 0, g = 0, b = 0;
            for (int k = -radius; k <= radius; k++) {
                int c = in[base + Math.min(last, Math.max(0, k)) * step];
                r += (c >> 16) & 0xFF;
                g += (c >> 8) & 0xFF;
                b += c & 0xFF;
            }
            for (int i = 0; i < length; i++) {
                res[base + i * step] = 0xFF000000 | ((r / taps) << 16) | ((g / taps) << 8) | (b / taps);
                int add = in[base + Math.min(last, i + radius + 1) * step];
                int sub = in[base + Math.max(0, i - radius) * step];
                r += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                g += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                b += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    static SurfaceView find(View v) {
        if (v instanceof SurfaceView) return (SurfaceView) v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                SurfaceView found = find(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}

package org.levimc.launcher.util;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import org.levimc.launcher.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;

public class PersonalizationManager {
    private static final String PREFS_NAME = "personalization_prefs";
    private static final String KEY_ACCENT_COLOR = "accent_color";
    private static final String KEY_BG_IMAGE_PATH = "bg_image_path";
    private static final String KEY_BG_IMAGE_BLUR = "bg_image_blur";
    private static final String KEY_BG_IMAGE_BRIGHTNESS = "bg_image_brightness";

    public static final int BG_BLUR_MIN = 0;
    public static final int BG_BLUR_MAX = 25;
    public static final int BG_BRIGHTNESS_MIN = 1;
    public static final int BG_BRIGHTNESS_MAX = 150;
    public static final int BG_BRIGHTNESS_DEFAULT = 100;

    private static int sChangeGeneration = 0;

    /** WCAG AA for normal-size text. */
    private static final double MIN_TEXT_CONTRAST = 4.5;

    private final SharedPreferences prefs;
    private final Context context;
    /**
     * The context the caller handed us. An Activity context carries the in-app night-mode override
     * (see {@link ThemeManager}); the application context does not, so theme-dependent colours are
     * resolved through this one. Weak, so a long-lived manager never pins an Activity.
     */
    private final WeakReference<Context> uiContextRef;

    private static final int GLASS_ALPHA_DARK = 165;
    private static final int GLASS_R_DARK = 25;
    private static final int GLASS_G_DARK = 25;
    private static final int GLASS_B_DARK = 25;

    private static final int GLASS_ALPHA_LIGHT = 185;
    private static final int GLASS_R_LIGHT = 255;
    private static final int GLASS_G_LIGHT = 255;
    private static final int GLASS_B_LIGHT = 255;

    public PersonalizationManager(Context context) {
        this.context = context.getApplicationContext();
        this.uiContextRef = new WeakReference<>(context);
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private Context uiContext() {
        Context ui = uiContextRef.get();
        return ui != null ? ui : context;
    }

    /**
     * Accent used for <b>fills</b>: buttons, tabs, switches, progress bars.
     * Without a user choice this is the theme's own {@code primary} (light and dark differ),
     * so the default look always matches the palette in {@code colors.xml}.
     * Never use it directly as text colour on a surface: see {@link #getAccentTextColor()}.
     */
    public int getAccentColor() {
        return getAccentColor(uiContext());
    }

    public int getAccentColor(Context ctx) {
        if (hasCustomAccent()) {
            return prefs.getInt(KEY_ACCENT_COLOR, 0);
        }
        return ContextCompat.getColor(ctx, R.color.primary);
    }

    /**
     * Accent used for <b>text and glyphs on a surface</b>. Guaranteed to reach WCAG AA (4.5:1)
     * against the theme's surface and background: the palette's {@code accent_text} for the default
     * accent, a lightness-adjusted version of the user's colour otherwise.
     */
    public int getAccentTextColor() {
        return getAccentTextColor(uiContext());
    }

    public int getAccentTextColor(Context ctx) {
        return resolveAccentText(getAccentColor(ctx), ctx);
    }

    /** Text/icon colour for content drawn <b>on</b> {@link #getAccentColor()} (dark ink or white, whichever reads better). */
    public int getOnAccentColor() {
        return getOnAccentColor(getAccentColor(uiContext()), uiContext());
    }

    /** Text/icon colour for content drawn on an arbitrary opaque {@code fill}. */
    public int getOnAccentColor(int fill) {
        return getOnAccentColor(fill, uiContext());
    }

    public int getOnAccentColor(int fill, Context ctx) {
        return pickOnColor(fill, ContextCompat.getColor(ctx, R.color.on_primary));
    }

    /** WCAG contrast ratio (1..21) of {@code foreground} over an opaque {@code background}. */
    public static double contrastRatio(int foreground, int background) {
        return ColorUtils.calculateContrast(foreground, opaque(background));
    }

    static int pickOnColor(int fill, int ink) {
        fill = opaque(fill);
        return contrastRatio(ink, fill) >= contrastRatio(Color.WHITE, fill) ? ink : Color.WHITE;
    }

    /**
     * Returns {@code color}, or the closest colour of the same hue that still has at least
     * {@code minRatio} contrast against every given background. Light backgrounds darken the colour,
     * dark backgrounds lighten it.
     */
    static int ensureContrast(int color, double minRatio, int... backgrounds) {
        color = opaque(color);
        if (meetsContrast(color, minRatio, backgrounds)) return color;

        double meanLuminance = 0;
        for (int bg : backgrounds) meanLuminance += ColorUtils.calculateLuminance(opaque(bg));
        boolean darken = meanLuminance / backgrounds.length > 0.5;

        float[] hsl = new float[3];
        ColorUtils.colorToHSL(color, hsl);
        float lo = darken ? 0f : hsl[2];
        float hi = darken ? hsl[2] : 1f;
        int best = darken ? Color.BLACK : Color.WHITE;
        for (int i = 0; i < 12; i++) {
            float mid = (lo + hi) / 2f;
            hsl[2] = mid;
            int candidate = ColorUtils.HSLToColor(hsl);
            if (meetsContrast(candidate, minRatio, backgrounds)) {
                best = candidate;
                if (darken) lo = mid; else hi = mid;
            } else {
                if (darken) hi = mid; else lo = mid;
            }
        }
        return best;
    }

    private static boolean meetsContrast(int color, double minRatio, int... backgrounds) {
        for (int bg : backgrounds) {
            if (contrastRatio(color, bg) < minRatio) return false;
        }
        return true;
    }

    private static int opaque(int color) {
        return color | 0xFF000000;
    }

    private int resolveAccentText(int accentFill, Context ctx) {
        if (opaque(accentFill) == opaque(ContextCompat.getColor(ctx, R.color.primary))) {
            return ContextCompat.getColor(ctx, R.color.accent_text);
        }
        return ensureContrast(accentFill, MIN_TEXT_CONTRAST,
                ContextCompat.getColor(ctx, R.color.surface),
                ContextCompat.getColor(ctx, R.color.background),
                ContextCompat.getColor(ctx, R.color.surface_variant));
    }

    public void setAccentColor(int color) {
        prefs.edit().putInt(KEY_ACCENT_COLOR, color).apply();
        sChangeGeneration++;
    }

    /** Default swatch of the previous (cyan) palette; installs that stored it must follow the new theme. */
    private static final int LEGACY_DEFAULT_ACCENT = 0xFF28C8F4;

    /**
     * True when the user picked an accent of their own. The first preset is the Nobiam default and
     * counts as "no choice": it follows the theme (light and dark use different moss tones), which
     * also migrates installs that stored it explicitly, including the old cyan default.
     */
    public boolean hasCustomAccent() {
        if (!prefs.contains(KEY_ACCENT_COLOR)) return false;
        int stored = prefs.getInt(KEY_ACCENT_COLOR, 0);
        return stored != 0 && stored != PRESET_COLORS[0] && stored != LEGACY_DEFAULT_ACCENT
                && stored != 0xFF7DB85A;
    }

    public void clearAccentColor() {
        prefs.edit().remove(KEY_ACCENT_COLOR).apply();
        sChangeGeneration++;
    }

    public String getBackgroundImagePath() {
        return prefs.getString(KEY_BG_IMAGE_PATH, null);
    }

    public boolean hasBackgroundImage() {
        if (getBackgroundVideoPath() != null) return true;
        String path = getBackgroundImagePath();
        if (path == null) return false;
        return new File(path).exists();
    }

    public int getBackgroundImageBlur() {
        return clamp(prefs.getInt(KEY_BG_IMAGE_BLUR, BG_BLUR_MIN), BG_BLUR_MIN, BG_BLUR_MAX);
    }

    public void setBackgroundImageBlur(int blurRadius) {
        int clamped = clamp(blurRadius, BG_BLUR_MIN, BG_BLUR_MAX);
        if (getBackgroundImageBlur() == clamped) return;
        prefs.edit().putInt(KEY_BG_IMAGE_BLUR, clamped).apply();
        sChangeGeneration++;
    }

    public int getBackgroundImageBrightness() {
        return clamp(prefs.getInt(KEY_BG_IMAGE_BRIGHTNESS, BG_BRIGHTNESS_DEFAULT),
                BG_BRIGHTNESS_MIN, BG_BRIGHTNESS_MAX);
    }

    public void setBackgroundImageBrightness(int brightnessPercent) {
        int clamped = clamp(brightnessPercent, BG_BRIGHTNESS_MIN, BG_BRIGHTNESS_MAX);
        if (getBackgroundImageBrightness() == clamped) return;
        prefs.edit().putInt(KEY_BG_IMAGE_BRIGHTNESS, clamped).apply();
        sChangeGeneration++;
    }

    public void setBackgroundImage(Uri sourceUri, Context activityContext) {
        try {
            File destDir = new File(context.getFilesDir(), "personalization");
            if (!destDir.exists()) destDir.mkdirs();
            File destFile = new File(destDir, "background.jpg");

            InputStream is = activityContext.getContentResolver().openInputStream(sourceUri);
            if (is == null) return;

            Bitmap original = BitmapFactory.decodeStream(is);
            is.close();
            if (original == null) return;

            int maxDim = 2048;
            float scale = Math.min((float) maxDim / original.getWidth(), (float) maxDim / original.getHeight());
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(original,
                        (int) (original.getWidth() * scale),
                        (int) (original.getHeight() * scale), true);
                original.recycle();
                original = scaled;
            }

            FileOutputStream fos = new FileOutputStream(destFile);
            original.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            fos.close();
            original.recycle();

            prefs.edit().putString(KEY_BG_IMAGE_PATH, destFile.getAbsolutePath()).apply();
            sChangeGeneration++;
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public String getBackgroundVideoPath() {
        String path = prefs.getString("bg_video_path", null);
        return path != null && new File(path).exists() ? path : null;
    }

    private void clearBackgroundVideo() {
        String path = getBackgroundVideoPath();
        if (path != null) new File(path).delete();
        prefs.edit().remove("bg_video_path").apply();
        sChangeGeneration++;
    }

    /** Accepts a photo or a video picked by the user. Call off the UI thread. */
    public boolean setBackgroundMedia(Uri uri, Context activityContext) {
        String mime = activityContext.getContentResolver().getType(uri);
        if (mime == null || !mime.startsWith("video/")) {
            int before = sChangeGeneration;
            setBackgroundImage(uri, activityContext);
            if (before == sChangeGeneration) return false;
            clearBackgroundVideo();
            return true;
        }
        File dir = new File(context.getFilesDir(), "personalization");
        dir.mkdirs();
        File tmp = new File(dir, "background_video.tmp");
        try (InputStream in = activityContext.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
        clearBackgroundImage();
        File dest = new File(dir, "background.mp4");
        if (!tmp.renameTo(dest)) return false;
        prefs.edit().putString("bg_video_path", dest.getAbsolutePath()).apply();
        sChangeGeneration++;
        return true;
    }

    public void clearBackgroundImage() {
        clearBackgroundVideo();
        String path = getBackgroundImagePath();
        if (path != null) {
            File f = new File(path);
            if (f.exists()) f.delete();
        }
        prefs.edit().remove(KEY_BG_IMAGE_PATH).apply();
        sChangeGeneration++;
    }

    // The wallpaper is shown on every screen. Decoding it (and, below Android 12, blurring it) on the
    // UI thread for each new screen delayed the first frame, so the decoded and blurred bitmaps are
    // kept per process and shared. Callers must treat the returned bitmap as read-only: never recycle it.
    private static final Object BG_LOCK = new Object();
    private static Bitmap sBgCache;
    private static String sBgCacheKey;
    private static Bitmap sBlurCache;
    private static String sBlurCacheKey;

    public Bitmap loadBackgroundBitmap() {
        String path = getBackgroundImagePath();
        if (path == null || !new File(path).exists()) {
            // Built-in island wallpaper until the user picks their own.
            synchronized (BG_LOCK) {
                if (sBgCache == null || !"island".equals(sBgCacheKey)) {
                    sBgCache = BitmapFactory.decodeResource(context.getResources(), org.levimc.launcher.R.drawable.bg_island);
                    sBgCacheKey = "island";
                    sBlurCache = null;
                    sBlurCacheKey = null;
                }
                return sBgCache;
            }
        }
        File f = new File(path);
        String key = path + ":" + f.lastModified() + ":" + f.length();
        synchronized (BG_LOCK) {
            if (sBgCache != null && key.equals(sBgCacheKey) && !sBgCache.isRecycled()) {
                return sBgCache;
            }
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int sample = 1;
            // Only halve while the image stays at least as large as the screen in both dimensions,
            // so CENTER_CROP never has to upscale.
            while (bounds.outWidth / (sample * 2) >= dm.widthPixels
                    && bounds.outHeight / (sample * 2) >= dm.heightPixels) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(path, opts);
            if (bmp == null) return null;
            synchronized (BG_LOCK) {
                sBgCache = bmp;
                sBgCacheKey = key;
                sBlurCache = null;
                sBlurCacheKey = null;
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    public static int getChangeGeneration() {
        return sChangeGeneration;
    }

    public void applyToActivity(Activity activity) {
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;

        int accent = getAccentColor(activity);
        boolean hasBg = hasBackgroundImage();

        // The splash and sign-in screens take the user's wallpaper but keep their own colours.
        if (activity instanceof org.levimc.launcher.ui.activities.SplashActivity
                || activity instanceof org.levimc.launcher.ui.activities.MsftLoginActivity) {
            if (hasBg) applyBackgroundImage(activity, rootView);
            return;
        }

        if (hasBg || activity.findViewById(org.levimc.launcher.R.id.nav_card) != null) {
            applyBackgroundImage(activity, rootView);
        }

        if (accent != 0) {
            applyAccentColorRecursive(rootView, accent, activity);
            applyNavBarAccent(activity, accent);
        }
    }

    private void applyNavBarAccent(Activity activity, int accent) {
        TextView appName = activity.findViewById(R.id.nav_app_name);
        if (appName != null) {
            applySolidAccentText(appName, accent);
        }

    }

    /** Paints {@code textView} in the accent, adjusted so it stays readable on the current surface. */
    public void applySolidAccentText(TextView textView, int accentColor) {
        textView.getPaint().setShader(null);
        textView.setTextColor(resolveAccentText(accentColor, textView.getContext()));
        textView.invalidate();
    }

    private void applyBackgroundImage(Activity activity, ViewGroup rootView) {
        String video = getBackgroundVideoPath();
        String videoKey = video == null ? null : video + ":" + new File(video).lastModified();
        View oldVideo = rootView.findViewWithTag("personalization_video");
        if (oldVideo != null && !oldVideo.getContentDescription().toString().equals(videoKey)) {
            rootView.removeView(oldVideo);
            oldVideo = null;
        }
        if (video != null) {
            View still = rootView.findViewWithTag("personalization_bg");
            if (still != null) rootView.removeView(still);
            if (oldVideo == null) {
                View player = new org.levimc.launcher.ui.views.VideoBackgroundView(activity, video);
                player.setTag("personalization_video");
                player.setContentDescription(videoKey);
                player.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                rootView.addView(player, 0, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            applyScrim(activity, rootView, 1);
            return;
        }
        ImageView bgView = rootView.findViewWithTag("personalization_bg");
        if (bgView == null) {
            bgView = new ImageView(activity);
            bgView.setTag("personalization_bg");
            bgView.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            bgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            rootView.addView(bgView, 0);
        }
        if (!applyBackgroundImageToView(bgView)) return;

        applyScrim(activity, rootView, rootView.indexOfChild(bgView) + 1);
    }

    private void applyScrim(Activity activity, ViewGroup rootView, int index) {
        View overlayView = rootView.findViewWithTag("personalization_overlay");
        if (overlayView == null) {
            overlayView = new View(activity);
            overlayView.setTag("personalization_overlay");
            rootView.addView(overlayView, index, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        boolean isDark = isDarkMode(activity);
        int alpha = isDark ? 100 : 40;
        // A video cannot take the image colour filter, so it is dimmed by the scrim instead.
        if (getBackgroundVideoPath() != null) {
            int dim = Math.max(0, 100 - getBackgroundImageBrightness()) * 255 / 100;
            overlayView.setBackgroundColor(Color.argb(Math.min(220, alpha + dim), 0, 0, 0));
        } else {
            overlayView.setBackgroundColor(isDark ? Color.argb(alpha, 0, 0, 0) : Color.argb(alpha, 255, 255, 255));
        }
        overlayView.setVisibility(View.VISIBLE);
        makeChildBackgroundsTranslucent(rootView, activity);
    }

    public void refreshBackgroundEffects(Activity activity) {
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;
        ImageView bgView = rootView.findViewWithTag("personalization_bg");
        if (bgView != null) {
            refreshBackgroundImageView(bgView);
        }
    }

    public void refreshBackgroundColorEffects(Activity activity) {
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;
        ImageView bgView = rootView.findViewWithTag("personalization_bg");
        if (bgView != null) {
            applyBackgroundImageEffects(bgView);
        }
    }

    public boolean supportsRealtimeBackgroundBlur() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    public boolean applyBackgroundImageToView(ImageView bgView) {
        Bitmap bmp = loadBackgroundBitmap();
        if (bmp == null) return false;

        Bitmap displayBitmap = bmp;
        int blur = getBackgroundImageBlur();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && blur > 0) {
            Bitmap blurred = null;
            String blurKey;
            synchronized (BG_LOCK) {
                blurKey = sBgCacheKey + ":" + blur;
                if (sBlurCache != null && blurKey.equals(sBlurCacheKey) && !sBlurCache.isRecycled()) {
                    blurred = sBlurCache;
                }
            }
            if (blurred == null) {
                blurred = createBlurredBitmap(bmp, blur);
                if (blurred != null && blurred != bmp) {
                    synchronized (BG_LOCK) {
                        sBlurCache = blurred;
                        sBlurCacheKey = blurKey;
                    }
                }
            }
            // bmp is the shared cached copy: it is never recycled here.
            if (blurred != null) displayBitmap = blurred;
        }

        bgView.setImageBitmap(displayBitmap);
        applyBackgroundImageEffects(bgView);
        return true;
    }

    public void refreshBackgroundImageView(ImageView bgView) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            applyBackgroundImageToView(bgView);
        } else {
            applyBackgroundImageEffects(bgView);
        }
    }

    public void applyBackgroundImageEffects(ImageView bgView) {
        int blurRadius = getBackgroundImageBlur();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (blurRadius > 0) {
                bgView.setRenderEffect(RenderEffect.createBlurEffect(
                        blurRadius, blurRadius, Shader.TileMode.CLAMP));
            } else {
                bgView.setRenderEffect(null);
            }
        }

        float brightness = getBackgroundImageBrightness() / 100f;
        if (Math.abs(brightness - 1f) < 0.001f) {
            bgView.clearColorFilter();
            return;
        }

        ColorMatrix matrix = new ColorMatrix(new float[]{
                brightness, 0, 0, 0, 0,
                0, brightness, 0, 0, 0,
                0, 0, brightness, 0, 0,
                0, 0, 0, 1, 0
        });
        bgView.setColorFilter(new ColorMatrixColorFilter(matrix));
    }

    private Bitmap createBlurredBitmap(Bitmap source, int radius) {
        if (source == null || radius <= 0) return source;
        try {
            int maxDim = 720;
            int width = source.getWidth();
            int height = source.getHeight();
            float scale = Math.min(1f, (float) maxDim / Math.max(width, height));
            int scaledWidth = Math.max(1, Math.round(width * scale));
            int scaledHeight = Math.max(1, Math.round(height * scale));
            Bitmap working = Bitmap.createScaledBitmap(source, scaledWidth, scaledHeight, true)
                    .copy(Bitmap.Config.ARGB_8888, true);

            int w = working.getWidth();
            int h = working.getHeight();
            int[] pixels = new int[w * h];
            int[] temp = new int[w * h];
            int[] output = new int[w * h];
            working.getPixels(pixels, 0, w, 0, 0, w, h);

            int windowSize = radius * 2 + 1;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int a = 0;
                int r = 0;
                int g = 0;
                int b = 0;
                for (int i = -radius; i <= radius; i++) {
                    int color = pixels[row + clamp(i, 0, w - 1)];
                    a += Color.alpha(color);
                    r += Color.red(color);
                    g += Color.green(color);
                    b += Color.blue(color);
                }
                for (int x = 0; x < w; x++) {
                    temp[row + x] = Color.argb(a / windowSize, r / windowSize, g / windowSize, b / windowSize);

                    int removeColor = pixels[row + clamp(x - radius, 0, w - 1)];
                    int addColor = pixels[row + clamp(x + radius + 1, 0, w - 1)];
                    a += Color.alpha(addColor) - Color.alpha(removeColor);
                    r += Color.red(addColor) - Color.red(removeColor);
                    g += Color.green(addColor) - Color.green(removeColor);
                    b += Color.blue(addColor) - Color.blue(removeColor);
                }
            }

            for (int x = 0; x < w; x++) {
                int a = 0;
                int r = 0;
                int g = 0;
                int b = 0;
                for (int i = -radius; i <= radius; i++) {
                    int color = temp[clamp(i, 0, h - 1) * w + x];
                    a += Color.alpha(color);
                    r += Color.red(color);
                    g += Color.green(color);
                    b += Color.blue(color);
                }
                for (int y = 0; y < h; y++) {
                    output[y * w + x] = Color.argb(a / windowSize, r / windowSize, g / windowSize, b / windowSize);

                    int removeColor = temp[clamp(y - radius, 0, h - 1) * w + x];
                    int addColor = temp[clamp(y + radius + 1, 0, h - 1) * w + x];
                    a += Color.alpha(addColor) - Color.alpha(removeColor);
                    r += Color.red(addColor) - Color.red(removeColor);
                    g += Color.green(addColor) - Color.green(removeColor);
                    b += Color.blue(addColor) - Color.blue(removeColor);
                }
            }

            working.setPixels(output, 0, w, 0, 0, w, h);
            return working;
        } catch (Exception e) {
            return null;
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int getGlassColor(boolean isDark) {
        if (isDark) {
            return Color.argb(GLASS_ALPHA_DARK, GLASS_R_DARK, GLASS_G_DARK, GLASS_B_DARK);
        } else {
            return Color.argb(GLASS_ALPHA_LIGHT, GLASS_R_LIGHT, GLASS_G_LIGHT, GLASS_B_LIGHT);
        }
    }

    private void makeChildBackgroundsTranslucent(ViewGroup parent, Activity activity) {
        int bgColor = ContextCompat.getColor(activity, R.color.background);
        int surfColor = ContextCompat.getColor(activity, R.color.surface);
        int surfVariantColor = ContextCompat.getColor(activity, R.color.surface_variant);
        boolean isDark = isDarkMode(activity);
        int glassColor = getGlassColor(isDark);

        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if ("personalization_bg".equals(child.getTag()) || "personalization_video".equals(child.getTag()) || "personalization_overlay".equals(child.getTag())) {
                continue;
            }

            if (child instanceof CardView) {
                CardView cv = (CardView) child;
                int cardColor = cv.getCardBackgroundColor().getDefaultColor();
                if (cardColor == surfColor || cardColor == bgColor || cardColor == surfVariantColor
                        || isNearBlack(cardColor) || isNearWhite(cardColor)) {
                    cv.setCardBackgroundColor(glassColor);
                }
                makeChildBackgroundsTranslucent((ViewGroup) child, activity);
                continue;
            }

            Drawable bg = child.getBackground();
            if (bg instanceof ColorDrawable) {
                int color = ((ColorDrawable) bg).getColor();
                if (color == bgColor || isNearBlack(color)) {
                    child.setBackgroundColor(Color.TRANSPARENT);
                } else if (color == surfColor || color == surfVariantColor || isNearWhite(color)) {
                    child.setBackgroundColor(glassColor);
                }
            } else if (bg instanceof GradientDrawable) {
                GradientDrawable gd = (GradientDrawable) bg;
                try {
                    if (gd.getColor() != null) {
                        int gdColor = gd.getColor().getDefaultColor();
                        if (gdColor == surfColor || gdColor == bgColor || gdColor == surfVariantColor
                                || isNearBlack(gdColor) || isNearWhite(gdColor)) {
                            GradientDrawable newGd = new GradientDrawable();
                            newGd.setCornerRadius(dpToPx(activity, 22));
                            newGd.setStroke(Math.round(dpToPx(activity, 1)), Color.argb(isDark ? 70 : 180, 255, 255, 255));
                            newGd.setColor(glassColor);
                            child.setBackground(newGd);
                        }
                    }
                } catch (Exception ignored) {}
            } else if (bg instanceof StateListDrawable) {
                StateListDrawable sld = (StateListDrawable) bg;
                boolean modified = false;
                for (int si = 0; si < sld.getStateCount(); si++) {
                    Drawable stateDrawable = sld.getStateDrawable(si);
                    if (stateDrawable instanceof GradientDrawable) {
                        GradientDrawable sgd = (GradientDrawable) stateDrawable;
                        try {
                            if (sgd.getColor() != null) {
                                int sgdColor = sgd.getColor().getDefaultColor();
                                if (sgdColor == surfColor || sgdColor == bgColor || sgdColor == surfVariantColor
                                        || isNearBlack(sgdColor) || isNearWhite(sgdColor)) {
                                    sgd.setColor(glassColor);
                                    modified = true;
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }
                if (modified) {
                    sld.invalidateSelf();
                }
            }

            if (child instanceof ViewGroup) {
                makeChildBackgroundsTranslucent((ViewGroup) child, activity);
            }
        }
    }

    private boolean isNearBlack(int color) {
        return Color.red(color) < 20 && Color.green(color) < 20 && Color.blue(color) < 20 && Color.alpha(color) > 200;
    }

    private boolean isNearWhite(int color) {
        return Color.red(color) > 235 && Color.green(color) > 235 && Color.blue(color) > 235 && Color.alpha(color) > 200;
    }

    public void applyAccentColorRecursive(View view, int accentColor, Activity activity) {
        applyAccentColorRecursive(view, accentColor, (Context) activity);
    }

    /**
     * Re-tints every view under {@code view} that still carries one of the palette's default accent
     * colours. Fills get {@code accentColor}; text and glyphs on surfaces get a contrast-safe
     * variant; text on accent-filled buttons gets dark ink or white, whichever reads better.
     */
    public void applyAccentColorRecursive(View view, int accentColor, Context ctx) {
        AccentPalette palette = new AccentPalette(this, accentColor, ctx);
        applyAccentRecursive(view, palette);
        // Remember what we painted, so the next pass can repaint those views for a new accent
        // in place (they no longer carry the palette defaults).
        sLastFill = palette.fill;
        sLastContainer = palette.container;
        sLastOnContainer = palette.onContainer;
        sLastOnFill = palette.onFill;
        sLastText = palette.text;
        sLastHeroStart = palette.heroStart;
        sLastHeroStroke = palette.heroStroke;
        sLastLaunchStart = palette.launchStart;
        sLastLaunchEnd = palette.launchEnd;
    }

    private static int sLastFill, sLastContainer, sLastOnContainer, sLastOnFill, sLastText;
    private static int sLastHeroStart, sLastHeroStroke, sLastLaunchStart, sLastLaunchEnd;

    /** Soft tonal fill derived from the accent (the "primary container" role). */
    public int getAccentContainerColor(Context ctx) {
        return new AccentPalette(this, getAccentColor(ctx), ctx).container;
    }

    /** Readable ink/glyph colour for content drawn on {@link #getAccentContainerColor}. */
    public int getOnAccentContainerColor(Context ctx) {
        return new AccentPalette(this, getAccentColor(ctx), ctx).onContainer;
    }

    /** Colours resolved once per pass instead of once per view. */
    private static final class AccentPalette {
        final int fill;
        final int text;
        final int onFill;
        final int container;
        final int onContainer;
        final int defaultPrimary;
        final int defaultSecondary;
        final int defaultTertiary;
        final int defaultAccentText;
        final int defaultContainer;
        final int defaultOnContainer;
        final int defaultOnPrimary;
        /** The home hero card and the Launch button have their own hand-tuned tones; they follow the accent too. */
        final int defaultHeroStart;
        final int defaultHeroStroke;
        final int defaultLaunchStart;
        final int defaultLaunchEnd;
        final int heroStart;
        final int heroStroke;
        final int launchStart;
        final int launchEnd;
        final int idle;
        final float density;

        AccentPalette(PersonalizationManager pm, int fill, Context ctx) {
            this.fill = fill;
            this.defaultPrimary = ContextCompat.getColor(ctx, R.color.primary);
            this.defaultSecondary = ContextCompat.getColor(ctx, R.color.secondary);
            this.defaultTertiary = ContextCompat.getColor(ctx, R.color.tertiary);
            this.defaultAccentText = ContextCompat.getColor(ctx, R.color.accent_text);
            this.defaultContainer = ContextCompat.getColor(ctx, R.color.primary_container);
            this.defaultOnContainer = ContextCompat.getColor(ctx, R.color.on_primary_container);
            this.defaultOnPrimary = ContextCompat.getColor(ctx, R.color.on_primary);
            this.defaultHeroStart = ContextCompat.getColor(ctx, R.color.hero_start);
            this.defaultHeroStroke = ContextCompat.getColor(ctx, R.color.hero_stroke);
            this.defaultLaunchStart = ContextCompat.getColor(ctx, R.color.launch_start);
            this.defaultLaunchEnd = ContextCompat.getColor(ctx, R.color.launch_end);
            this.idle = ContextCompat.getColor(ctx, R.color.on_surface_variant);
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.text = pm.resolveAccentText(fill, ctx);
            this.onFill = pm.getOnAccentColor(fill, ctx);
            if (opaque(fill) == opaque(defaultPrimary)) {
                // The designed palette already is the moss accent: keep its hand-tuned tones.
                this.container = defaultContainer;
                this.onContainer = defaultOnContainer;
            } else {
                boolean dark = pm.isDarkMode(ctx);
                int base = dark ? ContextCompat.getColor(ctx, R.color.surface) : Color.WHITE;
                this.container = ColorUtils.blendARGB(fill, base, dark ? 0.76f : 0.80f);
                this.onContainer = ensureContrast(fill, MIN_TEXT_CONTRAST, container);
            }
            if (opaque(fill) == opaque(defaultPrimary)) {
                this.heroStart = defaultHeroStart;
                this.heroStroke = defaultHeroStroke;
                this.launchStart = defaultLaunchStart;
                this.launchEnd = defaultLaunchEnd;
            } else {
                boolean dark = pm.isDarkMode(ctx);
                int surface = ContextCompat.getColor(ctx, R.color.surface);
                this.heroStart = ColorUtils.blendARGB(surface, opaque(fill), dark ? 0.17f : 0.16f);
                this.heroStroke = ColorUtils.setAlphaComponent(fill, Color.alpha(defaultHeroStroke));
                this.launchStart = shiftLightness(fill, 0.06f);
                this.launchEnd = shiftLightness(fill, -0.09f);
            }
        }

        boolean isDefaultFill(int color) {
            return color == defaultPrimary || color == defaultSecondary || color == defaultTertiary
                    || (sLastFill != 0 && color == sLastFill);
        }

        boolean isDefaultContainer(int color) {
            return color == defaultContainer || (sLastContainer != 0 && color == sLastContainer);
        }

        boolean isDefaultOnContainer(int color) {
            return color == defaultOnContainer || (sLastOnContainer != 0 && color == sLastOnContainer);
        }

        boolean isDefaultOnFill(int color) {
            return color == defaultOnPrimary || (sLastOnFill != 0 && color == sLastOnFill);
        }

        boolean isDefaultAccentText(int color) {
            return color == defaultPrimary || color == defaultAccentText
                    || (sLastText != 0 && color == sLastText);
        }

        /** Maps a palette-default colour found in a drawable to its accent equivalent. */
        int mapFillColor(int color) {
            if (isDefaultFill(color)) return fill;
            if (isDefaultContainer(color)) return container;
            if (color == defaultHeroStart || (sLastHeroStart != 0 && color == sLastHeroStart)) return heroStart;
            if (color == defaultLaunchStart || (sLastLaunchStart != 0 && color == sLastLaunchStart)) return launchStart;
            if (color == defaultLaunchEnd || (sLastLaunchEnd != 0 && color == sLastLaunchEnd)) return launchEnd;
            // Translucent / hard-coded variants of the moss accent (glows, rings): keep the alpha, swap the hue.
            int rgb = color & 0xFFFFFF;
            if (rgb == 0x7DB85A || rgb == 0x98C97A) return (color & 0xFF000000) | (fill & 0xFFFFFF);
            return color;
        }
    }

    private static int shiftLightness(int color, float delta) {
        float[] hsl = new float[3];
        ColorUtils.colorToHSL(opaque(color), hsl);
        hsl[2] = Math.max(0f, Math.min(1f, hsl[2] + delta));
        return ColorUtils.HSLToColor(hsl);
    }

    /** Repaints shape colours inside {@code d} (layers, ripples, insets). Caller passes a mutated drawable. */
    private static void recolorDrawable(Drawable d, AccentPalette c) {
        if (d == null) return;
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                Drawable layer = ld.getDrawable(i);
                // A GradientDrawable can't report its stroke colour, so accent strokes are tagged with
                // an id in their drawable XML and repainted explicitly.
                if (layer instanceof GradientDrawable) {
                    int id = ld.getId(i);
                    if (id == R.id.accent_stroke_hero) {
                        ((GradientDrawable) layer).setStroke(Math.round(1f * c.density), c.heroStroke);
                        continue;
                    }
                    if (id == R.id.accent_stroke_focus) {
                        ((GradientDrawable) layer).setStroke(Math.round(1.5f * c.density), c.fill);
                        continue;
                    }
                }
                recolorDrawable(layer, c);
            }
        } else if (d instanceof InsetDrawable) {
            recolorDrawable(((InsetDrawable) d).getDrawable(), c);
        } else if (d instanceof DrawableContainer) {
            // StateListDrawable & co: repaint every state's shape.
            // DrawableContainerState#getChild(int) only exists from API 29 (minSdk is 28), and a missing
            // method is a NoSuchMethodError that the callers' catch (Exception) would not stop.
            Drawable.ConstantState cs = Build.VERSION.SDK_INT >= 29 ? d.getConstantState() : null;
            if (cs instanceof DrawableContainer.DrawableContainerState) {
                DrawableContainer.DrawableContainerState st = (DrawableContainer.DrawableContainerState) cs;
                for (int i = 0; i < st.getChildCount(); i++) recolorDrawable(st.getChild(i), c);
            } else if (Build.VERSION.SDK_INT < 29) {
                // API 28 can't list a state list's children; at least repaint the state on screen.
                recolorDrawable(((DrawableContainer) d).getCurrent(), c);
            }
        } else if (d instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) d;
            int[] colors = gd.getColors();
            if (colors != null) {
                int[] mapped = colors.clone();
                boolean changed = false;
                for (int i = 0; i < mapped.length; i++) {
                    int m = c.mapFillColor(mapped[i]);
                    if (m != mapped[i]) { mapped[i] = m; changed = true; }
                }
                if (changed) gd.setColors(mapped);
            } else {
                ColorStateList cs = gd.getColor();
                if (cs != null) {
                    int cur = cs.getDefaultColor();
                    int m = c.mapFillColor(cur);
                    if (m != cur) gd.setColor(m);
                }
            }
        }
    }

    /** Re-tints the glyphs a TextView/Button draws beside its text when they carry a palette accent. */
    private static void recolorCompoundTint(TextView tv, AccentPalette c) {
        try {
            ColorStateList tintList = tv.getCompoundDrawableTintList();
            if (tintList == null) return;
            int tint = tintList.getDefaultColor();
            if (tint == c.defaultPrimary || c.isDefaultAccentText(tint)) {
                tv.setCompoundDrawableTintList(ColorStateList.valueOf(c.text));
            } else if (c.isDefaultOnContainer(tint)) {
                tv.setCompoundDrawableTintList(ColorStateList.valueOf(c.onContainer));
            } else if (c.isDefaultOnFill(tint)) {
                tv.setCompoundDrawableTintList(ColorStateList.valueOf(c.onFill));
            }
        } catch (Exception ignored) {}
    }

    /** Caret, selection highlight and drag handles follow the accent instead of the theme's colorPrimary. */
    private static void recolorEditText(android.widget.EditText et, AccentPalette c) {
        try {
            et.setHighlightColor(ColorUtils.setAlphaComponent(c.fill, 0x55));
            if (Build.VERSION.SDK_INT >= 29) {
                Drawable cursor = et.getTextCursorDrawable();
                if (cursor != null) {
                    cursor = cursor.mutate();
                    cursor.setTint(c.fill);
                    et.setTextCursorDrawable(cursor);
                }
                Drawable left = et.getTextSelectHandleLeft();
                if (left != null) {
                    left = left.mutate();
                    left.setTint(c.fill);
                    et.setTextSelectHandleLeft(left);
                }
                Drawable right = et.getTextSelectHandleRight();
                if (right != null) {
                    right = right.mutate();
                    right.setTint(c.fill);
                    et.setTextSelectHandleRight(right);
                }
                Drawable mid = et.getTextSelectHandle();
                if (mid != null) {
                    mid = mid.mutate();
                    mid.setTint(c.fill);
                    et.setTextSelectHandle(mid);
                }
            }
        } catch (Exception ignored) {}
    }

    private void applyAccentRecursive(View view, AccentPalette c) {
        int accentColor = c.fill;

        try {
            Drawable bg = view.getBackground();
            if (bg != null) {
                recolorDrawable(bg.mutate(), c);
            }
        } catch (Exception ignored) {}

        if (view instanceof com.google.android.material.switchmaterial.SwitchMaterial) {
            com.google.android.material.switchmaterial.SwitchMaterial sw =
                    (com.google.android.material.switchmaterial.SwitchMaterial) view;
            try {
                int[][] states = {{android.R.attr.state_checked}, {}};
                sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
                sw.setTrackTintList(new ColorStateList(states, new int[]{
                        ColorUtils.blendARGB(accentColor, Color.BLACK, 0.35f), 0xFF6A7F95}));
            } catch (Exception ignored) {}
        }

        if (view instanceof Switch && !(view instanceof com.google.android.material.switchmaterial.SwitchMaterial)) {
            Switch sw = (Switch) view;
            try {
                int[][] states = {{android.R.attr.state_checked}, {}};
                sw.setThumbTintList(new ColorStateList(states, new int[]{accentColor, 0xFFAAAAAA}));
                int trackChecked = Color.argb(100, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor));
                sw.setTrackTintList(new ColorStateList(states, new int[]{trackChecked, 0xFF555555}));
            } catch (Exception ignored) {}
        }

        if (view instanceof androidx.appcompat.widget.SwitchCompat && !(view instanceof com.google.android.material.switchmaterial.SwitchMaterial)) {
            androidx.appcompat.widget.SwitchCompat sw = (androidx.appcompat.widget.SwitchCompat) view;
            try {
                int[][] states = {{android.R.attr.state_checked}, {}};
                sw.setThumbTintList(new ColorStateList(states, new int[]{accentColor, 0xFFAAAAAA}));
                int trackChecked = Color.argb(100, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor));
                sw.setTrackTintList(new ColorStateList(states, new int[]{trackChecked, 0xFF555555}));
            } catch (Exception ignored) {}
        }

        if (view instanceof SeekBar) {
            SeekBar sb = (SeekBar) view;
            try {
                sb.setProgressTintList(ColorStateList.valueOf(accentColor));
                sb.setThumbTintList(ColorStateList.valueOf(accentColor));
            } catch (Exception ignored) {}
        }

        if (view instanceof ProgressBar) {
            ProgressBar pb = (ProgressBar) view;
            try {
                pb.setProgressTintList(ColorStateList.valueOf(accentColor));
                pb.setProgressBackgroundTintList(ColorStateList.valueOf(Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))));
                ColorStateList indeterminate = pb.getIndeterminateTintList();
                boolean onAccent = indeterminate != null && c.isDefaultOnFill(indeterminate.getDefaultColor());
                pb.setIndeterminateTintList(ColorStateList.valueOf(onAccent ? c.onFill : accentColor));
            } catch (Exception ignored) {}
        }

        if (view instanceof Button) {
            Button btn = (Button) view;
            boolean filled = false;
            try {
                ColorStateList tintList = btn.getBackgroundTintList();
                if (tintList != null && c.isDefaultFill(tintList.getDefaultColor())) {
                    // Keep a distinct disabled colour if the original tint defined one.
                    int[] disabledState = {-android.R.attr.state_enabled};
                    int disabled = tintList.getColorForState(disabledState, tintList.getDefaultColor());
                    btn.setBackgroundTintList(disabled == tintList.getDefaultColor()
                            ? ColorStateList.valueOf(accentColor)
                            : new ColorStateList(new int[][]{disabledState, {}}, new int[]{disabled, accentColor}));
                    btn.setTextColor(c.onFill);
                    filled = true;
                }
            } catch (Exception ignored) {}

            Drawable bg = btn.getBackground();
            if (bg instanceof GradientDrawable) {
                GradientDrawable gd = (GradientDrawable) bg;
                try {
                    if (gd.getColor() != null && c.isDefaultFill(gd.getColor().getDefaultColor())) {
                        gd.setColor(accentColor);
                        btn.setTextColor(c.onFill);
                        filled = true;
                    }
                } catch (Exception ignored) {}
            }

            if (btn instanceof com.google.android.material.button.MaterialButton) {
                com.google.android.material.button.MaterialButton mb = (com.google.android.material.button.MaterialButton) btn;
                ColorStateList it = mb.getIconTint();
                if (it != null && c.isDefaultOnFill(it.getDefaultColor())) mb.setIconTint(ColorStateList.valueOf(c.onFill));
            }

            // Ink-on-accent text whose fill is a drawable (the Launch gradient): follow the new fill.
            if (!filled && c.isDefaultOnFill(btn.getCurrentTextColor())) {
                btn.setTextColor(c.onFill);
                filled = true;
            }

            // Text-only button: the accent is the text, so it must read on the surface behind it.
            if (!filled && c.isDefaultAccentText(btn.getCurrentTextColor())) {
                btn.setTextColor(c.text);
            }
            recolorCompoundTint(btn, c);
        }

        if (view instanceof TextView && !(view instanceof Button)) {
            TextView tv = (TextView) view;

            int cur = tv.getCurrentTextColor();
            if (c.isDefaultAccentText(cur)) {
                tv.setTextColor(c.text);
            } else if (c.isDefaultOnContainer(cur)) {
                tv.setTextColor(c.onContainer);
            } else if (c.isDefaultOnFill(cur)) {
                tv.setTextColor(c.onFill);
            }

            recolorCompoundTint(tv, c);
        }

        // Widgets that take their accent from the theme (colorPrimary) rather than from a colour we
        // can match: cursor and selection, outlined text fields, radio buttons and check boxes.
        if (view instanceof android.widget.EditText) {
            recolorEditText((android.widget.EditText) view, c);
        }
        if (view instanceof com.google.android.material.textfield.TextInputLayout) {
            try {
                com.google.android.material.textfield.TextInputLayout til =
                        (com.google.android.material.textfield.TextInputLayout) view;
                til.setBoxStrokeColor(accentColor);
                til.setHintTextColor(ColorStateList.valueOf(c.text));
                til.setCursorColor(ColorStateList.valueOf(accentColor));
            } catch (Exception ignored) {}
        }
        if (view instanceof android.widget.RadioButton || view instanceof android.widget.CheckBox) {
            try {
                int[][] states = {{android.R.attr.state_checked}, {}};
                ((android.widget.CompoundButton) view).setButtonTintList(
                        new ColorStateList(states, new int[]{accentColor, c.idle}));
            } catch (Exception ignored) {}
        }

        if (view instanceof ImageView && !(view instanceof Button)) {
            ImageView iv = (ImageView) view;
            if (iv.getImageTintList() != null) {
                int tint = iv.getImageTintList().getDefaultColor();
                if (c.isDefaultAccentText(tint)) {
                    iv.setImageTintList(ColorStateList.valueOf(c.text));
                } else if (c.isDefaultOnContainer(tint)) {
                    iv.setImageTintList(ColorStateList.valueOf(c.onContainer));
                } else if (c.isDefaultOnFill(tint)) {
                    iv.setImageTintList(ColorStateList.valueOf(c.onFill));
                }
            }
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyAccentRecursive(group.getChildAt(i), c);
            }
        }
    }

    public void applyAccentToView(View view, Context context) {
        int accent = getAccentColor(context);
        if (accent == 0) return;
        applyAccentColorRecursive(view, accent, context);
    }

    private boolean isDarkMode(Activity activity) {
        return isDarkMode((Context) activity);
    }

    public boolean isDarkMode(Context ctx) {
        int nightModeFlags = ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return nightModeFlags == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    public int getEffectiveSurfaceColor() {
        Context ui = uiContext();
        if (hasBackgroundImage()) {
            return getGlassColor(isDarkMode(ui));
        }
        return ContextCompat.getColor(ui, R.color.surface);
    }

    public void applyGlassToView(View view) {
        if (!hasBackgroundImage()) return;
        Context ui = uiContext();
        boolean isDark = isDarkMode(ui);
        int glassColor = getGlassColor(isDark);
        int surfColor = ContextCompat.getColor(ui, R.color.surface);
        int bgColor = ContextCompat.getColor(ui, R.color.background);
        int surfVariantColor = ContextCompat.getColor(ui, R.color.surface_variant);

        Drawable bg = view.getBackground();
        if (bg instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) bg;
            try {
                if (gd.getColor() != null) {
                    int gdColor = gd.getColor().getDefaultColor();
                    if (gdColor == surfColor || gdColor == bgColor || gdColor == surfVariantColor
                            || isNearBlack(gdColor) || isNearWhite(gdColor)) {
                        gd.setColor(glassColor);
                    }
                }
            } catch (Exception ignored) {}
        } else if (bg instanceof StateListDrawable) {
            StateListDrawable sld = (StateListDrawable) bg;
            for (int si = 0; si < sld.getStateCount(); si++) {
                Drawable stateDrawable = sld.getStateDrawable(si);
                if (stateDrawable instanceof GradientDrawable) {
                    GradientDrawable sgd = (GradientDrawable) stateDrawable;
                    try {
                        if (sgd.getColor() != null) {
                            int sgdColor = sgd.getColor().getDefaultColor();
                            if (sgdColor == surfColor || sgdColor == bgColor || sgdColor == surfVariantColor
                                    || isNearBlack(sgdColor) || isNearWhite(sgdColor)) {
                                sgd.setColor(glassColor);
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
            sld.invalidateSelf();
        } else if (view instanceof CardView) {
            CardView cv = (CardView) view;
            int cardColor = cv.getCardBackgroundColor().getDefaultColor();
            if (cardColor == surfColor || cardColor == bgColor || cardColor == surfVariantColor
                    || isNearBlack(cardColor) || isNearWhite(cardColor)) {
                cv.setCardBackgroundColor(glassColor);
            }
        }
    }

    private float dpToPx(Context context, float dp) {
        return dp * context.getResources().getDisplayMetrics().density;
    }

    public static final int[] PRESET_COLORS = {
            0xFF7BDB68, 0xFF5AC8FF, 0xFFFF8FBA, 0xFFFFC857
    };

    public static final int[] MORE_COLORS = {
            0xFFFF9800, 0xFFF57C00, 0xFFE65100,
            0xFFFF5722, 0xFFBF360C, 0xFFD32F2F,
            0xFFC62828, 0xFFAD1457, 0xFF880E4F,
            0xFFE91E63, 0xFFF06292, 0xFF80CBC4,
            0xFF00897B, 0xFF00695C, 0xFF004D40,
            0xFF5C6BC0, 0xFF3F51B5, 0xFF283593,
            0xFF1A237E, 0xFF1565C0, 0xFF0D47A1,
            0xFF0277BD, 0xFF00838F, 0xFF006064,
            0xFF00796B, 0xFF00695C, 0xFF004D40,
            0xFF2E7D32, 0xFF1B5E20, 0xFF33691E,
            0xFF827717, 0xFF9E9E9E, 0xFF757575,
            0xFF616161, 0xFF455A64, 0xFF37474F,
            0xFF4AE0A0, 0xFFCDDC39, 0xFF8BC34A
    };
}

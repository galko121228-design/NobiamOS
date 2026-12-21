package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.nativemod.NativeInitWorker;
import org.levimc.launcher.core.mods.inbuilt.nativemod.TabListMod;
import org.levimc.launcher.preloader.PreloaderInput;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tab list panel: a centred grid of player cards (head and nickname) in black glass.
 *
 * The panel is not a standalone HUD widget any more. {@link TabListButton} owns it and calls
 * {@link #setOpen(boolean)}: the panel is on screen only while the button is held and disappears
 * when it is released. The window is never touchable, so it cannot swallow touches while the
 * player is aiming.
 *
 * Names and skin heads come from {@link TabListMod}, which mirrors the packet handler's add/remove
 * entries; the panel never touches game memory. A player's PNG skin is decoded off the UI thread
 * and cropped to the 8x8 head face; while it loads, or when a skin is missing/unsupported, the
 * panel falls back to a procedural face. The panel shows no ping at all, and the local player's own
 * entry is left out of both the cards and the player count.
 */
public final class TabListOverlay {
    private static final String TAG = "LeviTabList";
    private static final long REFRESH_INTERVAL_MS = 250L;
    /** Keeps the last list for a moment while the game rebuilds its HUD, then shows waiting. */
    private static final long STALE_GRACE_MS = 3000L;
    /** The first attempt starts at once; later ones back off while the game is still loading. */
    private static final long[] NATIVE_RETRY_DELAYS_MS = {400L, 800L, 1500L, 2500L, 4000L, 4000L, 4000L, 4000L};
    private static final int NATIVE_INIT_MAX_ATTEMPTS = NATIVE_RETRY_DELAYS_MS.length + 1;
    private static final long FADE_IN_MS = 110L;
    private static final long FADE_OUT_MS = 80L;

    /** Panel geometry in density-independent units at scale 1. */
    private static final float PAD_DP = 8f;
    private static final float GAP_DP = 6f;
    private static final float CARD_W_DP = 104f;
    private static final float CARD_H_DP = 56f;
    private static final float HEADER_H_DP = 28f;
    private static final float FOOTER_H_DP = 14f;
    private static final float PANEL_RADIUS_DP = 16f;
    private static final float CARD_RADIUS_DP = 10f;
    private static final float FACE_SIZE_DP = 28f;
    private static final int MAX_ROWS = 5;
    /** At most this many player cards are drawn; the rest are summarised in the footer. */
    private static final int MAX_CARDS = 20;
    private static final float MAX_FIT = 1.25f;
    private static final float SCREEN_FILL_W = 0.94f;
    private static final float SCREEN_FILL_H = 0.82f;
    private static final int FACE_CACHE_LIMIT = 160;

    private final Activity activity;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final byte[] nameBuffer = new byte[TabListMod.BUFFER_SIZE];
    private final String[] decodedNames = new String[TabListMod.MAX_PLAYERS];
    private final int[] decodedNativeIndices = new int[TabListMod.MAX_PLAYERS];
    private final Map<String, FaceEntry> faceCache = new HashMap<>();
    private final Map<String, Integer> pendingFaces = new HashMap<>();
    private final float density;

    private TabListView view;
    private WindowManager.LayoutParams wmParams;
    private FrameLayout fallbackRoot;
    private boolean prepared;
    private boolean open;
    private boolean nativeReady;
    private boolean nativeInitQueued;
    private int nativeInitAttempts;
    private boolean nativeUnsupported;
    private boolean nativeUnavailableLogged;
    private boolean clearedForOutOfWorld;
    private long lastGoodDataMs;
    private String localNick;
    private ExecutorService faceExecutor;
    private int faceGeneration;

    private static final class FaceEntry {
        final int stamp;
        final Bitmap bitmap;

        FaceEntry(int stamp, Bitmap bitmap) {
            this.stamp = stamp;
            this.bitmap = bitmap;
        }
    }

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (!open || view == null) return;
            refreshOnce();
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    public TabListOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Called when the Tab button appears. Installs the packet hook early so the players the
     * server sends while joining are already captured by the time the button is first held.
     */
    void prepare() {
        if (prepared) return;
        prepared = true;
        ensureNative();
    }

    /** Opens (button pressed) or closes (button released) the panel. */
    void setOpen(boolean next) {
        if (open == next) return;
        if (next && (!prepared || activity.isFinishing() || activity.isDestroyed())) return;
        open = next;
        handler.removeCallbacks(refreshRunnable);
        if (next) {
            ensureView();
            if (view == null) {
                open = false;
                return;
            }
            localNick = LocalPlayerName.resolve(activity);
            syncNative();
            if (nativeUnsupported) view.setNativeUnavailable(true);
            refreshOnce();
            showView();
            handler.postDelayed(refreshRunnable, REFRESH_INTERVAL_MS);
        } else {
            syncNative();
            hideView();
        }
    }

    /** Called when the Tab button goes away (module turned off or the activity is closing). */
    void release() {
        open = false;
        prepared = false;
        ++faceGeneration;
        handler.removeCallbacksAndMessages(null);
        if (faceExecutor != null) {
            faceExecutor.shutdownNow();
            faceExecutor = null;
        }
        faceCache.clear();
        pendingFaces.clear();
        syncNative();
        TabListView v = view;
        view = null;
        if (v != null) {
            v.animate().cancel();
            try {
                if (wmParams != null && windowManager != null) {
                    windowManager.removeView(v);
                } else if (fallbackRoot != null) {
                    fallbackRoot.removeView(v);
                }
            } catch (Exception ignored) {
            }
            v.clearCaches();
        }
        wmParams = null;
        fallbackRoot = null;
    }

    // ------------------------------------------------------------------ data

    private void refreshOnce() {
        TabListView v = view;
        if (v == null) return;
        if (nativeReady && isOutOfWorld()) {
            if (!clearedForOutOfWorld) {
                clearedForOutOfWorld = true;
                // Never show players from a world that was already left.
                TabListMod.nativeClear();
            }
            lastGoodDataMs = 0L;
            v.setData(null, 0);
        } else if (nativeReady) {
            clearedForOutOfWorld = false;
            int count = TabListMod.nativeFillPlayers(nameBuffer);
            long now = SystemClock.uptimeMillis();
            if (count >= 0) {
                lastGoodDataMs = now;
                int total = decodeNames(count);
                v.setData(decodedNames, total);
                ensureFaces(total);
            } else if (now - lastGoodDataMs > STALE_GRACE_MS) {
                v.setData(null, 0);
            }
        } else {
            v.setData(null, 0);
            ensureNative();
        }
    }

    /**
     * Splits fixed NUL-padded UTF-8 slots into strings, skipping empty slots and the local
     * player's own entry; returns the number of names kept.
     */
    private int decodeNames(int count) {
        int total = 0;
        final int limit = Math.max(0, Math.min(count, TabListMod.MAX_PLAYERS));
        for (int i = 0; i < limit; ++i) {
            int base = i * TabListMod.NAME_BYTES;
            int length = 0;
            while (length < TabListMod.NAME_BYTES && nameBuffer[base + length] != 0) {
                ++length;
            }
            if (length == 0) continue;
            String name = new String(nameBuffer, base, length, StandardCharsets.UTF_8);
            if (!name.isEmpty() && !LocalPlayerName.sameName(name, localNick)) {
                decodedNativeIndices[total] = i;
                decodedNames[total++] = name;
            }
        }
        return total;
    }

    /**
     * Makes sure every visible card either has a decoded skin face for its current skin stamp,
     * a remembered decode failure for that stamp, or a pending decode task.
     */
    private void ensureFaces(int total) {
        final TabListView v = view;
        if (v == null) return;
        final int visible = Math.min(Math.max(0, total), MAX_CARDS);
        boolean changed = false;
        for (int i = 0; i < visible; ++i) {
            final String name = decodedNames[i];
            if (name == null) continue;
            final int index = decodedNativeIndices[i];
            final int stamp = TabListMod.nativeSkinStamp(index);
            final FaceEntry entry = faceCache.get(name);
            if (stamp == 0) {
                if (entry != null) {
                    faceCache.remove(name);
                    changed = true;
                }
                if (pendingFaces.remove(name) != null) {
                    changed = true;
                }
                continue;
            }
            if (entry != null && entry.stamp == stamp) {
                continue;
            }
            if (entry != null) {
                faceCache.remove(name);
                changed = true;
            }
            final Integer pending = pendingFaces.get(name);
            if (pending != null && pending == stamp) {
                continue;
            }
            pendingFaces.put(name, stamp);
            requestFace(name, index, stamp);
        }
        if (changed) v.invalidate();
    }

    private void requestFace(String name, int nativeIndex, int stamp) {
        if (faceExecutor == null || faceExecutor.isShutdown()) {
            faceExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "tablist-face");
                thread.setDaemon(true);
                return thread;
            });
        }
        final int generation = faceGeneration;
        faceExecutor.execute(() -> decodeFace(name, nativeIndex, stamp, generation));
    }

    /** Runs on the face worker thread; only reads the cached native skin bytes. */
    private void decodeFace(String name, int nativeIndex, int stamp, int generation) {
        Bitmap face = null;
        boolean definitive = false;
        try {
            byte[] buffer = new byte[TabListMod.MAX_SKIN_BYTES];
            int length = TabListMod.nativeFillSkin(nativeIndex, buffer);
            if (length > 0 && length <= buffer.length) {
                if (TabListMod.nativeSkinStamp(nativeIndex) == stamp) {
                    face = decodeFaceBitmap(buffer, length);
                    definitive = true;
                }
            } else if (TabListMod.nativeSkinStamp(nativeIndex) == stamp) {
                definitive = true;
            }
        } catch (Throwable ignored) {
            face = null;
            definitive = false;
        }
        final Bitmap decodedFace = face;
        final boolean isDefinitive = definitive;
        handler.post(() -> {
            if (generation != faceGeneration) return;
            final Integer pending = pendingFaces.get(name);
            if (pending == null || pending != stamp) return;
            pendingFaces.remove(name);
            if (isDefinitive) {
                if (decodedFace != null && faceCache.size() >= FACE_CACHE_LIMIT) {
                    faceCache.clear();
                }
                faceCache.put(name, new FaceEntry(stamp, decodedFace));
            }
            final TabListView v = view;
            if (v != null) v.invalidate();
        });
    }

    private static Bitmap decodeFaceBitmap(byte[] bytes, int length) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, length, bounds);
            final int width = bounds.outWidth;
            final int height = bounds.outHeight;
            if (width < SkinFace.MIN_DIMENSION || height < SkinFace.MIN_DIMENSION
                    || width > SkinFace.MAX_DIMENSION || height > SkinFace.MAX_DIMENSION) {
                return null;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inScaled = false;
            options.inDither = false;
            Bitmap source = BitmapFactory.decodeByteArray(bytes, 0, length, options);
            if (source == null) return null;
            try {
                if (source.getWidth() != width || source.getHeight() != height) return null;
                int[] pixels = new int[width * height];
                source.getPixels(pixels, 0, width, 0, 0, width, height);
                int[] face = SkinFace.extract(pixels, width, height);
                if (face == null) return null;
                return Bitmap.createBitmap(face, SkinFace.SIZE, SkinFace.SIZE,
                        Bitmap.Config.ARGB_8888);
            } finally {
                source.recycle();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ native

    private void ensureNative() {
        if (nativeReady || nativeUnsupported || nativeInitQueued || !prepared) return;
        if (!TabListMod.isSupportedVersion()) {
            markUnavailable("tab list is only verified for Minecraft 1.21.80");
            return;
        }
        // The hook stays installed for the whole process, so turning the module off and on
        // again only flips the native flag: no waiting, no scanning.
        if (TabListMod.isInitialized()) {
            onNativeReady();
            return;
        }
        if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
            markUnavailable("the tab list hook did not install after "
                    + NATIVE_INIT_MAX_ATTEMPTS + " attempts");
            return;
        }

        nativeInitQueued = true;
        final long delay = nativeInitAttempts == 0
                ? 0L : NATIVE_RETRY_DELAYS_MS[nativeInitAttempts - 1];
        nativeInitAttempts++;
        // Installing scans the game library, so it runs on a worker thread, never on the UI thread.
        final Runnable attempt = () -> NativeInitWorker.run(() -> {
            final boolean installed = TabListMod.init() || TabListMod.isInitialized();
            handler.post(() -> {
                nativeInitQueued = false;
                if (!prepared) return;
                if (installed) {
                    onNativeReady();
                } else if (nativeInitAttempts >= NATIVE_INIT_MAX_ATTEMPTS) {
                    markUnavailable("the tab list hook did not install");
                } else {
                    // Keep trying in the background even while the panel is closed.
                    ensureNative();
                }
            });
        });
        if (delay == 0L) {
            attempt.run();
        } else {
            handler.postDelayed(attempt, delay);
        }
    }

    private void onNativeReady() {
        nativeReady = true;
        nativeUnsupported = false;
        syncNative();
        TabListView v = view;
        if (v != null) v.setNativeUnavailable(false);
    }

    private void markUnavailable(String reason) {
        nativeUnsupported = true;
        if (!nativeUnavailableLogged) {
            nativeUnavailableLogged = true;
            Log.w(TAG, reason);
        }
        TabListView v = view;
        if (v != null) v.setNativeUnavailable(true);
    }

    /** The player snapshot is only handed out while the panel is open. */
    private void syncNative() {
        if (!nativeReady) return;
        TabListMod.nativeSetEnabled(prepared && open);
    }

    /**
     * True when the game's own HUD screen is known to be gone (main menu, world left). When the
     * build has no menu profile the state cannot be observed, and the stale grace period alone
     * clears the panel.
     */
    private static boolean isOutOfWorld() {
        return !PreloaderInput.shouldForceGlobalModMenu() && !PreloaderInput.isHudScreenOpen();
    }

    // ------------------------------------------------------------------ window

    private void ensureView() {
        if (view != null) return;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        TabListView v = new TabListView(activity);
        v.setVisibility(View.GONE);
        try {
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.CENTER;
            params.y = -Math.round(10f * density);
            params.token = activity.getWindow().getDecorView().getWindowToken();
            windowManager.addView(v, params);
            wmParams = params;
            view = v;
        } catch (Exception windowError) {
            View root = activity.findViewById(android.R.id.content);
            if (!(root instanceof FrameLayout)) return;
            try {
                ((FrameLayout) root).addView(v, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER));
                fallbackRoot = (FrameLayout) root;
                wmParams = null;
                view = v;
            } catch (Exception ignored) {
            }
        }
    }

    private void showView() {
        TabListView v = view;
        if (v == null) return;
        v.animate().cancel();
        if (v.getVisibility() != View.VISIBLE) {
            v.setAlpha(0f);
            v.setVisibility(View.VISIBLE);
        }
        v.animate().alpha(1f).setDuration(FADE_IN_MS).start();
    }

    private void hideView() {
        final TabListView v = view;
        if (v == null) return;
        v.animate().cancel();
        v.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction(() -> {
            if (!open && view == v) v.setVisibility(View.GONE);
        }).start();
    }

    // ------------------------------------------------------------------ drawing

    private final class TabListView extends View {
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pixelPaint = new Paint();
        private final RectF rect = new RectF();
        private final RectF inner = new RectF();
        private final Path clipPath = new Path();
        private final Rect faceSource = new Rect(0, 0, SkinFace.SIZE, SkinFace.SIZE);
        private final Typeface boldTypeface = Typeface.create("sans-serif", Typeface.BOLD);
        private final Typeface mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final Map<String, Bitmap> fallbackFaceCache = new HashMap<>();
        private final String[] cardName = new String[MAX_CARDS];
        private final String waitingText;
        private final String emptyText;
        private final String unavailableText;
        private final float d = density;

        private boolean nativeUnavailable;
        private boolean hasData;
        private int shownCards;
        private int totalCount;
        private int cols = 3;
        private int rows = 1;
        private int extraCount;
        private float panelWidthDp;
        private float panelHeightDp;
        private float drawScale = d;
        private String countText = "–";
        private String labelText = "";
        private String extraText = "";
        private String messageText = "";

        TabListView(Activity context) {
            super(context);
            paint.setSubpixelText(true);
            pixelPaint.setFilterBitmap(false);
            pixelPaint.setAntiAlias(false);
            setWillNotDraw(false);
            setClickable(false);
            waitingText = context.getString(R.string.tab_list_waiting);
            emptyText = context.getString(R.string.tab_list_empty);
            unavailableText = context.getString(R.string.tab_list_unsupported);
            setContentDescription(context.getString(R.string.inbuilt_mod_tab_list));
            updateTexts();
            computeLayout();
        }

        void clearCaches() {
            fallbackFaceCache.clear();
        }

        void setNativeUnavailable(boolean unavailable) {
            if (nativeUnavailable == unavailable) return;
            nativeUnavailable = unavailable;
            if (unavailable) {
                hasData = false;
                shownCards = 0;
                totalCount = 0;
                extraCount = 0;
            }
            updateTexts();
            computeLayout();
            requestLayout();
            invalidate();
        }

        /** players == null means no fresh list (cleared / waiting); otherwise the first `total` slots are valid. */
        void setData(String[] players, int total) {
            final boolean nextHas = players != null && !nativeUnavailable;
            final int nextTotal = nextHas ? Math.max(0, total) : 0;
            final int nextShown = Math.min(nextTotal, MAX_CARDS);
            boolean changed = nextHas != hasData || nextTotal != totalCount
                    || nextShown != shownCards;
            for (int i = 0; i < MAX_CARDS; ++i) {
                String name = i < nextShown ? players[i] : null;
                if (!Objects.equals(cardName[i], name)) {
                    cardName[i] = name;
                    changed = true;
                }
            }
            if (!changed) return;

            hasData = nextHas;
            totalCount = nextTotal;
            shownCards = nextShown;
            extraCount = Math.max(0, nextTotal - nextShown);
            updateTexts();
            computeLayout();
            requestLayout();
            invalidate();
        }

        private void updateTexts() {
            countText = hasData ? String.valueOf(totalCount) : "–";
            labelText = activity.getResources().getQuantityString(
                    R.plurals.tab_list_players_label, hasData ? totalCount : 0);
            extraText = extraCount > 0 ? activity.getString(R.string.tab_list_more, extraCount) : "";
            if (nativeUnavailable) {
                messageText = unavailableText;
            } else if (!hasData) {
                messageText = waitingText;
            } else if (totalCount == 0) {
                messageText = emptyText;
            } else {
                messageText = "";
            }
        }

        private void computeLayout() {
            int n = shownCards;
            if (n <= 20) {
                cols = Math.max(3, Math.min(5, n));
            } else if (n <= 30) {
                cols = 6;
            } else {
                cols = 8;
            }
            rows = Math.max(1, Math.min(MAX_ROWS, (n + cols - 1) / cols));
            panelWidthDp = PAD_DP * 2f + cols * CARD_W_DP + (cols - 1) * GAP_DP;
            panelHeightDp = PAD_DP * 2f + HEADER_H_DP + GAP_DP + rows * CARD_H_DP + (rows - 1) * GAP_DP
                    + (extraCount > 0 ? FOOTER_H_DP : 0f);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            float fitW = metrics.widthPixels * SCREEN_FILL_W / (panelWidthDp * d);
            float fitH = metrics.heightPixels * SCREEN_FILL_H / (panelHeightDp * d);
            float fit = Math.max(0.1f, Math.min(MAX_FIT, Math.min(fitW, fitH)));
            drawScale = fit * d;
            setMeasuredDimension(Math.round(panelWidthDp * drawScale), Math.round(panelHeightDp * drawScale));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getWidth() <= 0 || getHeight() <= 0) return;
            canvas.save();
            canvas.scale(drawScale, drawScale);

            // Black glass panel.
            rect.set(0.5f, 0.5f, panelWidthDp - 0.5f, panelHeightDp - 0.5f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xE6080A0E);
            canvas.drawRoundRect(rect, PANEL_RADIUS_DP, PANEL_RADIUS_DP, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(0x38FFFFFF);
            canvas.drawRoundRect(rect, PANEL_RADIUS_DP, PANEL_RADIUS_DP, paint);
            paint.setStyle(Paint.Style.FILL);

            drawHeader(canvas);

            final float gridTop = PAD_DP + HEADER_H_DP + GAP_DP;
            if (shownCards <= 0) {
                rect.set(PAD_DP, gridTop, panelWidthDp - PAD_DP, gridTop + CARD_H_DP);
                paint.setColor(0xCC0A0C10);
                canvas.drawRoundRect(rect, CARD_RADIUS_DP, CARD_RADIUS_DP, paint);
                paint.setTypeface(mediumTypeface);
                paint.setTextSize(11f);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(0xFF8B93A7);
                String text = TextUtils.ellipsize(messageText, paint,
                        panelWidthDp - PAD_DP * 4f, TextUtils.TruncateAt.END).toString();
                canvas.drawText(text, panelWidthDp / 2f, rect.centerY() + 4f, paint);
            } else {
                final int visibleCards = Math.min(shownCards, cols * rows);
                for (int i = 0; i < visibleCards; ++i) {
                    float x = PAD_DP + (i % cols) * (CARD_W_DP + GAP_DP);
                    float y = gridTop + (i / cols) * (CARD_H_DP + GAP_DP);
                    drawCard(canvas, i, x, y);
                }
                if (extraCount > 0) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTypeface(mediumTypeface);
                    paint.setTextAlign(Paint.Align.RIGHT);
                    paint.setTextSize(9.5f);
                    paint.setColor(0xFF8B93A7);
                    canvas.drawText(extraText, panelWidthDp - PAD_DP - 2f,
                            panelHeightDp - PAD_DP - 1f, paint);
                }
            }
            canvas.restore();
        }

        private void drawHeader(Canvas canvas) {
            final float top = PAD_DP;
            final float centerY = top + HEADER_H_DP / 2f;

            // Left pill: person icon, player count and the pluralised label.
            paint.setTypeface(boldTypeface);
            paint.setTextSize(14f);
            float countWidth = paint.measureText(countText);
            paint.setTypeface(mediumTypeface);
            paint.setTextSize(11f);
            float labelWidth = paint.measureText(labelText);
            float leftWidth = 10f + 14f + 6f + countWidth + 4f + labelWidth + 12f;
            rect.set(PAD_DP, top, PAD_DP + leftWidth, top + HEADER_H_DP);
            paint.setColor(0x8C000000);
            canvas.drawRoundRect(rect, 9f, 9f, paint);

            float iconX = PAD_DP + 10f;
            paint.setColor(0xFFF2F4FA);
            canvas.drawCircle(iconX + 7f, centerY - 3.6f, 3.3f, paint);
            inner.set(iconX + 1f, centerY + 0.8f, iconX + 13f, centerY + 7.6f);
            canvas.drawRoundRect(inner, 4f, 4f, paint);

            float textX = iconX + 14f + 6f;
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTypeface(boldTypeface);
            paint.setTextSize(14f);
            paint.setColor(0xFFFFFFFF);
            canvas.drawText(countText, textX, centerY + 5f, paint);
            paint.setTypeface(mediumTypeface);
            paint.setTextSize(11f);
            paint.setColor(0xFFB4BDD0);
            canvas.drawText(labelText, textX + countWidth + 4f, centerY + 4.3f, paint);
        }

        private void drawCard(Canvas canvas, int index, float x, float y) {
            final String name = cardName[index];
            if (name == null) return;

            rect.set(x, y, x + CARD_W_DP, y + CARD_H_DP);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xCC0A0C10);
            canvas.drawRoundRect(rect, CARD_RADIUS_DP, CARD_RADIUS_DP, paint);

            // Pixel head, clipped to rounded corners and drawn without smoothing.
            float faceLeft = x + (CARD_W_DP - FACE_SIZE_DP) / 2f;
            inner.set(faceLeft, y + 6f, faceLeft + FACE_SIZE_DP, y + 6f + FACE_SIZE_DP);
            clipPath.reset();
            clipPath.addRoundRect(inner, 5f, 5f, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawBitmap(faceFor(name), faceSource, inner, pixelPaint);
            canvas.restore();

            paint.setTypeface(boldTypeface);
            paint.setTextSize(11f);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setColor(0xFFFFFFFF);
            paint.setShadowLayer(1.2f, 0f, 0.6f, 0xAA000000);
            String shown = TextUtils.ellipsize(name, paint, CARD_W_DP - 10f, TextUtils.TruncateAt.END).toString();
            canvas.drawText(shown, x + CARD_W_DP / 2f, y + 47f, paint);
            paint.clearShadowLayer();
        }

        private Bitmap faceFor(String name) {
            FaceEntry entry = TabListOverlay.this.faceCache.get(name);
            if (entry != null && entry.bitmap != null && !entry.bitmap.isRecycled()) {
                return entry.bitmap;
            }
            return fallbackFaceFor(name);
        }

        private Bitmap fallbackFaceFor(String name) {
            Bitmap face = fallbackFaceCache.get(name);
            if (face != null) return face;
            if (fallbackFaceCache.size() >= FACE_CACHE_LIMIT) fallbackFaceCache.clear();
            face = Bitmap.createBitmap(PlayerFace.pixels(name), PlayerFace.SIZE, PlayerFace.SIZE,
                    Bitmap.Config.ARGB_8888);
            fallbackFaceCache.put(name, face);
            return face;
        }
    }
}

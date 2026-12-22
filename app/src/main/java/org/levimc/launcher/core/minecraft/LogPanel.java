package org.levimc.launcher.core.minecraft;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayDeque;

/** Кнопка LOG поверх игры: показывает logcat этого приложения без компьютера и root. */
public final class LogPanel {
    private static final ArrayDeque<String> all = new ArrayDeque<>();
    private static final ArrayDeque<String> totem = new ArrayDeque<>();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static boolean readerStarted, onlyTotem = true;
    private static volatile boolean dirty;
    private static Runnable pending;

    private static WindowManager wm;
    private static TextView bubble, output;
    private static LinearLayout panel;
    private static ScrollView scroll;

    private static final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (panel == null) return;
            if (dirty) render();
            ui.postDelayed(this, 1000);
        }
    };

    public static void show(Activity activity) {
        if (bubble != null || activity.isFinishing() || activity.isDestroyed()) return;
        startReader();
        wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
        bubble = button(activity, "LOG", null);
        WindowManager.LayoutParams p = params(activity,
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.y = 200;
        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downX = e.getRawX(); downY = e.getRawY();
                    startX = p.x; startY = p.y; moved = false;
                } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    moved |= Math.abs(dx) > 16 || Math.abs(dy) > 16;
                    if (moved) {
                        p.x = startX + (int) dx;
                        p.y = startY + (int) dy;
                        wm.updateViewLayout(bubble, p);
                    }
                } else if (e.getActionMasked() == MotionEvent.ACTION_UP && !moved) {
                    if (panel == null) open(activity); else close();
                }
                return true;
            }
        });
        // Окно ещё может быть не готово: тогда повторяем чуть позже.
        if (p.token == null || !add(bubble, p)) {
            bubble = null;
            pending = () -> show(activity);
            ui.postDelayed(pending, 500);
        }
    }

    private static boolean add(View v, WindowManager.LayoutParams p) {
        try {
            wm.addView(v, p);
            return true;
        } catch (RuntimeException e) {
            Log.e("LogPanel", "addView failed", e);
            return false;
        }
    }

    private static void remove(View v) {
        try {
            wm.removeViewImmediate(v);
        } catch (RuntimeException e) {
            Log.w("LogPanel", "removeView failed", e);
        }
    }

    public static void hide() {
        if (pending != null) ui.removeCallbacks(pending);
        pending = null;
        close();
        if (bubble != null) remove(bubble);
        bubble = null;
        wm = null;
    }

    private static void open(Activity a) {
        panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xEE101010);

        LinearLayout bar = new LinearLayout(a);
        TextView filter = button(a, onlyTotem ? "Тотем" : "Всё", null);
        filter.setOnClickListener(v -> {
            onlyTotem = !onlyTotem;
            filter.setText(onlyTotem ? "Тотем" : "Всё");
            render();
        });
        bar.addView(filter, weight());
        bar.addView(button(a, "Копировать", v -> copy(a)), weight());
        bar.addView(button(a, "Очистить", v -> {
            synchronized (all) { all.clear(); totem.clear(); }
            render();
        }), weight());
        bar.addView(button(a, "Закрыть", v -> close()), weight());
        panel.addView(bar);

        output = new TextView(a);
        output.setTextColor(Color.WHITE);
        output.setTextSize(11);
        output.setTypeface(Typeface.MONOSPACE);
        output.setPadding(12, 8, 12, 8);
        scroll = new ScrollView(a);
        scroll.addView(output);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        int width = a.getResources().getDisplayMetrics().widthPixels;
        int height = a.getResources().getDisplayMetrics().heightPixels;
        WindowManager.LayoutParams p = params(a, (int) (width * 0.75f), (int) (height * 0.75f));
        p.gravity = Gravity.CENTER;
        if (!add(panel, p)) {
            panel = null;
            return;
        }
        render();
        ui.postDelayed(refresh, 1000);
    }

    private static void close() {
        ui.removeCallbacks(refresh);
        if (panel != null) remove(panel);
        panel = null;
    }

    private static String text() {
        synchronized (all) {
            return String.join("\n", onlyTotem ? totem : all);
        }
    }

    private static void render() {
        if (output == null || scroll == null) return;
        dirty = false;
        // Не прокручиваем вниз, если пользователь читает старые строки.
        boolean atBottom = output.getHeight() - scroll.getScrollY() - scroll.getHeight() < 60;
        String t = text();
        output.setText(t.isEmpty() ? "Пока пусто" : t);
        if (atBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private static void copy(Activity a) {
        String t = text();
        if (t.length() > 100_000) t = t.substring(t.length() - 100_000);
        ClipboardManager c = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        c.setPrimaryClip(ClipData.newPlainText("log", t));
        Toast.makeText(a, "Скопировано", Toast.LENGTH_SHORT).show();
    }

    private static synchronized void startReader() {
        if (readerStarted) return;
        readerStarted = true;
        // logcat при запуске отдаёт буфер заново: очищаем, чтобы не было дублей.
        synchronized (all) { all.clear(); totem.clear(); }
        Thread t = new Thread(() -> {
            try {
                Process proc = new ProcessBuilder("logcat", "-v", "threadtime")
                        .redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) append(line);
                }
                append("LogPanel: logcat завершился (AutoTotem)");
            } catch (Exception e) {
                append("LogPanel: не удалось запустить logcat (AutoTotem): " + e);
            }
            synchronized (LogPanel.class) { readerStarted = false; }
        }, "log-panel");
        t.setDaemon(true);
        t.start();
    }

    private static void append(String line) {
        synchronized (all) {
            all.addLast(line);
            if (all.size() > 600) all.removeFirst();
            // В фильтр «Тотем» попадают и крэши, чтобы их не пропустить.
            if (line.contains("AutoTotem") || line.contains("FATAL EXCEPTION")
                    || line.contains("Fatal signal") || line.contains("AndroidRuntime")) {
                totem.addLast(line);
                if (totem.size() > 300) totem.removeFirst();
            }
        }
        dirty = true;
    }

    private static TextView button(Context c, String label, View.OnClickListener click) {
        TextView b = new TextView(c);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(24, 20, 24, 20);
        b.setBackgroundColor(0xCC333333);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1f);
    }

    private static WindowManager.LayoutParams params(Activity a, int w, int h) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.token = a.getWindow().getDecorView().getWindowToken();
        return p;
    }
}

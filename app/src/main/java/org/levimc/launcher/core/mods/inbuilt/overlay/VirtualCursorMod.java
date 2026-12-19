package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

public class VirtualCursorMod {
    private static boolean active = false;
    private static final OverlayTap click = new OverlayTap();
    private static int clickSlop;
    private static float cursorX = 0;
    private static float cursorY = 0;
    
    private static android.widget.ImageView cursorView;
    private static android.view.WindowManager windowManager;
    private static android.view.WindowManager.LayoutParams cursorParams;
    private static boolean positionUpdatePending;
    private static final Runnable applyCursorPosition = () -> {
        positionUpdatePending = false;
        if (cursorView == null || windowManager == null || cursorParams == null) return;
        int x = (int) cursorX;
        int y = (int) cursorY;
        if (cursorParams.x == x && cursorParams.y == y) return;
        cursorParams.x = x;
        cursorParams.y = y;
        windowManager.updateViewLayout(cursorView, cursorParams);
    };

    // Only visual window moves are batched. Game input still sees every original event.
    private static void scheduleCursorPosition() {
        if (cursorView == null || !cursorView.isAttachedToWindow() || positionUpdatePending) return;
        if (cursorParams.x == (int) cursorX && cursorParams.y == (int) cursorY) return;
        positionUpdatePending = true;
        cursorView.postOnAnimation(applyCursorPosition);
    }

    public static boolean isActive() {
        return active;
    }

    public static void setActive(boolean isActive, Activity activity) {
        if (active != isActive) click.cancel();
        active = isActive;
        if (active) clickSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        if (active) {
            android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            if (cursorX == 0 && cursorY == 0) {
                cursorX = metrics.widthPixels / 2f;
                cursorY = metrics.heightPixels / 2f;
            }
        }
        setCursorVisible(active, activity);
    }

    private static void setCursorVisible(boolean visible, Activity activity) {
        if (visible) {
            if (cursorView == null && activity != null) {
                windowManager = (android.view.WindowManager) activity.getSystemService(android.content.Context.WINDOW_SERVICE);
                cursorView = new android.widget.ImageView(activity);
                cursorView.setImageResource(org.levimc.launcher.R.drawable.ic_virtual_cursor);
                
                int size = (int) (24 * activity.getResources().getDisplayMetrics().density);
                cursorParams = new android.view.WindowManager.LayoutParams(
                        size, size,
                        android.view.WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | 
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE |
                        android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        android.graphics.PixelFormat.TRANSLUCENT
                );
                cursorParams.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                cursorParams.x = (int) cursorX;
                cursorParams.y = (int) cursorY;
                cursorParams.token = activity.getWindow().getDecorView().getWindowToken();

                try {
                    windowManager.addView(cursorView, cursorParams);
                } catch (Exception ignored) {
                    cursorView = null;
                    cursorParams = null;
                    windowManager = null;
                }
            }
        } else {
            if (cursorView != null && windowManager != null) {
                cursorView.removeCallbacks(applyCursorPosition);
                try {
                    windowManager.removeView(cursorView);
                } catch (Exception ignored) {}
                cursorView = null;
                cursorParams = null;
                windowManager = null;
            }
            positionUpdatePending = false;
        }
    }

    public static void cancelPendingTap() { click.cancel(); }

    public static void processTouchEvent(MotionEvent event, Activity activity) {
        if (!active) return;

        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        float screenWidth = metrics.widthPixels;
        float screenHeight = metrics.heightPixels;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                click.start(event.getPointerId(0), event.getX(), event.getY(), event.getEventTime(), true);
                break;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_OUTSIDE:
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                click.cancel();
                break;
            case MotionEvent.ACTION_MOVE:
                int pointer = event.getPointerId(0);
                for (int i = 0; i < event.getHistorySize(); ++i) {
                    click.move(pointer, event.getHistoricalX(i), event.getHistoricalY(i), clickSlop, true);
                }
                click.move(pointer, event.getX(), event.getY(), clickSlop, event.getPointerCount() == 1);
                if (event.getHistorySize() > 0) {
                    float dx = event.getX() - event.getHistoricalX(0);
                    float dy = event.getY() - event.getHistoricalY(0);
                    
                    float sensitivity = org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager.getInstance(activity).getCursorSensitivity() / 100f;
                    
                    cursorX += dx * sensitivity;
                    cursorY += dy * sensitivity;

                    // Clamp to screen
                    cursorX = Math.max(0, Math.min(cursorX, screenWidth));
                    cursorY = Math.max(0, Math.min(cursorY, screenHeight));

                    scheduleCursorPosition();

                    sendHoverMove(activity, cursorX, cursorY, event.getEventTime());
                }
                break;
            case MotionEvent.ACTION_UP:
                if (click.release(event.getPointerId(0), event.getX(), event.getY(), event.getEventTime(),
                        clickSlop, 200, (event.getFlags() & MotionEvent.FLAG_CANCELED) == 0)) {
                    sendClick(activity, cursorX, cursorY, event.getEventTime());
                }
                break;
        }
    }

    private static void sendHoverMove(Activity activity, float x, float y, long time) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[1];
        properties[0] = new MotionEvent.PointerProperties();
        properties[0].id = 0;
        properties[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;

        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;

        MotionEvent hoverEvent = MotionEvent.obtain(
                time, time,
                MotionEvent.ACTION_HOVER_MOVE,
                1, properties, coords,
                0, 0, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0
        );

        try {
            if (activity instanceof org.levimc.launcher.core.minecraft.MinecraftActivity) {
                ((org.levimc.launcher.core.minecraft.MinecraftActivity) activity).dispatchGenericMotionEventToGame(hoverEvent);
            }
        } catch (Exception ignored) {}
        hoverEvent.recycle();
    }

    private static void sendClick(Activity activity, float x, float y, long time) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[1];
        properties[0] = new MotionEvent.PointerProperties();
        properties[0].id = 0;
        properties[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;

        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;

        MotionEvent downEvent = MotionEvent.obtain(
                time, time,
                MotionEvent.ACTION_DOWN,
                1, properties, coords,
                0, MotionEvent.BUTTON_PRIMARY, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0
        );

        try {
            if (activity instanceof org.levimc.launcher.core.minecraft.MinecraftActivity) {
                ((org.levimc.launcher.core.minecraft.MinecraftActivity) activity).dispatchTouchEventToGame(downEvent);
            }
        } catch (Exception ignored) {}
        downEvent.recycle();

        MotionEvent upEvent = MotionEvent.obtain(
                time, time + 10,
                MotionEvent.ACTION_UP,
                1, properties, coords,
                0, 0, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0
        );

        try {
            if (activity instanceof org.levimc.launcher.core.minecraft.MinecraftActivity) {
                ((org.levimc.launcher.core.minecraft.MinecraftActivity) activity).dispatchTouchEventToGame(upEvent);
            }
        } catch (Exception ignored) {}
        upEvent.recycle();
    }
}

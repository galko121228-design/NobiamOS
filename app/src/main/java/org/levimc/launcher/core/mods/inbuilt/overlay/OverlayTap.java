package org.levimc.launcher.core.mods.inbuilt.overlay;

/** A single short tap, without ever leaving the button or exceeding touch slop. */
final class OverlayTap {
    private int pointer = -1;
    private float downX;
    private float downY;
    private long downTime;

    void start(int id, float x, float y, long time, boolean inside) {
        pointer = inside ? id : -1;
        downX = x;
        downY = y;
        downTime = time;
    }

    void move(int id, float x, float y, float slop, boolean inside) {
        if (!inside || id != pointer || Math.abs(x - downX) > slop || Math.abs(y - downY) > slop) cancel();
    }

    boolean release(int id, float x, float y, long time, float slop, long timeout, boolean inside) {
        move(id, x, y, slop, inside);
        boolean tap = pointer >= 0 && time >= downTime && time - downTime < timeout;
        cancel();
        return tap;
    }

    void cancel() { pointer = -1; }
}

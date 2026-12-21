package org.levimc.launcher.core.mods.inbuilt.overlay;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OverlayTapTest {
    @Test public void onlyOneReleaseAfterTheOriginalPressCanTap() {
        var tap = new OverlayTap();
        assertFalse(tap.release(7, 5, 5, 30, 8, 200, true));
        tap.start(7, 5, 5, 30, true);
        assertTrue(tap.release(7, 6, 5, 120, 8, 200, true));
        assertFalse(tap.release(7, 6, 5, 121, 8, 200, true));
    }

    @Test public void swipeAwayAndBackNeverClicksEvenWhenReleaseIsInside() {
        var tap = new OverlayTap();
        tap.start(7, 5, 5, 30, true);
        tap.move(7, 25, 5, 8, true);
        tap.move(7, 5, 5, 8, true);
        assertFalse(tap.release(7, 5, 5, 120, 8, 200, true));
    }

    @Test public void cancelledGestureDifferentPointerAndOutsideReleaseNeverClick() {
        var tap = new OverlayTap();
        tap.start(7, 5, 5, 30, true);
        tap.cancel();
        assertFalse(tap.release(7, 5, 5, 120, 8, 200, true));
        tap.start(7, 5, 5, 30, true);
        assertFalse(tap.release(8, 5, 5, 120, 8, 200, true));
        tap.start(7, 2, 5, 30, true);
        assertFalse(tap.release(7, -1, 5, 120, 8, 200, false));
    }

    @Test public void longOrOutsideDownNeverClicks() {
        var tap = new OverlayTap();
        tap.start(7, 0, 0, 30, false);
        assertFalse(tap.release(7, 0, 0, 50, 8, 200, true));
        tap.start(7, 0, 0, 30, true);
        assertFalse(tap.release(7, 0, 0, 230, 8, 200, true));
    }
}

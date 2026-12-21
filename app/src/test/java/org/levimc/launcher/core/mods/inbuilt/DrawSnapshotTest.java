package org.levimc.launcher.core.mods.inbuilt;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class DrawSnapshotTest {
    private static Object[] frame(String text, int bg) {
        return new Object[]{new int[]{0}, new float[]{1, 2, 30, 40, Float.intBitsToFloat(bg), 0},
                new int[]{-1}, new float[]{16}, new String[]{text}, new String[]{"mod"}, null, null};
    }

    @Test public void equalSnapshotsReuseCommandsAndDoNotInvalidate() {
        var snapshot = new ExternalModBridge.DrawSnapshot();
        assertTrue(snapshot.update(frame("fps", 0xffc00001)));
        var commands = snapshot.getCommands();
        var first = commands[0];
        assertFalse(snapshot.update(frame(new String("fps"), 0xffc00001)));
        assertTrue(snapshot.update(frame("61 fps", 0xffc00001)));
        assertSame(commands, snapshot.getCommands());
        assertSame(first, snapshot.getCommands()[0]);
        assertEquals("61 fps", first.text);
    }

    @Test public void packedColorMayBeAFloatNaNButStillChangesTheDrawing() {
        var snapshot = new ExternalModBridge.DrawSnapshot();
        snapshot.update(frame("fps", 0xffc00001));
        assertTrue(snapshot.update(frame("fps", 0xffc00002)));
        assertEquals(0xffc00002, Float.floatToRawIntBits(snapshot.getCommands()[0].x3));
    }

    @Test public void lostOrMalformedFrameClearsTheOldDrawingOnce() {
        var snapshot = new ExternalModBridge.DrawSnapshot();
        snapshot.update(frame("fps", 0));
        Object[] bad = frame("fps", 0);
        bad[1] = new float[5];
        assertTrue(snapshot.update(bad));
        assertEquals(0, snapshot.getCommands().length);
        assertFalse(snapshot.update(null));
        assertTrue(snapshot.update(frame("fps", 0)));
    }
}

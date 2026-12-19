package org.levimc.launcher.core.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class GameFramerateTest {
    private static final String OPTIONS =
            "game_language:en_US\n" +
            "gfx_max_framerate:60\n" +
            "gfx_vsync:1\n" +
            "gfx_viewdistance:12\n";

    @Test
    public void unlockChangesOnlyTheFramerateLinesAndRemembersOriginals() {
        Map<String, String> previous = new HashMap<>();
        String out = GameFramerate.unlockText(OPTIONS, previous);

        assertEquals(
                "game_language:en_US\n" +
                "gfx_max_framerate:0\n" +
                "gfx_vsync:0\n" +
                "gfx_viewdistance:12\n", out);
        assertEquals("60", previous.get("gfx_max_framerate"));
        assertEquals("1", previous.get("gfx_vsync"));
    }

    @Test
    public void unlockDoesNotInventMissingKeys() {
        Map<String, String> previous = new HashMap<>();
        String text = "game_language:en_US\n";
        assertEquals(text, GameFramerate.unlockText(text, previous));
        assertTrue(previous.isEmpty());
    }

    @Test
    public void restoreBringsOriginalsBackOnlyWhileUnlockedValuesAreStillThere() {
        Map<String, String> originals = new HashMap<>();
        originals.put("gfx_max_framerate", "60");
        originals.put("gfx_vsync", "1");

        String userChangedVsync = "gfx_max_framerate:999\ngfx_vsync:1\n";
        assertEquals("gfx_max_framerate:60\ngfx_vsync:1\n",
                GameFramerate.restoreText(userChangedVsync, originals));

        String userChangedFps = "gfx_max_framerate:120\ngfx_vsync:0\n";
        assertEquals("gfx_max_framerate:120\ngfx_vsync:1\n",
                GameFramerate.restoreText(userChangedFps, originals));
    }

    @Test
    public void keepsWindowsLineEndings() {
        Map<String, String> previous = new HashMap<>();
        String out = GameFramerate.unlockText("gfx_max_framerate:60\r\ngfx_vsync:1\r\n", previous);
        assertEquals("gfx_max_framerate:0\r\ngfx_vsync:0\r\n", out);
    }
    @Test
    public void framePacingIsReversibleAndPreservesBomWhitespaceAndMissingFinalNewline() {
        String text = "\ufeffgfx_max_framerate: 60  \r\nframe_pacing_enabled:1\r\ngfx_renderdistance:8";
        Map<String, String> previous = new HashMap<>();
        String updated = GameFramerate.unlockText(text, previous);
        assertEquals("\ufeffgfx_max_framerate: 0  \r\nframe_pacing_enabled:0\r\ngfx_renderdistance:8", updated);
        assertEquals(Map.of("gfx_max_framerate", "60", "frame_pacing_enabled", "1"), previous);
        assertEquals(text, GameFramerate.restoreText(updated, previous));
    }

    @Test
    public void unlimitedAlreadySetDoesNotOverwriteBackup() {
        Map<String, String> previous = new HashMap<>();
        String text = "gfx_max_framerate:0\ngfx_vsync:0\nframe_pacing_enabled:0";
        assertEquals(text, GameFramerate.unlockText(text, previous));
        assertTrue(previous.isEmpty());
    }
}

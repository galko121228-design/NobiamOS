package org.levimc.launcher.core.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class GameLanguageTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File write(String content) throws Exception {
        File f = tmp.newFile("options.txt");
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void replacesExistingLanguageAndKeepsOtherLines() throws Exception {
        File f = write("gfx_fancygraphics:1\ngame_language:en_US\naudio_music:1\n");
        assertTrue(GameLanguage.setLanguageInOptions(f, "ru_RU"));
        assertEquals("gfx_fancygraphics:1\ngame_language:ru_RU\naudio_music:1\n", read(f));
    }

    @Test
    public void appendsLanguageWhenMissing() throws Exception {
        File f = write("gfx_fancygraphics:1\naudio_music:1\n");
        assertTrue(GameLanguage.setLanguageInOptions(f, "ru_RU"));
        assertEquals("gfx_fancygraphics:1\naudio_music:1\ngame_language:ru_RU\n", read(f));
    }

    @Test
    public void leavesFileUntouchedWhenAlreadyRussian() throws Exception {
        File f = write("game_language:ru_RU\naudio_music:1\n");
        assertFalse(GameLanguage.setLanguageInOptions(f, "ru_RU"));
        assertEquals("game_language:ru_RU\naudio_music:1\n", read(f));
    }

    @Test
    public void preservesWindowsLineEndings() throws Exception {
        File f = write("a:1\r\ngame_language:en_US\r\n");
        assertTrue(GameLanguage.setLanguageInOptions(f, "ru_RU"));
        assertEquals("a:1\r\ngame_language:ru_RU\r\n", read(f));
    }
}

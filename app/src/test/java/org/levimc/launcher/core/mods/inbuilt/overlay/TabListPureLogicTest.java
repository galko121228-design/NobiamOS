package org.levimc.launcher.core.mods.inbuilt.overlay;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TabListPureLogicTest {
    @Test public void sameNameAlwaysGivesTheSameOpaqueFace() {
        int[] a = PlayerFace.pixels("Nobiam_");
        int[] b = PlayerFace.pixels("Nobiam_");
        assertEquals(PlayerFace.SIZE * PlayerFace.SIZE, a.length);
        assertArrayEquals(a, b);
        for (int pixel : a) assertEquals(0xFF, pixel >>> 24);
    }

    @Test public void differentNamesGiveDifferentFaces() {
        String[] names = {"Nobiam_", "xX_Wolf_Xx", "Artyom2007", "KotikPro", "Sasha_MC", "DiamondDan"};
        int different = 0;
        for (int i = 1; i < names.length; ++i) {
            if (!java.util.Arrays.equals(PlayerFace.pixels(names[0]), PlayerFace.pixels(names[i]))) ++different;
        }
        assertTrue(different >= names.length - 2);
    }

    @Test public void nullAndEmptyNamesStillProduceAFace() {
        assertEquals(PlayerFace.SIZE * PlayerFace.SIZE, PlayerFace.pixels(null).length);
        assertEquals(PlayerFace.SIZE * PlayerFace.SIZE, PlayerFace.pixels("").length);
        assertNotEquals(0, PlayerFace.pixels("").length);
    }

    @Test public void extractsBaseHeadFrom64x64Skin() {
        int[] pixels = new int[64 * 64];
        java.util.Arrays.fill(pixels, 0xFF112233);
        // The hat layer area must be transparent, otherwise an opaque hat covers the face.
        for (int y = 0; y < 8; ++y) {
            for (int x = 0; x < 8; ++x) {
                pixels[(8 + y) * 64 + 40 + x] = 0;
                pixels[(8 + y) * 64 + 8 + x] = 0xFF000000 | ((y * 8 + x) << 16) | 0xAA;
            }
        }
        int[] face = SkinFace.extract(pixels, 64, 64);
        assertNotNull(face);
        assertEquals(64, face.length);
        for (int y = 0; y < 8; ++y) {
            for (int x = 0; x < 8; ++x) {
                int expected = 0xFF000000 | ((y * 8 + x) << 16) | 0xAA;
                assertEquals(expected, face[y * 8 + x]);
            }
        }
    }

    @Test public void blendsHatLayerOverFace() {
        int[] pixels = new int[64 * 64];
        pixels[8 * 64 + 8] = 0xFF0000FF;
        pixels[8 * 64 + 40] = 0x80FF0000;
        pixels[9 * 64 + 8] = 0xFF00FF00;
        pixels[9 * 64 + 40] = 0x00FFFFFF;
        int[] face = SkinFace.extract(pixels, 64, 64);
        assertNotNull(face);
        int blended = face[0];
        assertEquals(0xFF, blended >>> 24);
        int r = (blended >> 16) & 0xFF;
        int b = blended & 0xFF;
        assertTrue(r > 110 && r < 150);
        assertTrue(b > 110 && b < 150);
        assertEquals(0xFF00FF00, face[8]);
    }

    @Test public void supportsLegacySkinsAndRejectsSmallImages() {
        assertNull(SkinFace.extract(null, 64, 64));
        assertNull(SkinFace.extract(new int[15 * 16], 15, 16));
        assertNull(SkinFace.extract(new int[16 * 15], 16, 15));
        int[] legacy = new int[64 * 32];
        java.util.Arrays.fill(legacy, 0xFF123456);
        int[] face = SkinFace.extract(legacy, 64, 32);
        assertNotNull(face);
        assertEquals(0xFF123456, face[0]);
    }
}

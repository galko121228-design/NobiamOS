package org.levimc.launcher.core.mods.inbuilt.overlay;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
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
}

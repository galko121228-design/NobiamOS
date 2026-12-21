package org.levimc.launcher.core.mods.inbuilt;

import org.junit.Test;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UnifiedModTest {
    private UnifiedMod mod(String id, UnifiedMod.Source source, AtomicInteger calls) {
        return new UnifiedMod(id, "name", "", "", source, false, List.of(), false,
                "group", "group", (m, enabled) -> calls.incrementAndGet(), null);
    }

    @Test public void fpsUnlockRequiresIndividualMenuToggleButBulkCanDisableIt() {
        AtomicInteger calls = new AtomicInteger();
        UnifiedMod fps = mod(ModIds.FPS_UNLOCK, UnifiedMod.Source.INBUILT, calls);
        assertTrue(fps.requiresDirectEnable());
        fps.applyEnabled(true);
        assertFalse(fps.isEnabled());
        assertEquals(0, calls.get());
        fps.applyEnabledFromMenu(true);
        assertTrue(fps.isEnabled());
        assertEquals(1, calls.get());
        fps.applyEnabled(false);
        assertFalse(fps.isEnabled());
        assertEquals(2, calls.get());
    }

    @Test public void quickDropCannotBeTurnedOnThroughFavoritesOrBulkToggle() {
        AtomicInteger calls = new AtomicInteger();
        UnifiedMod drop = mod(ModIds.QUICK_DROP, UnifiedMod.Source.INBUILT, calls);
        assertTrue(drop.requiresDirectEnable());
        drop.applyEnabled(true);
        assertFalse(drop.isEnabled());
        assertEquals(0, calls.get());
        drop.applyEnabledFromMenu(true);
        assertTrue(drop.isEnabled());
        assertEquals(1, calls.get());
    }

    @Test public void otherModulesStillAllowBulkEnable() {
        AtomicInteger calls = new AtomicInteger();
        UnifiedMod fpsDisplay = mod(ModIds.FPS_DISPLAY, UnifiedMod.Source.INBUILT, calls);
        UnifiedMod external = mod(ModIds.FPS_UNLOCK, UnifiedMod.Source.EXTERNAL, calls);
        fpsDisplay.applyEnabled(true);
        external.applyEnabled(true);
        assertTrue(fpsDisplay.isEnabled());
        assertTrue(external.isEnabled());
        assertEquals(2, calls.get());
    }
}

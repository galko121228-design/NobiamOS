package org.levimc.launcher.core.minecraft;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MinecraftVersionCompatibilityTest {
    @Test
    public void acceptsSupportedLegacyVersionRange() {
        assertFalse(MinecraftVersionCompatibility.isSupportedVersion("1.21.0.3"));
        assertFalse(MinecraftVersionCompatibility.isSupportedVersion("1.21.79"));
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("1.21.132.3"));
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("1.26.0"));
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("1.26.52.3"));
    }

    @Test
    public void acceptsNewBedrockVersionNumbering() {
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("26.0"));
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("26.60.6"));
        assertEquals(0, MinecraftVersionCompatibility.compareVersions("26.60.6", "1.26.60.6"));
    }

    @Test
    public void rejectsRecognizedVersionsOutsideSupportedRange() {
        assertFalse(MinecraftVersionCompatibility.isSupportedVersion("1.20.81"));
        assertFalse(MinecraftVersionCompatibility.isSupportedVersion("1.27.0"));
        assertFalse(MinecraftVersionCompatibility.isSupportedVersion("27.0"));
    }

    @Test
    public void comparesBetaVersionsNumerically() {
        assertTrue(MinecraftVersionCompatibility.isAtLeast("1.21.110.22-beta", "1.21.110"));
        assertTrue(MinecraftVersionCompatibility.isAtLeast("26.0.0", "1.21.130"));
        assertFalse(MinecraftVersionCompatibility.isAtLeast("1.21.100", "1.21.110"));
    }

    @Test
    public void cameraVtableProfileIsLimitedToKnownSeries() {
        assertTrue(MinecraftVersionCompatibility.hasCameraApiVtableProfile("1.26.52.3"));
        assertTrue(MinecraftVersionCompatibility.hasCameraApiVtableProfile("26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasCameraApiVtableProfile("1.26.50.5"));
        assertFalse(MinecraftVersionCompatibility.hasCameraApiVtableProfile("1.26.52.100"));
        assertFalse(MinecraftVersionCompatibility.hasCameraApiVtableProfile("1.21.132.3"));
    }

    @Test
    public void menuHookProfilesStartAtKnownVersionLine() {
        assertTrue(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("1.26.30.5"));
        assertTrue(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("26.60.6"));
        assertTrue(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("26.63.0"));
        assertTrue(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("1.26.61.1"));
        assertFalse(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("1.26.20.5"));
        assertFalse(MinecraftVersionCompatibility.hasPreloaderMenuHookProfile("1.21.132.3"));
    }

    @Test
    public void nativeHudProfilesAreLimitedTo12180() {
        assertTrue(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.80.25"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.80.100"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.21.132.3"));
        assertTrue(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasArmorDurabilityProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasArmorDurabilityProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.80.25"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.80.100"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.21.132.3"));
        assertTrue(MinecraftVersionCompatibility.hasPotionHudProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasPotionHudProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasPotionHudProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.80.25"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.80.100"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.21.132.3"));
        assertTrue(MinecraftVersionCompatibility.hasFullbrightProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasFullbrightProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasFullbrightProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasNametagProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasNametagProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasNametagProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasNametagProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasNametagProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasNametagProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasNametagProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasNametagProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasEspProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasEspProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasEspProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasEspProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasEspProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasEspProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasEspProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasEspProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasAttackCpsProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasAttackCpsProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasAttackCpsProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasAttackCpsProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasAttackCpsProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasAttackCpsProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasAttackCpsProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasAttackCpsProfile("unknown-build"));
    }

    @Test
    public void zoomAndSnaplookProfilesCoverVerifiedCameraHooks() {
        assertTrue(MinecraftVersionCompatibility.hasCameraFovProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasCameraFovProfile("1.21.80.25"));
        assertFalse(MinecraftVersionCompatibility.hasCameraFovProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasCameraFovProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasCameraFovProfile("1.21.80.100"));
        assertFalse(MinecraftVersionCompatibility.hasCameraFovProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasCameraFovProfile("unknown-build"));

        assertTrue(MinecraftVersionCompatibility.hasZoomProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasZoomProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasZoomProfile("1.26.52.3"));
        assertTrue(MinecraftVersionCompatibility.hasZoomProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasZoomProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasZoomProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasZoomProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasZoomProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasZoomProfile("1.26.53"));

        assertTrue(MinecraftVersionCompatibility.hasSnaplookProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasSnaplookProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasSnaplookProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasSnaplookProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasSnaplookProfile("1.21.79"));
        assertFalse(MinecraftVersionCompatibility.hasSnaplookProfile("1.26.53"));
        assertFalse(MinecraftVersionCompatibility.hasSnaplookProfile("unknown-build"));
    }

    @Test
    public void deathPointProfileCovers12180And12660() {
        assertTrue(MinecraftVersionCompatibility.hasDeathPointProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasDeathPointProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasDeathPointProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasDeathPointProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasDeathPointProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasDeathPointProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasDeathPointProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasDeathPointProfile("unknown-build"));
    }

    @Test
    public void profileFamilyPredicateCoversOnly12660() {
        assertTrue(MinecraftVersionCompatibility.is12660ProfileVersion("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.is12660ProfileVersion("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.is12660ProfileVersion("26.61.0"));
        assertFalse(MinecraftVersionCompatibility.is12660ProfileVersion("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.is12660ProfileVersion("1.21.80"));
        assertFalse(MinecraftVersionCompatibility.is12660ProfileVersion("unknown-build"));
    }

    @Test
    public void autoClickerProfileCovers12180And12660() {
        assertTrue(MinecraftVersionCompatibility.hasAutoClickerProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasAutoClickerProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasAutoClickerProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasAutoClickerProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasAutoClickerProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasAutoClickerProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasAutoClickerProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasAutoClickerProfile("unknown-build"));
    }

    @Test
    public void noRenderProfileCovers12180And12660() {
        assertTrue(MinecraftVersionCompatibility.hasNoRenderProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasNoRenderProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasNoRenderProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasNoRenderProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasNoRenderProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasNoRenderProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasNoRenderProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasNoRenderProfile("unknown-build"));
    }

    @Test
    public void chunkBordersProfileCovers12180And12660() {
        assertTrue(MinecraftVersionCompatibility.hasChunkBordersProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasChunkBordersProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasChunkBordersProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasChunkBordersProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasChunkBordersProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasChunkBordersProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasChunkBordersProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasChunkBordersProfile("unknown-build"));
    }

    @Test
    public void viewModelProfileCovers12180And12660() {
        assertTrue(MinecraftVersionCompatibility.hasViewModelProfile("1.21.80"));
        assertTrue(MinecraftVersionCompatibility.hasViewModelProfile("1.21.80.25"));
        assertTrue(MinecraftVersionCompatibility.hasViewModelProfile("1.26.60.4"));
        assertTrue(MinecraftVersionCompatibility.hasViewModelProfile("26.60.6"));
        assertFalse(MinecraftVersionCompatibility.hasViewModelProfile("1.26.60.100"));
        assertFalse(MinecraftVersionCompatibility.hasViewModelProfile("1.26.52.3"));
        assertFalse(MinecraftVersionCompatibility.hasViewModelProfile("1.21.81"));
        assertFalse(MinecraftVersionCompatibility.hasViewModelProfile("unknown-build"));
    }

    @Test
    public void leavesUnknownVersionStringsLaunchable() {
        assertTrue(MinecraftVersionCompatibility.isSupportedVersion("unknown-build"));
    }
}

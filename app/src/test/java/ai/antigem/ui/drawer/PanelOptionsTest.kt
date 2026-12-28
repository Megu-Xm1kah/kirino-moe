package ai.antigem.ui.drawer

import org.junit.Assert.assertEquals
import org.junit.Test

class PanelOptionsTest {
    @Test fun linkedMigrationOnlyRunsForImplicitDefault() {
        assertEquals(true, needsLinkedMigration(true, false))
        assertEquals(false, needsLinkedMigration(true, true))
        assertEquals(false, needsLinkedMigration(false, true))
    }

    @Test
    fun legacyDrawerPresetDefaultsInheritGlobalFocusOnMigration() {
        // Pre-unification Island/Floating preset wrote radius=0, dim=35, tint=0 without Migrated flag.
        val historyMask = legacyDrawerMask(
            migrated = false,
            hasRadius = true, radius = 0,
            hasDim = true, dim = 35,
            hasTint = true, tint = 0,
            hasLegacyBlur = false, legacyBlur = 0,
            left = true
        )
        val coreMask = legacyDrawerMask(
            migrated = false,
            hasRadius = true, radius = 0,
            hasDim = true, dim = 35,
            hasTint = true, tint = 0,
            hasLegacyBlur = false, legacyBlur = 0,
            left = false
        )
        assertEquals(0, historyMask)
        assertEquals(0, coreMask)
    }

    @Test
    fun legacyNonZeroBlurAndCustomDimArePreservedOnMigration() {
        val glassMask = legacyDrawerMask(
            migrated = false,
            hasRadius = true, radius = 16,
            hasDim = true, dim = 35,
            hasTint = true, tint = 0,
            hasLegacyBlur = false, legacyBlur = 0,
            left = true
        )
        assertEquals(1, glassMask)

        val minimalMask = legacyDrawerMask(
            migrated = false,
            hasRadius = true, radius = 0,
            hasDim = true, dim = 15,
            hasTint = true, tint = 0,
            hasLegacyBlur = false, legacyBlur = 0,
            left = false
        )
        assertEquals(2, minimalMask)

        val legacyBlurMask = legacyDrawerMask(
            migrated = false,
            hasRadius = false, radius = 14,
            hasDim = false, dim = 45,
            hasTint = false, tint = 0,
            hasLegacyBlur = true, legacyBlur = 14,
            left = true
        )
        assertEquals(1, legacyBlurMask)
    }

    @Test
    fun migratedExplicitZeroRadiusOverrideIsPreserved() {
        val mask = legacyDrawerMask(
            migrated = true,
            hasRadius = true, radius = 0,
            hasDim = false, dim = 45,
            hasTint = false, tint = 0,
            hasLegacyBlur = false, legacyBlur = 0,
            left = true
        )
        assertEquals(1, mask)
    }

    @Test
    fun layoutPresetsInheritGlobalFocusInsteadOfForcingZeroBlur() {
        val global = PanelFocus(radius = 19, dim = 43, tint = 1)
        for (index in 0..4) {
            val (spec, bits) = presetFocusSpec(left = true, index = index, global = global)
            assertEquals("preset $index should inherit global focus", 0, bits)
            assertEquals(index, spec.preset)
            assertEquals(if (index == 3) 76 else DEFAULT_DRAWER_WIDTH, spec.width)
        }
    }

    @Test
    fun drawerWidthsMatchAcrossAllPresets() {
        val global = PanelFocus(radius = 19, dim = 43)
        for (index in 0..6) {
            val history = presetFocusSpec(true, index, global).first
            val core = presetFocusSpec(false, index, global).first
            assertEquals(if (index == 3) 76 else 84, history.width)
            assertEquals("preset $index", history.width, core.width)
        }
    }

    @Test
    fun minimalOverridesOnlyDimAndGlassRespectsGlobalBlur() {
        val activeGlobal = PanelFocus(radius = 19, dim = 43, tint = 0)
        val (minimalSpec, minimalBits) = presetFocusSpec(left = false, index = 5, global = activeGlobal)
        assertEquals(2, minimalBits)
        assertEquals(15, minimalSpec.dim)
        assertEquals(DEFAULT_DRAWER_WIDTH, minimalSpec.width)

        val (glassWithGlobal, glassBitsWithGlobal) = presetFocusSpec(left = true, index = 6, global = activeGlobal)
        assertEquals(0, glassBitsWithGlobal)
        assertEquals(19, glassWithGlobal.radius)

        val zeroGlobal = PanelFocus(radius = 0, dim = 45, tint = 0)
        val (glassWithZero, glassBitsWithZero) = presetFocusSpec(left = true, index = 6, global = zeroGlobal)
        assertEquals(1, glassBitsWithZero)
        assertEquals(16, glassWithZero.radius)
    }
}

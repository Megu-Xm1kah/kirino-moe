package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotPreferencesAwarenessTest {

    @Test
    fun awarenessLevelFromIdDefaultsToAware() {
        assertEquals(CompanionAwarenessLevel.SILENT, CompanionAwarenessLevel.fromId("silent"))
        assertEquals(CompanionAwarenessLevel.AWARE, CompanionAwarenessLevel.fromId("aware"))
        assertEquals(CompanionAwarenessLevel.EXPRESSIVE, CompanionAwarenessLevel.fromId("expressive"))
        assertEquals(CompanionAwarenessLevel.AWARE, CompanionAwarenessLevel.fromId(null))
        assertEquals(CompanionAwarenessLevel.AWARE, CompanionAwarenessLevel.fromId(""))
        assertEquals(CompanionAwarenessLevel.AWARE, CompanionAwarenessLevel.fromId("unknown"))
    }

    @Test
    fun sanitizeClampsQuietHoursIntoValidRange() {
        val sanitized = MascotPreferences.sanitize(
            MascotSettings(
                quietStartHour = -5,
                quietEndHour = 29,
            ),
        )
        assertEquals(0, sanitized.quietStartHour)
        assertEquals(23, sanitized.quietEndHour)

        val valid = MascotPreferences.sanitize(
            MascotSettings(
                quietStartHour = 22,
                quietEndHour = 6,
            ),
        )
        assertEquals(22, valid.quietStartHour)
        assertEquals(6, valid.quietEndHour)
    }

    @Test
    fun isWithinQuietHoursHandlesOvernightRange() {
        assertFalse(isWithinQuietHours(hourOfDay = 22, enabled = true, startHour = 23, endHour = 7))
        assertTrue(isWithinQuietHours(hourOfDay = 23, enabled = true, startHour = 23, endHour = 7))
        assertTrue(isWithinQuietHours(hourOfDay = 0, enabled = true, startHour = 23, endHour = 7))
        assertTrue(isWithinQuietHours(hourOfDay = 6, enabled = true, startHour = 23, endHour = 7))
        assertFalse(isWithinQuietHours(hourOfDay = 7, enabled = true, startHour = 23, endHour = 7))
        assertFalse(isWithinQuietHours(hourOfDay = 14, enabled = true, startHour = 23, endHour = 7))
    }

    @Test
    fun isWithinQuietHoursHandlesDaytimeRange() {
        assertFalse(isWithinQuietHours(hourOfDay = 8, enabled = true, startHour = 9, endHour = 17))
        assertTrue(isWithinQuietHours(hourOfDay = 9, enabled = true, startHour = 9, endHour = 17))
        assertTrue(isWithinQuietHours(hourOfDay = 12, enabled = true, startHour = 9, endHour = 17))
        assertTrue(isWithinQuietHours(hourOfDay = 16, enabled = true, startHour = 9, endHour = 17))
        assertFalse(isWithinQuietHours(hourOfDay = 17, enabled = true, startHour = 9, endHour = 17))
    }

    @Test
    fun isWithinQuietHoursReturnsFalseWhenDisabledOrEqualHours() {
        assertFalse(isWithinQuietHours(hourOfDay = 23, enabled = false, startHour = 23, endHour = 7))
        assertFalse(isWithinQuietHours(hourOfDay = 12, enabled = false, startHour = 9, endHour = 17))
        assertFalse(isWithinQuietHours(hourOfDay = 10, enabled = true, startHour = 10, endHour = 10))
        assertFalse(isWithinQuietHours(hourOfDay = 0, enabled = true, startHour = 0, endHour = 0))
    }
}

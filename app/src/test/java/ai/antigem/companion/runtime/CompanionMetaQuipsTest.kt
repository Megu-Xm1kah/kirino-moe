package ai.antigem.companion.runtime

import ai.antigem.companion.mascot.CompanionAwarenessLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionMetaQuipsTest {

    @Test
    fun enforcesGlobalAndPerTriggerCooldownsForNormalTriggers() {
        val engine = CompanionMetaQuipEngine(
            cooldownMs = 10_000L,
            perTriggerCooldownMs = 30_000L,
            highPriorityThrottleMs = 2_000L,
        )

        val first = engine.maybeQuip(CompanionMetaTrigger.SCREEN_TERMINAL, nowMs = 1_000L)
        assertNotNull(first)

        // Blocked by global cooldown (10s) even for a different normal trigger.
        assertNull(engine.maybeQuip(CompanionMetaTrigger.SCREEN_IDE, nowMs = 5_000L))

        // Allowed after global cooldown for a different normal trigger.
        val second = engine.maybeQuip(CompanionMetaTrigger.SCREEN_IDE, nowMs = 11_000L)
        assertNotNull(second)

        // Same trigger (SCREEN_TERMINAL) still blocked by per-trigger cooldown (30s from 1_000ms).
        assertNull(engine.maybeQuip(CompanionMetaTrigger.SCREEN_TERMINAL, nowMs = 25_000L))

        // Allowed once both global and per-trigger cooldowns have elapsed.
        val third = engine.maybeQuip(CompanionMetaTrigger.SCREEN_TERMINAL, nowMs = 31_000L)
        assertNotNull(third)
    }

    @Test
    fun highPriorityTriggersBypassGlobalCooldownWithShortSpamThrottle() {
        val engine = CompanionMetaQuipEngine(
            cooldownMs = 18_000L,
            perTriggerCooldownMs = 45_000L,
            highPriorityThrottleMs = 2_000L,
        )

        assertNotNull(engine.maybeQuip(CompanionMetaTrigger.SCREEN_IDE, nowMs = 10_000L))

        // Within 2s spam throttle -> suppressed even for high-priority triggers.
        assertNull(engine.maybeQuip(CompanionMetaTrigger.PETTED, nowMs = 11_500L))
        assertNull(engine.maybeQuip(CompanionMetaTrigger.APPROVAL_WAITING, nowMs = 11_999L))

        // At 2s -> high-priority PETTED bypasses 18s global cooldown.
        val petted = engine.maybeQuip(CompanionMetaTrigger.PETTED, nowMs = 12_000L)
        assertNotNull(petted)

        // At +2s -> APPROVAL_WAITING also bypasses global cooldown.
        val approval = engine.maybeQuip(CompanionMetaTrigger.APPROVAL_WAITING, nowMs = 14_000L)
        assertNotNull(approval)
    }

    @Test
    fun quietModeSuppressesCasualQuipsAndAllowsWaitingTriggersOnly() {
        val engine = CompanionMetaQuipEngine(
            cooldownMs = 1_000L,
            perTriggerCooldownMs = 1_000L,
            highPriorityThrottleMs = 1_000L,
        )

        assertNull(engine.maybeQuip(CompanionMetaTrigger.PETTED, nowMs = 1_000L, quietMode = true))
        assertNull(engine.maybeQuip(CompanionMetaTrigger.SCREEN_TERMINAL, nowMs = 5_000L, quietMode = true))
        assertNull(engine.maybeQuip(CompanionMetaTrigger.TASK_COMPLETED, nowMs = 10_000L, quietMode = true))

        val approval = engine.maybeQuip(CompanionMetaTrigger.APPROVAL_WAITING, nowMs = 12_000L, quietMode = true)
        assertNotNull(approval)

        val question = engine.maybeQuip(CompanionMetaTrigger.QUESTION_WAITING, nowMs = 15_000L, quietMode = true)
        assertNotNull(question)
    }

    @Test
    fun rotatesThroughVariantsWithoutRepeatingLastQuip() {
        val engine = CompanionMetaQuipEngine(
            cooldownMs = 0L,
            perTriggerCooldownMs = 0L,
            highPriorityThrottleMs = 0L,
        )

        val variants = CompanionMetaQuipEngine.variantsFor(CompanionMetaTrigger.PETTED)
        assertTrue(variants.size >= 2)

        var previousText: String? = null
        val seen = HashSet<String>()
        for (i in 0 until variants.size * 2) {
            val quip = engine.maybeQuip(CompanionMetaTrigger.PETTED, nowMs = i * 1_000L)
            assertNotNull(quip)
            assertNotEquals(previousText, quip!!.text)
            previousText = quip.text
            seen += quip.text
        }
        assertEquals(variants.toSet(), seen)
    }

    @Test
    fun silentAwarenessAndQuietHoursSuppressAllQuips() {
        val engine = CompanionMetaQuipEngine(
            cooldownMs = 1_000L,
            perTriggerCooldownMs = 1_000L,
            highPriorityThrottleMs = 1_000L,
        )

        assertNull(
            engine.maybeQuip(
                CompanionMetaTrigger.APPROVAL_WAITING,
                nowMs = 1_000L,
                awarenessLevel = CompanionAwarenessLevel.SILENT,
            ),
        )
        assertNull(
            engine.maybeQuip(
                CompanionMetaTrigger.PETTED,
                nowMs = 5_000L,
                awarenessLevel = CompanionAwarenessLevel.SILENT,
            ),
        )
        assertNull(
            engine.maybeQuip(
                CompanionMetaTrigger.APPROVAL_WAITING,
                nowMs = 10_000L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
                inQuietHours = true,
            ),
        )
        assertNull(
            engine.maybeQuip(
                CompanionMetaTrigger.SCREEN_IDE,
                nowMs = 15_000L,
                awarenessLevel = CompanionAwarenessLevel.AWARE,
                inQuietHours = true,
            ),
        )
    }

    @Test
    fun expressiveAwarenessUsesShorterCooldownWithMinimumFloor() {
        // Default 18s cooldown -> EXPRESSIVE floors at 15s (shorter than AWARE's 18s).
        val defaultEngine = CompanionMetaQuipEngine()
        assertNotNull(
            defaultEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_TERMINAL,
                nowMs = 1_000L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )
        assertNull(
            defaultEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_IDE,
                nowMs = 15_999L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )
        assertNotNull(
            defaultEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_IDE,
                nowMs = 16_000L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )

        // Larger 40s cooldown -> EXPRESSIVE halves it to 20s.
        val slowEngine = CompanionMetaQuipEngine(cooldownMs = 40_000L, perTriggerCooldownMs = 60_000L)
        assertNotNull(
            slowEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_TERMINAL,
                nowMs = 1_000L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )
        assertNull(
            slowEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_IDE,
                nowMs = 20_999L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )
        assertNotNull(
            slowEngine.maybeQuip(
                CompanionMetaTrigger.SCREEN_IDE,
                nowMs = 21_000L,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
            ),
        )
    }

    @Test
    fun allQuipsStayWithinLengthAndLineBounds() {
        for (trigger in CompanionMetaTrigger.entries) {
            val variants = CompanionMetaQuipEngine.variantsFor(trigger)
            assertTrue("Expected at least 2 variants for $trigger", variants.size >= 2)
            for (text in variants) {
                assertTrue("Blank quip for $trigger", text.isNotBlank())
                assertTrue(
                    "Quip too long (${text.length} > ${CompanionMetaQuipEngine.MAX_QUIP_CHARS}) for $trigger: $text",
                    text.length <= CompanionMetaQuipEngine.MAX_QUIP_CHARS,
                )
                assertTrue(
                    "Quip exceeds 2 lines for $trigger: $text",
                    text.lines().size <= 2,
                )
            }
        }
    }
}

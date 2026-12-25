package ai.antigem.companion.chat

import ai.antigem.companion.mascot.CompanionCardStyle
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.companion.mascot.parseCompanionTintColor
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure display tests for the companion sheet message formatting. */
class CompanionSheetDisplayTest {

    @Test
    fun sessionIsActiveWithHarnessOrModelIdentity() {
        assertTrue(companionSessionActive("claude", ""))
        assertTrue(companionSessionActive("", "sonnet"))
        assertFalse(companionSessionActive("", ""))
        assertFalse(companionSessionActive("   ", "\n"))
    }

    @Test
    fun blankInfoValuesFallBackToUnknownLabel() {
        assertEquals("unknown", companionInfoValue("", "unknown"))
        assertEquals("unknown", companionInfoValue("  \n ", "unknown"))
        assertEquals("kirino", companionInfoValue(" kirino ", "unknown"))
    }

    @Test
    fun memoryPresenceFollowsAnyCategory() {
        assertFalse(companionHasMemory(0, 0, 0, 0))
        assertTrue(companionHasMemory(1, 0, 0, 0))
        assertTrue(companionHasMemory(0, 2, 0, 0))
        assertTrue(companionHasMemory(0, 0, 3, 0))
        assertTrue(companionHasMemory(0, 0, 0, 4))
    }

    @Test
    fun stripsFullCompanionContextPrefix() {
        val message = "<companion_context>\nYou are Gemini Chan.\n</companion_context>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun leavesNormalMessagesUntouched() {
        val message = "  hello\n\nworld  "
        assertEquals(message, stripCompanionContextPrefix(message))
    }

    @Test
    fun closingTagIsCaseInsensitive() {
        val message = "<companion_context>\npersona notes\n</COMPANION_CONTEXT>\n\nhello"
        assertEquals("hello", stripCompanionContextPrefix(message))
    }

    @Test
    fun literalClosingTagInNormalMessageIsPreserved() {
        val message = "why does </companion_context> show up in my logs?"
        assertEquals(message, stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsInjectedPreambleWithoutOpeningTag() {
        val message = "You are Gemini Chan.\n</companion_context>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun cardStyleRoundTripsAndFallsBack() {
        CompanionCardStyle.entries.forEach { assertEquals(it, CompanionCardStyle.fromId(it.id)) }
        assertEquals(CompanionCardStyle.GLASS, CompanionCardStyle.fromId(null))
        assertEquals(CompanionCardStyle.GLASS, CompanionCardStyle.fromId("bogus"))
    }

    @Test
    fun preservesMultilineUserText() {
        val message = "<companion_context>\npersona\n</companion_context>\n\nfirst line\nsecond line\n\nlast line"
        assertEquals("first line\nsecond line\n\nlast line", stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsLeadingRuntimeStateBlock() {
        val message = "<runtime_state>\nScreen: Chat\nHub: online\n</runtime_state>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsCompanionContextFollowedByRuntimeStateBlock() {
        val message = "<companion_context>\npersona\n</companion_context>\n\n<runtime_state>\nScreen: IDE\n</runtime_state>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun literalRuntimeStateClosingTagMidMessageIsPreserved() {
        val plain = "why does </runtime_state> show up in my logs?"
        assertEquals(plain, stripCompanionContextPrefix(plain))

        val afterContext = "<companion_context>\npersona\n</companion_context>\n\nwhy does </runtime_state> show up?"
        assertEquals("why does </runtime_state> show up?", stripCompanionContextPrefix(afterContext))
    }

    @Test
    fun parsesCompanionTintColor() {
        assertEquals(Color(0xFF7C5CFF), parseCompanionTintColor("#7C5CFF"))
        assertEquals(Color(0xFF34B37E), parseCompanionTintColor(" #34b37e "))
        assertNull(parseCompanionTintColor(""))
        assertNull(parseCompanionTintColor("  "))
        assertNull(parseCompanionTintColor("7C5CFF"))
        assertNull(parseCompanionTintColor("#7C5C"))
        assertNull(parseCompanionTintColor("#GGGGGG"))
    }

    @Test
    fun sanitizeClampsAppearanceFields() {
        val low = MascotPreferences.sanitize(
            MascotSettings(cardOpacity = 0f, cardBlurDp = -5f, bubbleOpacity = 0f, cardTintHex = "bad")
        )
        assertEquals(0.45f, low.cardOpacity, 0f)
        assertEquals(0f, low.cardBlurDp, 0f)
        assertEquals(0.5f, low.bubbleOpacity, 0f)
        assertEquals("", low.cardTintHex)
        val high = MascotPreferences.sanitize(
            MascotSettings(cardOpacity = 9f, cardBlurDp = 99f, bubbleOpacity = 9f, cardTintHex = "#7c5cff")
        )
        assertEquals(1f, high.cardOpacity, 0f)
        assertEquals(28f, high.cardBlurDp, 0f)
        assertEquals(1f, high.bubbleOpacity, 0f)
        assertEquals("#7C5CFF", high.cardTintHex)
        val nan = MascotPreferences.sanitize(MascotSettings(cardOpacity = Float.NaN, cardBlurDp = Float.NaN))
        assertEquals(0.86f, nan.cardOpacity, 0f)
        assertEquals(16f, nan.cardBlurDp, 0f)
    }

    @Test
    fun sanitizeClampsCardHeightAndCornerAndRecoversNaN() {
        val low = MascotPreferences.sanitize(
            MascotSettings(cardHeightFraction = 0.1f, cardCornerDp = 4f)
        )
        assertEquals(0.42f, low.cardHeightFraction, 0f)
        assertEquals(12f, low.cardCornerDp, 0f)

        val high = MascotPreferences.sanitize(
            MascotSettings(cardHeightFraction = 1.5f, cardCornerDp = 80f)
        )
        assertEquals(0.85f, high.cardHeightFraction, 0f)
        assertEquals(36f, high.cardCornerDp, 0f)

        val nan = MascotPreferences.sanitize(
            MascotSettings(cardHeightFraction = Float.NaN, cardCornerDp = Float.NaN)
        )
        assertEquals(0.62f, nan.cardHeightFraction, 0f)
        assertEquals(24f, nan.cardCornerDp, 0f)
    }

    @Test
    fun sanitizeClampsOverlayBackgroundBlurAndDefaultsOff() {
        val defaults = MascotSettings()
        assertFalse(defaults.blurOverlayBackground)
        assertEquals(16f, defaults.overlayBackgroundBlurDp, 0f)

        val low = MascotPreferences.sanitize(
            MascotSettings(blurOverlayBackground = true, overlayBackgroundBlurDp = -10f)
        )
        assertTrue(low.blurOverlayBackground)
        assertEquals(0f, low.overlayBackgroundBlurDp, 0f)

        val high = MascotPreferences.sanitize(
            MascotSettings(overlayBackgroundBlurDp = 99f)
        )
        assertEquals(32f, high.overlayBackgroundBlurDp, 0f)

        val nan = MascotPreferences.sanitize(
            MascotSettings(overlayBackgroundBlurDp = Float.NaN)
        )
        assertEquals(16f, nan.overlayBackgroundBlurDp, 0f)
    }

    @Test
    fun stripsLeadingAssistantSectionTags() {
        assertEquals("Hey there!", stripCompanionAssistantPrefix("[ANSWER] Hey there!"))
        assertEquals("All set.", stripCompanionAssistantPrefix("[DONE] All set."))
        assertEquals("Case-insensitive works.", stripCompanionAssistantPrefix("  [answer]\nCase-insensitive works."))
        assertEquals("Stacked tags stripped.", stripCompanionAssistantPrefix("[UPDATE] [NOTE] Stacked tags stripped."))
    }

    @Test
    fun preservesNormalMidSentenceAndTagOnlyAssistantContent() {
        val prose = "Normal reply without tags."
        assertEquals(prose, stripCompanionAssistantPrefix(prose))

        val midSentence = "Here is why [ANSWER] appears mid-sentence."
        assertEquals(midSentence, stripCompanionAssistantPrefix(midSentence))

        assertEquals("[ANSWER]", stripCompanionAssistantPrefix("[ANSWER]"))
        assertEquals("[DONE]   ", stripCompanionAssistantPrefix("[DONE]   "))
    }

    @Test
    fun stripsSectionTagsAfterLeadingThoughtBlocks() {
        val agy = "<!-- thought:9642 -->Checking tone<!-- /thought -->\n[ANSWER] Hey there!"
        assertEquals(
            "<!-- thought:9642 -->Checking tone<!-- /thought -->\nHey there!",
            stripCompanionAssistantPrefix(agy)
        )
        val think = "<think>planning</think>\n[EXECUTE] [NOTE] Ready now."
        assertEquals(
            "<think>planning</think>\nReady now.",
            stripCompanionAssistantPrefix(think)
        )
        val tagOnlyAfterThought = "<!-- thought:12 -->hm<!-- /thought -->\n[ANSWER]   "
        assertEquals(tagOnlyAfterThought, stripCompanionAssistantPrefix(tagOnlyAfterThought))
    }

    @Test
    fun formatCompanionAssistantContentHidesThoughtsWhenDisabledAndStripsMarkers() {
        val raw = "<!-- thought:9642 -->Checking tone<!-- /thought -->\n<!-- tool_call:4 -->\n[ANSWER] Hey there!"
        assertEquals("Hey there!", formatCompanionAssistantContent(raw, showThinking = false))

        val thinkOnly = "<think>planning quietly</think>\n<!-- tool_call:1 -->"
        assertEquals("", formatCompanionAssistantContent(thinkOnly, showThinking = false))
    }

    @Test
    fun formatCompanionAssistantContentPreservesThoughtsWhenEnabledAndStripsMarkers() {
        val raw = "<!-- thought:9642 -->Checking tone<!-- /thought -->\n<!-- tool_call:4 -->\n[ANSWER] Hey there!"
        assertEquals(
            "<!-- thought:9642 -->Checking tone<!-- /thought -->\n\nHey there!",
            formatCompanionAssistantContent(raw, showThinking = true)
        )

        val withThinkTag = "<think>step 1</think>\n<!-- tool_call:2 -->\n[DONE] Ready!"
        assertEquals(
            "<think>step 1</think>\n\nReady!",
            formatCompanionAssistantContent(withThinkTag, showThinking = true)
        )
    }
}

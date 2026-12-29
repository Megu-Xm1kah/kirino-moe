package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingThoughtTest {
    @Test
    fun everyCandidateInsideAnExtendedGraphemeRevealsTheWholeCluster() {
        for (cluster in listOf("👨‍👩‍👧‍👦", "🇵🇭", "e\u0301", "✈️", "👍🏽")) {
            val source = cluster + "x".repeat(80)
            for (candidate in 1 until cluster.length) {
                // Force the bounded word search to fall back to this exact UTF-16 offset.
                val padded = source.take(candidate * 20)
                assertEquals(cluster, padded.take(thoughtRevealEnd(padded, 0, 20)))
            }
        }
    }

    @Test
    fun smallBurstRevealsWordsWithoutChangingWhitespace() {
        val source = "one two\n  three"
        val first = thoughtRevealEnd(source, 0, 10)
        assertEquals("one", source.take(first))
        assertEquals("one two", source.take(thoughtRevealEnd(source, first, 9)))
    }

    @Test
    fun incomingBurstsShareTheOriginalTickBudget() {
        var source = ""
        var end = 0
        for (ticks in 10 downTo 1) {
            source += "DeepSeek **reasoning**\n".repeat(100)
            val next = thoughtRevealEnd(source, end, ticks)
            assertTrue(next > end)
            if (ticks > 1) assertTrue(next < source.length)
            end = next
        }
        assertEquals(source.length, end)
    }

    @Test
    fun unspacedBurstAdvancesWithoutSplittingSurrogatePairs() {
        val source = "🚀".repeat(105)
        var end = 0
        for (ticks in 10 downTo 1) {
            end = thoughtRevealEnd(source, end, ticks)
            if (end < source.length) assertFalse(Character.isLowSurrogate(source[end]))
        }
        assertEquals(source.length, end)
    }
}

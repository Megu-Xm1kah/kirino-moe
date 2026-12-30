package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatViewStashTest {
    @Test
    fun resolveScrollTargetFindsExactAnchorKeyAfterShifts() {
        val saved = ChatScrollState(
            anchorKey = "msg-42",
            firstVisibleIndex = 2,
            scrollOffset = 180,
            atBottom = false
        )
        val prependedKeys = listOf("older-1", "older-2", "older-3", "msg-40", "msg-41", "msg-42", "msg-43")
        assertEquals(5 to 180, ChatViewStash.resolveScrollTarget(saved, prependedKeys))

        val trimmedKeys = listOf("msg-42", "msg-43", "msg-44")
        assertEquals(0 to 180, ChatViewStash.resolveScrollTarget(saved, trimmedKeys))
    }

    @Test
    fun resolveScrollTargetFallsBackAndRespectsGuards() {
        val atBottom = ChatScrollState("msg-1", firstVisibleIndex = 1, scrollOffset = 40, atBottom = true)
        assertNull(ChatViewStash.resolveScrollTarget(atBottom, listOf("msg-0", "msg-1")))

        val missingAnchor = ChatScrollState("gone", firstVisibleIndex = 10, scrollOffset = -12, atBottom = false)
        assertNull(ChatViewStash.resolveScrollTarget(missingAnchor, emptyList()))
        assertEquals(2 to 0, ChatViewStash.resolveScrollTarget(missingAnchor, listOf("a", "b", "c")))

        val negativeIndex = ChatScrollState(null, firstVisibleIndex = -3, scrollOffset = 64, atBottom = false)
        assertEquals(0 to 64, ChatViewStash.resolveScrollTarget(negativeIndex, listOf("a", "b", "c")))
    }

    @Test
    fun savePeekClearAndLruEvictionWorkCleanly() {
        val prefix = "scroll-lru-test-"
        val first = ChatScrollState("k-0", 0, 10, atBottom = false)
        ChatViewStash.saveScroll("${prefix}0", first)
        assertEquals(first, ChatViewStash.peekScroll("${prefix}0"))

        ChatViewStash.clearScroll("${prefix}0")
        assertNull(ChatViewStash.peekScroll("${prefix}0"))

        for (i in 0 until 32) {
            ChatViewStash.saveScroll("$prefix$i", ChatScrollState("k-$i", i, i * 4, atBottom = false))
        }
        // Promote entry 0 via access-order peek so entry 1 becomes the eldest.
        assertEquals(0, ChatViewStash.peekScroll("${prefix}0")?.firstVisibleIndex)

        ChatViewStash.saveScroll("${prefix}32", ChatScrollState("k-32", 32, 128, atBottom = false))

        assertEquals(0, ChatViewStash.peekScroll("${prefix}0")?.firstVisibleIndex)
        assertNull(ChatViewStash.peekScroll("${prefix}1"))
        assertEquals(32, ChatViewStash.peekScroll("${prefix}32")?.firstVisibleIndex)

        for (i in 0..32) {
            ChatViewStash.clearScroll("$prefix$i")
        }
    }
}

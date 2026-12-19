package ai.antigem.data.agent

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSnapshotCacheTest {
    private fun message(conv: String, text: String) =
        ChatMessage(id = "$conv-$text", conversationId = conv, role = MessageRole.USER, content = text, createdAt = 0L)

    @Test
    fun `a snapshot is read back only under its own box harness and chat`() {
        CloudSnapshotCache.clear()
        val key = CloudSnapshotCache.key("boxA", "dsh", "chat1")
        assertTrue(CloudSnapshotCache.put(key, listOf(message("chat1", "hi"))))
        assertEquals("hi", CloudSnapshotCache.get(key)?.messages?.single()?.content)
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("boxB", "dsh", "chat1")))
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("boxA", "opencode", "chat1")))
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("boxA", "dsh", "chat2")))
    }

    @Test
    fun `empty and identical snapshots are not replaced`() {
        CloudSnapshotCache.clear()
        val key = CloudSnapshotCache.key("box", "codex", "c")
        assertFalse(CloudSnapshotCache.put(key, emptyList()))
        assertNull(CloudSnapshotCache.get(key))
        assertTrue(CloudSnapshotCache.put(key, listOf(message("c", "one"))))
        // a refresh with the same content keeps the snapshot (and its saved time)
        val savedAt = CloudSnapshotCache.get(key)!!.savedAtMs
        assertFalse(CloudSnapshotCache.put(key, listOf(message("c", "one"))))
        assertEquals(savedAt, CloudSnapshotCache.get(key)!!.savedAtMs)
        assertTrue(CloudSnapshotCache.put(key, listOf(message("c", "two"))))
        assertEquals("two", CloudSnapshotCache.get(key)?.messages?.single()?.content)
    }

    @Test
    fun `the least recently used conversation is dropped past the cap`() {
        CloudSnapshotCache.clear()
        for (i in 0 until CloudSnapshotCache.MAX_CONVERSATIONS) {
            CloudSnapshotCache.put(CloudSnapshotCache.key("box", "agy", "c$i"), listOf(message("c$i", "m$i")))
        }
        // reading c0 makes c1 the least recently used one
        assertNotNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "agy", "c0")))
        CloudSnapshotCache.put(CloudSnapshotCache.key("box", "agy", "new"), listOf(message("new", "x")))
        assertEquals(CloudSnapshotCache.MAX_CONVERSATIONS, CloudSnapshotCache.size())
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "agy", "c1")))
        assertNotNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "agy", "c0")))
        assertNotNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "agy", "new")))
    }

    @Test
    fun `clearBox drops one box only`() {
        CloudSnapshotCache.clear()
        CloudSnapshotCache.put(CloudSnapshotCache.key("boxA", "dsh", "a"), listOf(message("a", "a")))
        CloudSnapshotCache.put(CloudSnapshotCache.key("boxB", "dsh", "b"), listOf(message("b", "b")))
        CloudSnapshotCache.clearBox("boxA")
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("boxA", "dsh", "a")))
        assertNotNull(CloudSnapshotCache.get(CloudSnapshotCache.key("boxB", "dsh", "b")))
        CloudSnapshotCache.clear()
    }

    @Test
    fun `an authoritative empty answer drops the snapshot`() {
        CloudSnapshotCache.clear()
        val key = CloudSnapshotCache.key("box", "dsh", "c")
        assertTrue(CloudSnapshotCache.put(key, listOf(message("c", "one"))))
        // the server says the chat is empty now: the stale snapshot must not survive
        assertTrue(CloudSnapshotCache.putAuthoritative(key, emptyList()))
        assertNull(CloudSnapshotCache.get(key))
        assertFalse(CloudSnapshotCache.putAuthoritative(key, emptyList()))
        assertTrue(CloudSnapshotCache.putAuthoritative(key, listOf(message("c", "two"))))
        assertEquals("two", CloudSnapshotCache.get(key)?.messages?.single()?.content)
        // an explicit invalidation (a deleted chat) drops it too, once
        assertTrue(CloudSnapshotCache.invalidate(key))
        assertFalse(CloudSnapshotCache.invalidate(key))
        assertNull(CloudSnapshotCache.get(key))
    }

    private fun bigMessage(conv: String, chars: Int) =
        ChatMessage(id = conv, conversationId = conv, role = MessageRole.USER, content = "x".repeat(chars), createdAt = 0L)

    @Test
    fun `a single snapshot over the per-snapshot cap is rejected`() {
        CloudSnapshotCache.clear()
        val key = CloudSnapshotCache.key("box", "codex", "big")
        // 600k chars = ~1.2 MiB in UTF-16, over the 1 MiB per-snapshot cap
        assertFalse(CloudSnapshotCache.put(key, listOf(bigMessage("big", 600_000))))
        assertNull(CloudSnapshotCache.get(key))
        // just under the cap is kept
        assertTrue(CloudSnapshotCache.put(key, listOf(bigMessage("big", 500_000))))
        assertNotNull(CloudSnapshotCache.get(key))
        CloudSnapshotCache.clear()
    }

    @Test
    fun `an authoritative answer over the cap drops the old snapshot`() {
        CloudSnapshotCache.clear()
        val key = CloudSnapshotCache.key("box", "dsh", "big")
        assertTrue(CloudSnapshotCache.put(key, listOf(message("big", "small"))))
        assertNotNull(CloudSnapshotCache.get(key))
        // the server's answer is too big to keep: the old snapshot must not survive as if it were it
        assertTrue(CloudSnapshotCache.putAuthoritative(key, listOf(bigMessage("big", 600_000))))
        assertNull(CloudSnapshotCache.get(key))
    }

    @Test
    fun `the byte budget evicts the least recently used snapshots`() {
        CloudSnapshotCache.clear()
        // ten ~1 MB snapshots: the 8 MiB budget keeps only the newest eight
        for (i in 0 until 10) {
            assertTrue(
                CloudSnapshotCache.put(
                    CloudSnapshotCache.key("box", "dsh", "c$i"),
                    listOf(bigMessage("c$i", 500_000))
                )
            )
        }
        assertEquals(8, CloudSnapshotCache.size())
        assertTrue(CloudSnapshotCache.totalBytes() <= CloudSnapshotCache.MAX_BYTES)
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "dsh", "c0")))
        assertNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "dsh", "c1")))
        assertNotNull(CloudSnapshotCache.get(CloudSnapshotCache.key("box", "dsh", "c9")))
        CloudSnapshotCache.clear()
    }

    @Test
    fun `a scope is current only on its box and generation`() {
        var box = "boxA"
        val tracker = CloudBoxScopeTracker { box }
        val first = tracker.attach()
        assertTrue(tracker.isCurrent(first))
        // a re-attach (another chat or a redial) makes the previous scope stale
        val second = tracker.attach()
        assertFalse(tracker.isCurrent(first))
        assertTrue(tracker.isCurrent(second))
        // a box switch without re-attaching: the captured box no longer matches
        box = "boxB"
        assertFalse(tracker.isCurrent(second))
        tracker.detach()
        assertFalse(tracker.isCurrent(null))
        val third = tracker.attach()
        assertTrue(tracker.isCurrent(third))
        assertEquals("boxB", third.boxKey)
    }
}

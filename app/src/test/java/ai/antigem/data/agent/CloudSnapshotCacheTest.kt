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
}

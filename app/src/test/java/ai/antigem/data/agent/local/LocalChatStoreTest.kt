package ai.antigem.data.agent.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalChatStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun chat(id: String, vararg images: File) = LocalChat(
        id, id, "model", messages = listOf(
            LocalMessage("user", "user", "hello", images = images.map { it.absolutePath })
        )
    )

    @Test fun summariesTrackReplacementsWithoutKeepingTranscripts() {
        val store = LocalChatStore(folder.root)
        val original = chat("a")
        store.save(original)
        val cold = LocalChatStore(folder.root)
        assertEquals(original.copy(messages = emptyList()), cold.list().single())
        val renamed = original.copy(title = "b", archived = true)
        cold.save(renamed)
        assertEquals(renamed.copy(messages = emptyList()), cold.list().single())
        assertEquals(renamed, cold.load("a"))
        cold.delete("a")
        assertTrue(cold.list().isEmpty())
    }

    @Test fun truncationAndDeletionRespectSharedAndExternalFiles() {
        val store = LocalChatStore(folder.root)
        val shared = folder.newFile("media/shared.jpg")
        val removed = folder.newFile("media/removed.jpg")
        val external = folder.newFile("external.jpg")
        store.save(chat("a", shared, removed, external))
        store.save(chat("b", shared))
        store.list()
        store.save(chat("a").copy(messages = emptyList()))
        store.list()
        assertFalse(removed.exists())
        assertTrue(shared.exists())
        assertTrue(external.exists())
        store.delete("b")
        store.list()
        assertFalse(shared.exists())
    }

    @Test fun incompleteScanDefersOrphanCollectionUntilRecovery() {
        val store = LocalChatStore(folder.root)
        val orphan = folder.newFile("media/orphan.jpg")
        val damaged = folder.newFile("broken.json").apply { writeText("{") }
        store.list()
        assertTrue(orphan.exists())
        assertTrue(damaged.delete())
        store.list()
        assertFalse(orphan.exists())
    }
}

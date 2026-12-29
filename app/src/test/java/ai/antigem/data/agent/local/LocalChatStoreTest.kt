package ai.antigem.data.agent.local

import ai.antigem.domain.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalChatStoreTest {
    @Test fun promotionAndRollbackKeepOnlyTheMatchingLocalDraft() {
        assertTrue(sameLocalDraft("local-new-abc", "local-abc"))
        assertTrue(sameLocalDraft("local-abc", "local-new-abc"))
        assertFalse(sameLocalDraft("local-new-abc", "local-def"))
        assertFalse(sameLocalDraft("new", "local-abc"))
    }

    @get:Rule val folder = TemporaryFolder()

    @Test fun successfulSendPreservesNewAndReplacedChips() {
        val sent = ChatAttachment(name = "image", path = "original", isImage = true)
        val replacement = sent.copy()
        val added = sent.copy(id = "new")
        val remaining = listOf(sent, replacement, added).withoutSubmitted(listOf(sent))
        assertEquals(listOf(replacement, added), remaining)
        assertTrue(remaining.first() === replacement)
    }

    @Test fun onlyUncommittedImageCopiesAreRemoved() {
        val source = folder.newFile("source.jpg")
        val partial = folder.newFile("partial.jpg")
        val saved = folder.newFile("saved.jpg")
        StagedLocalImages().apply {
            track(partial.absolutePath)
            close()
        }
        StagedLocalImages().apply {
            track(saved.absolutePath)
            commit()
            close()
        }
        assertFalse(partial.exists())
        assertTrue(source.exists())
        assertTrue(saved.exists())
    }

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

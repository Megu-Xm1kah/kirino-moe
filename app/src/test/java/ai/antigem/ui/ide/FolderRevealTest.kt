package ai.antigem.ui.ide

import ai.antigem.data.daemon.FileNode
import ai.antigem.data.daemon.TreeLevelResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderRevealTest {
    private val root = "/repo"
    private val folder = "/repo/src"
    private val listing = TreeLevelResult.Listing(listOf(FileNode("src", folder, true)), null, false, false)
    private val empty = TreeLevelResult.Listing(emptyList(), null, false, false)

    @Test fun concurrentRevealRetriesCancelledOwnerAndReusesSuccess() = runBlocking {
        var reads = 0
        val tree = IdeFileTreeState { path, _ ->
            if (path == root) listing else if (++reads == 1) awaitCancellation() else empty
        }
        tree.setRoot(root)
        val owner = launch(start = CoroutineStart.UNDISPATCHED) { tree.revealFolder(root, folder) }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { tree.revealFolder(root, folder) }
        owner.cancelAndJoin()
        withTimeout(2000) { waiter.join() }
        tree.revealFolder(root, folder)
        assertEquals(2, reads)
        assertEquals(0, tree.childCount(folder))
    }

    @Test fun expandedFolderRetriesAnError() = runBlocking {
        var reads = 0
        val tree = IdeFileTreeState { path, _ ->
            if (path == root) listing else if (++reads == 1) TreeLevelResult.Failed("offline") else empty
        }
        tree.setRoot(root)
        repeat(2) { tree.revealFolder(root, folder) }
        assertEquals(0, tree.childCount(folder))
    }

    @Test fun projectChangeReleasesWaitersBeforeOldReadFinishes() = runBlocking {
        val tree = IdeFileTreeState { path, _ -> if (path == root) awaitCancellation() else empty }
        val owner = launch(start = CoroutineStart.UNDISPATCHED) { tree.setRoot(root) }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { tree.revealFolder(root, folder) }
        tree.setRoot("/other")
        withTimeout(2000) { waiter.join() }
        owner.cancelAndJoin()
        assertEquals("/other", tree.root)
    }
}

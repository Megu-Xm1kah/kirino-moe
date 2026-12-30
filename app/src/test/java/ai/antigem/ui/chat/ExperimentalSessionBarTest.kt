package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Test

class ExperimentalSessionBarTest {
    @Test
    fun nativeCoreFollowsSwipeAvailabilityRegardlessOfSavedItems() {
        for (items in listOf(emptyList(), listOf("core"))) {
            assertEquals(false, showCoreButton(items, true, false, false))
            assertEquals(true, showCoreButton(items, true, true, false))
            assertEquals(true, showCoreButton(items, true, false, true))
            assertEquals(true, showCoreButton(items, true, true, true))
        }
    }

    @Test
    fun floatingCoreFollowsSavedItemsRegardlessOfSwipeAvailability() {
        for (disabled in listOf(false, true)) {
            for (talkBack in listOf(false, true)) {
                assertEquals(true, showCoreButton(listOf("core"), false, disabled, talkBack))
                assertEquals(false, showCoreButton(emptyList(), false, disabled, talkBack))
            }
        }
    }

    @Test
    fun nativeShortcutsLeaveSavedCorePreferenceIntact() {
        val saved = mutableListOf("newchat", "core")
        assertEquals(listOf("newchat"), chatHeaderShortcuts(saved, native = true))
        assertEquals(listOf("newchat", "core"), saved)
    }

    @Test
    fun shortcutOrderRespectsAvailableActionsAndWindowMode() {
        val saved = listOf("files", "run", "core", "terminal", "notes", "more")
        assertEquals(listOf("run", "terminal", "notes", "more"),
            chatHeaderShortcuts(saved, native = true, files = false))
        assertEquals(listOf("files", "terminal", "more"),
            chatHeaderShortcuts(saved, native = false, notes = false))
    }

    private val root = Conversation(id = "root")

    @Test
    fun waitingOverridesRunningAndIdleWorkersStayInHistoryOnly() {
        val idle = Conversation(id = "idle")
        val running = Conversation(id = "running", isRunning = true)
        val waiting = running.copy(id = "question")
        val session = WorkerSession(root.id, listOf(idle, running, waiting), true,
            emptySet(), null, setOf(waiting.id))
        assertEquals(listOf(running, waiting), session.activeWorkers)
        assertEquals(false, session.busy(waiting))
        assertEquals(idle, session.byId[idle.id])
    }

    @Test
    fun validNativeParentWinsAndOnlyDirectChildrenAppear() {
        val child = Conversation(id = "child", parentConversationId = root.id)
        val nested = Conversation(id = "nested", parentConversationId = child.id)
        val links = mapOf(child.id to nested.id, nested.id to root.id)
        assertEquals(
            listOf(child),
            sessionWorkers(root.id, listOf(root, child, nested), links, emptySet())
        )
    }

    @Test
    fun summonsRecoverMissingAndSelfParentsAcrossHarnesses() {
        val child = Conversation(id = "worker", agent = AgentKind.CODEX, parentConversationId = "gone")
        val self = Conversation(id = "self", parentConversationId = "self")
        val latest = child.copy(isRunning = true)
        val chats = listOf(root, child, self, latest)
        assertEquals(
            listOf(latest, self),
            sessionWorkers(root.id, chats, chats.associate { it.id to root.id }, emptySet())
        )
    }

    @Test
    fun excludesArchivedTrashedAndUnrelatedChats() {
        val chats = listOf(
            root,
            Conversation(id = "archive", archived = true, parentConversationId = root.id),
            Conversation(id = "trash"),
            Conversation(id = "other")
        )
        assertEquals(
            emptyList<Conversation>(),
            sessionWorkers(root.id, chats, mapOf("trash" to root.id), setOf("trash"))
        )
    }
}

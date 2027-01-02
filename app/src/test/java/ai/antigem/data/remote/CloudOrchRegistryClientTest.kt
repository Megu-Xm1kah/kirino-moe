package ai.antigem.data.remote

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cloud orchestration registry merge's ownership rules (pure: no network, no Android).
 *
 * What runs here: which registry chats are added, which rows are refreshed/removed, and the rule that
 * a row this merge does not own is never touched. What cannot run here: the HTTP pull itself
 * ([CloudOrchRegistryClient.snapshot]) - it needs a bridge.
 */
class CloudOrchRegistryClientTest {
    private var remote = RegistryTarget("http://box-a:4196", "token", "")
    private val client = CloudOrchRegistryClient(remote = { remote })

    @Test fun sameHostSwitchDiscardsSuspendedPullBeforeInboxMergeOrPin() = runBlocking {
        val url = "http://shared:4196"
        val origin = RegistryTarget(url, "token", "a")
        remote = origin
        val started = CompletableDeferred<RegistryTarget>()
        val response = CompletableDeferred<CloudOrchSnapshot>()
        val pins = mutableListOf<Pair<String, String>>()
        var rows = emptyList<Conversation>()
        var merges = 0
        val merge: (List<RegistryChat>, RegistryTarget) -> Unit = { registry, target ->
            merges++
            rows = client.mergeConversations(rows, registry, target = target,
                pin = { pins.add(it.id to target.key) })
        }
        val pull = launch {
            client.pullOnce(fetch = {
                started.complete(it)
                response.await()
            }, mergeRegistry = merge)
        }
        assertSame(origin, started.await())
        remote = RegistryTarget(url, "token", "b")
        val stale = listOf(chat("old", agent = "agy"))
        response.complete(CloudOrchSnapshot(registry = stale, inbox = listOf(inbox("old"))))
        pull.join()
        assertTrue(client.inbox.value.isEmpty())
        assertEquals(0, merges)
        assertTrue(client.mergeConversations(rows, stale, target = origin, pin = { error("stale pin") }).isEmpty())
        client.pullOnce(fetch = {
            CloudOrchSnapshot(registry = listOf(chat("new", agent = "agy")))
        }, mergeRegistry = merge)
        assertEquals(listOf("new" to "b@$url"), pins)
        assertEquals(listOf("new"), rows.map { it.id })
    }

    private fun chat(
        id: String,
        agent: String = "dsh",
        state: String = "idle",
        title: String = "Chat $id",
        parent: String = "",
        model: String = "m1",
        workspace: String = "/data/workspace/x",
        updatedAt: Long = 1_766_000_000_000L
    ) = RegistryChat(
        id = id, agent = agent, workspace = workspace, parent = parent,
        title = title, state = state, updatedAt = updatedAt, model = model
    )

    private fun inbox(id: String, acked: Boolean = false, createdAt: Long = 1_766_000_000_000L) =
        InboxEntry(id = id, chatId = "c1", parent = "p1", kind = "finished", summary = "done", createdAt = createdAt, acked = acked)

    @Test
    fun addsAnUnknownRegistryChatOnce() {
        val first = client.mergeConversations(emptyList(), listOf(chat("c1")))
        assertEquals(1, first.size)
        // the same snapshot again changes nothing: same list instance, no duplicate
        assertSame(first, client.mergeConversations(first, listOf(chat("c1"))))
        assertEquals(1, client.mergeConversations(first, listOf(chat("c1"))).size)
    }

    @Test
    fun refreshesRowsItOwnsFromTheSnapshot() {
        val running = client.mergeConversations(emptyList(), listOf(chat("c1", state = "running")))
        assertTrue(running.single().isRunning)

        // a finished chat must stop reading as running, or the app thinks work goes on forever
        val idle = client.mergeConversations(
            running, listOf(chat("c1", state = "idle", title = "Renamed", model = "m2", updatedAt = 1_766_000_100_000L))
        )
        val row = idle.single()
        assertFalse(row.isRunning)
        assertFalse(row.hasActivity)
        assertEquals("Renamed", row.title)
        assertEquals("m2", row.modelId)
        assertEquals(1_766_000_100_000L, row.updatedAt)
    }

    @Test
    fun removesAnOwnedRowWhenItsRecordLeavesTheSnapshot() {
        val listed = client.mergeConversations(emptyList(), listOf(chat("c1"), chat("c2")))
        assertEquals(2, listed.size)
        val merged = client.mergeConversations(listed, listOf(chat("c2")))
        assertEquals(listOf("c2"), merged.map { it.id })
        assertEquals(listOf("c2"), client.mergeConversations(merged, listOf(chat("c2"))).map { it.id })
    }

    @Test
    fun neverTouchesRowsItDoesNotOwn() {
        val live = Conversation(id = "c1", title = "Live copy", agent = AgentKind.DSH)
        val merged = client.mergeConversations(listOf(live), listOf(chat("c1", title = "Registry copy")))
        assertSame(live, merged.single())
        assertEquals("Live copy", merged.single().title)
    }

    @Test
    fun fillsOnlyAMissingParentOnForeignRows() {
        val live = Conversation(id = "c1", title = "Live copy", agent = AgentKind.DSH)
        val merged = client.mergeConversations(listOf(live), listOf(chat("c1", parent = "p1"))).single()
        assertEquals("p1", merged.parentConversationId)
        assertEquals("subagent", merged.subagentRole)
        assertEquals(1, merged.nestingDepth)
        // an existing parent is never replaced
        val parented = merged.copy(parentConversationId = "p0")
        assertSame(parented, client.mergeConversations(listOf(parented), listOf(chat("c1", parent = "p1"))).single())
    }

    @Test
    fun skipsChatsAnotherBackendLists() {
        val ownedElsewhere: (String) -> Boolean = { it == "c1" }
        assertEquals(emptyList<Conversation>(), client.mergeConversations(emptyList(), listOf(chat("c1")), ownedElsewhere))

        // a row this merge owns goes away once its real backend starts listing it
        val mine = client.mergeConversations(emptyList(), listOf(chat("c2")))
        assertEquals(emptyList<Conversation>(), client.mergeConversations(mine, listOf(chat("c2")), isOwnedElsewhere = { it == "c2" }))
    }

    @Test
    fun dropsMergedRowsWhenTheBridgeHostChanges() {
        val old = client.mergeConversations(emptyList(), listOf(chat("c1")))
        assertEquals(1, old.size)

        // the active box switched: the old host's merged rows are not this host's chats
        remote = RegistryTarget("http://box-b:4196", "token", "")
        assertEquals(emptyList<Conversation>(), client.mergeConversations(old, emptyList()))
    }

    @Test
    fun doesNotResurrectARowDeletedInTheApp() {
        val listed = client.mergeConversations(emptyList(), listOf(chat("c1")))
        assertEquals(1, listed.size)
        // the user deleted it: the daemon still lists it, but it must not come back
        assertEquals(emptyList<Conversation>(), client.mergeConversations(emptyList(), listOf(chat("c1"))))
    }

    @Test
    fun skipsAgentNamesItDoesNotKnow() {
        assertEquals(emptyList<Conversation>(), client.mergeConversations(emptyList(), listOf(chat("c1", agent = "mystery"))))
    }

    @Test
    fun mapsKnownAgentNames() {
        val rows = client.mergeConversations(
            emptyList(),
            listOf(chat("a", agent = "agy"), chat("b", agent = "claude"), chat("c", agent = "opencode"),
                chat("d", agent = "codex"), chat("e", agent = "dsh"))
        )
        assertEquals(
            listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH),
            rows.sortedBy { it.id }.map { it.agent }
        )
    }

    @Test
    fun inboxIsTheSnapshotsUnackedListNotAnAccumulation() {
        client.storeInbox(listOf(inbox("cb_1"), inbox("cb_2")))
        assertEquals(listOf("cb_1", "cb_2"), client.inbox.value.map { it.id })

        // a later snapshot replaces it: an entry the daemon no longer sends does not linger
        client.storeInbox(listOf(inbox("cb_2")))
        assertEquals(listOf("cb_2"), client.inbox.value.map { it.id })

        // acked entries are never held
        client.storeInbox(listOf(inbox("cb_3", acked = true)))
        assertTrue(client.inbox.value.isEmpty())

        // newest first, deduped
        client.storeInbox(listOf(inbox("cb_4", createdAt = 10), inbox("cb_5", createdAt = 20), inbox("cb_4", createdAt = 10)))
        assertEquals(listOf("cb_5", "cb_4"), client.inbox.value.map { it.id })
    }

    @Test
    fun newRowsCarryTheRegistryTreeAndState() {
        val row = client.mergeConversations(
            emptyList(),
            listOf(chat("child", state = "waiting", parent = "parent", updatedAt = 1_766_000_200_000L))
        ).single()
        assertEquals("parent", row.parentConversationId)
        assertEquals("subagent", row.subagentRole)
        assertEquals(1, row.nestingDepth)
        assertTrue(row.isRunning)
        assertTrue(row.notFullyIdle)
        assertEquals(1_766_000_200_000L, row.updatedAt)
        assertEquals("file:///data/workspace/x", row.workspaceUri)
    }

    @Test
    fun nestsAChildUnderAParentThatIsListedWithoutTouchingTheParent() {
        val parent = Conversation(id = "p1", title = "Parent", agent = AgentKind.DSH)
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", title = "Registry parent"))
        val merged = client.mergeConversations(listOf(parent), snapshot)
        assertEquals(2, merged.size)
        // the parent is a real backend's row: only the child is added
        assertSame(parent, merged.single { it.id == "p1" })
        val child = merged.single { it.id == "c1" }
        assertEquals("p1", child.parentConversationId)
        assertEquals("subagent", child.subagentRole)
        assertEquals(1, child.nestingDepth)
        // a second pull changes nothing: same list instance, no duplicate
        assertSame(merged, client.mergeConversations(merged, snapshot))
    }

    @Test
    fun addsAKnownParentOnceWhenNoBackendListsIt() {
        // the parent's agent is one the app does not know, so it gets no full row of its own
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery", title = "Parent"))
        val first = client.mergeConversations(emptyList(), snapshot)
        assertEquals(listOf("c1", "p1"), first.map { it.id }.sorted())
        val placeholder = first.single { it.id == "p1" }
        // the placeholder takes the child's agent so both show under the same filter
        assertEquals(AgentKind.DSH, placeholder.agent)
        assertEquals("Parent", placeholder.title)
        // one row, not one per merge
        assertSame(first, client.mergeConversations(first, snapshot))
        assertEquals(2, client.mergeConversations(first, snapshot).size)
        // once the parent's agent is known, its row follows the record (still one row)
        val known = client.mergeConversations(
            first, listOf(chat("c1", parent = "p1"), chat("p1", agent = "opencode", title = "Parent"))
        )
        assertEquals(2, known.size)
        assertEquals(AgentKind.OPENCODE, known.single { it.id == "p1" }.agent)
    }

    @Test
    fun removesTheParentPlaceholderWithItsRecord() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery"))
        val first = client.mergeConversations(emptyList(), snapshot)
        assertEquals(2, first.size)
        // the record leaves the snapshot: the placeholder is owned, so it goes too
        assertEquals(listOf("c1"), client.mergeConversations(first, listOf(chat("c1", parent = "p1"))).map { it.id })
    }

    @Test
    fun doesNotResurrectAParentPlaceholderDeletedInTheApp() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery"))
        val first = client.mergeConversations(emptyList(), snapshot)
        val withoutParent = first.filterNot { it.id == "p1" }
        // the user deleted the placeholder: the child record still names it, but it must not come back
        assertEquals(listOf("c1"), client.mergeConversations(withoutParent, snapshot).map { it.id })
        // ... not on the next pull either, while the daemon still lists it
        val merged = client.mergeConversations(withoutParent, snapshot)
        assertEquals(listOf("c1"), client.mergeConversations(merged, snapshot).map { it.id })
    }

    @Test
    fun doesNotAddAParentAnotherBackendLists() {
        // the real backend owns the parent row: the merge never shadows it with a placeholder
        val merged = client.mergeConversations(
            emptyList(),
            listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery")),
            isOwnedElsewhere = { it == "p1" }
        )
        assertEquals(listOf("c1"), merged.map { it.id })
    }

    @Test
    fun doesNotAddAParentForAChildAnotherBackendOwns() {
        // c1 is a real backend's row: this merge does not own it, so it does not resurrect p1 from it
        val foreign = Conversation(id = "c1", parentConversationId = "p1", agent = AgentKind.OPENCODE)
        val merged = client.mergeConversations(
            listOf(foreign),
            listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery")),
            isOwnedElsewhere = { it == "c1" }
        )
        assertEquals(listOf("c1"), merged.map { it.id })
    }

    @Test
    fun doesNotCloseAParentCycle() {
        // p1's record names p2 as its parent and p2's names p1: a placeholder for p1 would close the loop
        val merged = client.mergeConversations(
            emptyList(),
            listOf(
                chat("c1", parent = "p1"),
                chat("p1", agent = "mystery", parent = "p2"),
                chat("p2", agent = "mystery", parent = "p1")
            )
        )
        assertEquals(listOf("c1"), merged.map { it.id })
    }

    @Test
    fun dropsAPlaceholderWhenItsLastChildGoes() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery"))
        val first = client.mergeConversations(emptyList(), snapshot)
        assertEquals(2, first.size)
        // the child record leaves, the parent record stays: nothing nests under the placeholder any more
        val after = client.mergeConversations(first, listOf(chat("p1", agent = "mystery")))
        assertTrue(after.isEmpty())
        // and it is not re-added as a plain row while its agent still maps to nothing
        assertTrue(client.mergeConversations(after, listOf(chat("p1", agent = "mystery"))).isEmpty())
    }

    @Test
    fun dropsPlaceholdersWhenTheBridgeHostChanges() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery"))
        val old = client.mergeConversations(emptyList(), snapshot)
        assertEquals(2, old.size)
        remote = RegistryTarget("http://box-b:4196", "token", "")
        assertTrue(client.mergeConversations(old, emptyList()).isEmpty())
    }

    @Test
    fun pinsAPlaceholderAndMovesItsPinWhenItsAgentChanges() {
        val pinned = mutableSetOf<String>()
        val unpinned = mutableSetOf<String>()
        val pin: (Conversation) -> Unit = { pinned += it.id }
        val unpin: (String) -> Unit = { unpinned += it }
        val first = client.mergeConversations(
            emptyList(),
            listOf(chat("c1", parent = "p1", agent = "opencode"), chat("p1", agent = "mystery")),
            pin = pin, unpin = unpin
        )
        assertEquals(setOf("c1", "p1"), pinned)
        // the child is dsh now: the placeholder follows it, so its old pin is dropped and replaced
        val second = client.mergeConversations(
            first,
            listOf(chat("c1", parent = "p1", agent = "dsh"), chat("p1", agent = "mystery")),
            pin = pin, unpin = unpin
        )
        assertTrue("p1" in unpinned)
        unpinned.clear()
        // the placeholder is dropped: its pin goes with it
        client.mergeConversations(second, listOf(chat("p1", agent = "mystery")), pin = pin, unpin = unpin)
        assertTrue("p1" in unpinned)
    }

    @Test
    fun relinquishesAPlaceholderTheHubRunsOrStops() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery", state = "running"))
        val first = client.mergeConversations(emptyList(), snapshot)
        assertTrue(first.single { it.id == "p1" }.isRunning)
        // the hub resets the running state on its own instance: a daemon-owned change, so its row now
        val hub = first.single { it.id == "p1" }.copy(isRunning = false, hasActivity = false)
        val withHub = first.map { if (it.id == "p1") hub else it }
        val merged = client.mergeConversations(withHub, snapshot)
        assertSame(hub, merged.single { it.id == "p1" })
        // ... and it stays when the record leaves: it is not this merge's row
        assertSame(hub, client.mergeConversations(merged, listOf(chat("c1", parent = "p1"))).single { it.id == "p1" })
    }

    @Test
    fun keepsAPlaceholderCopiedForARenameOrModelPick() {
        val first = client.mergeConversations(
            emptyList(), listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery", state = "idle"))
        )
        // the app renames it and picks a model on a copy: user-editable fields only, so an edit, not a takeover
        val edited = first.map { if (it.id == "p1") it.copy(title = "My name", modelId = "picked") else it }
        val merged = client.mergeConversations(
            edited, listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery", state = "running"))
        )
        // still owned: the daemon's running state is applied ...
        assertTrue(merged.single { it.id == "p1" }.isRunning)
        // ... and the row is still removed with its record (a relinquished row would stay)
        assertEquals(listOf("c1"), client.mergeConversations(merged, listOf(chat("c1", parent = "p1"))).map { it.id })
    }

    @Test
    fun promotesAPlaceholderWhenItsRecordAgentBecomesKnown() {
        val first = client.mergeConversations(emptyList(), listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery")))
        assertEquals(2, first.size)
        // the record's agent now maps: the placeholder is promoted to a normal owned row, in place
        val known = client.mergeConversations(first, listOf(chat("c1", parent = "p1"), chat("p1", agent = "opencode")))
        assertEquals(AgentKind.OPENCODE, known.single { it.id == "p1" }.agent)
        // its last child leaves: the row stays (a still-placeholder row would be dropped for one pull)
        assertEquals(listOf("p1"), client.mergeConversations(known, listOf(chat("p1", agent = "opencode"))).map { it.id })
    }

    @Test
    fun relinquishesAPlaceholderTheHubLists() {
        val snapshot = listOf(chat("c1", parent = "p1"), chat("p1", agent = "mystery"))
        val first = client.mergeConversations(emptyList(), snapshot)
        // the AGY hub lists the same chat as its own row instance
        val hub = Conversation(id = "p1", title = "Hub copy", agent = AgentKind.AGY)
        val withHub = first.map { if (it.id == "p1") hub else it }
        val merged = client.mergeConversations(withHub, snapshot)
        assertSame(hub, merged.single { it.id == "p1" })
        // its record leaves: the hub's row is not this merge's to remove
        assertSame(hub, client.mergeConversations(merged, listOf(chat("c1", parent = "p1"))).single { it.id == "p1" })
    }

    @Test
    fun keepsUserEditsWhileStillFollowingTheDaemon() {
        val first = client.mergeConversations(emptyList(), listOf(chat("c1", state = "running")))
        // the user renames it and picks a model: those are never overwritten by a later pull
        val edited = first.map { it.copy(title = "My name", modelId = "picked") }
        val refreshed = client.mergeConversations(edited, listOf(chat("c1", state = "idle", title = "Daemon name", model = "m2")))
        val row = refreshed.single()
        assertEquals("My name", row.title)
        assertEquals("picked", row.modelId)
        // ... while daemon-owned fields still follow
        assertFalse(row.isRunning)
        // and the rename survives the next pull too (the daemon view is tracked, not the user's row)
        assertEquals("My name", client.mergeConversations(refreshed, listOf(chat("c1", state = "idle", title = "Daemon name"))).single().title)
    }

    @Test
    fun refreshesTheWorkspaceAndAgentOfOwnedRows() {
        val row = client.mergeConversations(emptyList(), listOf(chat("c1", agent = "dsh"))).single()
        val refreshed = client.mergeConversations(
            listOf(row), listOf(chat("c1", agent = "opencode", workspace = "/data/workspace/y"))
        ).single()
        assertEquals(AgentKind.OPENCODE, refreshed.agent)
        assertEquals("file:///data/workspace/y", refreshed.workspaceUri)
    }

    @Test
    fun pinsMergedIdsAndUnpinsWhenTheyGo() {
        val pinned = mutableSetOf<String>()
        val unpinned = mutableSetOf<String>()
        val rows = client.mergeConversations(emptyList(), listOf(chat("c1")), pin = { pinned += it.id }, unpin = { unpinned += it })
        assertEquals(setOf("c1"), pinned)
        assertEquals(emptySet<String>(), unpinned)

        // the record is gone: its pin goes too
        client.mergeConversations(rows, emptyList(), pin = { pinned += it.id }, unpin = { unpinned += it })
        assertEquals(setOf("c1"), unpinned)

        // a row the real backend lists keeps its pin: that pin is its own
        val other = client.mergeConversations(emptyList(), listOf(chat("c2")))
        client.mergeConversations(other, listOf(chat("c2")), isOwnedElsewhere = { it == "c2" }, unpin = { unpinned += it })
        assertFalse("c2" in unpinned)
    }

    @Test
    fun forgottenIsSharedSoANewProcessDoesNotResurrect() {
        val persisted = HashSet<String>()
        val first = CloudOrchRegistryClient(remote = { remote }, forgotten = persisted)
        val listed = first.mergeConversations(emptyList(), listOf(chat("c1")))
        assertEquals(1, listed.size)
        // the user deleted it in the app
        assertEquals(emptyList<Conversation>(), first.mergeConversations(emptyList(), listOf(chat("c1"))))
        assertTrue("c1" in persisted)
        // a new process loads the same persisted set: the daemon record does not bring it back
        val next = CloudOrchRegistryClient(remote = { remote }, forgotten = persisted)
        assertEquals(emptyList<Conversation>(), next.mergeConversations(emptyList(), listOf(chat("c1"))))
    }

    @Test
    fun anEmptyRegistryChangesNothing() {
        val existing = listOf(Conversation(id = "x", title = "x"))
        assertSame(existing, client.mergeConversations(existing, emptyList()))
        assertTrue(client.inbox.value.isEmpty())
    }
}

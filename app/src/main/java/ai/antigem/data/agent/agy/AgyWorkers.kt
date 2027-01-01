package ai.antigem.data.agent.agy

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.preferences.SummonedChatLinks
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.AiModel
import ai.antigem.ui.chat.ChatViewModel
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

// A false result selects the ordinary immediate path. Refusal must never fall through to it.
internal inline fun queueAgyIfNeeded(
    busy: Boolean, pending: Boolean, box: Boolean,
    noinline onQueued: ((String) -> Unit)?, enqueue: () -> String
): Boolean {
    if (!busy && (onQueued == null || !pending)) return false
    checkNotNull(onQueued) { "AGY is busy. Wait for the turn to finish." }
    check(!box) { "Busy cloud AGY chats do not support queueing." }
    onQueued(enqueue())
    return true
}

internal fun agyUsageMatches(email: String, account: String) =
    email.isNotBlank() && email.trim().equals(account.trim(), ignoreCase = true)

internal fun agyModelId(model: String, effort: String, catalog: List<AiModel>): String {
    if (model.isBlank() || effort.isBlank()) return model
    val base = catalog.firstOrNull { it.id == model }?.groupKey?.ifBlank { model } ?: model
    return catalog.singleOrNull { it.groupKey == base && it.levelKey == effort }?.id ?: base
}

internal data class WorkerStatus(
    val state: String, val pending: List<AgyRemotePermission>, val updatedAt: Long = 0,
    val model: String = "", val effort: String = ""
) {
    val busy get() = state == "running" || state == "waiting"
}

internal fun workerStatus(id: String, status: AgyRemoteSessionStatus?, permissions: List<AgyRemotePermission>): WorkerStatus {
    check(status != null && status.id == id && status.state in setOf("running", "waiting", "idle", "error")) {
        "Missing or invalid AGY session status"
    }
    check(permissions.all { it.session_id == id && it.key.isNotBlank() }) { "Invalid AGY permission identity" }
    return WorkerStatus(if (permissions.isEmpty()) status.state else "waiting", permissions, status.updated_at,
        status.model, status.effort)
}

internal fun AgyRemotePermission.once(approve: Boolean): String {
    return (if (approve) allowOption() else rejectOption())?.optionId
        ?: if (approve) error("AGY did not offer one-time approval") else "cancelled"
}

/** Consecutive refresh failures after which a watch poller gives up (~4 min at the retry delay). */
internal class WatchFailures {
    private var count = 0
    fun retry() = ++count < 20
    fun reset() { count = 0 }
}

internal fun AcpTranscript.workerHistory(id: String, history: List<AgyRemoteMessage>, tail: List<ChatMessage>) =
    restoreAcpHistory(id, history, tail, historyBefore)

/** Independent of the shared screen store. A host switch invalidates in-flight observations. */
internal class AgyWorkers(private val vm: ChatViewModel, private val scope: CoroutineScope) {
    private data class Target(val box: Boolean, val host: String, val id: String)
    private fun target(id: String, box: Boolean = vm.remoteAgyBackend.isBoxChat(id)) =
        Target(box, if (box) vm.dshPrefs.remoteUrl.value else AuthPreferences.currentBridgeHttpUrl, id)

    private fun Target.owner() = if (box) vm.remoteAgyBackend.modelOwner() else vm.agyBackend.modelOwner()

    private fun writableTarget(id: String) = target(id).also {
        check(it.box || !vm.agyBackend.isSavedHistory(id)) { "Saved AGY history is read-only" }
    }

    private fun Target.client(): RemoteAgyClient {
        check(this == target(id, box)) { "AGY host changed" }
        if (box && id.isNotBlank()) return vm.remoteAgyBackend.boxConnection(id, host)
        return (if (box) vm.remoteAgyBackend.client else vm.agyBackend.client).pinned(host)
    }

    private val states = ConcurrentHashMap<Target, WorkerStatus>()
    private val watching = ConcurrentHashMap.newKeySet<Target>()
    private val active = vm.getApplication<android.app.Application>()
        .getSharedPreferences("agy_active_workers", android.content.Context.MODE_PRIVATE)

    // Reattach only previously active sessions listed by the same host. Never replay a prompt.
    fun recover(id: String) {
        if (!vm.remoteAgyBackend.isBoxChat(id) && vm.agyBackend.isSavedHistory(id)) return
        val t = target(id)
        if (t !in watching && active.getBoolean(t.toString(), false)) watch(t)
    }
    fun cached(id: String) = states[target(id)]
    fun model(id: String) = if (vm.remoteAgyBackend.isBoxChat(id))
        vm.remoteAgyBackend.conversations.value.find { it.id == id }?.modelId.orEmpty()
    else vm.agyBackend.modelOfChat(id)

    private fun publish(t: Target, state: WorkerStatus) {
        check(t == target(t.id)) { "AGY session target changed" }
        ai.antigem.data.attention.AttentionHub.onAcpPermissions(t.id, state.pending)
        if (states.put(t, state)?.busy != state.busy) {
            val edit = active.edit()
            if (state.busy) edit.putBoolean(t.toString(), true) else edit.remove(t.toString())
            edit.apply()
        }
        if (t.box) vm.remoteAgyBackend.workerState(t.id, state.busy)
        else vm.agyBackend.recordBusy(t.id, state.busy)
    }

    private suspend fun refresh(t: Target): WorkerStatus {
        val owner = t.owner()
        val (status, pending) = t.client().session(t.id).getOrThrow()
        val state = workerStatus(t.id, status, pending)
        check(t == target(t.id) && owner == t.owner()) { "AGY session target changed" }
        val catalog = if (t.box) vm.remoteAgyBackend.availableModels else vm.agyBackend.availableModels
        return state.copy(model = agyModelId(state.model, state.effort, catalog.value)).also { publish(t, it) }
    }

    suspend fun status(id: String): WorkerStatus {
        val t = target(id)
        return refresh(t).also { if (it.busy) watch(t) }
    }

    private fun watch(t: Target) {
        if (!watching.add(t)) return
        scope.launch {
            try {
                val failures = WatchFailures()
                while (isActive && t == target(t.id)) {
                    delay(2000)
                    val state = try {
                        refresh(t)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Bound the retry: a deleted or dead session must not
                        // leak a poller forever. The next status/send re-arms.
                        if (t != target(t.id)) break
                        if (!failures.retry()) {
                            states.remove(t)
                            active.edit().remove(t.toString()).apply()
                            break
                        }
                        delay(10000)
                        continue
                    }
                    failures.reset()
                    if (!state.busy) break
                }
            } finally {
                watching.remove(t)
            }
        }
    }

    suspend fun history(id: String): List<ChatMessage> = withContext(Dispatchers.Default) {
        val t = target(id)
        if (!t.box && vm.agyBackend.isSavedHistory(id)) return@withContext vm.agyBackend.savedHistory(id)
        val transcript = AcpTranscript(id)
        var truncated = false
        var page: AcpPage
        do {
            ensureActive()
            val after = transcript.next
            page = t.client().events(id, after, 0)
            transcript.applyPage(page)
            check(!page.more || page.reset || transcript.next > after) { "AGY replay stalled" }
            truncated = page.truncated || (!page.reset && truncated)
        } while (page.more)
        val tail = transcript.messages(page.busy)
        val rows = if (truncated || tail.isEmpty())
            transcript.workerHistory(id, t.client().messages(id).getOrThrow(), tail) else tail
        check(t == target(id)) { "AGY session target changed" }
        rows
    }

    suspend fun create(box: Boolean, path: String, title: String, model: String, effort: String, parent: String): String {
        val t = target("", box)
        val owner = t.owner()
        val client = t.client()
        val session = client.newSession(path, title, model, effort, parent).getOrThrow()
        // Check the host against the captured target before registering: on a
        // switch the created session is closed on its own host, not orphaned.
        val now = target("", box)
        if (t.box != now.box || t.host != now.host) {
            if (session.id.isNotBlank() && session.id != parent) client.close(session.id).getOrThrow()
            error("AGY host changed")
        }
        check(owner == now.owner()) { "AGY account or session changed" }
        register(session, box, parent, client.boxKey)
        return session.id
    }

    private suspend fun register(session: AgyRemoteSession, box: Boolean, parent: String, key: String) {
        val id = session.id
        check(id != parent && (if (box) !vm.agyBackend.ownsLocal(id) else !vm.remoteAgyBackend.isBoxChat(id))) {
            "Conflicting AGY session ID $id"
        }
        if (box) vm.remoteAgyBackend.registerWorker(session, key) else vm.agyBackend.registerWorker(session)
        if (parent.isNotBlank()) {
            SummonedChatLinks.init(vm.getApplication())
            SummonedChatLinks.link(parent, id)
        }
    }

    suspend fun fork(id: String): String {
        val t = writableTarget(id)
        val client = t.client()
        val child = client.forkSession(id).getOrThrow()
        if (t != target(id)) {
            if (child.isNotBlank() && child != id) client.close(child).getOrThrow()
            error("AGY host changed")
        }
        register(AgyRemoteSession(id = child), t.box, id, client.boxKey)
        if (t.box) vm.remoteAgyBackend.refreshSessions() else vm.agyBackend.syncAgyConversations()
        return child
    }

    suspend fun send(id: String, prompt: String, files: List<ChatAttachment>,
                     onQueued: ((String) -> Unit)? = null, callback: AgyQueueCallback? = null,
                     allowed: () -> Boolean = { true }) {
        val t = writableTarget(id)
        check(callback == null || !t.box) { "AGY callback host changed" }
        val generation = vm.agyBackend.queueGeneration(t.host, id)
        val busy = refresh(t).busy
        val pending = onQueued != null && !t.box && vm.agyBackend.hasQueued(t.host, id)
        val queued = queueAgyIfNeeded(busy, pending, t.box, onQueued) {
            val turn = callback?.let {
                val connection = t.client()
                val ticket = try {
                    connection.ticket(id)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    error("Cannot queue reply_to: phone AGY turn receipts unavailable. Update the bridge or omit reply_to.")
                }
                AgyQueuedTurn(ticket.scope, it.bind(connection)).also { bound -> check(bound.valid()) }
            }
            currentCoroutineContext().ensureActive()
            check(t == writableTarget(id)) { "AGY session target changed" }
            vm.agyBackend.queueWorker(t.host, id, prompt, files, turn, generation)
        }
        if (queued) return
        val client = t.client()
        if (callback != null && !t.box) {
            val ticket = client.ticket(id)
            val turn = AgyQueuedTurn(ticket.scope, callback.bind(client))
            fun valid() = turn.valid() && t == writableTarget(id) &&
                generation == vm.agyBackend.queueGeneration(t.host, id)
            val delivery = turn.listener.start(null)
            val receipt = client.trackedPrompt(ticket, prompt, files, ::valid)
            vm.agyBackend.observeTurn(client, receipt, turn, delivery, ::valid)
        } else client.prompt(id, prompt, files) {
            allowed() && t == target(id) && (!t.box || vm.remoteAgyBackend.ownsBox(id, client.boxKey))
        }.getOrThrow()
        publish(t, WorkerStatus("running", emptyList()))
        watch(t)
    }

    fun observePhoneAdmission(id: String, host: String) {
        val t = target(id)
        if (t.box || t.host != host) return
        publish(t, WorkerStatus("running", emptyList()))
        watch(t)
    }

    suspend fun cancel(id: String) {
        val t = writableTarget(id)
        if (!t.box) vm.agyBackend.holdQueue(id, t.host)
        t.client().cancel(id).getOrThrow()
        watch(t)
    }

    suspend fun switch(id: String, model: String, effort: String = "") {
        val t = writableTarget(id)
        val owner = t.owner()
        val result = t.client().setModel(id, model, effort).getOrThrow()
        check(t == target(id) && owner == t.owner()) { "AGY session target changed" }
        if (t.box) vm.remoteAgyBackend.workerModel(id,
            agyModelId(result.model, result.effort, vm.remoteAgyBackend.availableModels.value))
        else vm.agyBackend.workerModel(id, result.model, result.effort)
    }

    suspend fun respond(id: String, tool: String, key: String, approve: Boolean): Int {
        val t = writableTarget(id)
        val requests = refresh(t).pending.filter {
            (tool.isBlank() || it.tool == tool) && (key.isBlank() || it.key == key)
        }
        check(requests.isNotEmpty()) { "No matching AGY permission is pending" }
        val answers = requests.map { it.key to it.once(approve) }
        for ((request, option) in answers) t.client().permission(id, request, option).getOrThrow()
        watch(t)
        return answers.size
    }
}

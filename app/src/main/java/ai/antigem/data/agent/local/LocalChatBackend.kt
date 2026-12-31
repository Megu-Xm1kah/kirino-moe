package ai.antigem.data.agent.local

import android.app.Application
import android.util.Log
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.localllm.LocalLlmBridgeClient
import ai.antigem.data.localllm.LocalLlmEngine
import ai.antigem.data.localllm.LocalLlmModel
import ai.antigem.data.localllm.LocalLlm
import ai.antigem.data.localllm.LocalLlmStatus
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.TokenUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import java.util.UUID
import ai.antigem.i18n.L

/** Where the Local agent stands. */
enum class LocalState(private val labelText: () -> String) {
    CHECKING({ L.agent.localChatBackend.checking }),
    READY({ L.agent.localChatBackend.ready }),
    /** The server is not this phone's Termux: the models (downloaded by it) are not reachable. */
    UNAVAILABLE({ L.agent.localChatBackend.termuxModeOnly }),
    OFFLINE({ L.agent.localChatBackend.serverOffline }),
    NO_RUNTIME({ L.agent.localChatBackend.runtimeNotDownloaded }),
    NO_MODEL({ L.agent.localChatBackend.noModelDownloaded });

    val label: String get() = labelText()
}

/**
 * The Local agent: plain chat with an on-device model (LiteRT-LM on the phone's GPU, see LocalLlmEngine). No tools,
 * no app context, no memory: the model reads only the user's system prompt and the chat. Chats are kept on the phone
 * (LocalChatStore). When a chat fills the model's context, older messages are summarized ("compacted") by the model
 * itself, by hand or automatically.
 *
 * The bridge only provides the files (runtime and models, Settings → On-device); everything else runs here.
 */
class LocalChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: LocalAgentPreferences = LocalAgentPreferences.get(application)
) : AgentChatBackend {

    override val kind = AgentKind.LOCAL

    private val chats = LocalChatStore(application)
    private val bridge = LocalLlmBridgeClient()

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()
    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()
    private val _conversationError = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()

    private val _state = MutableStateFlow(LocalState.CHECKING)
    val state: StateFlow<LocalState> = _state.asStateFlow()
    private val _status = MutableStateFlow<LocalLlmStatus?>(null)
    /** The bridge's runtime and model list (downloaded or not). */
    val status: StateFlow<LocalLlmStatus?> = _status.asStateFlow()
    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    /** The downloaded models, for the model picker. */
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    private val _selectedModelId = MutableStateFlow(prefs.model.value)
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()

    private val _contextUsed = MutableStateFlow(0)
    /** Tokens the open chat takes in the model's context (after the last answer, or an estimate). */
    val contextUsed: StateFlow<Int> = _contextUsed.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    /** What the agent is doing besides answering ("Compacting the chat…"). */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** The open chat as saved (null: a new chat, nothing sent yet). */
    private var chat: LocalChat? = null
    /** The chat the screen shows; a turn that finishes in another chat only saves. */
    @Volatile private var openId: String? = null
    private var selection = 0L
    private var refresh = 0L
    private var tail: Job? = null

    // Reserve order at submission time, including reads and read-modify-write operations.
    // Inference runs outside this queue so navigation stays available during a turn.
    @Synchronized private fun <T> disk(id: String? = null, action: () -> T): Deferred<Result<T>> {
        val previous = tail
        return backendScope.async(Dispatchers.IO) {
            previous?.join()
            runCatching(action).onFailure { error ->
                Log.w(TAG, "Local chat storage failed", error)
                if (id != null) active(id) { _conversationError.value = error.message ?: L.agent.localChatBackend.theModelFailed }
            }
        }.also { tail = it }
    }

    @Synchronized private fun active(id: String, action: () -> Unit) {
        if (openId == id && localConversation()?.id == id) action()
    }

    private fun currentChat() = chat?.takeIf { it.id == localConversation()?.id && it.id == openId }
    /** The answer being written: shown while it streams (only in its own chat). */
    @Volatile private var live: ChatMessage? = null
    /** The chat whose answer (or compaction) is running; the engine does one at a time. */
    @Volatile private var streamingId: String? = null

    /** "Working" (Stop button, spinner) only for the chat on screen, like the other agents. */
    private fun syncStreaming() {
        _isStreaming.value = streamingId != null && streamingId == openId
    }

    fun selectedModel(): LocalLlmModel? = _status.value?.models?.firstOrNull { it.id == _selectedModelId.value && it.installed }

    // ------------------------------------------------------------------ lifecycle

    override fun start() {
        reloadList()
        refreshModels()
    }

    override fun stop() {
        stopStreaming()
    }

    /** Leaves the chat on screen (another agent's chat opens). */
    @Synchronized override fun detach() {
        selection++
        _contextUsed.value = 0
        openId = null
        chat = null
        syncStreaming()
        _isLoadingConversation.value = false
        _messages.value = emptyList()
        _conversationError.value = null
        _notice.value = null
    }

    @Synchronized private fun reloadList() {
        val request = ++refresh
        disk {
            if (synchronized(this) { request != refresh }) return@disk
            val list = chats.list().map { it.toConversation() }
            synchronized(this) { if (request == refresh) _conversations.value = list }
        }
    }

    private fun LocalChat.toConversation() = Conversation(
        id = id, title = title, modelId = modelId, sessionId = id, createdAt = createdAt, updatedAt = updatedAt,
        agent = AgentKind.LOCAL, archived = archived
    )

    /** Asks the bridge which models are downloaded. */
    fun refreshModels() {
        backendScope.launch(Dispatchers.IO) {
            if (!LocalLlm.availableHere(application)) {
                _state.value = LocalState.UNAVAILABLE
                return@launch
            }
            _isRefreshingModels.value = true
            bridge.status()
                .onSuccess { s ->
                    _status.value = s
                    val installed = s.models.filter { it.installed }
                    _availableModels.value = installed.map { m ->
                        AiModel(
                            id = m.id, displayName = m.name, description = m.description.orEmpty(),
                            supportsThinking = m.thinking, supportsImages = m.images, contextLimit = m.context
                        )
                    }
                    if (installed.none { it.id == _selectedModelId.value }) {
                        (installed.firstOrNull { it.id == prefs.model.value } ?: installed.firstOrNull())?.let { _selectedModelId.value = it.id }
                    }
                    _state.value = when {
                        !s.runtime.installed -> LocalState.NO_RUNTIME
                        installed.isEmpty() -> LocalState.NO_MODEL
                        else -> LocalState.READY
                    }
                }
                .onFailure {
                    if (_status.value == null) _state.value = LocalState.OFFLINE
                    Log.w(TAG, "status failed: ${it.message}")
                }
            _isRefreshingModels.value = false
        }
    }

    // ------------------------------------------------------------------ chats

    @Synchronized override fun startNewChat() {
        selection++
        val id = NEW_PREFIX + UUID.randomUUID()
        chat = null
        openId = id
        _selectedModelId.value = prefs.model.value.takeIf { p -> _availableModels.value.any { it.id == p } }
            ?: _availableModels.value.firstOrNull()?.id ?: _selectedModelId.value
        store.currentConversation.value = Conversation(id = id, title = "New Chat", modelId = _selectedModelId.value, sessionId = id, agent = AgentKind.LOCAL)
        syncStreaming()
        _isLoadingConversation.value = false
        _messages.value = emptyList()
        _contextUsed.value = 0
        _conversationError.value = null
        _notice.value = null
        if (_status.value == null) refreshModels()
    }

    @Synchronized override fun selectConversation(id: String) {
        val request = ++selection
        // the chat on screen changes now: never the previous chat's messages while this one loads
        openId = id
        chat = null
        _messages.value = emptyList()
        _contextUsed.value = 0
        _conversationError.value = null
        _notice.value = null
        _isLoadingConversation.value = true
        (_conversations.value.find { it.id == id } ?: Conversation(
            id = id, title = "", modelId = "", sessionId = id, agent = AgentKind.LOCAL
        )).let { conv ->
            store.currentConversation.value = conv
            if (conv.modelId.isNotBlank()) _selectedModelId.value = conv.modelId
        }
        syncStreaming()
        disk(id) {
            ai.antigem.ui.chat.ChatPerf.mark("request", "read file", id)
            val c = chats.load(id)
            ai.antigem.ui.chat.ChatPerf.mark("history applied", "read + decoded, messages=${c?.messages?.size}", id)
            active(id) {
                if (request != selection) return@active
                if (c == null) {
                    startNewChat()
                    return@active
                }
                chat = c
                store.currentConversation.value = c.toConversation()
                if (c.modelId.isNotBlank()) _selectedModelId.value = c.modelId
                _contextUsed.value = c.lastTokens.takeIf { it > 0 } ?: estimate(c)
                emit()
                _isLoadingConversation.value = false
            }
        }
    }

    @Synchronized override fun deleteConversation(id: String) {
        // never delete a chat while its answer streams: the turn would save the file again at the end and resurrect it
        if (streamingId == id) {
            active(id) { _conversationError.value = L.agent.localChatBackend.waitForTheAnswerToFinish }
            return
        }
        disk(id) {
            chats.delete(id)
            failures.update { it.remove(id) }
            LocalLlmEngine.forget(id)
            reloadList()
        }
        if (openId == id) startNewChat()
    }

    @Synchronized override fun forkConversation(id: String) {
        val request = selection
        disk(id) {
            val src = chats.load(id) ?: return@disk
            try {
            // its own copies of the images: deleting one chat never takes the other's
            val messages = src.messages.map { m ->
                if (m.images.isEmpty()) m else m.copy(images = m.images.mapNotNull { p -> runCatching { java.io.File(p).readBytes() }.getOrNull()?.let { chats.saveImage(it) } })
            }
            val copy = src.copy(id = CHAT_PREFIX + UUID.randomUUID(), title = src.title + " (fork)", createdAt = now(), updatedAt = now(), messages = messages)
            chats.save(copy)
            synchronized(this) { if (selection == request) selectConversation(copy.id) }
            } finally {
                reloadList()
            }
        }
    }

    override fun renameConversation(id: String, title: String) = edit(id) { it.copy(title = title) }

    override fun setArchived(id: String, archived: Boolean) = edit(id) { it.copy(archived = archived) }

    private fun edit(id: String, change: (LocalChat) -> LocalChat) {
        disk(id) {
            val c = chats.load(id) ?: return@disk
            val changed = change(c)
            chats.save(changed)
            active(id) {
                chat = currentChat()?.let(change)
                chat?.let { store.currentConversation.value = it.toConversation() }
            }
            reloadList()
        }
    }

    /** Messages of a chat that is not open (sidebar export / share). */
    suspend fun loadMessages(id: String): List<ChatMessage> = loadMessagesOrNull(id).orEmpty()

    internal suspend fun loadMessagesOrNull(id: String): List<ChatMessage>? = chats.load(id)?.messages?.map { it.toChatMessage(id) }

    @Synchronized override fun selectModel(modelId: String) {
        _selectedModelId.value = modelId
        prefs.setModel(modelId)
        val c = currentChat()
        if (c != null) {
            val updated = c.copy(modelId = modelId)
            chat = updated
            edit(c.id) { it.copy(modelId = modelId) }
            store.currentConversation.value = updated.toConversation()
        } else {
            localConversation()?.takeIf { it.id == openId }?.let { store.currentConversation.value = it.copy(modelId = modelId) }
        }
        selectedModel()?.let { warmUp(it) }
    }

    /** The context size of the open chat's model (the bridge keeps it per model; the next answer reloads the model). */
    fun setContextSize(tokens: Int) {
        val id = _selectedModelId.value
        backendScope.launch(Dispatchers.IO) {
            bridge.setContext(id, tokens).onFailure { _conversationError.value = L.agent.localChatBackend.couldNotChangeTheContextMessage(it.message) }
            refreshModels()
        }
    }

    /** Frees [modelId]'s memory (or stops it loading). */
    fun unloadModel(modelId: String) {
        _status.value?.models?.firstOrNull { it.id == modelId }?.path?.let { LocalLlmEngine.unload(it) }
    }

    private fun warmUp(m: LocalLlmModel) {
        val s = _status.value ?: return
        val rt = s.runtime.path ?: return
        LocalLlmEngine.warmUp(LocalLlmEngine.Request(m, rt, s.backend, "", emptyList(), null, null, null))
    }

    // ------------------------------------------------------------------ sending

    private val failures = MutableStateFlow(LocalSendFailures())
    internal val failedSubmissions = failures.asStateFlow()

    internal fun restoreFailure(id: String, failure: FailedLocalSubmission, restore: () -> Unit) {
        active(id) {
            if (failures.value[id] !== failure || store.attachments.value.isNotEmpty()) return@active
            restore()
            failures.update { it.consume(id, failure) }
        }
    }

    override fun sendMessage(content: String) {
        submitComposer(content) {}
    }

    @Synchronized internal fun submitComposer(content: String, prune: (List<ChatAttachment>) -> Unit): Boolean {
        val attachments = store.attachments.value
        if (!canSend(content, attachments)) return false
        val conv = localConversation() ?: return false
        store.attachments.update { it.withoutSubmitted(attachments) }
        prune(attachments)
        failures.update { it.remove(conv.id) }
        sendNow(content, attachments, conv, fromComposer = true)
        return true
    }

    /** Sends with exactly [attachments]: the input box's own attachments are left untouched. */
    @Synchronized override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (!canSend(content, attachments)) return false
        val conv = localConversation() ?: return false
        sendNow(content, attachments, conv)
        return true
    }

    private fun localConversation(): Conversation? =
        store.currentConversation.value?.takeIf { it.agent == AgentKind.LOCAL }

    private fun canSend(content: String, attachments: List<ChatAttachment>): Boolean {
        val id = localConversation()?.id ?: return false
        if (openId != id || _isLoadingConversation.value || (!id.startsWith(NEW_PREFIX) && currentChat() == null)) return false
        val text = content.trim()
        if (text.isEmpty() && attachments.isEmpty()) return false
        if (streamingId != null) {
            _conversationError.value = if (streamingId == openId) L.agent.localChatBackend.waitForTheAnswerToFinish
                else L.agent.localChatBackend.anotherOnDeviceChatIsStill
            return false
        }
        // what the model can take: text, and images when it sees them; audio and other files never (the attachments
        // stay in the box, so nothing is lost)
        val model = selectedModel()
        val images = attachments.filter { it.isImage }
        val problem = when {
            attachments.any { it.isAudio } -> L.agent.localChatBackend.onDeviceChatsCantTakeAudio
            attachments.any { !it.isImage } -> L.agent.localChatBackend.onDeviceChatsReadTextAnd
            images.isNotEmpty() && model != null && !model.images -> L.agent.localChatBackend.nameCantSeeImagesPickA(model.name)
            else -> null
        }
        if (problem != null) {
            _conversationError.value = problem
            return false
        }
        return true
    }

    private fun sendNow(content: String, attachments: List<ChatAttachment>, conv: Conversation, fromComposer: Boolean = false) {
        val text = content.trim()
        val images = attachments.filter { it.isImage }
        val persistentId = if (conv.id.startsWith(NEW_PREFIX)) CHAT_PREFIX + conv.id.removePrefix(NEW_PREFIX) else conv.id
        val base = chat ?: LocalChat(
            id = persistentId,
            title = text.lineSequence().firstOrNull()?.take(48)?.takeIf { it.isNotBlank() } ?: L.agent.localChatBackend.image,
            modelId = _selectedModelId.value
        )
        // the fresh chat's theme override follows it from its temporary id to its saved id
        if (conv.id.startsWith(NEW_PREFIX) && base.id == persistentId) {
            ai.antigem.theme.ThemeOverrides.remapChat(conv.id, base.id)
        }
        val withUser = base.copy(
            messages = base.messages + LocalMessage(id = UUID.randomUUID().toString(), role = "user", content = text),
            updatedAt = now(), modelId = _selectedModelId.value
        )
        runTurn(withUser, images, if (fromComposer) FailedLocalSubmission(content, images) else null)
    }

    /** The bytes of an attached image: its shrunk copy, the file, or the picked content. */
    private fun imageBytes(a: ai.antigem.domain.model.ChatAttachment): ByteArray? =
        a.base64?.takeIf { it.isNotBlank() }?.let { runCatching { android.util.Base64.decode(it.substringAfter("base64,"), android.util.Base64.DEFAULT) }.getOrNull() }
            ?: java.io.File(a.path).takeIf { a.path.isNotBlank() && it.isFile }?.readBytes()
            ?: a.localUri?.let { u -> runCatching { application.contentResolver.openInputStream(android.net.Uri.parse(u))?.use { it.readBytes() } }.getOrNull() }

    /** Writes the answer to the last user message again (the old answer and anything after it go). */
    @Synchronized fun regenerate(messageId: String) {
        val c = currentChat() ?: return
        if (streamingId != null) return
        val i = c.messages.indexOfFirst { it.id == messageId }
        if (i < 0 || i <= c.summaryIndex) return
        // an assistant message: drop it and what follows; a user message: keep it and answer it again
        val cut = if (c.messages[i].role == "assistant") i else i + 1
        val kept = c.messages.take(cut)
        if (kept.lastOrNull()?.role != "user") return
        runTurn(c.copy(messages = kept, updatedAt = now()))
    }

    /** Takes back a sent message and what came after it; its text goes back to the input box. */
    @Synchronized fun editMessage(messageId: String, onRestored: (String) -> Unit) {
        val c = currentChat() ?: return
        if (streamingId != null) return
        val i = c.messages.indexOfFirst { it.id == messageId && it.role == "user" }
        if (i < 0 || i <= c.summaryIndex) return
        val text = c.messages[i].content
        val changed = c.copy(messages = c.messages.take(i), updatedAt = now())
        chat = changed
        disk(c.id) {
            val latest = chats.load(c.id) ?: return@disk
            chats.save(latest.copy(messages = changed.messages, updatedAt = changed.updatedAt))
            reloadList()
        }
        _contextUsed.value = estimate(changed)
        emit()
        onRestored(text)
    }

    override fun stopStreaming() {
        LocalLlmEngine.cancel()
    }

    /** Summarizes the chat so far (Compact): the model then sees only the summary and what comes next. */
    @Synchronized override fun compact() {
        val c = currentChat() ?: return
        if (streamingId != null) return
        streamingId = c.id
        syncStreaming()
        launchTurn(c.id) {
            if (compactNow(c, reason = "manual") == null) active(c.id) {
                _conversationError.value = L.agent.localChatBackend.nothingToCompactYet
            }
        }
    }

    private fun launchTurn(id: String, work: suspend () -> Unit) {
        backendScope.launch(Dispatchers.IO) {
            try {
                work()
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Local turn failed", e)
                active(id) { _conversationError.value = e.message ?: L.agent.localChatBackend.theModelFailed }
            }
        }.invokeOnCompletion {
            synchronized(this) {
                live = null
                streamingId = null
                syncStreaming()
                active(id) {
                    _notice.value = null
                    emit()
                }
            }
        }
    }

    private fun runTurn(start: LocalChat, images: List<ChatAttachment> = emptyList(), submission: FailedLocalSubmission? = null) {
        val previous = chat
        val draft = localConversation()
        val fresh = draft?.id?.startsWith(NEW_PREFIX) == true
        chat = start
        openId = start.id
        store.currentConversation.value = start.toConversation()
        _conversationError.value = null
        streamingId = start.id
        syncStreaming()
        live = ChatMessage(id = UUID.randomUUID().toString(), conversationId = start.id, role = MessageRole.ASSISTANT, content = "", isStreaming = true)
        emit()
        val initial = disk(start.id) {
            val staged = StagedLocalImages()
            try {
                val prepared = if (images.isEmpty()) start else {
                    val paths = images.map { a ->
                        val path = imageBytes(a)?.let { chats.saveImage(it) } ?: throw java.io.IOException(L.agent.localChatBackend.image)
                        staged.track(path)
                    }
                    start.copy(messages = start.messages.dropLast(1) + start.messages.last().copy(images = paths))
                }
                persist(prepared, fresh, staged)
                prepared
            } catch (e: Exception) {
                if (staged.committed) throw e
                active(start.id) {
                    chat = previous
                    openId = draft?.id
                    store.currentConversation.value = draft
                    _conversationError.value = e.message ?: L.agent.localChatBackend.theModelFailed
                    emit()
                }
                if (submission != null && draft != null) failures.update { it.record(draft.id, submission) }
                throw e
            } finally {
                staged.close()
                reloadList()
            }
        }
        launchTurn(start.id) { answer(initial.await().getOrThrow()) }
    }

    /** One answer: compacts first when the chat is about to fill the context, retries once after a compaction. */
    private suspend fun answer(start: LocalChat) {
        var c = start
        val settings = prefs.settings.value
        if (_status.value == null) refreshStatusNow()
        val s = _status.value
        val model = s?.models?.firstOrNull { it.id == start.modelId && it.installed }
        if (s == null || model == null || s.runtime.path == null || !s.runtime.installed) {
            fail(c, when {
                !LocalLlm.availableHere(application) -> L.agent.localChatBackend.onDeviceModelsNeedTheServer
                s == null -> L.agent.localChatBackend.theServerDidNotAnswerStart
                !s.runtime.installed -> L.agent.localChatBackend.downloadTheRuntimeFirstSettingsOn
                else -> L.agent.localChatBackend.downloadAModelFirstSettingsOn
            })
            return
        }
        // the chat is about to fill the context: summarize first
        val lastUser = c.messages.lastOrNull()?.content.orEmpty()
        val limit = model.context * settings.compactAtPercent / 100
        if (settings.autoCompact && c.visible().second.size > 1 && (c.lastTokens.takeIf { it > 0 } ?: estimate(c)) + tokens(lastUser) > limit) {
            compactNow(c.copy(messages = c.messages.dropLast(1)), reason = "auto")?.let { compacted ->
                c = compacted.copy(messages = compacted.messages + c.messages.last())
                save(c)
            }
        }
        var retried = false
        while (true) {
            val outcome = generate(c, model, s, settings)
            if (outcome is Outcome.Overflow && !retried && c.visible().second.size > 1) {
                retried = true
                val compacted = compactNow(c.copy(messages = c.messages.dropLast(1)), reason = "overflow")
                if (compacted != null) {
                    c = compacted.copy(messages = compacted.messages + c.messages.last())
                    save(c)
                    continue
                }
            }
            if (outcome is Outcome.Overflow) fail(c, outcome.message)
            return
        }
    }

    private sealed class Outcome {
        object Done : Outcome()
        class Overflow(val message: String) : Outcome()
    }

    private suspend fun generate(c: LocalChat, model: LocalLlmModel, s: LocalLlmStatus, settings: LocalChatSettings): Outcome {
        val (summary, visible) = c.visible()
        val req = LocalLlmEngine.Request(
            model = model,
            runtimePath = s.runtime.path!!,
            backend = s.backend,
            system = systemPrompt(settings, summary),
            messages = engineMessages(visible, model),
            temperature = settings.temperature,
            topP = settings.topP,
            maxTokens = settings.maxOutput.takeIf { it > 0 },
            topK = settings.topK,
            thinking = settings.thinking && model.thinking,
            slotId = c.id,
            vision = model.images && visible.any { it.images.isNotEmpty() }
        )
        val text = StringBuilder()
        val thought = StringBuilder()
        val dirty = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = System.currentTimeMillis()
        // the screen gets the answer as it grows, a few times a second
        val answerId = live?.id
        val ticker = backendScope.launch {
            while (isActive) {
                delay(80)
                if (dirty.getAndSet(false)) {
                    synchronized(this@LocalChatBackend) {
                        val current = live
                        if (current != null && current.id == answerId) {
                            live = synchronized(text) { current.copy(content = text.toString(), thoughtText = thought.toString().ifEmpty { null }) }
                            active(c.id) { emit() }
                        }
                    }
                }
            }
        }
        try {
            val r = LocalLlmEngine.generate(req, object : LocalLlmEngine.Sink {
                override fun onText(delta: String) { synchronized(text) { text.append(delta) }; dirty.set(true) }
                override fun onThought(delta: String) { synchronized(text) { thought.append(delta) }; dirty.set(true) }
            })
            val msg = LocalMessage(
                id = live?.id ?: UUID.randomUUID().toString(), role = "assistant", content = r.text.trim(),
                thought = r.thought.trim().ifEmpty { null }, totalTokens = r.totalTokens, outputTokens = r.completionTokens,
                durationMs = System.currentTimeMillis() - started, modelId = model.id
            )
            val withAnswer = c.copy(messages = c.messages + msg, updatedAt = now())
            // a stopped answer has no count: estimate it (the next answer measures again)
            val total = r.totalTokens.takeIf { it > 0 } ?: estimate(withAnswer)
            val done = withAnswer.copy(lastTokens = total)
            synchronized(this) { live = null }
            save(done)
            return Outcome.Done
        } catch (e: java.util.concurrent.CancellationException) {
            // Stop (while loading or answering): nothing is saved, the message can be sent again
            synchronized(this) { live = null }
            if (text.isNotEmpty()) save(c.copy(messages = c.messages + LocalMessage(id = UUID.randomUUID().toString(), role = "assistant", content = text.toString().trim(), modelId = model.id), updatedAt = now()))
            return Outcome.Done
        } catch (e: LocalLlmEngine.ContextOverflowException) {
            return Outcome.Overflow(e.message ?: L.agent.localChatBackend.theChatNoLongerFitsIn)
        } catch (e: Exception) {
            Log.w(TAG, "generate failed", e)
            fail(c, e.message ?: L.agent.localChatBackend.theModelFailed, partial = text.toString())
            return Outcome.Done
        } finally {
            ticker.cancel()
        }
    }

    /**
     * Has the model summarize [c] (its messages after the last summary), and returns the chat with a new summary
     * message at the end, or null when there is nothing to summarize or it failed. The request goes to the chat's own
     * conversation, which already holds those messages: only the instruction is new, so it is quick.
     */
    private suspend fun compactNow(c: LocalChat, reason: String): LocalChat? {
        val (summary, visible) = c.visible()
        if (visible.size < 2) return null
        val s = _status.value ?: return null
        val model = s.models.firstOrNull { it.id == c.modelId && it.installed } ?: return null
        val rt = s.runtime.path ?: return null
        val settings = prefs.settings.value
        active(c.id) { _notice.value = L.agent.localChatBackend.compactingTheChat }
        // i18n: off (prompts the model reads)
        val instruction = "Summarize our conversation so far so it can continue from the summary alone. Keep every fact, " +
            "decision, name, number, code snippet and open question, and the user's latest request in detail. " +
            "Write it as notes, under 300 words. Reply with the summary only."
        // i18n: on
        val vision = model.images && visible.any { it.images.isNotEmpty() }
        fun request(system: String, messages: List<LocalLlmEngine.ChatMessage>, slot: String) = LocalLlmEngine.Request(
            model = model, runtimePath = rt, backend = s.backend, system = system, messages = messages,
            temperature = settings.temperature, topP = settings.topP, maxTokens = 700, topK = settings.topK, thinking = false, slotId = slot,
            vision = vision
        )
        val quiet = object : LocalLlmEngine.Sink {
            override fun onText(delta: String) {}
            override fun onThought(delta: String) {}
        }
        val raw: String? = try {
            // in the chat's own conversation (same prompt and sampler: its tokens are reused)
            LocalLlmEngine.generate(request(
                systemPrompt(settings, summary),
                engineMessages(visible, model) + LocalLlmEngine.ChatMessage("user", instruction),
                c.id
            ), quiet).text
        } catch (e: LocalLlmEngine.ContextOverflowException) {
            // no room left even for that: summarize the newest part of a transcript instead
            val budget = model.context * 2  // ~ characters for half the context
            // i18n: off (a transcript for the model)
            val transcript = buildString {
                summary?.let { append("Earlier summary: ").append(it).append("\n\n") }
                visible.forEach { append(if (it.role == "user") "User: " else "Assistant: ").append(it.content).append("\n\n") }
            }.takeLast(budget)
            // i18n: on
            runCatching {
                LocalLlmEngine.generate(request("You summarize conversations.", listOf(LocalLlmEngine.ChatMessage("user", "$instruction\n\n<conversation>\n$transcript\n</conversation>")), "compact"), quiet).text
            }.getOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "compact failed ($reason)", e)
            null
        }
        val text = raw?.trim()
        LocalLlmEngine.forget(c.id)
        active(c.id) { _notice.value = null }
        if (text.isNullOrBlank()) {
            active(c.id) { _conversationError.value = L.agent.localChatBackend.couldNotCompactTheChat }
            return null
        }
        val compacted = c.copy(
            messages = c.messages + LocalMessage(id = UUID.randomUUID().toString(), role = "summary", content = text),
            updatedAt = now()
        )
        val est = tokens(systemPrompt(settings, text))
        if (reason == "manual") save(compacted.copy(lastTokens = est))
        return compacted.copy(lastTokens = est)
    }

    // i18n: off (the model's system prompt)
    /** TGA images by file, so a chat's images are encoded once (and compare equal turn after turn). */
    private val imageCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 12
    }

    /** The chat as the engine takes it; images only for a model that sees them. */
    private fun engineMessages(visible: List<LocalMessage>, model: LocalLlmModel): List<LocalLlmEngine.ChatMessage> = visible.map { m ->
        val images = if (!model.images) emptyList() else m.images.mapNotNull { p ->
            synchronized(imageCache) { imageCache[p] } ?: runCatching { java.io.File(p).readBytes() }.getOrNull()
                ?.let { LocalLlmEngine.encodeImage(it) }?.also { synchronized(imageCache) { imageCache[p] = it } }
        }
        LocalLlmEngine.ChatMessage(m.role, m.content, images)
    }

    private fun systemPrompt(settings: LocalChatSettings, summary: String?): String =
        if (summary == null) settings.systemPrompt
        else settings.systemPrompt + "\n\nSummary of the earlier part of this conversation:\n" + summary
    // i18n: on

    private suspend fun refreshStatusNow() {
        bridge.status().onSuccess { _status.value = it }
    }

    private suspend fun fail(c: LocalChat, message: String, partial: String = "") {
        val msg = LocalMessage(id = live?.id ?: UUID.randomUUID().toString(), role = "assistant", content = partial.trim(), error = true, modelId = c.modelId)
        synchronized(this) { live = null }
        save(c.copy(messages = c.messages + msg, updatedAt = now()))
        active(c.id) { _conversationError.value = message }
    }

    private suspend fun save(c: LocalChat) {
        disk(c.id) {
            persist(c, fresh = false)
            reloadList()
        }.await().getOrThrow()
    }

    // A turn owns the transcript. Metadata may have changed while inference was running.
    private fun persist(c: LocalChat, fresh: Boolean, staged: StagedLocalImages? = null) {
        val saved = if (fresh) c else {
            val latest = checkNotNull(chats.load(c.id))
            c.copy(title = latest.title, archived = latest.archived, modelId = latest.modelId)
        }
        chats.save(saved)
        staged?.commit()
        active(c.id) {
            chat = saved
            store.currentConversation.value = saved.toConversation()
            _contextUsed.value = saved.lastTokens.takeIf { it > 0 } ?: estimate(saved)
            emit()
        }
    }

    /** The open chat's messages on screen (with the answer being written). */
    private fun emit() {
        val c = chat
        _messages.value = ai.antigem.ui.chat.ChatPerf.emit {
            // a saved message that did not change is the same object as last time (this runs every 80 ms while an answer
            // streams: new copies made the chat compare every message's text again)
            val last = madeMessages
            val next = java.util.IdentityHashMap<LocalMessage, ChatMessage>(c?.messages?.size ?: 0)
            val list = c?.messages?.map { m ->
                (last[m]?.takeIf { it.conversationId == c.id } ?: m.toChatMessage(c.id)).also { next[m] = it }
            }.orEmpty()
            madeMessages = next
            live?.takeIf { c != null && it.conversationId == c.id }?.let { list + it } ?: list
        }
    }

    /** The message made for each saved message by [emit], by object (a changed message is a new object). */
    @Volatile private var madeMessages = java.util.IdentityHashMap<LocalMessage, ChatMessage>()

    private fun LocalMessage.toChatMessage(chatId: String) = ChatMessage(
        id = id,
        conversationId = chatId,
        role = when (role) { "user" -> MessageRole.USER; "summary" -> MessageRole.SUMMARY; else -> MessageRole.ASSISTANT },
        content = if (error && content.isBlank()) L.agent.localChatBackend.noAnswerError else content,
        thoughtText = thought,
        attachments = images.map { p ->
            ai.antigem.domain.model.ChatAttachment(name = java.io.File(p).name, path = p, isImage = true, localUri = android.net.Uri.fromFile(java.io.File(p)).toString(), mimeType = "image/jpeg")
        },
        tokenUsage = if (role == "assistant" && totalTokens > 0) TokenUsage(
            promptTokens = (totalTokens - outputTokens).coerceAtLeast(0), outputTokens = outputTokens,
            totalTokens = totalTokens, durationMs = durationMs, isEstimated = true
        ) else null,
        createdAt = createdAt,
        modelId = modelId
    )

    /** A rough token count (about 3 characters each, on the safe side). */
    private fun tokens(text: String) = text.length / 3 + 1

    private fun estimate(c: LocalChat): Int {
        val (summary, visible) = c.visible()
        return tokens(systemPrompt(prefs.settings.value, summary)) + visible.sumOf { tokens(it.content) + 4 }
    }

    override fun retryConnections() = refreshModels()

    override fun onAppForegrounded() {
        if (_status.value == null || _state.value != LocalState.READY) refreshModels()
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TAG = "LocalChatBackend"
        const val NEW_PREFIX = "local-new-"
        const val CHAT_PREFIX = "local-"
    }
}

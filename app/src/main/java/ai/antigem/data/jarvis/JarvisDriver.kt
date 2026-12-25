package ai.antigem.data.jarvis

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeChatBackend
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Drives the Jarvis text chats (the command centers) whether they are on screen or not: is it working, send it a
 * message (the news of its teams), stop it, and what it is running right now. A chat that is not on screen gets its
 * own backend that stays attached to it (like a task's), so its state is live and sending never touches the chat on
 * screen or the attachments the user is adding there.
 */
object JarvisDriver {
    private val claude = ConcurrentHashMap<String, ClaudeChatBackend>()
    private val openCode = ConcurrentHashMap<String, OpenCodeChatBackend>()
    private val codex = ConcurrentHashMap<String, ai.antigem.data.agent.codex.CodexChatBackend>()
    private val dsh = ConcurrentHashMap<String, ai.antigem.data.agent.dsh.DshChatBackend>()
    private val fx = ConcurrentHashMap<String, ai.antigem.data.agent.fx.FxChatBackend>()
    private val hub by lazy { AgyHubClient() }
    private val vm get() = JarvisController.vm

    fun agentOf(id: String): AgentKind = JarvisManagers.get(id)?.agent ?: when {
        // a chat this driver holds a backend for (it was started in the background, may not be listed yet)
        openCode.containsKey(id) -> AgentKind.OPENCODE
        codex.containsKey(id) -> AgentKind.CODEX
        dsh.containsKey(id) -> AgentKind.DSH
        fx.containsKey(id) -> AgentKind.FX
        claude.containsKey(id) -> AgentKind.CLAUDE
        else -> JarvisController.agentOfChat(id)
    }

    private fun onScreen(id: String) = vm.currentConversation.value?.id == id

    /** The chat is working on a turn right now. */
    fun isBusy(id: String): Boolean {
        if (!JarvisController.isAttached || id.isBlank()) return false
        val agent = agentOf(id)
        if (onScreen(id) && vm.currentConversation.value?.agent == agent && vm.isCurrentChatActivelyRunning.value) return true
        return when (agent) {
            AgentKind.FX -> (if (onScreen(id)) vm.fxBackendForScreen.isCurrentChatActivelyRunning.value else fx[id]?.isCurrentChatActivelyRunning?.value == true) ||
                vm.fxBackendFor(id).conversations.value.any { it.id == id && it.isRunning }
            AgentKind.LOCAL -> vm.localBackend.isStreaming.value && onScreen(id)
            AgentKind.DSH -> dsh[id]?.isCurrentChatActivelyRunning?.value == true ||
                vm.dshBackend.conversations.value.any { it.id == id && it.isRunning }
            AgentKind.CLAUDE -> claude[id]?.isCurrentChatActivelyRunning?.value == true ||
                vm.claudeBackend.conversations.value.any { it.id == id && it.isRunning }
            AgentKind.OPENCODE -> openCode[id]?.isCurrentChatActivelyRunning?.value == true ||
                vm.openCodeBackendFor(id).conversations.value.any { it.id == id && it.isRunning }
            AgentKind.CODEX -> codex[id]?.isCurrentChatActivelyRunning?.value == true ||
                vm.codexBackendFor(id).conversations.value.any { it.id == id && it.isRunning }
            AgentKind.AGY -> {
                val c = vm.agyBackend.conversations.value.find { it.id == id }
                c != null && vm.systemConnectionState.value.isHubOnline && (c.isRunning || c.notFullyIdle)
            }
        }
    }

    /** Keeps a live backend on a chat that is not on screen (its state and messages stay current). */
    fun ensure(id: String) {
        if (!JarvisController.isAttached || onScreen(id)) return
        when (agentOf(id)) {
            AgentKind.FX -> fx.getOrPut(id) { newFx(vm.isBoxChatId(id, AgentKind.FX)).also { it.selectConversation(id) } }
            AgentKind.LOCAL -> Unit
            AgentKind.DSH -> dsh.getOrPut(id) { newDsh().also { it.selectConversation(id) } }
            AgentKind.CLAUDE -> claude.getOrPut(id) { newClaude().also { it.selectConversation(id) } }
            AgentKind.OPENCODE -> openCode.getOrPut(id) { newOpenCode(vm.isBoxChatId(id, AgentKind.OPENCODE)).also { it.selectConversation(id) } }
            AgentKind.CODEX -> codex.getOrPut(id) { newCodex(vm.isBoxChatId(id, AgentKind.CODEX)).also { it.selectConversation(id) } }
            AgentKind.AGY -> Unit
        }
    }

    /** The chat's own Claude backend (only while it is not on screen and something is going on). */
    fun claudeOf(id: String): ClaudeChatBackend? = claude[id]

    /** The chat's own OpenCode backend. */
    fun openCodeOf(id: String): OpenCodeChatBackend? = openCode[id]

    /** The chat's own Codex backend. */
    fun codexOf(id: String): ai.antigem.data.agent.codex.CodexChatBackend? = codex[id]

    /** The chat's own DeepSeek Harness backend. */
    fun dshOf(id: String): ai.antigem.data.agent.dsh.DshChatBackend? = dsh[id]

    fun fxOf(id: String): ai.antigem.data.agent.fx.FxChatBackend? = fx[id]

    /** Every live background OpenCode backend this driver keeps (chat_new/driver chats), by chat id. */
    fun allOpenCodeBackends(): Map<String, OpenCodeChatBackend> = openCode.toMap()

    /** Every live background Codex backend this driver keeps (chat_new/driver chats), by chat id. */
    fun allCodexBackends(): Map<String, ai.antigem.data.agent.codex.CodexChatBackend> = codex.toMap()

    /** Every live background DeepSeek Harness backend this driver keeps (chat_new/driver chats), by chat id. */
    fun allDshBackends(): Map<String, ai.antigem.data.agent.dsh.DshChatBackend> = dsh.toMap()

    /** A live backend is kept on this chat. */
    fun isAttached(id: String): Boolean = claude.containsKey(id) || openCode.containsKey(id) || codex.containsKey(id) || dsh.containsKey(id) || fx.containsKey(id)

    fun release(id: String) {
        claude.remove(id)?.let { runCatching { it.detach() } }
        openCode.remove(id)?.let { runCatching { it.stop() } }
        codex.remove(id)?.let { runCatching { it.stop() } }
        dsh.remove(id)?.let { runCatching { it.stop() } }
        fx.remove(id)?.let { runCatching { it.stop() } }
    }

    private fun newClaude() = ClaudeChatBackend(JarvisController.app, JarvisController.scopeForDrivers, ChatSessionStore(), vm.claudePrefs, ClaudeBridgeClient())

    private fun newOpenCode(remote: Boolean = false) = OpenCodeChatBackend(
        JarvisController.app, JarvisController.scopeForDrivers, ChatSessionStore(), vm.openCodePrefs,
        OpenCodeBridgeClient(remote = remote, remotePrefs = if (remote) vm.dshPrefs else null),
        rememberChoices = false,
        onRemoteChatCreated = if (remote) ({ id -> vm.dshPrefs.addBoxOpenCodeId(id) }) else null,
        onRemoteChatDeleted = if (remote) ({ id -> vm.dshPrefs.removeBoxOpenCodeId(id) }) else null
    ).also { it.start() }

    private fun newCodex(remote: Boolean = false) = ai.antigem.data.agent.codex.CodexChatBackend(
        JarvisController.app, JarvisController.scopeForDrivers, ChatSessionStore(), vm.codexPrefs,
        ai.antigem.data.agent.codex.CodexBridgeClient(remote = remote, remotePrefs = if (remote) vm.dshPrefs else null),
        rememberChoices = false,
        onRemoteChatCreated = if (remote) ({ newId, oldId ->
            vm.dshPrefs.addBoxCodexId(newId)
            if (oldId != null && oldId != newId) {
                vm.dshPrefs.removeBoxCodexId(oldId)
                // the background driver follows the replacement id, so follow-up calls to newId find it live
                synchronized(codex) { codex.remove(oldId)?.let { codex[newId] = it } }
            }
        }) else null,
        onRemoteChatDeleted = if (remote) ({ id -> vm.dshPrefs.removeBoxCodexId(id) }) else null
    ).also { it.start() }

    private fun newDsh() = ai.antigem.data.agent.dsh.DshChatBackend(
        JarvisController.app, JarvisController.scopeForDrivers, ChatSessionStore(), vm.dshPrefs,
        ai.antigem.data.agent.dsh.DshBridgeClient(vm.dshPrefs), rememberChoices = false
    )

    private fun newFx(remote: Boolean = false) = ai.antigem.data.agent.fx.FxChatBackend(
        JarvisController.app, JarvisController.scopeForDrivers, ChatSessionStore(),
        ai.antigem.data.agent.fx.FxPreferences(JarvisController.app, remote = remote)
    ).also { it.start() }

    /** The prompt carries the chat's own id, hidden, so it can name itself as a parent in chat_new. */
    private fun identified(chatId: String, text: String): String =
        ai.antigem.data.remote.PromptExpansion.chatIdentity(chatId)?.let { "$text\n\n$it" } ?: text

    /**
     * Sends [text] to the chat. On screen (and nothing attached in the input) it goes through the screen's backend so
     * the user sees it at once; otherwise through the chat's own backend.
     *
     * [attachments], when given, are exactly what goes with the prompt (an empty list sends none): the input box's
     * attachments are never read, changed or cleared, even in the chat on screen. Null keeps the old behavior, where
     * a chat on screen takes what the user has in the box. [beforeSend], when given, runs on the backend that is about
     * to send, after it is attached and before the message goes.
     */
    suspend fun send(
        id: String,
        text: String,
        attachments: List<ChatAttachment>? = null,
        beforeSend: (suspend (AgentChatBackend) -> Unit)? = null
    ): Result<Unit> = runCatching {
        val agent = agentOf(id)
        val prompt = identified(id, text)
        val explicit = attachments != null
        val atts = attachments.orEmpty()
        val screenFree = onScreen(id) && vm.currentConversation.value?.agent == agent &&
            (explicit || vm.attachments.value.isEmpty())
        // the same delivery for every backend: an explicit send brings its own list, the old one takes the input box's
        val deliver: (AgentChatBackend) -> Unit = { b ->
            if (explicit) {
                // a refused send is a failure, never a silent success: chat_prompt must not report sent: true
                if (!b.sendMessage(prompt, atts)) {
                    error("The chat's backend did not take the message (it may be busy, unavailable, or unable to take these attachments).")
                }
            } else b.sendMessage(prompt)
        }
        when (agent) {
            AgentKind.FX -> if (screenFree) {
                val screenFx = vm.fxBackendFor(id)
                beforeSend?.invoke(screenFx)
                deliver(screenFx)
            } else {
                val fresh = !fx.containsKey(id)
                val b = fx.getOrPut(id) { newFx(vm.isBoxChatId(id, AgentKind.FX)).also { it.selectConversation(id) } }
                if (fresh) delay(900) else if (b.currentConversation.value?.id != id) { b.selectConversation(id); delay(900) }
                beforeSend?.invoke(b)
                deliver(b)
            }
            AgentKind.LOCAL -> if (screenFree) {
                beforeSend?.invoke(vm.localBackend)
                deliver(vm.localBackend)
            } else error("Open the on-device chat first: it only runs while it is on screen.")
            AgentKind.DSH -> if (screenFree) {
                beforeSend?.invoke(vm.dshBackend)
                deliver(vm.dshBackend)
            } else {
                val fresh = !dsh.containsKey(id)
                val b = dsh.getOrPut(id) { newDsh().also { it.selectConversation(id) } }
                if (fresh) delay(900) else if (b.currentConversation.value?.id != id) { b.selectConversation(id); delay(900) }
                beforeSend?.invoke(b)
                deliver(b)
            }
            AgentKind.CLAUDE -> if (screenFree) {
                beforeSend?.invoke(vm.claudeBackend)
                deliver(vm.claudeBackend)
            } else {
                val fresh = !claude.containsKey(id)
                val b = claude.getOrPut(id) { newClaude().also { it.selectConversation(id) } }
                // a backend that was just attached loads the chat first
                if (fresh) delay(900) else if (b.currentConversation.value?.id != id) { b.selectConversation(id); delay(900) }
                beforeSend?.invoke(b)
                deliver(b)
            }
            AgentKind.OPENCODE -> if (screenFree) {
                beforeSend?.invoke(vm.openCodeBackendFor(id))
                deliver(vm.openCodeBackendFor(id))
            } else {
                val fresh = !openCode.containsKey(id)
                val b = openCode.getOrPut(id) { newOpenCode(vm.isBoxChatId(id, AgentKind.OPENCODE)).also { it.selectConversation(id) } }
                if (fresh) delay(900) else if (b.currentConversation.value?.id != id) { b.selectConversation(id); delay(900) }
                beforeSend?.invoke(b)
                deliver(b)
            }
            AgentKind.AGY -> if (screenFree) deliver(vm.agyBackend) else {
                val enum = AgyHubClient.resolveModelEnum(vm.agyBackend.modelOfChat(id))
                if (explicit) hub.sendUserPrompt(id, prompt, enum, media = vm.agyBackend.mediaFor(atts)).getOrThrow()
                else hub.sendUserPrompt(id, prompt, enum).getOrThrow()
            }
            AgentKind.CODEX -> if (screenFree) {
                beforeSend?.invoke(vm.codexBackendFor(id))
                deliver(vm.codexBackendFor(id))
            } else {
                val fresh = !codex.containsKey(id)
                val b = codex.getOrPut(id) { newCodex(vm.isBoxChatId(id, AgentKind.CODEX)).also { it.selectConversation(id) } }
                if (fresh) delay(900) else if (b.currentConversation.value?.id != id) { b.selectConversation(id); delay(900) }
                beforeSend?.invoke(b)
                deliver(b)
            }
        }
    }

    /**
     * Starts a chat on [agent] without touching the chat on screen: its own backend stays attached to it, the way a
     * task's is, so the page does not move and nothing the user has open is detached. Returns the new chat's id.
     * [prompt] goes in at once when given, [effort] is the chat's reasoning effort (AGY: the thinking-level model),
     * [title] names it before the first turn (so auto-titling keeps it), [mode] starts it in a chat mode (OpenCode
     * agent, Codex plan, Claude plan), and the backend is released after it has been idle for a while.
     */
    suspend fun create(agent: AgentKind, prompt: String? = null, project: String? = null, model: String? = null, effort: String? = null, title: String? = null, mode: String? = null, remote: Boolean = false): String {
        val level = effort?.trim()?.takeIf { it.isNotBlank() }
        val name = title?.trim()?.takeIf { it.isNotBlank() }
        val chatMode = mode?.trim()?.takeIf { it.isNotBlank() }
        // refused before anything starts, not after a backend was made
        validateSetup(agent, model, level, chatMode, remote)?.let { throw IllegalArgumentException(it) }
        val id = when (agent) {
            AgentKind.LOCAL -> error("The on-device chat only runs while it is on screen.")
            AgentKind.FX -> {
                if (chatMode != null) error("fx has no chat mode in Kirino.")
                val b = newFx(remote)
                // the permanent session id comes from createChatNow: no temporary id is ever registered
                val chatId = runCatching { b.createChatNow(project, model) }.getOrElse { b.stop(); throw it }
                if (remote) vm.dshPrefs.addBoxFxId(chatId)
                withBackend({ b.stop() }) {
                    name?.let { b.renameConversation(chatId, it) }
                    if (!prompt.isNullOrBlank()) b.sendMessage(identified(chatId, prompt))
                }
                fx[chatId] = b
                chatId
            }
            AgentKind.AGY -> {
                if (chatMode != null) error("Antigravity has no chat mode in Kirino.")
                val chatId = java.util.UUID.randomUUID().toString()
                val base = model?.takeIf { it.isNotBlank() } ?: vm.agyBackend.selectedModelId.value
                // Antigravity has one model per thinking level: the level picks the model
                val chosen = level?.let { l -> vm.agyBackend.modelAtLevel(base, l).getOrElse { throw IllegalArgumentException(it.message) } } ?: base
                val enum = AgyHubClient.resolveModelEnum(chosen)
                val home = ai.antigem.data.local.LocalEnvironmentManager.getHomeDir(JarvisController.app).absolutePath
                val rawWs = project?.trim()?.takeIf { it.isNotBlank() }
                    ?: ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path ?: home
                val ws = when {
                    rawWs.startsWith("file://") -> rawWs
                    rawWs.startsWith("/") -> "file://$rawWs"
                    rawWs.startsWith("~/") -> "file://${home.trimEnd('/')}/${rawWs.removePrefix("~/")}"
                    else -> {
                        val underProjects = java.io.File(home, "projects/$rawWs")
                        val resolved = if (underProjects.exists()) underProjects else java.io.File(home, rawWs)
                        "file://${resolved.absolutePath}"
                    }
                }
                hub.startCascade(chatId, enum, ws).getOrThrow()
                vm.agyBackend.rememberChatModel(chatId, chosen)
                name?.let { vm.agyBackend.renameConversation(chatId, it) }
                if (!prompt.isNullOrBlank()) hub.sendUserPrompt(chatId, identified(chatId, prompt), enum).getOrThrow()
                JarvisController.scopeForDrivers.launch {
                    delay(2500)
                    runCatching { vm.agyBackend.syncAgyConversations(force = true) }
                }
                chatId
            }
            AgentKind.CLAUDE -> {
                val b = newClaude()
                b.startNewChat()
                delay(150)
                val chatId = b.currentConversation.value?.id ?: run { b.stop(); error("Could not create the chat") }
                project?.takeIf { it.isNotBlank() }?.let { b.setWorkspaceOfNewChat(it) }
                model?.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
                withBackend({ b.stop() }) {
                    level?.let { l ->
                        val levels = b.modelInfos.value.find { it.value == b.selectedModelId.value }?.supportedEffortLevels.orEmpty()
                            .ifEmpty { JarvisController.CLAUDE_EFFORT_LEVELS }
                        require(l in levels) { "No effort \"$l\" for this Claude model. It supports: ${levels.joinToString()}." }
                        b.setEffort(l)
                    }
                    name?.let { b.renameConversation(chatId, it) }
                    chatMode?.let { m ->
                        val chatModeId = ai.antigem.data.agent.ChatModes.resolve(AgentKind.CLAUDE, m)
                            ?: error("No Claude mode \"$m\". Modes: default, plan.")
                        b.setPermissionMode(chatModeId)
                    }
                    if (!prompt.isNullOrBlank()) b.sendMessage(identified(chatId, prompt))
                }
                claude[chatId] = b
                JarvisController.scopeForDrivers.launch {
                    delay(4000)
                    runCatching { vm.claudeBackend.refreshSessions() }
                }
                chatId
            }
            AgentKind.OPENCODE -> {
                val b = newOpenCode(remote)
                b.startNewChat()
                delay(150)
                val chatId = b.currentConversation.value?.id ?: run { b.stop(); error("Could not create the chat") }
                if (remote) vm.dshPrefs.addBoxOpenCodeId(chatId)
                project?.takeIf { it.isNotBlank() }?.let { b.setWorkspaceOfNewChat(it) }
                model?.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
                withBackend({ b.stop() }) {
                    level?.let { l ->
                        val variants = b.variantsOf(b.selectedModelId.value)
                        require(variants.isEmpty() || l in variants) {
                            "No thinking level \"$l\" for this OpenCode model. It supports: ${variants.joinToString()}."
                        }
                        b.setVariant(l)
                    }
                    name?.let { b.renameConversation(chatId, it) }
                    chatMode?.let { m ->
                        val known = b.agents.value.map { it.id }
                        require(known.isEmpty() || m in known) { "No OpenCode agent \"$m\". It has: ${known.joinToString()}." }
                        b.selectAgent(m)
                    }
                    if (!prompt.isNullOrBlank()) b.sendMessage(identified(chatId, prompt))
                }
                openCode[chatId] = b
                JarvisController.scopeForDrivers.launch {
                    delay(4000)
                    runCatching { if (remote) vm.remoteOpenCodeBackend.refreshSessions() else vm.openCodeBackend.refreshSessions() }
                }
                chatId
            }
            AgentKind.CODEX -> {
                val b = newCodex(remote)
                val chatId = runCatching { b.createChatNow(project, model) }.getOrElse { b.stop(); throw it }
                if (remote) vm.dshPrefs.addBoxCodexId(chatId)
                withBackend({ b.stop() }) {
                    level?.let { l ->
                        val levels = b.effortsOf(model?.takeIf { it.isNotBlank() } ?: b.selectedModelId.value)
                        require(levels.isEmpty() || l in levels) { "No effort \"$l\" for this Codex model. It supports: ${levels.joinToString()}." }
                        b.selectEffort(l)
                        // keep it with the thread too, so it survives this backend being released before the first turn
                        ai.antigem.data.agent.codex.CodexChatBackend.setEffortOfThread(chatId, l, b.client)
                            .onFailure { error("Could not save the reasoning effort on the Codex thread: ${it.message ?: it.javaClass.simpleName}") }
                    }
                    name?.let { b.renameConversation(chatId, it) }
                    chatMode?.let { m ->
                        val mode = ai.antigem.data.agent.ChatModes.resolve(AgentKind.CODEX, m)
                            ?: error("No Codex mode \"$m\". Modes: default, plan.")
                        b.setPlanMode(mode == "plan")
                    }
                    if (!prompt.isNullOrBlank()) b.sendMessage(identified(chatId, prompt))
                }
                codex[chatId] = b
                JarvisController.scopeForDrivers.launch {
                    delay(4000)
                    runCatching { if (remote) vm.remoteCodexBackend.refreshThreads() else vm.codexBackend.refreshThreads() }
                }
                chatId
            }
            AgentKind.DSH -> {
                if (chatMode != null) error("Use chat_mode after creating the chat: DeepSeek Harness switches plan mode with a command in the chat.")
                val b = newDsh()
                val chatId = runCatching { b.createChatNow(project, model) }.getOrElse { b.stop(); throw it }
                withBackend({ b.stop() }) {
                    level?.let { l ->
                        val levels = b.effortsOf(b.selectedModelId.value)
                        require(levels.isEmpty() || l in levels) { "No effort \"$l\" for this DeepSeek Harness model. It supports: ${levels.joinToString()}." }
                        b.selectEffort(l)
                    }
                    name?.let { b.renameConversation(chatId, it) }
                    if (!prompt.isNullOrBlank()) b.sendMessage(identified(chatId, prompt))
                }
                dsh[chatId] = b
                JarvisController.scopeForDrivers.launch {
                    delay(4000)
                    runCatching { vm.dshBackend.refreshSessions() }
                }
                chatId
            }
        }
        // a chat the agent started by itself is let go once it has been idle for a minute
        JarvisController.scopeForDrivers.launch {
            var idle = 0
            repeat(30) {
                delay(30_000)
                if (isBusy(id)) idle = 0 else idle++
                if (idle >= 2) { release(id); return@launch }
            }
            if (!isBusy(id)) release(id)
        }
        return id
    }

    /** Runs a new backend's setup; a failure stops it instead of leaving it running. */
    private inline fun withBackend(stop: () -> Unit, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            runCatching { stop() }
            throw t
        }
    }

    /** Why [agent] cannot start with this effort or mode (null: it can), read from the backends before one is made. */
    private fun validateSetup(agent: AgentKind, model: String?, level: String?, mode: String?, remote: Boolean = false): String? {
        if (level != null) {
            when (agent) {
                AgentKind.AGY -> vm.agyBackend.modelAtLevel(
                    model?.takeIf { it.isNotBlank() } ?: vm.agyBackend.selectedModelId.value, level
                ).exceptionOrNull()?.let { return it.message ?: "That thinking level does not exist." }
                AgentKind.CLAUDE -> {
                    val m = model?.takeIf { it.isNotBlank() } ?: vm.claudeBackend.selectedModelId.value
                    val levels = vm.claudeBackend.modelInfos.value.find { it.value == m }?.supportedEffortLevels.orEmpty()
                        .ifEmpty { JarvisController.CLAUDE_EFFORT_LEVELS }
                    if (level !in levels) return "No effort \"$level\" for this Claude model. It supports: ${levels.joinToString()}."
                }
                AgentKind.OPENCODE -> {
                    val ocBackend = if (remote) vm.remoteOpenCodeBackend else vm.openCodeBackend
                    val m = model?.takeIf { it.isNotBlank() } ?: ocBackend.selectedModelId.value
                    val variants = ocBackend.variantsOf(m)
                    if (variants.isNotEmpty() && level !in variants) {
                        return "No thinking level \"$level\" for this OpenCode model. It supports: ${variants.joinToString()}."
                    }
                }
                AgentKind.CODEX -> {
                    val cxBackend = if (remote) vm.remoteCodexBackend else vm.codexBackend
                    val m = model?.takeIf { it.isNotBlank() } ?: cxBackend.selectedModelId.value
                    val levels = cxBackend.effortsOf(m)
                    if (levels.isNotEmpty() && level !in levels) return "No effort \"$level\" for this Codex model. It supports: ${levels.joinToString()}."
                }
                AgentKind.DSH -> {
                    val m = model?.takeIf { it.isNotBlank() } ?: vm.dshBackend.selectedModelId.value
                    val levels = vm.dshBackend.effortsOf(m)
                    if (levels.isNotEmpty() && level !in levels) {
                        return "No effort \"$level\" for this DeepSeek Harness model. It supports: ${levels.joinToString()}."
                    }
                }
                AgentKind.FX -> Unit
                AgentKind.LOCAL -> Unit
            }
        }
        if (mode != null) {
            when (agent) {
                AgentKind.OPENCODE -> {
                    val known = (if (remote) vm.remoteOpenCodeBackend else vm.openCodeBackend).agents.value.map { it.id }
                    if (known.isNotEmpty() && mode !in known) return "No OpenCode agent \"$mode\". It has: ${known.joinToString()}."
                }
                AgentKind.CLAUDE, AgentKind.CODEX ->
                    if (ai.antigem.data.agent.ChatModes.resolve(agent, mode) == null) {
                        return "No ${agent.name.lowercase()} mode \"$mode\". Modes: ${ai.antigem.data.agent.ChatModes.optionsFor(agent).joinToString { it.id }}."
                    }
                AgentKind.AGY, AgentKind.DSH, AgentKind.FX, AgentKind.LOCAL -> return "mode is not supported for ${agent.name.lowercase()} chats."
            }
        }
        return null
    }

    /** Stops the chat's current turn. */
    suspend fun stop(id: String) {
        when (agentOf(id)) {
            AgentKind.FX -> (if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.FX) vm.fxBackendForScreen else fx[id] ?: vm.fxBackendFor(id)).interrupt(id)
            AgentKind.LOCAL -> if (onScreen(id)) vm.localBackend.stopStreaming()
            AgentKind.DSH -> (dsh[id] ?: vm.dshBackend).interrupt(id)
            AgentKind.CLAUDE -> {
                if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.CLAUDE) vm.claudeBackend.stopStreaming()
                claude[id]?.stopStreaming()
                if (!onScreen(id) && claude[id] == null) {
                    val b = claude.getOrPut(id) { newClaude().also { it.selectConversation(id) } }
                    delay(700)
                    b.stopStreaming()
                }
            }
            AgentKind.OPENCODE -> (openCode[id] ?: vm.openCodeBackendFor(id)).interrupt(id)
            AgentKind.CODEX -> (codex[id] ?: vm.codexBackendFor(id)).interrupt(id)
            AgentKind.AGY -> hub.cancelCascadeInvocation(id)
        }
    }

    /** The chat's messages as they are live (Claude, OpenCode); null when only the server has them (Antigravity). */
    fun liveMessages(id: String): List<ChatMessage>? = when (agentOf(id)) {
        AgentKind.FX -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.FX) vm.fxBackendForScreen.messages.value else fx[id]?.messages?.value
        AgentKind.LOCAL -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.LOCAL) vm.localBackend.messages.value else null
        AgentKind.DSH -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.DSH) vm.dshBackend.messages.value else dsh[id]?.messages?.value
        AgentKind.CLAUDE -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.CLAUDE) vm.claudeBackend.messages.value else claude[id]?.messages?.value
        AgentKind.OPENCODE -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.OPENCODE) vm.openCodeBackendFor(id).messages.value else openCode[id]?.messages?.value
        AgentKind.CODEX -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.CODEX) vm.codexBackendFor(id).messages.value else codex[id]?.messages?.value
        AgentKind.AGY -> if (onScreen(id) && vm.currentConversation.value?.agent == AgentKind.AGY) vm.messages.value else null
    }

    /** The tool the chat's current reply is running, if any. */
    suspend fun runningTool(id: String): ToolCall? {
        val msgs = liveMessages(id) ?: runCatching { JarvisController.readChat(id) }.getOrNull() ?: return null
        return msgs.lastOrNull { it.role == MessageRole.ASSISTANT }?.toolCalls?.lastOrNull { it.status == "RUNNING" }
    }

    /** The chat's last reply text (hidden blocks taken out). */
    suspend fun lastReply(id: String): String {
        val msgs = liveMessages(id)?.takeIf { it.isNotEmpty() } ?: runCatching { JarvisController.readChat(id) }.getOrDefault(emptyList())
        val raw = msgs.lastOrNull { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }?.content.orEmpty()
        return JarvisText.reply(raw).text
    }
}

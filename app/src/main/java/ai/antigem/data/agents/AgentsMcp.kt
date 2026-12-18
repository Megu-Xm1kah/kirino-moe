package ai.antigem.data.agents

import android.app.Application
import android.content.Context
import ai.antigem.data.agent.claude.ClaudeQuotaGroups
import ai.antigem.data.agent.codex.CodexLimitWindow
import ai.antigem.data.chat.ChatMcp
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisDriver
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AgyQuotaGroups
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.QuotaGroup
import ai.antigem.domain.model.QuotaWindowUi
import ai.antigem.domain.model.quotaPercentText
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * agents_mcp: the app's agent harnesses, their accounts and models as an MCP surface.
 *
 * agent_list reads who is signed in and healthy on each harness, model_quota reads the plan limits
 * Kirino already tracks, model_reasoning reads or changes a chat's (or harness's) effort and Claude's
 * thinking switch, and agent_approvals lists every approval waiting across harnesses and answers one
 * (falling back to the chat tools for an approval only a chat's message carries). The model list itself
 * stays in chat_mcp's chat_models, and a chat's model in chat_model: nothing is repeated here.
 *
 * Served by AndroidLocalBridgeServer at /agents, and included in the aggregated Kirino Ultra Max endpoint.
 */
object AgentsMcp {

    const val INSTRUCTIONS = "Works with the Kirino app's agent harnesses (agy, claude, opencode, codex, dsh, fx) and their " +
        "models: who is signed in and healthy (agent_list), what plan limits are left (model_quota), a chat's or " +
        "harness's reasoning effort and Claude's thinking switch (model_reasoning), and every approval waiting across " +
        "harnesses (agent_approvals). model_reasoning changes a chat by id, or the chat on screen; with agent only it " +
        "reads that harness. agent_approvals approve/reject take a chat id and answer it like chat_approve / " +
        "chat_reject. The models of each harness are chat_models, and a chat's model is chat_model (both in chat_mcp). " +
        "The app must be running on this phone."

    private val HARNESSES = listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH, AgentKind.FX)

    private fun prop(type: String, description: String) = JSONObject().apply {
        put("type", type); put("description", description)
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    fun tools(): JSONArray = ai.antigem.data.remote.KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("agent_list",
            "Who is signed in on each harness (agy, claude, opencode, codex, dsh, fx), whether it is healthy, how many " +
                "of its chats run now, and the app's workspaces (name, path, active, and the project value " +
                "chat_new takes). Reads the app's own state; it changes nothing.",
            emptyList(),
            "agent" to prop("string", "Only this harness: agy, claude, opencode, codex, dsh, fx")))
        put(tool("model_quota",
            "Remaining plan quota per harness and account, where Kirino already tracks it: Antigravity's quota " +
                "groups, Claude's 5h/7d limits, Codex's rate limits. A harness with no tracking says so; nothing is fetched.",
            emptyList(),
            "agent" to prop("string", "Only this harness: agy, claude, opencode, codex, dsh, fx")))
        put(tool("model_reasoning",
            "Read or change the reasoning effort (and Claude's thinking switch) of one chat or harness. With no id, " +
                "the chat on screen; with agent only, that harness's levels and default. effort=\"default\" clears it.",
            emptyList(),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "agent" to prop("string", "Harness to read (agy, claude, opencode, codex, dsh, fx) when no chat is named"),
            "effort" to prop("string", "New level (e.g. low, medium, high, xhigh, max); \"default\" clears it"),
            "thinking" to prop("boolean", "Claude Code only: turn extended thinking on or off")))
        put(tool("agent_approvals",
            "Every approval waiting across all harnesses, tasks and Jarvis chats in one list, with the chat id and " +
                "tool. action=approve or reject answers one chat's approvals exactly like chat_approve / chat_reject.",
            emptyList(),
            "action" to prop("string", "list (default), approve or reject"),
            "id" to prop("string", "Chat id (approve / reject: required)"),
            "tool" to prop("string", "Only this tool's approval (list filters; approve/reject answers just it)"),
            "reason" to prop("string", "What to tell the agent (reject only)")))
    })

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        val vm = ChatViewModelHolder.get(context.applicationContext as Application)
        return when (name) {
            "agent_list" -> agents(vm, args)
            "model_quota" -> quotas(vm, args)
            "model_reasoning" -> reasoning(vm, args)
            "agent_approvals" -> approvals(context, args)
            else -> error("Unknown agents tool \"$name\".")
        }
    }

    // ---------------- agent_list

    private fun agents(vm: ChatViewModel, args: JSONObject): JSONObject {
        val only = harnessArg(args).getOrElse { return error(it.message ?: "Unknown harness.") }
        val running = vm.allConversations.value.filter { it.isRunning }.groupingBy { it.agent }.eachCount()
        return json(JSONObject().apply {
            put("harnesses", JSONArray().apply {
                HARNESSES.filter { only == null || it == only }.forEach { put(agentRow(vm, it, running[it] ?: 0)) }
            })
            put("workspaces", workspacesJson())
        })
    }

    /**
     * The workspaces the app knows, as chat_new's project argument takes them: the configured projects plus the
     * active one (the default folder when none is configured), each with its exact path.
     */
    private fun workspacesJson(): JSONArray {
        val active = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value
        val list = (ai.antigem.data.daemon.IdeDaemonManager.projects.value + listOfNotNull(active))
            .distinctBy { it.path }
            .filter { it.path.isNotBlank() }
            .ifEmpty { listOfNotNull(ai.antigem.data.daemon.IdeDaemonManager.defaultProject()) }
        return JSONArray().apply {
            list.forEach { p ->
                put(JSONObject().apply {
                    put("name", p.name.ifBlank { p.path.substringAfterLast('/') })
                    put("path", p.path)
                    put("active", p.path == active?.path)
                    put("project", p.path)
                })
            }
        }
    }

    private fun agentRow(vm: ChatViewModel, kind: AgentKind, runningChats: Int): JSONObject = JSONObject().apply {
        put("agent", kind.name.lowercase())
        put("enabled", kind in vm.enabledAgents.value)
        put("running_chats", runningChats)
        when (kind) {
            AgentKind.AGY -> {
                val auth = vm.agyAuthInfo.value
                put("state", auth.status.name.lowercase())
                put("signed_in", auth.isLoggedIn)
                auth.email.takeIf { it.isNotBlank() }?.let { put("account", it) }
                auth.displayName.takeIf { it.isNotBlank() }?.let { put("name", it) }
                auth.planName.ifBlank { auth.userTier }.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                put("connection", vm.agyBackend.systemConnectionState.value.status.name.lowercase())
                vm.agyBackend.isServerOnline.value?.let { put("hub_online", it) }
                vm.agyBackend.bridgeStatusMessage.value?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
                put("active_instances", vm.agyBackend.activeInstances.value.size)
            }
            AgentKind.CLAUDE -> {
                val state = vm.claudeAccount.state.value
                val status = vm.claudeAccount.status.value
                put("state", state.name.lowercase())
                put("signed_in", status?.auth?.loggedIn == true)
                put("installed", status?.installed == true)
                status?.version?.takeIf { it.isNotBlank() }?.let { put("version", it) }
                status?.auth?.email?.takeIf { it.isNotBlank() }?.let { put("account", it) }
                status?.auth?.subscriptionType?.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                vm.claudeAccount.statusError.value?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
            }
            AgentKind.OPENCODE -> {
                put("state", vm.openCodeBackend.state.value.name.lowercase())
                vm.openCodeBackend.status.value?.let { status ->
                    put("installed", status.installed)
                    put("running", status.running)
                    status.version?.takeIf { it.isNotBlank() }?.let { put("version", it) }
                    status.error?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
                }
                vm.openCodeBackend.connectedProviders.value.takeIf { it.isNotEmpty() }?.let { put("providers", JSONArray(it)) }
            }
            AgentKind.CODEX -> {
                put("state", vm.codexBackend.state.value.name.lowercase())
                vm.codexBackend.status.value?.let { status ->
                    put("installed", status.installed)
                    put("running", status.running)
                    status.version?.takeIf { it.isNotBlank() }?.let { put("version", it) }
                    status.error?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
                }
                vm.codexBackend.account.value?.let { account ->
                    put("signed_in", true)
                    account.email?.takeIf { it.isNotBlank() }?.let { put("account", it) }
                    account.plan?.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                }
            }
            AgentKind.DSH -> {
                put("state", vm.dshBackend.state.value.name.lowercase())
                vm.dshBackend.status.value?.let { status ->
                    put("installed", status.installed)
                    status.version.takeIf { it.isNotBlank() }?.let { put("version", it) }
                    status.provider.takeIf { it.isNotBlank() }?.let { put("provider", it) }
                    status.model.takeIf { it.isNotBlank() }?.let { put("model", it) }
                    put("has_key", status.has_key)
                }
            }
            AgentKind.FX -> {
                // no status page yet: the provider is the one setting the app knows directly
                put("provider", vm.fxBackendForScreen.provider.value)
            }
            AgentKind.LOCAL -> Unit
        }
    }

    // ---------------- model_quota

    private fun quotas(vm: ChatViewModel, args: JSONObject): JSONObject {
        val only = harnessArg(args).getOrElse { return error(it.message ?: "Unknown harness.") }
        return json(JSONObject().apply {
            put("harnesses", JSONArray().apply {
                HARNESSES.filter { only == null || it == only }.forEach { put(quotaRow(vm, it)) }
            })
        })
    }

    private fun quotaRow(vm: ChatViewModel, kind: AgentKind): JSONObject = JSONObject().apply {
        put("agent", kind.name.lowercase())
        when (kind) {
            AgentKind.AGY -> {
                val auth = vm.agyAuthInfo.value
                auth.email.takeIf { it.isNotBlank() }?.let { put("account", it) }
                auth.planName.ifBlank { auth.userTier }.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                if (auth.availablePromptCredits != null || auth.monthlyPromptCredits != null) {
                    put("credits", JSONObject().apply {
                        auth.availablePromptCredits?.let { put("prompt_left", it) }
                        auth.monthlyPromptCredits?.let { put("prompt_monthly", it) }
                        auth.availableFlowCredits?.let { put("flow_left", it) }
                        auth.monthlyFlowCredits?.let { put("flow_monthly", it) }
                    })
                }
                val groups = AgyQuotaGroups.groups(vm.agyBackend.quotaSummary.value)
                put("tracked", groups.isNotEmpty())
                if (groups.isNotEmpty()) put("groups", groupsJson(groups))
                else put("note", "No quota read yet: Antigravity has to be signed in and running.")
            }
            AgentKind.CLAUDE -> {
                val usage = vm.claudeAccount.usage.value
                val live = vm.claudeBackend.rateLimits.value
                usage?.subscription_type?.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                val groups = ClaudeQuotaGroups.groups(usage, live)
                put("tracked", groups.isNotEmpty())
                if (live.isNotEmpty()) put("live", true)
                if (groups.isNotEmpty()) put("groups", groupsJson(groups))
                else put("note", "No plan limits read yet: Claude has to be signed in.")
                vm.claudeAccount.usageError.value?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
            }
            AgentKind.CODEX -> {
                val limits = vm.codexBackend.rateLimits.value
                limits?.plan?.takeIf { it.isNotBlank() }?.let { put("plan", it) }
                put("tracked", limits != null)
                limits?.primary?.let { put("primary", codexWindow(it)) }
                limits?.secondary?.let { put("secondary", codexWindow(it)) }
                if (limits == null) put("note", "No rate limits read yet: Codex has to be signed in.")
            }
            AgentKind.OPENCODE, AgentKind.DSH, AgentKind.FX -> {
                put("tracked", false)
                put("note", "Kirino does not track this harness's usage.")
            }
            AgentKind.LOCAL -> Unit
        }
    }

    private fun groupsJson(groups: List<QuotaGroup>) = JSONArray().apply { groups.forEach { put(quotaGroup(it)) } }

    private fun quotaGroup(g: QuotaGroup) = JSONObject().apply {
        put("id", g.id)
        put("title", g.title)
        if (g.description.isNotBlank()) put("description", g.description)
        g.fiveHour?.let { put("five_hour", quotaWindow(it)) }
        if (g.weekly.isNotEmpty()) put("weekly", JSONArray().apply { g.weekly.forEach { put(quotaWindow(it)) } })
    }

    private fun quotaWindow(w: QuotaWindowUi) = JSONObject().apply {
        put("label", w.label)
        put("remaining", w.remaining.toDouble())
        put("remaining_percent", quotaPercentText(w.remaining, w.oneDecimal))
        w.resetIso?.takeIf { it.isNotBlank() }?.let { put("resets_at", it) }
        w.countdown?.takeIf { it.isNotBlank() }?.let { put("resets_in", it) }
    }

    private fun codexWindow(w: CodexLimitWindow) = JSONObject().apply {
        put("used_percent", w.usedPercent)
        put("remaining_percent", "${(100.0 - w.usedPercent).coerceIn(0.0, 100.0).roundToInt()}%")
        w.windowMinutes?.let { put("window_minutes", it) }
        w.resetsAt?.let { put("resets_at", it) }
    }

    // ---------------- model_reasoning

    private suspend fun reasoning(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        val rawAgent = args.optString("agent").trim().lowercase()
        val wanted: AgentKind? = if (rawAgent.isBlank()) null else agentOf(rawAgent)
        if (rawAgent.isNotBlank() && wanted == null) {
            return error("Unknown harness \"$rawAgent\". Harnesses: agy, claude, opencode, codex, dsh, fx.")
        }
        val effortGiven = args.has("effort") || args.has("level")
        val effortRaw = (if (args.has("effort")) args.optString("effort") else args.optString("level")).trim().lowercase()
        val thinkingGiven = args.has("thinking")
        val thinking = if (thinkingGiven) args.optBoolean("thinking") else null

        val screen = vm.currentConversation.value
        val chat = when {
            id.isNotBlank() -> vm.allConversations.value.firstOrNull { it.id == id }
                ?: vm.jarvisConversations.value.firstOrNull { it.id == id }
                ?: JarvisController.attachedConversation(id)
                ?: return error("No chat with that id. chat_list gives the ids.")
            wanted != null -> screen?.takeIf { it.agent == wanted }
            else -> screen
        }

        // No chat to act on: read a harness, or set its default when the user named it.
        if (chat == null) {
            if (wanted == null) return error("No chat on screen. Pass id, or agent to read a harness.")
            val model = selectedModelOf(vm, wanted)
            val levels = JarvisController.effortLevelsFor(wanted, model)
            if (!effortGiven && !thinkingGiven) {
                return json(JSONObject().apply {
                    put("agent", rawAgent)
                    if (model.isNotBlank()) put("model", model)
                    levels.onSuccess { put("supported", true); put("levels", JSONArray(it)) }
                        .onFailure { put("supported", false); put("note", it.message ?: "No effort setting.") }
                    harnessEffort(vm, wanted)?.let { put("current", it) }
                    harnessThinking(vm, wanted)?.let { put("thinking", it) }
                })
            }
            if (thinking != null && wanted != AgentKind.CLAUDE && wanted != AgentKind.OPENCODE) {
                return error("thinking is supported for Claude Code and OpenCode chats only.")
            }
            val level = effortRaw.takeIf { it.isNotBlank() && it != "default" }
            if (wanted == AgentKind.OPENCODE) {
                // effort and thinking are one variant: thinking on keeps the named effort, off is "none"
                if (effortGiven || thinking != null) {
                    if (effortGiven && thinking != false && level != null) {
                        val list = levels.getOrElse { return error(it.message ?: "No effort setting for $rawAgent.") }
                        if (level !in list) return error("No effort \"$level\" for $rawAgent. It supports: ${list.joinToString()} (or default).")
                    }
                    setOpenCodeVariant(vm, null, onScreen = true, variant = if (thinking == false) "none" else level)
                        ?.let { return error(it) }
                }
            } else {
                if (effortGiven) {
                    val list = levels.getOrElse { return error(it.message ?: "No effort setting for $rawAgent.") }
                    if (level != null && level !in list) {
                        return error("No effort \"$level\" for $rawAgent. It supports: ${list.joinToString()} (or default).")
                    }
                    when (wanted) {
                        AgentKind.CLAUDE -> vm.claudeBackend.setEffort(level)
                        AgentKind.CODEX -> vm.codexBackend.selectEffort(
                            level ?: vm.codexBackend.defaultEffortOf(model)
                            ?: return error("The default effort of this Codex model is not known; name a level: ${list.joinToString()}.")
                        )
                        AgentKind.DSH -> vm.dshBackend.selectEffort(level ?: "")
                        else -> return error(levels.exceptionOrNull()?.message ?: "No effort setting for $rawAgent.")
                    }
                }
                if (thinking != null) vm.claudeBackend.setThinking(thinking)
            }
            return json(JSONObject().apply {
                put("agent", rawAgent)
                put("applied", true)
                put("note", "Applies to the $rawAgent chat on screen when it is that harness, otherwise to its next chat.")
            })
        }

        val kind = chat.agent
        val onScreen = chat.id == screen?.id
        // a background chat's own model is the only truth: never borrow the on-screen one
        val model = chat.modelId.takeIf { it.isNotBlank() }
            ?: (if (kind == AgentKind.AGY) vm.agyBackend.recordedModelOfChat(chat.id) else null)
            ?: selectedModelOf(vm, kind).takeIf { onScreen }
        val levels = if (model == null) {
            Result.failure(IllegalArgumentException("That chat's model is not known; open it once first."))
        } else {
            JarvisController.effortLevelsFor(kind, model)
        }
        val level = effortRaw.takeIf { it.isNotBlank() && it != "default" }

        if (thinking != null) {
            when (kind) {
                AgentKind.CLAUDE -> if (!onScreen && JarvisDriver.claudeOf(chat.id) == null) {
                    return error("That Claude chat is not open. Show it first with chat_open, then change its thinking.")
                }
                AgentKind.OPENCODE -> Unit
                else -> return error("thinking is not supported for ${kind.name.lowercase()} chats.")
            }
        }
        if (kind == AgentKind.OPENCODE) {
            // effort and thinking are one variant: thinking on keeps the named effort, off is "none"
            if (effortGiven || thinking != null) {
                if (effortGiven && thinking != false && level != null) {
                    val list = levels.getOrElse { return error(it.message ?: "No effort setting.") }
                    if (level !in list) return error("No effort \"$level\" for this OpenCode model. It supports: ${list.joinToString()} (or default).")
                }
                setOpenCodeVariant(vm, chat, onScreen, if (thinking == false) "none" else level)?.let { return error(it) }
            }
        } else {
            if (effortGiven) JarvisController.setChatEffort(chat.id, kind, level)?.let { return error(it) }
            if (thinking != null) {
                (if (onScreen) vm.claudeBackend else JarvisDriver.claudeOf(chat.id))?.setThinking(thinking)
            }
        }

        return json(JSONObject().apply {
            put("chat_id", chat.id)
            put("agent", kind.name.lowercase())
            put("on_screen", onScreen)
            model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
            levels.onSuccess { put("supported", true); put("levels", JSONArray(it)) }
                .onFailure { put("supported", false); put("note", it.message ?: "No effort setting.") }
            chatEffort(vm, chat.id, kind, onScreen)?.let { put("current", it) }
            chatThinking(vm, chat.id, kind, onScreen)?.let { put("thinking", it) }
            if (effortGiven || thinkingGiven) put("applied", true)
        })
    }

    private fun harnessEffort(vm: ChatViewModel, kind: AgentKind): String? = when (kind) {
        AgentKind.CLAUDE -> vm.claudeBackend.effort.value
        AgentKind.CODEX -> vm.codexBackend.effort.value
        AgentKind.DSH -> vm.dshBackend.effort.value
        AgentKind.OPENCODE -> vm.openCodeBackend.variant.value
        else -> null
    }

    /** The thinking switch a harness has (Claude's, OpenCode's variant), null when it has none. */
    private fun harnessThinking(vm: ChatViewModel, kind: AgentKind): Boolean? = when (kind) {
        AgentKind.CLAUDE -> vm.claudeBackend.thinkingEnabled.value
        AgentKind.OPENCODE -> {
            val model = vm.openCodeBackend.selectedModelId.value
            if (vm.openCodeBackend.variantsOf(model).isNotEmpty() ||
                vm.openCodeBackend.allModels.value.firstOrNull { it.id == model }?.supportsThinking == true
            ) vm.openCodeBackend.variant.value != "none" else null
        }
        else -> null
    }

    private fun chatEffort(vm: ChatViewModel, id: String, kind: AgentKind, onScreen: Boolean): String? = when (kind) {
        AgentKind.CLAUDE -> (if (onScreen) vm.claudeBackend else JarvisDriver.claudeOf(id))?.effort?.value
        AgentKind.CODEX -> (if (onScreen) vm.codexBackend else JarvisDriver.codexOf(id))?.effort?.value
        AgentKind.DSH -> (if (onScreen) vm.dshBackend else JarvisDriver.dshOf(id))?.effort?.value
        AgentKind.OPENCODE -> (if (onScreen) vm.openCodeBackend else JarvisDriver.openCodeOf(id))?.variant?.value
        else -> null
    }

    private fun chatThinking(vm: ChatViewModel, id: String, kind: AgentKind, onScreen: Boolean): Boolean? = when (kind) {
        AgentKind.CLAUDE -> (if (onScreen) vm.claudeBackend else JarvisDriver.claudeOf(id))?.thinkingEnabled?.value
        AgentKind.OPENCODE -> {
            val b = if (onScreen) vm.openCodeBackend else JarvisDriver.openCodeOf(id)
            val model = b?.selectedModelId?.value.orEmpty()
                .ifBlank { vm.allConversations.value.firstOrNull { it.id == id }?.modelId.orEmpty() }
            if (b != null && (b.variantsOf(model).isNotEmpty() ||
                    b.allModels.value.firstOrNull { it.id == model }?.supportsThinking == true)
            ) b.variant.value != "none" else null
        }
        else -> null
    }

    /**
     * Sets one OpenCode variant ([variant] null = the model's default thinking, "none" = no thinking) on the chat's own
     * backend, or on its session when it has none. Effort and thinking go through this once, never as two updates.
     */
    private suspend fun setOpenCodeVariant(vm: ChatViewModel, chat: Conversation?, onScreen: Boolean, variant: String?): String? {
        val id = chat?.id.orEmpty()
        val b = when {
            chat == null -> vm.openCodeBackend
            onScreen -> vm.openCodeBackend
            else -> JarvisDriver.openCodeOf(id)
        }
        val model = b?.selectedModelId?.value.orEmpty()
            .ifBlank { chat?.modelId.orEmpty() }
            .ifBlank { if (chat == null) vm.openCodeBackend.selectedModelId.value else "" }
        if (model.isBlank()) return "That chat's model is not known; open it once first."
        val variants = b?.variantsOf(model) ?: vm.openCodeBackend.variantsOf(model)
        if (variant == "none" && variants.isNotEmpty() && "none" !in variants) {
            return "This OpenCode model always thinks; it cannot be turned off."
        }
        if (variant != null && variants.isNotEmpty() && variant !in variants) {
            return "No variant \"$variant\" for this OpenCode model. It supports: ${variants.joinToString()}."
        }
        if (b != null) {
            b.setVariant(variant)
        } else {
            vm.openCodeBackend.setVariantOf(id, model, variant)
                .exceptionOrNull()?.let { return "Could not change thinking: ${it.message ?: it.javaClass.simpleName}" }
        }
        return null
    }

    // ---------------- agent_approvals

    private suspend fun approvals(context: Context, args: JSONObject): JSONObject {
        val action = args.optString("action", "list").trim().lowercase().ifBlank { "list" }
        return when (action) {
            "list" -> {
                val only = args.optString("tool").trim()
                val waiting = JarvisController.allPending().filter { only.isBlank() || it.tool == only }
                json(JSONObject().apply {
                    put("total", waiting.size)
                    put("approvals", JSONArray().apply {
                        waiting.forEach { p ->
                            put(JSONObject().apply {
                                put("chat_id", p.chatId)
                                put("tool", p.tool)
                                put("risk", p.risk.name.lowercase())
                                put("summary", p.summary)
                                put("source", p.source)
                            })
                        }
                    })
                    if (waiting.isEmpty()) put("note", "Nothing is waiting for approval.")
                })
            }
            "approve", "reject" -> {
                val id = args.optString("id").trim()
                if (id.isBlank()) {
                    return error("Pass id: the chat whose approval is answered. agent_approvals with action=list gives the chat ids.")
                }
                val approve = action == "approve"
                val only = args.optString("tool").trim()
                val waiting = pendingOf(id, only)
                if (waiting.isEmpty()) {
                    // nothing in the global list: the chat group still knows an AGY approval that only the chat's message carries
                    return ChatMcp.call(context, if (approve) "chat_approve" else "chat_reject", args)
                }
                val reason = args.optString("reason").trim().takeIf { it.isNotBlank() }
                waiting.forEach { if (approve) it.approve() else it.reject(reason) }
                json(JSONObject().apply {
                    put("chat_id", id)
                    put("approved", approve)
                    put("tools", JSONArray().apply { waiting.forEach { put(it.tool) } })
                })
            }
            else -> error("Unknown action \"$action\". Use list, approve or reject.")
        }
    }

    // ---------------- shared

    /** The approvals waiting in chat [id], all of them or only [only]'s tool. */
    private fun pendingOf(id: String, only: String) =
        JarvisController.allPending().filter { it.chatId == id && (only.isBlank() || it.tool == only) }

    /** The `agent` argument: no harness when it is absent, a failure when it names one that does not exist. */
    private fun harnessArg(args: JSONObject): Result<AgentKind?> {
        val raw = args.optString("agent").trim().lowercase()
        if (raw.isBlank()) return Result.success(null)
        val kind = agentOf(raw)
            ?: return Result.failure(IllegalArgumentException("Unknown harness \"$raw\". Harnesses: agy, claude, opencode, codex, dsh, fx."))
        return Result.success(kind)
    }

    /** The harness an argument names (null: no agent goes by that name). */
    private fun agentOf(raw: String): AgentKind? = when (raw) {
        "claude" -> AgentKind.CLAUDE
        "agy", "antigravity" -> AgentKind.AGY
        "opencode" -> AgentKind.OPENCODE
        "codex" -> AgentKind.CODEX
        "dsh", "deepseek", "deepseek harness" -> AgentKind.DSH
        else -> null
    }

    private fun selectedModelOf(vm: ChatViewModel, agent: AgentKind): String = when (agent) {
        AgentKind.AGY -> vm.agyBackend.selectedModelId.value
        AgentKind.CLAUDE -> vm.claudeBackend.selectedModelId.value
        AgentKind.OPENCODE -> vm.openCodeBackend.selectedModelId.value
        AgentKind.CODEX -> vm.codexBackend.selectedModelId.value
        AgentKind.DSH -> vm.dshBackend.selectedModelId.value
        AgentKind.FX -> vm.fxBackendForScreen.selectedModelId.value
        AgentKind.LOCAL -> vm.localBackend.selectedModelId.value
    }

    private fun json(o: JSONObject) = text(o.toString(2))

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun error(message: String) = text(message).put("isError", true)
}

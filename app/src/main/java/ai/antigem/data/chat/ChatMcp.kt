package ai.antigem.data.chat

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import ai.antigem.data.agent.ChatModes
import ai.antigem.data.box.Box
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteBaseUrl
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisDriver
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisTasks
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.domain.model.AgentKind
import ai.antigem.data.agent.agy.AgyQueueCallback
import ai.antigem.data.agent.agy.AgyDelivery
import ai.antigem.data.agent.agy.readTurnState
import ai.antigem.data.agent.agy.receiverBusy
import ai.antigem.data.agent.agy.AgyTurnListener
import ai.antigem.data.agent.agy.workerStatus
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChoiceQuestionnaire
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.cloud.CloudDesktopPrefs
import ai.antigem.ui.cloud.CloudDesktopServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * chat_mcp: the app's chats as an MCP surface, without the page.
 *
 * The tools read the same flows the chat screen reads and act through the app's own objects, so an agent can
 * list chats, read one, stop one and start a new one without tapping. Only the chat the user has open is live in
 * the app: every other chat is read from its agent, which is slower but current.
 * A chat of its own is started with JarvisDriver.create, which keeps a private backend on it (the way a task's
 * chat works), so starting or prompting a chat never moves the page and never detaches the chat on screen.
 * Served by AndroidLocalBridgeServer at /chat, and included in the aggregated Kirino Ultra Max endpoint.
 */
object ChatMcp {

    const val INSTRUCTIONS = "Works with the Kirino app's chats, not its page: list them (chat_list), read one " +
        "(chat_status, chat_messages), stop one (chat_stop), or start a new one (chat_new). " +
        "chat_new takes parent (the chat that started it) and chat_prompt takes from (the chat that sends): both are " +
        "your own chat id from the hidden line in your messages, and a delivered prompt starts with " +
        "[from <agent> chat <id>]. reply_to on either tool sends a callback prompt back when the chat settles " +
        "(finishes its turn, or waits on an approval or a question). Phone AGY requires turn receipts. " +
        "Immediate phone AGY sends can report approval waits and then the same turn's verified completion. " +
        "Queued sends report completion only. chat_models lists each harness's models; " +
        "chat_kv is a blackboard shared by a chat tree. " +
        "Only the chat the user has open is live; the others are read from their agent and get a backend of their own. " +
        "A new chat starts in the background and joins the chat list in a few seconds; the page does not move. " +
        "The app must be running on this phone; nothing here touches other apps."

    private const val DEFAULT_LIMIT = 15
    private const val MAX_LIMIT = 50
    /** Characters kept per question text and option label in chat_status. */
    private const val QUESTION_CHARS = 1_000
    /** How deep a chat tree may nest (edges from the root), and how many chats it may hold in all. */
    private const val MAX_TREE_DEPTH = 4
    private const val MAX_TREE_DESCENDANTS = 1_000
    /** The longest chat_wait: the bridge socket gives up after 30 seconds. */
    private const val WAIT_MAX_SECONDS = 20.0
    /** chat_prompt images: how many at most, and the largest file read (it is shrunk before it is sent). */
    private const val MAX_IMAGES = 8
    private const val MAX_IMAGE_BYTES = 50L * 1024 * 1024
    /** reply_to: how often the watched chat is checked, the grace before an already-settled chat is reported, and the life of a watch. */
    private const val CALLBACK_POLL_MS = 1_000L
    private const val CALLBACK_GRACE_MS = 6_000L
    /** A chat the list does not know yet (just created) may take this long to show its first turn. */
    private const val CALLBACK_START_MS = 60_000L
    /** The safety ceiling only: a watch stays armed until its chat settles, so a long worker turn wakes the parent once. */
    private const val CALLBACK_TIMEOUT_MS = 2 * 60 * 60_000L
    /** Characters of the watched chat's latest reply kept in a callback. */
    private const val CALLBACK_REPLY_CHARS = 700
    /** A callback that just prompted a chat is not answered by a callback back into it within this window (ping-pong). */
    private const val CALLBACK_LOOP_WINDOW_MS = 5 * 60_000L
    /** How many temporary-id aliases are kept at most: the map is a session cache, not a store. */
    private const val MAX_ID_ALIASES = 512
    /** How many links one alias chain is followed: a cycle or a runaway chain stops there. */
    private const val MAX_ID_ALIAS_HOPS = 16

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
        put(tool("chat_list",
            "List the app's chats, newest first by default: id, title, agent, whether it is running, whether it is " +
                "read-only, the model, the project and workspace, how long ago it changed, and the open approvals in " +
                "it. Filters combine; the tree filters walk the sidebar tree, and sort changes the order.",
            emptyList(),
            "agent" to prop("string", "Only this agent's chats: agy, claude, opencode, codex, dsh, local"),
            "running" to prop("boolean", "Only chats that are running"),
            "pinned" to prop("boolean", "Only pinned (true) or unpinned (false) chats"),
            "parent" to prop("string", "Only the direct children of this chat id (with recursive: every descendant)"),
            "roots_only" to prop("boolean", "true: only top-level chats, false: only nested ones (not with parent)"),
            "recursive" to prop("boolean", "With parent: list every descendant and its depth (default false)"),
            "include_archived" to prop("boolean", "Include archived chats (default false; archived overrides it)"),
            "archived" to prop("string", "active, archived or all (case-insensitive; overrides include_archived)"),
            "project" to prop("string", "Only chats in this workspace: its folder name, full path or a path suffix"),
            "waiting" to prop("boolean", "true: only chats waiting on an approval or a question, false: only chats waiting on nothing"),
            "read_only" to prop("boolean", "Only read-only (true) or writable (false) chats"),
            "query" to prop("string", "Only chats whose title or id contains this text"),
            "model" to prop("string", "Only chats whose model id contains this text"),
            "updated_after" to prop("number", "Only chats changed at or after this time (epoch ms)"),
            "updated_before" to prop("number", "Only chats changed at or before this time (epoch ms)"),
            "updated_within_minutes" to prop("number", "Only chats changed in the last N minutes (positive)"),
            "sort" to prop("string", "recent (default), oldest, pinned, running, title"),
            "limit" to prop("number", "How many to return (default 15, at most 50)"),
            "offset" to prop("number", "How many to skip (default 0)")))
        put(tool("chat_status",
            "One chat's state: whether it is the one on screen, whether it is running or read-only, the approvals and " +
                "questions waiting in it, and whether older messages are not loaded. Without an id, the chat on screen.",
            emptyList(), "id" to prop("string", "Chat id (default: the chat on screen)")))
        put(tool("chat_messages",
            "Read a chat's messages, newest first by default, with tool calls left out unless asked. Without an id, " +
                "the chat on screen. Long texts are cut to max_chars and marked.",
            emptyList(),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "limit" to prop("number", "How many messages (default 15, at most 50)"),
            "offset" to prop("number", "How many to skip (default 0)"),
            "from_end" to prop("boolean", "Newest first (default true)"),
            "role" to prop("string", "Only user, assistant or all (default all)"),
            "include_tools" to prop("boolean", "Include tool calls (default false)"),
            "include_thoughts" to prop("boolean", "Include the model's thinking text (default false)"),
            "max_chars" to prop("number", "Characters kept per message (default 800, at most 30000)")))
        put(tool("chat_prompt",
            "Send a prompt into a chat, including one that is not on screen (it gets a backend of its own, so the page " +
                "does not move and the user's attachments are left alone). The prompt is tagged with its sender, and " +
                "reply_to reports settlement. Immediate phone AGY also reports completion after an approval wait. images sends local image files with it, and " +
                "never touches the attachments the user has in the input box. Without an id, the chat on screen.",
            listOf("from"),
            "text" to prop("string", "What to send (needed unless images is given)"),
            "queue_if_busy" to prop("boolean", "Phone AGY only. If busy or already queued, append in memory and return sent=false, queued=true and queue_id. Queued reply_to requires bridge turn receipts and reports only that turn's verified completion. Stop holds the queue for retry or deletion. Idle chats with an empty queue send immediately."),
            "images" to JSONObject().put("type", "array")
                .put("description", "Absolute paths of local image files to send with the prompt (at most $MAX_IMAGES); each is checked and shrunk first")
                .put("items", JSONObject().put("type", "string")),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "from" to prop("string", "Required: your own chat id from the hidden line \"Your chat id: ...\" in your messages; the delivered prompt says who sent it."),
            "reply_to" to prop("string", "Optional callback chat. Phone AGY requires bridge turn receipts. Immediate sends report new pending approvals and then verified completion, queued sends only completion. Cancelled or unverifiable turns have no final callback. Other chats report the first settled state."),
            "read_only" to prop("boolean", "Mark the chat read-only (true: the user sees a compact viewer bar instead of the input, with a Take over button) or clear it (false); omitted leaves it unchanged. A read-only chat still takes prompts from you")))
        put(tool("chat_model",
            "Change one chat's model, by id (never the chat on screen by default: naming the chat is required). " +
                "AGY, OpenCode, Codex and DSH chats switch without the screen moving; the open chat's chip updates too.",
            listOf("id", "model"),
            "effort" to prop("string", "Optional AGY thought_level"),
            "id" to prop("string", "Chat id (required: no default, so another chat is never switched by accident)"),
            "mode" to prop("string", "OpenCode agent override (build, plan, notools or custom). Otherwise uses the model profile."),
            "model" to prop("string", "The model's id, e.g. provider/model")))
        put(tool("chat_open",
            "Show a chat on screen, by id, so the user sees it. It moves the page, and it refuses a chat that " +
                "has no session yet.",
            listOf("id"), "id" to prop("string", "Chat id (required)")))
        put(tool("chat_open_window",
            "Open the floating chat window on one chat, by id, so it is visible beside the main window. Until the " +
                "windows split their state, both show that chat.",
            listOf("id"), "id" to prop("string", "Chat id (required)")))
        put(tool("chat_fork",
            "Copy a chat into a new one and show the copy, by id. It moves the page and the other agents are " +
                "detached from it.",
            listOf("id"), "id" to prop("string", "Chat id (required)")))
        put(tool("chat_delete",
            "Delete one chat for good, by id. Naming the chat is required, so nothing is deleted by default; " +
                "deleting the chat on screen opens a new one. AGY ACP cannot permanently delete chats.",
            listOf("id"), "id" to prop("string", "Chat id (required)")))
        put(tool("chat_rename",
            "Rename one chat, by id. The user sees the new title in the list.",
            listOf("id", "title"),
            "id" to prop("string", "Chat id (required)"),
            "title" to prop("string", "The new title")))
        put(tool("chat_archive",
            "Archive or unarchive one chat, by id (archived by default). Archived chats leave the list unless it " +
                "includes them.",
            listOf("id"),
            "id" to prop("string", "Chat id (required)"),
            "archived" to prop("boolean", "Archive (default true) or unarchive")))
        put(tool("chat_pin",
            "Pin a chat to the top of the sidebar list, or unpin it, like the sidebar's long-press. Only a top-level " +
                "chat can be pinned (a nested one cannot). The sidebar updates at once.",
            listOf("id"),
            "id" to prop("string", "Chat id (required)"),
            "pinned" to prop("boolean", "Pin (default true) or unpin (false)")))
        put(tool("chat_mode",
            "Read the chat modes a chat or harness offers and the one in use, or switch a chat's mode. Modes are the " +
                "harness's own pills (OpenCode's agent, Codex/DSH plan, Claude plan / manual); approval and autonomy " +
                "policies are never modes.",
            emptyList(),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "agent" to prop("string", "Harness to read (agy, claude, opencode, codex, dsh) when no chat is named"),
            "mode" to prop("string", "Switch the chat to this mode (needs a chat: id or the one on screen)")))
        put(tool("chat_approve",
            "Approve the tool calls a chat is waiting on, optionally only one tool by name. chat_status lists " +
                "what is waiting. Without an id, the chat on screen.",
            emptyList(),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "key" to prop("string", "One AGY permission key from chat_pending (optional)"),
            "tool" to prop("string", "Only this waiting tool's name (default: everything waiting)")))
        put(tool("chat_reject",
            "Reject the tool calls a chat is waiting on, optionally only one tool by name. " +
                "Without an id, the chat on screen.",
            emptyList(),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "key" to prop("string", "One AGY permission key from chat_pending (optional)"),
            "tool" to prop("string", "Only this waiting tool's name (default: everything waiting)"),
            "reason" to prop("string", "What to tell the agent (optional)")))
        put(tool("chat_answer",
            "Answer the question a chat is waiting on: one string per question (an option's text or id, or a written " +
                "answer). AGY ACP cannot answer questions. Another agent's chat that is not on screen " +
                "needs a live backend, so prompt it first.",
            listOf("answers"),
            "id" to prop("string", "Chat id (default: the chat on screen)"),
            "answers" to JSONObject().put("type", "array").put("description", "One answer per question, in order")
                .put("items", JSONObject().put("type", "string")),
            "tool" to prop("string", "Only if this tool is the one asking (optional)")))
        put(tool("chat_search",
            "Find chats by a word in their title or their agent's name.",
            listOf("query"),
            "query" to prop("string", "What to look for"),
            "limit" to prop("number", "How many to return (default 15, at most 50)"),
            "offset" to prop("number", "How many to skip (default 0)")))
        put(tool("chat_stop",
            "Stop what a chat is doing, including a chat that is not on screen. Without an id, the chat on screen.",
            emptyList(), "id" to prop("string", "Chat id (default: the chat on screen)")))
        put(tool("chat_new",
            "Start a new chat on an agent in the background and return its id. The page does not move; the chat joins " +
                "the list in a few seconds. Give text to prompt it right away. Every chat started this way nests " +
                "under the chat that started it, and a tree stays at most $MAX_TREE_DEPTH levels and $MAX_TREE_DESCENDANTS chats.",
            listOf("parent"),
            "agent" to prop("string", "agy, claude, opencode, codex, dsh (default: the agent picked for new chats)"),
            "parent" to prop("string", "Required: the chat that started it. Pass your own chat id from the hidden line \"Your chat id: ...\" in your messages."),
            "text" to prop("string", "The first prompt (optional)"),
            "title" to prop("string", "A name for the chat, set at once instead of renaming it later (optional)"),
            "project" to prop("string", "The project folder (optional)"),
            "model" to prop("string", "The model for that chat (optional)"),
            "effort" to prop("string", "Reasoning effort for the new chat: codex (low, medium, high, xhigh…), claude, dsh, opencode (its thinking variants), or an Antigravity thinking level (ACP thought_level) (optional)"),
            "mode" to prop("string", "Chat mode for the new chat: OpenCode agent (build, plan…), Codex plan or default, Claude plan or default (DeepSeek Harness: use chat_mode after creating it) (optional)"),
            "reply_to" to prop("string", "Optional callback chat, requires text. Phone AGY requires turn receipts and can report approval waits followed by verified completion of the same turn. Other chats report the first settled state."),
            "target" to prop("string", "Where to run agy, opencode or codex: phone or cloud (optional; defaults to cloud when parent is a cloud chat and the remote host is configured, otherwise phone; dsh always runs on cloud)"),
            "read_only" to prop("boolean", "Start it read-only: the user sees a compact viewer bar instead of the input until they take it over; you can still prompt it (optional)")))
        put(tool("chat_reparent",
            "Move an existing chat under another chat in the sidebar tree, or detach it back to a root. " +
                "The move is refused when it would make a chat its own parent or a loop. Display only: the " +
                "chat's agent session does not change.",
            listOf("id"),
            "id" to prop("string", "Chat id (required: the chat to move)"),
            "parent" to prop("string", "The chat to nest it under (omit or empty: detach it to a root)")))
        put(tool("chat_stop_tree",
            "Stop a chat and every running chat under it, all at once. Naming the chat is required.",
            listOf("id"), "id" to prop("string", "Chat id (required: the top of the tree to stop)")))
        put(tool("chat_compact",
            "Compact a chat's context now, when its live backend can. The chat must not be working on a turn.",
            listOf("id"), "id" to prop("string", "Chat id (required: the chat to compact)")))
        put(tool("chat_pending",
            "Everything a chat and its whole subtree are waiting on, in one call: approvals and choice questions. " +
                "Questions are read from chats already live in the app (an idle chat is not loaded for them). " +
                "Without an id, the chat on screen.",
            emptyList(), "id" to prop("string", "Chat id (default: the chat on screen)")))
        put(tool("chat_results",
            "The latest assistant message of several chats at once, with each one's busy and waiting state.",
            listOf("ids"),
            "ids" to JSONObject().put("type", "array").put("description", "Chat ids, at most 20")
                .put("items", JSONObject().put("type", "string")),
            "max_chars" to prop("number", "Characters kept per reply (default 800, at most 30000)")))
        put(tool("chat_wait",
            "Wait on several chats and return as soon as any of them goes idle or starts waiting on an approval " +
                "or a question (at most 20 seconds).",
            listOf("ids"),
            "ids" to JSONObject().put("type", "array").put("description", "Chat ids to watch")
                .put("items", JSONObject().put("type", "string")),
            "timeout" to prop("number", "Seconds to wait (default 10, at most 20)")))
        put(tool("chat_models",
            "The harnesses (agy, claude, opencode, codex, dsh) and the models each one currently offers, with the " +
                "selected model marked, so a model id can be passed to chat_new or chat_model without guessing.",
            emptyList(),
            "agent" to prop("string", "Only this harness: agy, claude, opencode, codex, dsh"),
            "target" to prop("string", "Where to read agy/opencode/codex models from: phone or cloud (optional; default phone, cloud reads the remote host's agy/opencode/codex models)"),
            "limit" to prop("number", "How many models per harness (default 40, at most 200)")))
        put(tool("chat_kv",
            "A small key-value blackboard shared by a whole chat tree: get, set, list or delete one entry. " +
                "The tree's root chat scopes it, so a parent and its subagents read the same handoff notes.",
            listOf("op"),
            "op" to prop("string", "get, set, list or delete"),
            "key" to prop("string", "The entry's name (required except for list)"),
            "value" to prop("string", "What to store (set only): text; JSON text is read back parsed"),
            "root" to prop("string", "Any chat id in the tree (default: the chat on screen); its root scopes the store")))
        put(tool("cloud_pull_file",
            "Pull a file (an APK, a log, a build output…) from the Cloud box onto this phone's Downloads folder. " +
                "remote_path must be an absolute path under /data/ with no \"..\" segments; the file is saved in " +
                "/sdcard/Download/ and its local path, size and sha256 are returned.",
            listOf("remote_path"),
            "remote_path" to prop("string", "Absolute path of the file on the Cloud box (must start with /data/)"),
            "dest_name" to prop("string", "File name inside /sdcard/Download/ (optional; defaults to the remote file's name)"),
            "overwrite" to prop("boolean", "Overwrite an existing file in /sdcard/Download/ (default false)"),
            "box" to prop("string", "Box to pull from: its id or InstaBox machine name (optional; default the active box)")))
        put(tool("cloud_status",
            "Read the Cloud InstaBox machine's live state: running (with uptime and the remaining session cap), " +
                "suspended, or cooling down. Also returns the cooldown deadline the Cloud tab shows, so a caller " +
                "can tell whether waking it now would be refused.",
            emptyList(),
            "box" to prop("string", "Box to read: its id or InstaBox machine name (optional; default the active box)")))
        put(tool("cloud_sleep",
            "Suspend (power off) the Cloud InstaBox machine, the same action as the Cloud tab's Sleep pill. " +
                "With wait=true it polls until the machine reaches a steady state and reports suspended=true.",
            emptyList(),
            "wait" to prop("boolean", "Poll until the sleep settles instead of returning at once (default true)"),
            "box" to prop("string", "Box to suspend: its id or InstaBox machine name (optional; default the active box)")))
    })

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        val vm = ChatViewModelHolder.get(context.applicationContext as Application)
        return try {
            dispatch(vm, context, name, args)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            error(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun dispatch(vm: ChatViewModel, context: Context, name: String, args: JSONObject): JSONObject =
        when (name) {
            "chat_list" -> list(vm, args)
            "chat_status" -> status(vm, args)
            "chat_messages" -> messages(vm, args)
            "chat_prompt" -> prompt(vm, args)
            "chat_model" -> model(vm, args)
            "chat_open" -> open(vm, args)
            "chat_open_window" -> openWindow(context, vm, args)
            "chat_fork" -> fork(vm, args)
            "chat_delete" -> delete(vm, args)
            "chat_rename" -> rename(vm, args)
            "chat_archive" -> archive(vm, args)
            "chat_pin" -> pin(vm, args)
            "chat_mode" -> chatMode(vm, args)
            "chat_approve" -> respond(vm, args, approve = true)
            "chat_reject" -> respond(vm, args, approve = false)
            "chat_answer" -> answer(vm, args)
            "chat_search" -> search(vm, args)
            "chat_stop" -> stop(vm, args)
            "chat_new" -> new(vm, args)
            "chat_reparent" -> reparent(vm, args)
            "chat_stop_tree" -> stopTree(vm, args)
            "chat_compact" -> compact(vm, args)
            "chat_pending" -> pending(vm, args)
            "chat_results" -> results(vm, args)
            "chat_wait" -> wait(vm, args)
            "chat_models" -> models(vm, args)
            "chat_kv" -> kv(context, vm, args)
            "cloud_pull_file" -> pullCloudFile(context, args)
            "cloud_status" -> cloudStatus(context, args)
            "cloud_sleep" -> cloudSleep(context, args)
            else -> error("Unknown chat tool \"$name\".")
        }

    private fun list(vm: ChatViewModel, args: JSONObject): JSONObject =
        try {
            listChecked(vm, args)
        } catch (e: BadArgument) {
            error(e.message ?: "A chat_list argument has the wrong JSON type.")
        }

    private fun listChecked(vm: ChatViewModel, args: JSONObject): JSONObject {
        val rawAgent = args.optString("agent").trim().lowercase()
        val agent = if (rawAgent.isBlank()) null else agentOf(rawAgent)
            ?: return error("Unknown agent \"$rawAgent\". Agents: agy, claude, opencode, codex, dsh, local.")
        val onlyRunning = boolArg(args, "running")
        val onlyPinned = boolArg(args, "pinned")
        val parentId = args.optString("parent").trim().takeIf { it.isNotBlank() }?.let { resolveId(it) }
        val rootsOnly = boolArg(args, "roots_only")
        if (rootsOnly == true && parentId != null) {
            return error("roots_only=true and parent cannot be combined: a direct child is never a root.")
        }
        val recursive = boolArg(args, "recursive") ?: false
        if (recursive && parentId == null) return error("recursive needs parent: the chat whose descendants to list.")
        val project = args.optString("project").trim().takeIf { it.isNotBlank() }?.lowercase()
        val onlyWaiting = boolArg(args, "waiting")
        val onlyReadOnly = boolArg(args, "read_only")
        val query = args.optString("query").trim().takeIf { it.isNotBlank() }?.lowercase()
        val model = args.optString("model").trim().takeIf { it.isNotBlank() }?.lowercase()
        val rawArchived = args.optString("archived").trim()
        val archivedFilter = rawArchived.lowercase()
        if (archivedFilter !in setOf("", "active", "archived", "all")) {
            return error("Unknown archived filter \"$rawArchived\". Valid: active, archived, all.")
        }
        // archived (a tri-state) overrides include_archived when it is given
        val includeArchived = if (archivedFilter.isEmpty()) {
            boolArg(args, "include_archived") ?: false
        } else {
            archivedFilter != "active"
        }
        val archivedOnly = archivedFilter == "archived"
        val updatedAfter = longArg(args, "updated_after")
        val updatedBefore = longArg(args, "updated_before")
        val withinMinutes = doubleArg(args, "updated_within_minutes")
        if (withinMinutes != null && withinMinutes <= 0) {
            return error("updated_within_minutes must be a positive number of minutes.")
        }
        val withinCutoff = withinMinutes?.let { System.currentTimeMillis() - (it * 60_000).toLong() }
        val rawSort = args.optString("sort").trim()
        val sort = rawSort.lowercase().ifBlank { "recent" }
        if (sort !in setOf("recent", "oldest", "pinned", "running", "title")) {
            return error("Unknown sort \"$rawSort\". Valid: recent, oldest, pinned, running, title.")
        }
        val tree = chatTree(vm)
        // cloud OpenCode/Codex chats list from the remote host even when the local phone server is stopped:
        // starting their backends on demand is a no-op unless a remote host is configured and harnesses enabled
        if (vm.isRemoteBoxConfigured()) {
            vm.ensureRemoteHarnessStarted(AgentKind.AGY)
            vm.ensureRemoteHarnessStarted(AgentKind.OPENCODE)
            vm.ensureRemoteHarnessStarted(AgentKind.CODEX)
        }
        // pending approvals once for the whole list, with their keys so a hub item is never counted twice
        val pending = JarvisController.allPending()
        val pendingKeysByChat = pending.groupBy { it.chatId }
            .mapValues { (_, ps) -> ps.mapTo(HashSet()) { waitingKey(it) } }
        // what a chat waits on, read once per chat and shared by the waiting filter, the running sort and the row
        val waitingMemo = HashMap<String, Pair<Int, Int>>()
        fun countsOf(id: String): Pair<Int, Int> = waitingMemo.getOrPut(id) {
            vm.agyWorkers.cached(id)?.let { return@getOrPut it.pending.size to 0 }
            val questionKeys = waitingQuestions(liveMessages(vm, id).orEmpty())
                .mapTo(HashSet()) { waitingKey(id, it.stepIndex, it.id) }
            waitingFrom(id, pendingKeysByChat[id].orEmpty(), questionKeys)
        }
        fun waitingNow(c: Conversation): Boolean = countsOf(c.id).let { it.first > 0 || it.second > 0 }

        // the pin store is read once: filtering, sorting and the rows all see the same snapshot
        ai.antigem.data.preferences.PinnedChats.init(vm.getApplication())
        val pinnedIds = ai.antigem.data.preferences.PinnedChats.ids.value
        // a chat the list knows now is not kept as a pending creation, also between calls (and after a UI delete)
        watchCreated(vm)
        val listedIds = vm.listedConversations.value.mapTo(HashSet()) { it.id }
        listedIds.forEach { created.remove(it) }
        val hidden = ai.antigem.data.agent.HiddenChats.hiddenFromList.value
        val enabled = vm.enabledAgents.value
        // the same visibility allConversations applies: a disabled agent's cached chat is not listed
        val unstarted = created.values.filter {
            it.id !in listedIds && it.id !in hidden && it.agent in enabled && (it.agent == AgentKind.AGY || PendingChatDrafts.has(it.id))
        }
        val base = (vm.conversations.value + unstarted).distinctBy { it.id }.map { c ->
            val state = if (c.agent == AgentKind.AGY) vm.agyWorkers.cached(c.id) else null
            if (state == null) c else c.copy(isRunning = state.busy)
        }

        // with recursive: every descendant of parent, breadth first, with its depth (cycle-safe, parent excluded)
        val depthOf = HashMap<String, Int>()
        if (recursive && parentId != null) {
            val queue = ArrayDeque<String>()
            val visited = HashSet<String>().apply { add(parentId) }
            tree.childrenOf[parentId].orEmpty().forEach { child ->
                if (visited.add(child)) { depthOf[child] = 1; queue.add(child) }
            }
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                val depth = depthOf[id] ?: 0
                tree.childrenOf[id].orEmpty().forEach { child ->
                    if (visited.add(child)) { depthOf[child] = depth + 1; queue.add(child) }
                }
            }
        }

        val matched = base
            .filter { agent == null || it.agent == agent }
            .filter { if (archivedOnly) it.archived else includeArchived || !it.archived }
            .filter { onlyRunning == null || it.isRunning == onlyRunning }
            .filter { onlyPinned == null || (it.id in pinnedIds) == onlyPinned }
            .filter { rootsOnly == null || (tree.parentOf[it.id] == null) == rootsOnly }
            .filter { parentId == null || (if (recursive) depthOf.containsKey(it.id) else tree.parentOf[it.id] == parentId) }
            .filter { project == null || inProject(it, project) }
            .filter { onlyReadOnly == null || (it.readOnly || ChatReadOnly.isReadOnly(it.id)) == onlyReadOnly }
            .filter { query == null || it.title.lowercase().contains(query) || it.id.lowercase().contains(query) }
            .filter { model == null || it.modelId.lowercase().contains(model) }
            .filter { updatedAfter == null || it.updatedAt >= updatedAfter }
            .filter { updatedBefore == null || it.updatedAt <= updatedBefore }
            .filter { withinCutoff == null || it.updatedAt >= withinCutoff }
            .filter { onlyWaiting == null || waitingNow(it) == onlyWaiting }

        val ordered = when (sort) {
            "oldest" -> matched.sortedWith(compareBy { it.updatedAt })
            "pinned" -> matched.sortedWith(
                compareByDescending<Conversation> { it.id in pinnedIds }.thenByDescending { it.updatedAt }
            )
            "running" -> matched.sortedWith(
                compareByDescending<Conversation> { it.isRunning }
                    .thenByDescending { waitingNow(it) }
                    .thenByDescending { it.updatedAt }
            )
            "title" -> matched.sortedWith(
                compareBy<Conversation> { it.title.lowercase() }.thenByDescending { it.updatedAt }
            )
            else -> matched.sortedWith(compareByDescending { it.updatedAt })
        }
        val rows = ordered.map { conv ->
            row(
                vm, conv, tree,
                waitingCounts = countsOf(conv.id),
                pinnedIds = pinnedIds,
                // a prompted chat has a session already; it is only waiting for the sidebar to sync
                unstarted = conv.agent != AgentKind.AGY && ((conv.id !in prompted && ai.antigem.data.chat.PendingChatDrafts.has(conv.id)) ||
                    (conv.id !in listedIds && conv.id !in prompted))
            ).apply { depthOf[conv.id]?.let { put("depth", it) } }
        }
        return json(paged("chats", rows, args))
    }

    private suspend fun status(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val acp = if (conv.agent == AgentKind.AGY) vm.agyWorkers.status(conv.id) else null
        val listed = acp != null || vm.listedConversations.value.any { it.id == conv.id }
        val pending = if (acp != null) emptyList() else JarvisController.allPending().filter { it.chatId == conv.id }
        // choice questions are not approvals: they wait in the messages, so they are read from there
        val msgs = if (listed) chatMessagesFor(vm, conv) else emptyList()
        val questions = waitingQuestions(msgs)
        // the latest failure a caller can act on (quota / cooldown / auth / offline): explicit error fields
        // first, then only the newest assistant reply when it carries an explicit error signal (never ordinary
        // assistant prose that merely discusses "401" or "rate limit")
        val lastAssistant = msgs.lastOrNull { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }?.content
        val lastReply = lastAssistant?.let { JarvisText.reply(it) }
        val errorFields = listOfNotNull(
            vm.conversationError.value?.takeIf { conv.id == vm.currentConversation.value?.id },
            openCodeOf(vm, conv.id)?.conversationError?.value,
            codexOf(vm, conv.id)?.conversationError?.value,
            dshOf(vm, conv.id)?.conversationError?.value,
            claudeOf(vm, conv.id)?.conversationError?.value,
            lastReply?.error
        )
        val explicitKind = errorFields.firstNotNullOfOrNull { classifyChatError(it, explicitError = true) }
        val errorCandidate = errorFields.firstOrNull { classifyChatError(it, explicitError = true) != null }
            ?: lastReply?.text?.takeIf { classifyChatError(it) != null }
        val errorKind = explicitKind ?: lastReply?.text?.let { classifyChatError(it) }
        return json(row(vm, conv).apply {
            if (acp != null) {
                remove("model")
                if (acp.model.isNotBlank()) put("model", acp.model)
                if (acp.effort.isNotBlank()) put("effort", acp.effort)
            }
            if (errorKind != null) {
                put("error_kind", errorKind)
                errorCandidate?.takeIf { it.isNotBlank() }?.let { put("error", it.trim().take(300)) }
            }
            put("busy", acp?.busy ?: (listed && JarvisDriver.isBusy(conv.id)))
            if (acp != null) {
                put("state", acp.state)
                put("running", acp.busy)
            }
            put("older_loaded", listed && !vm.hasOlderMessages(conv.id))
            if (!listed) put("note", "That chat has no session yet: it joins the list after its first turn.")
            if (conv.id == vm.currentConversation.value?.id) {
                put("streaming", vm.isStreaming.value)
                put("messages_shown", vm.messages.value.size)
            }
            // what the live backend already knows about the context window; nothing is loaded for it
            contextOf(vm, conv)?.let { (used, limit) ->
                if (used > 0) put("context_used", used)
                if (limit > 0) put("context_limit", limit)
            }
            put("waiting", if (acp != null) waitingJson(vm, conv.id) else JSONArray().apply {
                pending.forEach { put(JSONObject().put("tool", it.tool).put("risk", it.risk.name.lowercase()).put("summary", it.summary)) }
                questions.forEach { t ->
                    questionsJson(t.questionnaire, QUESTION_CHARS)?.let { qs ->
                        put(JSONObject().put("tool", t.name).put("kind", "question").put("id", t.id).put("questions", qs))
                    }
                }
            })
        })
    }

    private suspend fun messages(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (conv.agent != AgentKind.AGY && vm.allConversations.value.none { it.id == conv.id }) {
            return error("That chat has no session yet, so it has no messages. Send it a prompt first.")
        }
        val onScreen = conv.id == vm.currentConversation.value?.id && !vm.hasOlderMessages(conv.id)
        var msgs = chatMessagesFor(vm, conv)
        val role = args.optString("role", "all").lowercase()
        if (role != "all") msgs = msgs.filter { roleName(it) == role }
        msgs = msgs.filter { it.content.isNotBlank() || it.toolCalls.isNotEmpty() }
        if (msgs.isEmpty()) return error("Nothing could be read from chat \"${conv.id}\". A chat that was just created may need a moment.")
        val newestFirst = args.optBoolean("from_end", true)
        val max = args.optInt("max_chars", 800).coerceIn(100, 30_000)
        val includeTools = args.optBoolean("include_tools")
        val includeThoughts = args.optBoolean("include_thoughts")
        val items = (if (newestFirst) msgs.reversed() else msgs).map { m ->
            JSONObject().apply {
                put("role", roleName(m))
                val whole = JarvisText.report(m.content)
                put("text", if (whole.length > max) whole.take(max) + "…" else whole)
                if (whole.length > max) { put("chars", whole.length); put("cut", true) }
                if (includeThoughts && !m.thoughtText.isNullOrBlank()) put("thought", m.thoughtText.orEmpty().take(max))
                if (includeTools && m.toolCalls.isNotEmpty()) put("tools", JSONArray().apply {
                    m.toolCalls.take(12).forEach { t ->
                        put(JSONObject().put("name", t.name).put("command", t.command.take(160)).put("status", t.status).apply {
                            // a question still waiting: its prompt and options, so a caller can answer it
                            if (t.status == "AWAITING_CHOICE") questionsJson(t.questionnaire, max)?.let { put("questions", it) }
                        })
                    }
                })
                if (m.isStreaming) put("streaming", true)
                put("time", ago(m.createdAt))
            }
        }
        return json(paged("messages", items, args).apply {
            put("chat_id", conv.id)
            put("order", if (newestFirst) "newest_first" else "oldest_first")
            put("live", onScreen)
        })
    }

    private suspend fun stop(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        // a chat that is not working is left alone: the agent is told, instead of a stop that did nothing
        val wasRunning = if (conv.agent == AgentKind.AGY) vm.agyWorkers.status(conv.id).busy
            else JarvisDriver.isBusy(conv.id) || conv.isRunning || conv.notFullyIdle
        val result = if (!wasRunning) "was not running" else when {
            conv.agent == AgentKind.AGY -> { vm.agyWorkers.cancel(conv.id); "Cancellation requested." }
            // a task stops through its own backend (JarvisTasks.stop, remote-aware); a cloud chat stops
            // through the routed remote backend, never the local phone one
            ai.antigem.data.jarvis.JarvisTasks.isTask(conv.id) -> JarvisController.stopChat(conv.id)
            conv.agent == AgentKind.OPENCODE && vm.isBoxChatId(conv.id, conv.agent) ->
                vm.openCodeBackendFor(conv.id).interrupt(conv.id).fold({ "Stopped." }, { "Could not stop: ${it.message}" })
            conv.agent == AgentKind.CODEX && vm.isBoxChatId(conv.id, conv.agent) ->
                vm.codexBackendFor(conv.id).interrupt(conv.id).fold({ "Stopped." }, { "Could not stop: ${it.message}" })
            else -> JarvisController.stopChat(conv.id)
        }
        bumpTargetGeneration(conv.id)
        return json(row(vm, conv).apply {
            put("was_running", wasRunning)
            put("result", result)
            put("on_screen", conv.id == vm.currentConversation.value?.id)
        })
    }

    private suspend fun model(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the chat whose model changes. No default, so another chat is never switched.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val model = args.optString("model").trim()
        if (model.isBlank()) return error("Pass model: the model's id, e.g. provider/model.")
        // whether the switch stopped a running turn is observed after it, not assumed before it
        if (args.has("mode") && conv.agent != AgentKind.OPENCODE) return error("Only OpenCode accepts mode here. Use chat_mode.")
        if (args.has("effort") && conv.agent != AgentKind.AGY) return error("Only AGY accepts effort here.")
        val busyBefore = JarvisDriver.isBusy(conv.id)
        val onScreen = conv.id == vm.currentConversation.value?.id
        val profile = ai.antigem.data.agent.ModelProfile.read(vm.getApplication<Application>(), conv.agent, model)
        val dsh = if (onScreen) vm.dshBackend else JarvisDriver.dshOf(conv.id)
        if (conv.agent == AgentKind.DSH && profile.mode != null && dsh == null)
            return error("Open this DSH chat to apply its saved mode.")
        val applied: Result<Unit>? = when (conv.agent) {
            AgentKind.AGY -> runCatching { vm.agyWorkers.switch(conv.id, model, args.optString("effort").trim()) }
            AgentKind.OPENCODE -> {
                val backend = if (onScreen) vm.openCodeBackendFor(conv.id) else
                    JarvisDriver.openCodeOf(conv.id) ?: JarvisTasks.openCodeBackendOf(conv.id) ?: vm.openCodeBackendFor(conv.id)
                backend.applyProfile(conv.id, model, profile.copy(mode = args.optString("mode").trim().ifBlank { profile.mode }))
            }
            AgentKind.CODEX -> vm.codexBackendFor(conv.id).switchProfileOf(conv.id, model, profile.effort)
            AgentKind.DSH -> (dsh ?: vm.dshBackend).switchModelOf(conv.id, model, profile.effort)
            else -> return error(
                "chat_model switches opencode, codex, dsh chats. A ${conv.agent.name.lowercase()} chat changes its " +
                    "model in the app."
            )
        }
        applied?.exceptionOrNull()?.let { return error("Could not switch: ${it.message ?: it.javaClass.simpleName}") }
        if (conv.agent == AgentKind.CODEX) profile.effort?.let { vm.codexPrefs.setEffortOf(conv.id, it) }
        if (conv.agent == AgentKind.CODEX || conv.agent == AgentKind.DSH) {
            profile.mode?.let { mode ->
                if (conv.agent != AgentKind.DSH || dsh?.planMode?.value != (mode == "plan"))
                    setMode(vm, conv.id, conv.agent, mode, vm.currentConversation.value?.id == conv.id)
                        ?.let { return error("Model switched, mode unchanged. $it") }
            }
        }
        val busyAfter = if (busyBefore) {
            delay(1_500)
            JarvisDriver.isBusy(conv.id)
        } else {
            false
        }
        val now = if (onScreen) vm.currentConversation.value?.modelId else null
        return json(row(vm, conv).apply {
            put("switched", true)
            if (conv.agent == AgentKind.AGY) {
                remove("model")
                vm.agyWorkers.model(conv.id).takeIf { it.isNotBlank() }?.let { put("model", it) }
            } else put("model", model)
            put("on_screen", onScreen)
            if (busyBefore) {
                put("busy_before", true)
                put("turn_kept", busyAfter)
                put("note", if (busyAfter) "The turn went on with the model ready for its next message." else
                    "Switching the model stopped that chat's turn.")
            } else {
                put("note", "The chat's next turn uses that model; the screen did not move.")
            }
            now?.let { put("current_model", it) }
        })
    }

    /** The harnesses and the models each one offers now, so a caller never has to guess a model id. */
    private suspend fun models(vm: ChatViewModel, args: JSONObject): JSONObject {
        val raw = args.optString("agent").trim().lowercase()
        val only = if (raw.isBlank()) null else (agentOf(raw)
            ?: return error("Unknown harness \"$raw\". Harnesses: agy, claude, opencode, codex, dsh."))
        if (only == AgentKind.LOCAL) return error("The on-device chat is not a harness. Harnesses: agy, claude, opencode, codex, dsh.")
        val rawTarget = args.optString("target").trim().lowercase()
        val cloud = rawTarget in setOf("cloud", "box")
        if (rawTarget.isNotBlank() && !cloud && rawTarget !in setOf("phone", "local")) {
            return error("Unknown target \"$rawTarget\". Valid: phone, cloud.")
        }
        if (cloud && !vm.isRemoteBoxConfigured()) {
            return error("Remote cloud host is not configured. Set the Remote URL and Bridge token in DSH settings first.")
        }
        if (cloud && only != null && only !in setOf(AgentKind.AGY, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH)) {
            return error("target=\"cloud\" is only supported for agy, dsh, opencode, codex; ${only.name.lowercase()} chats always run on this phone.")
        }
        val limit = args.optInt("limit", 40).coerceIn(1, 200)
        val order = listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH)
        return json(JSONObject().apply {
            put("harnesses", JSONArray().apply {
                order.filter { only == null || it == only }.forEach { kind ->
                    val all = modelsOf(vm, kind, cloud)
                    val selected = selectedModelOf(vm, kind, cloud)
                    put(JSONObject().apply {
                        put("agent", kind.name.lowercase())
                        put("target", if (kind == AgentKind.DSH || (cloud && kind in setOf(AgentKind.AGY, AgentKind.OPENCODE, AgentKind.CODEX))) "cloud" else "phone")
                        put("enabled", kind in vm.enabledAgents.value)
                        if (selected.isNotBlank()) put("selected", selected)
                        put("count", all.size)
                        put("models", JSONArray().apply {
                            all.take(limit).forEach { m ->
                                put(JSONObject().put("id", m.id).put("name", m.displayName.ifBlank { m.id }).apply {
                                    if (m.id == selected) put("selected", true)
                                    if (m.isDefault) put("default", true)
                                    val defaults = ai.antigem.data.agent.ModelProfile.read(vm.getApplication<Application>(), kind, m.id)
                                    defaults.mode?.let { put("profile_mode", it) }
                                    defaults.effort?.let { put("profile_effort", it) }
                                })
                            }
                        })
                        if (all.size > limit) put("has_more", true)
                        if (all.isEmpty()) put("note", "No models loaded: the harness has not listed them yet.")
                    })
                }
            })
        })
    }

    private suspend fun modelsOf(vm: ChatViewModel, agent: AgentKind, cloud: Boolean = false): List<AiModel> = when (agent) {
        AgentKind.AGY -> if (cloud) {
            vm.remoteAgyBackend.refreshModels()
            vm.remoteAgyBackend.availableModels.value
        } else vm.agyBackend.enabledModels.value.ifEmpty { vm.agyBackend.availableModels.value }
        AgentKind.CLAUDE -> vm.claudeBackend.availableModels.value
        AgentKind.OPENCODE -> if (cloud) {
            vm.ensureRemoteHarnessStarted(AgentKind.OPENCODE)
            if (vm.remoteOpenCodeBackend.availableModels.value.isEmpty()) {
                vm.remoteOpenCodeBackend.refreshModels()
                kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    while (vm.remoteOpenCodeBackend.availableModels.value.isEmpty()) kotlinx.coroutines.delay(200)
                }
            }
            vm.remoteOpenCodeBackend.availableModels.value
        } else vm.openCodeBackend.availableModels.value
        AgentKind.CODEX -> if (cloud) {
            vm.ensureRemoteHarnessStarted(AgentKind.CODEX)
            if (vm.remoteCodexBackend.availableModels.value.isEmpty()) {
                vm.remoteCodexBackend.refreshModels()
                kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    while (vm.remoteCodexBackend.availableModels.value.isEmpty()) kotlinx.coroutines.delay(200)
                }
            }
            vm.remoteCodexBackend.availableModels.value
        } else vm.codexBackend.availableModels.value
        AgentKind.DSH -> vm.dshBackend.availableModels.value
        AgentKind.LOCAL -> vm.localBackend.availableModels.value
    }

    private fun selectedModelOf(vm: ChatViewModel, agent: AgentKind, cloud: Boolean = false): String = when (agent) {
        AgentKind.AGY -> if (cloud) vm.remoteAgyBackend.selectedModelId.value else vm.agyBackend.selectedModelId.value
        AgentKind.CLAUDE -> vm.claudeBackend.selectedModelId.value
        AgentKind.OPENCODE -> if (cloud) vm.remoteOpenCodeBackend.selectedModelId.value else vm.openCodeBackend.selectedModelId.value
        AgentKind.CODEX -> if (cloud) vm.remoteCodexBackend.selectedModelId.value else vm.codexBackend.selectedModelId.value
        AgentKind.DSH -> vm.dshBackend.selectedModelId.value
        AgentKind.LOCAL -> vm.localBackend.selectedModelId.value
    }

    /** Chats chat_new started that the list has not picked up yet (they stay here so their id is not lost). */
    private val created = java.util.concurrent.ConcurrentHashMap<String, Conversation>()

    /** Of those, the ones that already got a prompt, so they have a session and can be opened or copied. */
    private val prompted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    internal fun isUnstartedDraft(id: String) = id !in prompted && PendingChatDrafts.has(id)

    /**
     * Temporary chat ids an agent has replaced with real ones (a new Codex chat gets its thread id on the first
     * turn). Callers keep using the id they were given, so every tool argument is resolved through this map.
     */
    private val idAliases = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val aliasSnapshot = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val workerAliases = aliasSnapshot.asStateFlow()

    /** Serializes remaps, so two of them cannot compress a chain into a cycle or lose one's rewrite. */
    private val aliasLock = Any()

    /**
     * Records that [oldId] is now [newId]. The chain is compressed on every remap: each alias points straight at
     * its newest id, so a long chain of remaps never runs out of hops. A remap that would close a cycle is ignored.
     */
    fun remapId(oldId: String, newId: String) {
        val old = oldId.trim()
        val new = newId.trim()
        if (old.isEmpty() || new.isEmpty() || old == new) return
        synchronized(aliasLock) {
            val canonical = resolveIdLocked(new)
            // new already leads back to old: aliasing old to it would close a cycle
            if (canonical == old) return
            idAliases[old] = canonical
            // path-compress every chain to one hop (a self-alias from a legacy cycle is dropped)
            idAliases.keys.toList().forEach { key ->
                val resolved = resolveIdLocked(key)
                if (resolved == key) idAliases.remove(key) else if (idAliases[key] != resolved) idAliases[key] = resolved
            }
            // the map is a session cache, not a store: drop arbitrary aliases over the bound
            while (idAliases.size > MAX_ID_ALIASES) {
                val victim = idAliases.keys.firstOrNull { it != old } ?: break
                idAliases.remove(victim)
            }
            aliasSnapshot.value = idAliases.toMap()
            // a running watch follows its chat: keys move under the same lock that registers and checks them
            watches.entries.toList().forEach { (key, token) ->
                val moved = resolvePairKeyLocked(key) ?: return@forEach
                if (moved != key) {
                    watches.remove(key, token)
                    watches.merge(moved, token) { a, b -> if (a >= b) a else b }
                }
            }
            // the guard moves only when its new key is free: two running loops keep their own lock otherwise
            callbackGuards.entries.toList().forEach { (key, guard) ->
                val moved = resolvePairKeyLocked(key) ?: return@forEach
                if (moved != key && callbackGuards[moved] == null) {
                    callbackGuards.remove(key, guard)
                    callbackGuards[moved] = guard
                }
            }
            // callback bookkeeping is keyed by chat id too: move it under the same lock as the watches
            callbackWoken.entries.toList().forEach { (chat, value) ->
                val newChat = resolveIdLocked(chat)
                val newTarget = resolveIdLocked(value.first)
                if (newChat != chat || newTarget != value.first) {
                    callbackWoken.remove(chat, value)
                    callbackWoken.merge(newChat, newTarget to value.second) { a, b -> if (a.second >= b.second) a else b }
                }
            }
            callbackDelivered.entries.toList().forEach { (key, value) ->
                val moved = resolvePairKeyLocked(key) ?: return@forEach
                if (moved != key) {
                    callbackDelivered.remove(key, value)
                    callbackDelivered.merge(moved, value) { a, b -> if (a.second >= b.second) a else b }
                }
            }
            targetGeneration.entries.toList().forEach { (chat, gen) ->
                val moved = resolveIdLocked(chat)
                if (moved != chat) {
                    targetGeneration.remove(chat, gen)
                    targetGeneration.merge(moved, gen) { a, b -> if (a >= b) a else b }
                }
            }
        }
        // the cached row and the prompt mark move with the chat (also from an intermediate id of the chain)
        val target = resolveId(new)
        created.keys.toList().forEach { id ->
            if (id != target && resolveId(id) == target) {
                created.remove(id)?.let { c -> created.putIfAbsent(target, c.copy(id = target, sessionId = target)) }
            }
        }
        prompted.toList().forEach { id ->
            if (id != target && resolveId(id) == target && prompted.remove(id)) prompted.add(target)
        }
    }

    /** [id] as it is known now: a temporary id follows its aliases to the real one (a cycle stops at its first id). */
    fun resolveId(id: String): String = synchronized(aliasLock) { resolveIdLocked(id) }

    private fun resolveIdLocked(id: String): String {
        var cur = id.trim()
        if (cur.isEmpty()) return id
        val seen = HashSet<String>()
        var hops = 0
        while (hops++ < MAX_ID_ALIAS_HOPS && seen.add(cur)) {
            val next = idAliases[cur] ?: break
            if (next == cur) { idAliases.remove(cur); break }
            cur = next
        }
        return cur
    }

    /** "target->reply_to" with both ids resolved, or null when the key is not a pair (under [aliasLock]). */
    private fun resolvePairKeyLocked(key: String): String? {
        val parts = key.split("->", limit = 2)
        if (parts.size != 2) return null
        return "${resolveIdLocked(parts[0])}->${resolveIdLocked(parts[1])}"
    }

    /** The canonical "target->reply_to" key (under [aliasLock]). */
    private fun pairKeyLocked(target: String, replyTo: String): String =
        "${resolveIdLocked(target)}->${resolveIdLocked(replyTo)}"

    /** The VM whose chat list is watched for created-chat eviction, and that watch (one per VM, never duplicated). */
    private val createdWatchVm = java.util.concurrent.atomic.AtomicReference<ChatViewModel?>(null)
    private val createdWatchJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private val createdWatchLock = Any()

    /**
     * Evicts a cached chat from [created] as soon as the app lists it. Without this a chat that was listed and then
     * deleted outside chat_delete would stay cached and come back in chat_list. Idempotent: the same VM keeps one
     * collector, and a new VM replaces the old one instead of adding a second.
     */
    private fun watchCreated(vm: ChatViewModel) {
        synchronized(createdWatchLock) {
            if (createdWatchVm.get() === vm && createdWatchJob.get()?.isActive == true) return
            createdWatchJob.getAndSet(null)?.cancel()
            createdWatchVm.set(vm)
            val job = vm.viewModelScope.launch {
                vm.listedConversations.collect { listed ->
                    val ids = listed.mapTo(HashSet()) { it.id }
                    created.keys.forEach { id -> if (id in ids) created.remove(id) }
                }
            }
            createdWatchJob.set(job)
            job.invokeOnCompletion {
                synchronized(createdWatchLock) {
                    if (createdWatchJob.get() === job) {
                        createdWatchJob.set(null)
                        createdWatchVm.set(null)
                    }
                }
            }
        }
    }

    /** The spawn caps are checked and reserved under this lock; the count is per tree root. */
    private val spawnLock = Any()
    private val spawnReserved = HashMap<String, Int>()

    /**
     * Reserves one place under [parentId]'s tree and returns its root, or the error JSON when the caps refuse it.
     * The reservation counts as a chat until it is released, so two chat_new calls at once cannot both pass the check.
     */
    private fun reserveSpawn(vm: ChatViewModel, parentId: String): Pair<String?, JSONObject?> = synchronized(spawnLock) {
        val tree = chatTree(vm)
        val depth = tree.depth(parentId) + 1
        if (depth > MAX_TREE_DEPTH) {
            return@synchronized null to error("That would nest $depth levels deep; a chat tree is at most $MAX_TREE_DEPTH levels. Use a parent nearer the top.")
        }
        val root = tree.rootOf(parentId)
        val held = spawnReserved[root] ?: 0
        val descendants = tree.subtree(root).size + held
        if (descendants >= MAX_TREE_DESCENDANTS) {
            return@synchronized null to error("The tree under \"$root\" already has $descendants chats; the limit is $MAX_TREE_DESCENDANTS.")
        }
        spawnReserved[root] = held + 1
        root to null
    }

    /** Lets a reserved place go: once the new chat is in the tree, or when starting it failed. */
    private fun releaseSpawn(root: String?) {
        if (root == null) return
        synchronized(spawnLock) {
            val held = spawnReserved[root] ?: return
            if (held <= 1) spawnReserved.remove(root) else spawnReserved[root] = held - 1
        }
    }

    /** The agent an id belongs to, when the chat itself is not listed (a subagent's chat, a fresh one). */
    private fun agentOfId(id: String): AgentKind? = when {
        id.startsWith("ses_") -> AgentKind.OPENCODE
        id.startsWith("agent-") -> AgentKind.CLAUDE
        id.startsWith("thr_") -> AgentKind.CODEX
        Regex("[0-9a-fA-F-]{36}").matches(id) -> AgentKind.CODEX
        else -> null
    }

    /** The app's page and the chat on screen, for the tools that move it. */
    private fun screen(vm: ChatViewModel) = JSONObject().apply {
        put("page", JarvisController.screen.value)
        put("chat_id", vm.currentConversation.value?.id)
    }

    private suspend fun open(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = resolveId(args.optString("id").trim())
        if (id.isBlank()) return error("Pass id: the chat to show. Nothing moves by default.")
        val listed = vm.allConversations.value.firstOrNull { it.id == id }
        if (listed == null) {
            if (created.containsKey(id) && id !in prompted) {
                return error("That chat has no turn yet, so it has no session to open. Send it a prompt first (chat_prompt).")
            }
            val agent = agentOfId(id) ?: return error("No chat with that id. chat_list or chat_search give the ids.")
            vm.selectConversation(id, agent)
        } else {
            vm.selectConversation(id, listed.agent)
        }
        // the chat is on screen only when its page is: ask for it, like app_home does
        vm.requestViewMode("CHAT")
        val shown = await(2_000) {
            vm.currentConversation.value?.id == id && ai.antigem.data.jarvis.JarvisController.screen.value == "chat"
        }
        return json(screen(vm).apply {
            put("chat_id", id)
            put("opened", shown)
            if (!shown) put("note", "The page did not take it; the chat needs a moment or the app refused it.")
        })
    }

    private fun openWindow(context: Context, vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the chat for the window. Nothing opens by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (vm.allConversations.value.none { it.id == conv.id }) {
            return error("That chat has no session yet, so there is nothing to show. Send it a prompt first.")
        }
        return try {
            context.startActivity(ai.antigem.ui.bubble.FloatingChatActivity.intent(context, conv.id))
            json(JSONObject().apply {
                put("launched", true)
                put("chat_id", conv.id)
                put("note", "The window opens over the app; until the windows split their state, both show that chat.")
            })
        } catch (e: Exception) {
            error("Could not open the window: ${e.message ?: e.javaClass.simpleName} (Android may block a background launch).")
        }
    }

    private suspend fun fork(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (conv.agent == AgentKind.AGY) {
            val (root, refusal) = reserveSpawn(vm, conv.id)
            if (refusal != null) return refusal
            try {
                val child = vm.agyWorkers.fork(conv.id)
                vm.selectConversation(child, AgentKind.AGY)
                val shown = await(2500) { vm.currentConversation.value?.id == child }
                return json(screen(vm).put("from", conv.id).put("copied", true)
                    .put("chat_id", child).put("on_screen", shown))
            } finally {
                releaseSpawn(root)
            }
        }
        if (vm.listedConversations.value.none { it.id == conv.id } && conv.id !in prompted) {
            return error("That chat has no session yet, so there is nothing to copy. Send it a prompt first.")
        }
        if (conv.agent == AgentKind.DSH) return error("DeepSeek Harness cannot copy a chat.")
        val before = vm.currentConversation.value?.id
        vm.forkConversation(conv.id)
        // the copy becomes the chat on screen: the user sees it
        val copy = await(2_500) { vm.currentConversation.value?.id != before && vm.currentConversation.value?.id != conv.id }
        val now = vm.currentConversation.value?.takeIf { it.id != before && it.id != conv.id }
        return json(screen(vm).apply {
            put("from", conv.id)
            put("copied", copy)
            now?.let { put("chat_id", it.id) }
            put("note", "The copy is the chat on screen; the other agents were detached from it.")
        })
    }

    private suspend fun delete(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the chat to delete. Nothing is deleted by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (conv.agent == AgentKind.AGY) return error("AGY ACP can close a session but cannot permanently delete it.")
        val onScreen = conv.id == vm.currentConversation.value?.id
        vm.deleteConversation(conv.id)
        val gone = await(2_000) { vm.allConversations.value.none { it.id == conv.id } }
        // a page left pointing at the chat it just lost is replaced by a new chat, instead of "Session not found"
        if (vm.currentConversation.value?.id == conv.id) {
            await(1_000) { vm.currentConversation.value?.id != conv.id }
            if (vm.currentConversation.value?.id == conv.id) vm.startNewChat(conv.agent)
        }
        created.remove(conv.id)
        // an empty chat's persisted row goes with it, so it never resurrects
        ai.antigem.data.chat.PendingChatDrafts.remove(conv.id)
        return json(JSONObject().apply {
            put("deleted", gone)
            put("id", conv.id)
            put("title", conv.title)
            put("on_screen", onScreen)
            if (!gone) put("note", "The app did not drop it yet; it may need a moment, or its agent refused.")
        })
    }

    private suspend fun rename(vm: ChatViewModel, args: JSONObject): JSONObject {
        if (args.optString("id").trim().isBlank()) return error("Pass id: the chat to rename. Nothing is renamed by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val title = args.optString("title").trim()
        if (title.isBlank()) return error("Pass title: the new title.")
        vm.renameConversation(conv.id, title)
        await(1_500) { vm.allConversations.value.firstOrNull { it.id == conv.id }?.title == title }
        val live = vm.allConversations.value.firstOrNull { it.id == conv.id } ?: conv
        return json(row(vm, live).apply {
            put("renamed", live.title == title)
            put("requested_title", title)
        })
    }

    private suspend fun archive(vm: ChatViewModel, args: JSONObject): JSONObject {
        if (args.optString("id").trim().isBlank()) return error("Pass id: the chat to archive. Nothing is archived by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val want = args.optBoolean("archived", true)
        vm.setConversationArchived(conv.id, want)
        await(1_500) { vm.allConversations.value.firstOrNull { it.id == conv.id }?.archived == want }
        val live = vm.allConversations.value.firstOrNull { it.id == conv.id } ?: conv
        return json(row(vm, live).apply {
            // the chat's archive flag now, and whether that is what was asked for
            put("archived", live.archived)
            put("matches", live.archived == want)
        })
    }

    /** Pins a chat to the top of the sidebar (or unpins it), through the same app-level store the drawer reads. */
    private fun pin(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the chat to pin or unpin.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val pinned = if (args.has("pinned")) args.optBoolean("pinned") else true
        // like the sidebar's long-press: only a top-level chat can be pinned (unpinning always works)
        val topLevel = chatTree(vm).parentOf[conv.id] == null
        if (pinned && !topLevel) {
            return error("Only a top-level chat can be pinned: \"${conv.title}\" is nested under another chat.")
        }
        ai.antigem.data.preferences.PinnedChats.init(vm.getApplication())
        ai.antigem.data.preferences.PinnedChats.setPinned(conv.id, pinned)
        return json(row(vm, conv).apply {
            put("top_level", topLevel)
            if (!pinned && !topLevel) put("note", "It was nested, so the sidebar never showed it pinned; the stale pin is gone.")
        })
    }

    /** Reads the chat modes of a chat or harness, and switches a chat's mode when `mode` is given. */
    private suspend fun chatMode(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = resolveId(args.optString("id").trim())
        val rawAgent = args.optString("agent").trim().lowercase()
        val wanted = if (rawAgent.isBlank()) null else agentOf(rawAgent)
            ?: return error("Unknown harness \"$rawAgent\". Harnesses: agy, claude, opencode, codex, dsh.")
        val rawMode = args.optString("mode").trim().takeIf { it.isNotBlank() }
        val screen = vm.currentConversation.value
        val chat = when {
            id.isNotBlank() -> resolve(vm, args) ?: JarvisController.attachedConversation(id)
                ?: return error("No chat with that id. chat_list gives the ids.")
            wanted != null -> screen?.takeIf { it.agent == wanted }
            else -> screen
        }
        if ((chat?.agent ?: wanted) == AgentKind.AGY) return error("AGY ACP exposes no chat modes.")
        if (chat == null) {
            if (wanted == null) return error("No chat on screen. Pass id, or agent to read a harness.")
            if (rawMode != null) return error("Pass id (or open a chat of that harness): a harness alone is read only.")
            val options = modesOf(vm, "", wanted, onScreen = true)
            return json(JSONObject().apply {
                put("agent", rawAgent)
                put("modes", modesJson(options))
                harnessMode(vm, wanted)?.let { put("current", it) }
                if (options.isEmpty()) put("note", "No chat mode is exposed for $rawAgent.")
            })
        }
        val kind = chat.agent
        val onScreen = chat.id == screen?.id
        if (rawMode != null) setMode(vm, chat.id, kind, rawMode, onScreen)?.let { return error(it) }
        val options = modesOf(vm, chat.id, kind, onScreen)
        return json(JSONObject().apply {
            put("chat_id", chat.id)
            put("agent", kind.name.lowercase())
            put("on_screen", onScreen)
            put("modes", modesJson(options))
            val actual = if (kind == AgentKind.OPENCODE) {
                val backend = if (onScreen) vm.openCodeBackendFor(chat.id) else
                    JarvisDriver.openCodeOf(chat.id) ?: JarvisTasks.openCodeBackendOf(chat.id) ?: vm.openCodeBackendFor(chat.id)
                backend.sessionAgent(chat.id).getOrNull()
            } else currentMode(vm, chat.id, kind, onScreen)
            actual?.let { put("current", it) }
            if (options.isEmpty()) put("note", "No chat mode is exposed for ${kind.name.lowercase()}.")
            if (rawMode != null) put("applied", true)
        })
    }

    private fun modesJson(options: List<ChatModes.Option>) = JSONArray().apply {
        options.forEach { o ->
            put(JSONObject().put("id", o.id).put("name", o.name).apply { if (o.description.isNotBlank()) put("description", o.description) })
        }
    }

    /** OpenCode's agents (Build, Plan, the user's own), or the fixed modes of the other harnesses. */
    private fun modesOf(vm: ChatViewModel, id: String, kind: AgentKind, onScreen: Boolean): List<ChatModes.Option> = when (kind) {
        AgentKind.OPENCODE -> {
            val agents = (if (onScreen) vm.openCodeBackendFor(id) else JarvisDriver.openCodeOf(id) ?: JarvisTasks.openCodeBackendOf(id))?.agents?.value.orEmpty()
            if (agents.isEmpty()) ChatModes.OPEN_CODE_FALLBACK
            else agents.map { ChatModes.Option(it.id, it.name.ifBlank { it.id }, it.description) }
        }
        else -> ChatModes.optionsFor(kind)
    }

    private fun harnessMode(vm: ChatViewModel, kind: AgentKind): String? = when (kind) {
        AgentKind.OPENCODE -> vm.openCodeBackend.agent.value
        AgentKind.CODEX -> if (vm.codexBackend.planMode.value) "plan" else "default"
        AgentKind.CLAUDE -> vm.claudeBackend.permissionMode.value
        AgentKind.DSH -> if (vm.dshBackend.planMode.value) "plan" else "default"
        else -> null
    }

    private fun currentMode(vm: ChatViewModel, id: String, kind: AgentKind, onScreen: Boolean): String? = when (kind) {
        AgentKind.OPENCODE -> (if (onScreen) vm.openCodeBackendFor(id) else JarvisDriver.openCodeOf(id) ?: JarvisTasks.openCodeBackendOf(id))?.agent?.value
        // an idle chat has no backend: the mode saved for its thread is what it will run with
        AgentKind.CODEX -> ((if (onScreen) vm.codexBackendFor(id) else JarvisTasks.codexBackendOf(id) ?: JarvisDriver.codexOf(id))
            ?.planMode?.value ?: vm.codexPrefs.planModeOf(id))?.let { if (it) "plan" else "default" }
        AgentKind.CLAUDE -> (if (onScreen) vm.claudeBackend else JarvisDriver.claudeOf(id))?.permissionMode?.value
        AgentKind.DSH -> (if (onScreen) vm.dshBackend else JarvisDriver.dshOf(id))?.planMode?.value?.let { if (it) "plan" else "default" }
        else -> null
    }

    /** Switches the mode; an error text, or null when it was set. */
    private suspend fun setMode(vm: ChatViewModel, id: String, kind: AgentKind, rawMode: String, onScreen: Boolean): String? {
        when (kind) {
            AgentKind.OPENCODE -> {
                val b = (if (onScreen) vm.openCodeBackendFor(id) else JarvisDriver.openCodeOf(id) ?: JarvisTasks.openCodeBackendOf(id)) ?: vm.openCodeBackendFor(id)
                val known = b.agents.value.map { it.id }
                if (known.isNotEmpty() && rawMode !in known) return "No OpenCode agent \"$rawMode\". It has: ${known.joinToString()}."
                b.setAgentOf(id, rawMode).exceptionOrNull()
                    ?.let { return "Could not switch the mode: ${it.message ?: it.javaClass.simpleName}" }
            }
            AgentKind.CODEX -> {
                val mode = ChatModes.resolve(AgentKind.CODEX, rawMode) ?: return "No Codex mode \"$rawMode\". Modes: default, plan."
                // every backend attached to this thread gets it: a stale one would send its next turn in the old mode
                val backends = buildList {
                    if (onScreen) add(vm.codexBackendFor(id))
                    JarvisTasks.codexBackendOf(id)?.let { add(it) }
                    JarvisDriver.codexOf(id)?.let { add(it) }
                    if (JarvisPreferences.currentChatId.value == id &&
                        JarvisPreferences.currentChatAgent.value == AgentKind.CODEX.name
                    ) add(JarvisController.jarvisCodex)
                }.distinct()
                // an idle chat keeps the mode for its thread, applied when it next runs or opens
                vm.codexPrefs.setPlanModeOf(id, mode == "plan")
                backends.forEach { it.setPlanMode(mode == "plan") }
            }
            AgentKind.CLAUDE -> {
                val mode = ChatModes.resolve(AgentKind.CLAUDE, rawMode) ?: return "No Claude mode \"$rawMode\". Modes: default, plan."
                val b = if (onScreen) vm.claudeBackend else JarvisDriver.claudeOf(id)
                    ?: return "That Claude chat is not open; its mode needs a running backend."
                b.setPermissionMode(mode)
            }
            AgentKind.DSH -> {
                val mode = ChatModes.resolve(AgentKind.DSH, rawMode) ?: return "No DeepSeek Harness mode \"$rawMode\". Modes: default, plan."
                val b = if (onScreen) vm.dshBackend else JarvisDriver.dshOf(id)
                    ?: return "That DeepSeek Harness chat is not open; its mode needs a running backend."
                b.setPlanMode(mode == "plan")
            }
            else -> return "${kind.name.lowercase()} has no chat mode in Kirino."
        }
        return null
    }

    /** Answers the tool calls a chat is waiting on: one by name, or all of them. */
    private suspend fun respond(vm: ChatViewModel, args: JSONObject, approve: Boolean): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val only = args.optString("tool").trim()
        if (conv.agent == AgentKind.AGY) {
            if (!approve && args.optString("reason").isNotBlank()) return error("AGY ACP cannot transmit a rejection reason.")
            val count = vm.agyWorkers.respond(conv.id, only, args.optString("key").trim(), approve)
            return json(JSONObject().put("chat_id", conv.id).put("approved", approve)
                .put("answered", true).put("count", count))
        }
        val waiting = JarvisController.allPending().filter { it.chatId == conv.id && (only.isBlank() || it.tool == only) }
        if (waiting.isEmpty()) {
            val any = JarvisController.allPending().count { it.chatId == conv.id }
            return error(if (any == 0) "Nothing is waiting in that chat." else "No \"$only\" is waiting there; it says the chat is waiting on something else.")
        }
        val reason = args.optString("reason").trim().takeIf { it.isNotBlank() }
        waiting.forEach { if (approve) it.approve() else it.reject(reason) }
        val answered = await(1_500) {
            JarvisController.allPending().none { it.chatId == conv.id && (only.isBlank() || it.tool == only) }
        }
        return json(JSONObject().apply {
            put("chat_id", conv.id)
            put("approved", approve)
            put("answered", answered)
            put("tools", JSONArray().apply { waiting.forEach { put(it.tool) } })
            if (!answered) put("note", "The app still lists it as waiting; it may need a moment.")
        })
    }

    private suspend fun answer(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (conv.agent == AgentKind.AGY) return error("AGY ACP cannot answer choice questions.")
        val list = args.optJSONArray("answers") ?: return error("Pass answers: one string per question.")
        val answers = (0 until list.length()).map { list.optString(it) }
        if (answers.isEmpty()) return error("Pass answers: one string per question.")
        val onScreen = conv.id == vm.currentConversation.value?.id
        val msgs = if (onScreen) vm.messages.value else JarvisController.readChat(conv.id)
        val pending = ai.antigem.ui.agents.findPendingQuestion(conv.agent, msgs)
            ?: return error("Nothing is asking in that chat right now.")
        val only = args.optString("tool").trim()
        if (only.isNotBlank() && pending.toolCall.name != only) {
            return error("The question waiting is \"${pending.toolCall.name}\", not \"$only\".")
        }
        val questions = pending.toolCall.questionnaire?.questions.orEmpty()
        val responses = questions.mapIndexed { i, q ->
            val raw = answers.getOrNull(i) ?: answers.lastOrNull().orEmpty()
            val option = q.options.firstOrNull { it.id == raw.trim() || it.label.equals(raw.trim(), ignoreCase = true) }
            ai.antigem.data.remote.dto.AskQuestionResponseItemDto(
                question = q.prompt,
                selectedOptionIds = option?.let { listOf(it.id) },
                writeInResponse = if (option == null) raw else null,
                isMultiSelect = q.isMultiSelect
            )
        }
        val summary = responses.joinToString("; ") { r ->
            r.selectedOptionIds?.joinToString().orEmpty().ifBlank { r.writeInResponse.orEmpty() }
        }
        when {
            onScreen -> vm.submitUserChoices(pending.toolCall, pending.messageId, responses, summary)
            conv.agent == AgentKind.OPENCODE -> (JarvisDriver.openCodeOf(conv.id) ?: JarvisTasks.openCodeBackendOf(conv.id)
                ?: vm.openCodeBackendFor(conv.id).takeIf { vm.isBoxChatId(conv.id, AgentKind.OPENCODE) })?.submitChoices(pending.toolCall, responses)
                ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
            conv.agent == AgentKind.CODEX -> (JarvisDriver.codexOf(conv.id) ?: JarvisTasks.codexBackendOf(conv.id)
                ?: vm.codexBackendFor(conv.id).takeIf { vm.isBoxChatId(conv.id, AgentKind.CODEX) })?.submitChoices(pending.toolCall, responses)
                ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
            conv.agent == AgentKind.DSH -> JarvisDriver.dshOf(conv.id)?.submitChoices(pending.toolCall, responses)
                ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
                ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
            conv.agent == AgentKind.CLAUDE -> JarvisDriver.claudeOf(conv.id)?.submitChoices(pending.toolCall, responses, summary)
                ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
            else -> return error("A ${conv.agent.name.lowercase()} chat answers its questions only while it is on screen.")
        }
        return json(row(vm, conv).apply {
            put("answered", true)
            put("tool", pending.toolCall.name)
            put("responses", responses.size)
            put("on_screen", onScreen)
        })
    }

    private fun search(vm: ChatViewModel, args: JSONObject): JSONObject {
        val q = args.optString("query").trim().lowercase()
        if (q.isBlank()) return error("Pass query: what to look for.")
        val tree = chatTree(vm)
        val rows = vm.conversations.value
            .filter { it.title.lowercase().contains(q) || it.agent.name.lowercase().contains(q) }
            .map { row(vm, it, tree) }
        return json(paged("chats", rows, args))
    }

    private fun workerConfig(
        vm: ChatViewModel, id: String, kind: AgentKind,
        backend: ai.antigem.data.agent.AgentChatBackend?,
        modelFallback: String? = null, effortFallback: String? = null
    ): WorkerConfig {
        val model = if (kind == AgentKind.AGY) modelFallback else
            backend?.selectedModelId?.value?.takeIf { it.isNotBlank() } ?: modelFallback
        val agy = if (kind == AgentKind.AGY && !model.isNullOrBlank())
            (if (vm.remoteAgyBackend.isBoxChat(id)) vm.remoteAgyBackend.availableModels.value else vm.agyBackend.enabledModels.value).firstOrNull { it.id == model || it.key == model } else null
        val effort = when (backend) {
            is ai.antigem.data.agent.claude.ClaudeChatBackend -> backend.effort.value
            is ai.antigem.data.agent.codex.CodexChatBackend -> backend.effort.value
            is ai.antigem.data.agent.dsh.DshChatBackend -> backend.effort.value
            is ai.antigem.data.agent.opencode.OpenCodeChatBackend -> backend.variant.value
            else -> if (kind == AgentKind.AGY && !vm.remoteAgyBackend.isBoxChat(id))
                vm.agyBackend.effortOfChat(id) ?: agy?.levelKey else agy?.levelKey
        }
        val mode = when (backend) {
            is ai.antigem.data.agent.opencode.OpenCodeChatBackend -> backend.agent.value
            is ai.antigem.data.agent.claude.ClaudeChatBackend -> backend.permissionMode.value
            is ai.antigem.data.agent.codex.CodexChatBackend, is ai.antigem.data.agent.dsh.DshChatBackend ->
                if (backend.planMode.value) "plan" else "default"
            else -> null
        }
        return WorkerConfig(
            model = model?.takeIf { it.isNotBlank() },
            effort = effort?.takeIf { it.isNotBlank() } ?: effortFallback?.takeUnless { kind == AgentKind.AGY },
            display = agy?.displayName ?: backend?.availableModels?.value?.firstOrNull { it.id == model }?.displayName,
            mode = mode?.takeIf { it.isNotBlank() },
            target = if (kind == AgentKind.DSH || vm.isBoxChatId(id, kind)) "cloud" else "phone"
        )
    }

    internal fun workerBackend(vm: ChatViewModel, worker: Conversation): ai.antigem.data.agent.AgentChatBackend? {
        val id = resolveId(worker.id)
        return when (worker.agent) {
            AgentKind.CODEX -> codexOf(vm, id)
            AgentKind.CLAUDE -> claudeOf(vm, id)
            AgentKind.OPENCODE -> openCodeOf(vm, id)
            AgentKind.DSH -> dshOf(vm, id)
            else -> null
        }
    }

    internal fun liveWorkerConfig(
        vm: ChatViewModel, worker: Conversation, backend: ai.antigem.data.agent.AgentChatBackend?
    ): Flow<WorkerConfig> {
        val id = resolveId(worker.id)
        fun current() = workerConfig(vm, id, worker.agent, backend, worker.modelId,
            if (worker.agent == AgentKind.CODEX && backend == null) vm.codexPrefs.effortOf(id) else null)
        if (backend == null) return if (worker.agent == AgentKind.AGY)
            (if (vm.remoteAgyBackend.isBoxChat(id)) vm.remoteAgyBackend.availableModels else vm.agyBackend.enabledModels).map { current() } else flowOf(current())
        val effort = when (backend) {
            is ai.antigem.data.agent.claude.ClaudeChatBackend -> backend.effort
            is ai.antigem.data.agent.codex.CodexChatBackend -> backend.effort
            is ai.antigem.data.agent.dsh.DshChatBackend -> backend.effort
            is ai.antigem.data.agent.opencode.OpenCodeChatBackend -> backend.variant
            else -> flowOf(null)
        }
        val mode = when (backend) {
            is ai.antigem.data.agent.opencode.OpenCodeChatBackend -> backend.agent
            is ai.antigem.data.agent.claude.ClaudeChatBackend -> backend.permissionMode
            else -> backend.planMode
        }
        return combine(backend.selectedModelId, backend.availableModels, effort, mode, backend.currentConversation) {
                _, _, _, _, conversation ->
            if (conversation?.id?.let(::resolveId) == id) current()
            else WorkerConfig(model = worker.modelId.takeIf { it.isNotBlank() })
        }
    }

    private suspend fun prompt(vm: ChatViewModel, args: JSONObject): JSONObject {
        // a draft is evicted as soon as the real session is listed, also after a restart
        watchCreated(vm)
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val text = args.optString("text").trim()
        val rawImages = args.opt("images")
        if (rawImages != null && rawImages !is JSONArray) return error("images must be an array of local image file paths.")
        val loaded = imageAttachments(rawImages as? JSONArray)
        if (loaded.isFailure) return error(loaded.exceptionOrNull()?.message ?: "Could not read the images.")
        val attachments = loaded.getOrThrow()
        if (text.isBlank() && attachments.isEmpty()) return error("Pass text, images, or both: what to send.")
        // who sends: the same rule as parent on chat_new, so a prompt always says which agent/chat pinged
        val fromId = resolveId(args.optString("from").trim())
        if (fromId.isBlank()) {
            return error("from is required: pass your own chat id from the hidden line \"Your chat id: ...\" in your messages.")
        }
        val from = knownChat(vm, fromId)
            ?: return error("No chat with id \"$fromId\": from must be your own chat id from the hidden line in your messages.")
        val replyTo = args.optString("reply_to").trim().takeIf { it.isNotBlank() }?.let { resolveId(it) }
        if (replyTo != null) {
            if (replyTo == conv.id) return error("reply_to must be another chat: a chat cannot call itself back.")
            if (knownChat(vm, replyTo) == null) return error("No chat with id \"$replyTo\": reply_to must be a chat that exists.")
        }
        if (conv.agent != AgentKind.AGY && JarvisDriver.isBusy(conv.id)) {
            return error("The chat is working on a turn. Wait for it, or call chat_stop first.")
        }
        // an empty chat keeps its model/effort/mode/workspace: re-apply what it was started with
        if (conv.agent != AgentKind.OPENCODE && conv.agent != AgentKind.AGY) vm.restoreDraftConfig(conv.id, conv.agent)
        var config: WorkerConfig? = if (conv.agent == AgentKind.AGY)
            workerConfig(vm, conv.id, conv.agent, null, vm.agyWorkers.model(conv.id)) else null
        val outgoing = "${senderTag(from.agent, fromId)}\n$text"
        val draft = isUnstartedDraft(conv.id)
        val belongs: (ChatMessage) -> Boolean = { resolveId(it.conversationId) == conv.id }
        fun boundaryOf(history: List<ChatMessage>?) = DispatchBoundary.fromTranscript(outgoing, history, draft, belongs)
        val tracked = conv.agent == AgentKind.AGY && replyTo != null && !vm.remoteAgyBackend.isBoxChat(conv.id)
        var boundary = if (replyTo == null || tracked) null else boundaryOf(
            dispatchTranscript(if (conv.agent == AgentKind.AGY) null else liveMessages(vm, conv.id), belongs) {
                runCatching { JarvisController.dispatchHistory(conv.id, conv.agent) }.getOrElse {
                    currentCoroutineContext().ensureActive()
                    null
                }
            }
        )
        val queueIfBusy = when (args.opt("queue_if_busy")) {
            null, false -> false
            true -> true
            else -> return error("queue_if_busy must be a boolean.")
        }
        if (queueIfBusy && conv.agent != AgentKind.AGY) return error("queue_if_busy requires AGY.")
        var queueId: String? = null
        val sent = JarvisDriver.send(
            conv.id, outgoing, attachments,
            onAgyQueued = if (queueIfBusy) ({ id -> queueId = id }) else null,
            queuedCallback = if (tracked && replyTo != null) phoneCallback(vm, conv, replyTo, "chat_prompt") else null,
            beforeSend = { backend ->
                // Restore the actual sending backend, which may be independent of the visible chat.
                if (backend is ai.antigem.data.agent.opencode.OpenCodeChatBackend && isUnstartedDraft(conv.id)) {
                    vm.restoreDraftConfig(conv.id, conv.agent, openCode = backend)
                }
                if (conv.agent == AgentKind.CLAUDE) {
                    vm.restoreDraftConfig(conv.id, conv.agent, backend as? ai.antigem.data.agent.claude.ClaudeChatBackend)
                }
                config = workerConfig(vm, conv.id, conv.agent, backend)
                if (replyTo != null) backend.messages.value.takeIf { it.any(belongs) }
                    ?.let { boundary = boundaryOf(it) }
            }
        )
        val failure = sent.exceptionOrNull()
        if (failure != null) return error("Could not send: ${failure.message ?: failure.javaClass.simpleName}")
        // only a send that went through gives the chat a session; a refused one stays unstarted
        if (queueId == null) prompted.add(conv.id)
        bumpTargetGeneration(conv.id)
        clearLoopGuardForExplicitDispatch(conv.id, fromId)
        if (replyTo != null && replyTo != fromId) clearLoopGuardForExplicitDispatch(conv.id, replyTo)
        // read-only never blocks the orchestrator: it is a viewer lock for the human, set or cleared only when asked
        if (args.has("read_only")) {
            ChatReadOnly.init(vm.getApplication())
            ChatReadOnly.setReadOnly(conv.id, args.optBoolean("read_only"))
        }
        // the agent answers in that chat, whether or not the user is looking at it
        if (queueId == null) await(1_500) { JarvisDriver.isBusy(conv.id) }
        val dispatch = (config ?: WorkerConfig()).asDispatch("chat_prompt")
        if (!tracked && queueId == null && replyTo != null) watchCallback(vm, conv.id, replyTo, WatchedDispatch(dispatch, checkNotNull(boundary)))
        return json(row(vm, conv).apply {
            if (queueId == null) put("dispatch", dispatch)
            put("sent", queueId == null)
            if (queueIfBusy) put("queued", queueId != null)
            queueId?.let { put("queue_id", it) }
            put("busy", JarvisDriver.isBusy(conv.id))
            put("on_screen", conv.id == vm.currentConversation.value?.id)
            if (attachments.isNotEmpty()) put("images", attachments.size)
            put("from", fromId)
            put("from_agent", from.agent.name.lowercase())
            if (replyTo != null) {
                put("reply_to", replyTo)
                put("watching", queueId == null)
                if (queueId != null) put("callback_pending", true)
            }
        })
    }

    private suspend fun new(vm: ChatViewModel, args: JSONObject): JSONObject {
        // a cached chat is evicted as soon as the app lists it, not only on the next chat_list
        watchCreated(vm)
        val raw = args.optString("agent").trim().lowercase()
        val agent = if (raw.isBlank()) vm.newChatAgent.value else agentOf(raw)
            ?: return error("Unknown agent \"$raw\". Agents: agy, claude, opencode, codex, dsh, local.")
        if (agent !in vm.enabledAgents.value) {
            return error("Agent ${agent.name.lowercase()} is not enabled. Enabled: ${vm.enabledAgents.value.joinToString { it.name.lowercase() }}")
        }
        val profile = args.optString("model").trim().takeIf { it.isNotBlank() }?.let {
            ai.antigem.data.agent.ModelProfile.read(vm.getApplication<Application>(), agent, it)
        }
        val effort = args.optString("effort").trim().lowercase().takeIf { it.isNotBlank() }
            ?: profile?.effort?.takeIf { agent != AgentKind.AGY }
        if (effort != null && agent !in setOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH)) {
            return error("effort is not supported for ${agent.name.lowercase()} chats.")
        }
        val title = args.optString("title").trim().takeIf { it.isNotBlank() }
        val mode = args.optString("mode").trim().takeIf { it.isNotBlank() }
            ?: profile?.mode?.takeIf { agent == AgentKind.OPENCODE || agent == AgentKind.CODEX }
        if (mode != null) {
            when (agent) {
                AgentKind.OPENCODE -> Unit // its own agent list is checked when the chat starts
                AgentKind.CODEX, AgentKind.CLAUDE ->
                    if (ChatModes.resolve(agent, mode) == null) {
                        return error("No ${agent.name.lowercase()} mode \"$mode\". Modes: ${ChatModes.optionsFor(agent).joinToString { it.id }}.")
                    }
                AgentKind.DSH -> return error("Use chat_mode after creating the chat: DeepSeek Harness switches plan mode with a command in the chat.")
                else -> return error("mode is not supported for ${agent.name.lowercase()} chats; use chat_mode after creating it.")
            }
        }
        // Every chat an agent starts nests under the chat that started it: only the New Chat button makes
        // roots. The parent is required and must be a real chat, checked before anything is created; a
        // missing or made-up id is refused, never guessed.
        val parentId = resolveId(args.optString("parent").trim())
        if (parentId.isBlank()) {
            return error("parent is required: pass your own chat id from the hidden line \"Your chat id: ...\" in your messages.")
        }
        val knownParent = vm.allConversations.value.any { it.id == parentId } ||
            vm.jarvisConversations.value.any { it.id == parentId } ||
            created.containsKey(parentId)
        if (!knownParent) {
            return error("No chat with id \"$parentId\": parent must be your own chat id from the hidden line in your messages.")
        }
        // where the new OpenCode/Codex chat runs: explicit target wins; omitted inherits a cloud parent
        // (DSH or a pinned Box chat) when the remote host is configured, and is Phone otherwise
        val rawTarget = args.optString("target").trim().lowercase()
        val explicitCloud = rawTarget in setOf("cloud", "box")
        val explicitPhone = rawTarget in setOf("phone", "local")
        if (rawTarget.isNotBlank() && !explicitCloud && !explicitPhone) {
            return error("Unknown target \"$rawTarget\". Valid: phone, cloud.")
        }
        val parentConv = knownChat(vm, parentId)
        val remote = when {
            explicitCloud -> true
            explicitPhone -> false
            parentConv != null && (parentConv.agent == AgentKind.DSH || vm.isBoxChatId(parentConv.id, parentConv.agent)) &&
                vm.isRemoteBoxConfigured() -> true
            else -> false
        }
        if (explicitCloud && agent !in setOf(AgentKind.AGY, AgentKind.DSH, AgentKind.OPENCODE, AgentKind.CODEX)) {
            return error("target=\"cloud\" is only supported for agy, dsh, opencode, codex; ${agent.name.lowercase()} chats always run on this phone.")
        }
        if (explicitCloud && agent != AgentKind.DSH && !vm.isRemoteBoxConfigured()) {
            return error("Remote cloud host is not configured. Set the Remote URL and Bridge token in DSH settings first.")
        }
        // the Cloud box must be awake first: check its cooldown and wake it (polling until running) BEFORE the
        // remote harnesses start, so a sleeping or cooling-down box never gets an early, doomed start
        if (explicitCloud || remote) {
            val app = vm.getApplication<Application>()
            val requestedBox = resolveBox(app, args).getOrElse { return error(it.message ?: "Unknown box.") }
            cloudBoxGate(app, requestedBox)?.let { return it }
            // the active box can change while the wake wait polls, and the chat is created on the active
            // backend: never silently start it on a box the caller did not ask for
            if (requestedBox != null && BoxRegistry.of(app).activeId.value != requestedBox.id) {
                return error("The active box changed while the Cloud box was waking. Retry the chat on the box that is active now.")
            }
        }
        if (remote && agent in setOf(AgentKind.AGY, AgentKind.OPENCODE, AgentKind.CODEX)) vm.ensureRemoteHarnessStarted(agent)
        // spawn caps: a chat tree stays shallow and small, so an agent cannot fork chats without end.
        // The place is reserved before the chat starts, so two calls at once cannot both pass the count.
        val (reservedRoot, refusal) = reserveSpawn(vm, parentId)
        if (refusal != null) return refusal
        try {
            val sendsText = args.optString("text").trim().isNotBlank()
            val replyTo = args.optString("reply_to").trim().takeIf { it.isNotBlank() }?.let { resolveId(it) }
            if (replyTo != null && knownChat(vm, replyTo) == null) {
                return error("No chat with id \"$replyTo\": reply_to must be a chat that exists.")
            }
            val tracked = agent == AgentKind.AGY && !remote && sendsText && replyTo != null
            val boundary = DispatchBoundary.capture(args.optString("text").trim(), emptyList(), newChat = true)
            val chatId = runCatching {
                JarvisDriver.create(
                    agent,
                    prompt = args.optString("text").trim().takeIf { it.isNotBlank() },
                    project = args.optString("project").trim().takeIf { it.isNotBlank() },
                    model = args.optString("model").trim().takeIf { it.isNotBlank() },
                    effort = effort,
                    title = title,
                    mode = mode,
                    remote = remote,
                    parent = parentId,
                    agyCallback = if (tracked && replyTo != null) ({ id ->
                        val chat = vm.agyBackend.conversations.value.first { it.id == id }
                        phoneCallback(vm, chat, replyTo, "chat_new")
                    }) else null
                )
            }.getOrElse { return error("Could not start the chat: ${it.message ?: it.javaClass.simpleName}") }
            if (agent == AgentKind.CODEX && effort != null) vm.codexPrefs.setEffortOf(resolveId(chatId), effort)
            if (remote && agent == AgentKind.OPENCODE) vm.dshPrefs.addBoxOpenCodeId(chatId)
            if (remote && agent == AgentKind.CODEX) vm.dshPrefs.addBoxCodexId(chatId)
            // a chat started in viewer mode: its id may be temporary (Codex remaps it), and the mark moves with it
            if (args.has("read_only")) {
                ChatReadOnly.init(vm.getApplication())
                ChatReadOnly.setReadOnly(chatId, args.optBoolean("read_only"))
            }
            // the edge is display only: the sidebar nests the child under the parent
            if (parentId != chatId) {
                ai.antigem.data.preferences.SummonedChatLinks.init(vm.getApplication())
                ai.antigem.data.preferences.SummonedChatLinks.link(parentId, chatId)
            }
            if (sendsText) prompted.add(chatId)
            // create() retains the exact backend it configured, including profile defaults.
            val backend = when (agent) {
                AgentKind.CLAUDE -> JarvisDriver.claudeOf(chatId)
                AgentKind.CODEX -> JarvisDriver.codexOf(chatId) ?: JarvisDriver.codexOf(resolveId(chatId))
                AgentKind.DSH -> JarvisDriver.dshOf(chatId)
                AgentKind.OPENCODE -> JarvisDriver.openCodeOf(chatId)
                else -> null
            }
            val dispatch = workerConfig(vm, chatId, agent, backend,
                if (agent == AgentKind.AGY) vm.agyWorkers.model(chatId) else args.optString("model"),
                effort).asDispatch("chat_new")
            bumpTargetGeneration(chatId)
            clearLoopGuardForExplicitDispatch(chatId, parentId)
            if (replyTo != null && replyTo != parentId) clearLoopGuardForExplicitDispatch(chatId, replyTo)
            if (!tracked && sendsText && replyTo != null) watchCallback(vm, chatId, replyTo, WatchedDispatch(dispatch, boundary))
            val listed = vm.listedConversations.value.firstOrNull { it.id == chatId }
            // the cached row keeps what was asked for (workspace, model), so chat_list shows it before the list syncs
            val conv = listed
                ?: Conversation(
                    id = chatId,
                    title = title.orEmpty(),
                    modelId = if (agent == AgentKind.AGY) vm.agyWorkers.model(chatId) else args.optString("model").trim(),
                    sessionId = chatId,
                    agent = agent,
                    workspaceUri = args.optString("project").trim().takeIf { it.isNotBlank() }
                        ?.let { ai.antigem.data.remote.HostFileUri.of(it) }.orEmpty()
                ).also {
                    created[chatId] = it
                    if (vm.allConversations.value.any { live -> live.id == chatId }) created.remove(chatId)
                }
            ai.antigem.data.chat.PendingChatDrafts.init(vm.getApplication())
            if (agent != AgentKind.AGY && (listed == null || !vm.isConfirmedListed(listed))) {
                // an empty chat its agent does not list yet (or only as a temporary local row): kept with what it was
                // started with so the sidebar still has it after a restart, until the real session is confirmed or deleted
                val parent = parentId.takeIf { it != chatId }
                ai.antigem.data.chat.PendingChatDrafts.put(
                    conv.copy(title = conv.title.ifBlank { title ?: "New Chat" }, parentConversationId = parent),
                    ai.antigem.data.chat.PendingChatDrafts.Config(
                        id = chatId,
                        model = args.optString("model").trim(),
                        effort = effort.orEmpty(),
                        mode = mode.orEmpty(),
                        parent = parent.orEmpty(),
                        workspace = args.optString("project").trim(),
                        createdAt = conv.createdAt
                    )
                )
                // the list may have picked up a confirmed session between the read above and this save
                val confirmedIds = vm.listedConversations.value
                    .filter(vm::isConfirmedListed)
                    .mapTo(HashSet()) { it.id }
                ai.antigem.data.chat.PendingChatDrafts.prune(confirmedIds)
            } else {
                // it is a real confirmed session: a draft left from an earlier run is not needed
                ai.antigem.data.chat.PendingChatDrafts.remove(chatId)
            }
            return json(row(vm, conv).apply {
                put("dispatch", dispatch)
                put("started", true)
                put("parent", parentId)
                put("on_screen", chatId == vm.currentConversation.value?.id)
                put("listed", listed != null)
                // the name the caller gave it (the backends apply it in the background; row() has the live one)
                if (title != null) put("title", title)
                if (replyTo != null) {
                    put("reply_to", replyTo)
                    put("watching", sendsText)
                    if (!sendsText) put("reply_to_note", "No turn was started, so nothing is watched; pass reply_to to chat_prompt when the chat gets one.")
                }
                put("note", "The chat runs in the background; the page did not move, and the chat joins the list in a few seconds.")
            })
        } finally {
            releaseSpawn(reservedRoot)
        }
    }

    /** Moves a chat under another in the sidebar tree (the summon links), or detaches it back to a root. */
    private fun reparent(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = resolveId(args.optString("id").trim())
        if (id.isBlank()) return error("Pass id: the chat to move. Nothing moves by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val parentId = resolveId(args.optString("parent").trim())
        val store = ai.antigem.data.preferences.SummonedChatLinks
        store.init(vm.getApplication())
        if (parentId.isNotBlank()) {
            if (parentId == id) return error("A chat cannot be its own parent.")
            val known = vm.allConversations.value.any { it.id == parentId } ||
                vm.jarvisConversations.value.any { it.id == parentId } ||
                created.containsKey(parentId)
            if (!known) return error("No chat with id \"$parentId\": the parent must be a chat that exists.")
            // a loop: id already sits above parent somewhere in the sidebar's chain
            val tree = chatTree(vm)
            var cur: String? = parentId
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur)) {
                if (cur == id) return error("That would make a loop: \"$id\" is already a parent of \"$parentId\".")
                cur = tree.parentOf[cur]
            }
            store.link(parentId, id)
        } else {
            store.unlink(id)
        }
        val wanted = parentId.takeIf { it.isNotBlank() }
        val now = store.links.value[id]
        return json(JSONObject().apply {
            put("id", id)
            put("reparented", now == wanted)
            if (now != null) put("parent", now) else put("root", true)
            conv.parentConversationId?.takeIf { it.isNotBlank() && it != now }?.let { native ->
                put("native_parent", native)
                put("note", "Its agent says it belongs to $native; the sidebar nests it there while that chat is listed, ahead of this link.")
            }
        })
    }

    /** Stops a chat and every running chat under it. */
    private suspend fun stopTree(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the top of the tree to stop. Nothing stops by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val tree = chatTree(vm)
        val ids = (listOf(conv.id) + tree.subtree(conv.id)).distinct()
        val pendingIds = JarvisController.allPending().map { it.chatId }.toSet()
        val results = JSONObject()
        val idle = JSONArray()
        for (chatId in ids) {
            val c = vm.allConversations.value.firstOrNull { it.id == chatId } ?: created[chatId]
            if (c?.agent == AgentKind.AGY) {
                runCatching {
                    if (vm.agyWorkers.status(chatId).busy) {
                        vm.agyWorkers.cancel(chatId)
                        results.put(chatId, "Cancellation requested.")
                    } else idle.put(chatId)
                }.onFailure {
                    currentCoroutineContext().ensureActive()
                    results.put(chatId, "Could not stop: ${it.message}")
                }
                continue
            }
            val working = JarvisDriver.isBusy(chatId) || c?.isRunning == true || c?.notFullyIdle == true ||
                chatId in pendingIds || hasWaitingQuestion(vm, chatId)
            if (!working) { idle.put(chatId); continue }
            results.put(chatId, JarvisController.stopChat(chatId))
        }
        return json(JSONObject().apply {
            put("id", conv.id)
            put("chats", ids.size)
            put("stopped", results.length())
            if (idle.length() > 0) put("already_idle", idle)
            if (results.length() > 0) put("results", results)
        })
    }

    /** Compacts a chat's context through the backend attached to it. */
    private suspend fun compact(vm: ChatViewModel, args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the chat to compact. Nothing compacts by default.")
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        if (JarvisDriver.isBusy(conv.id)) {
            return error("The chat is working on a turn. Wait for it, or call chat_stop first.")
        }
        val onScreen = vm.currentConversation.value?.id == conv.id
        val route = when (conv.agent) {
            AgentKind.LOCAL -> {
                if (!onScreen) return error("The on-device chat compacts only while it is on screen.")
                vm.localBackend.compact()
                "screen"
            }
            AgentKind.AGY -> return error("AGY ACP does not expose manual compaction.")
            AgentKind.CLAUDE -> {
                val b = claudeOf(vm, conv.id) ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
                b.sendMessage("/compact")
                "backend"
            }
            AgentKind.OPENCODE -> {
                val b = openCodeOf(vm, conv.id) ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
                b.compactNow()
                "backend"
            }
            AgentKind.CODEX -> {
                val b = codexOf(vm, conv.id) ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
                b.compact()
                "backend"
            }
            AgentKind.DSH -> {
                val b = dshOf(vm, conv.id) ?: return error("That chat has no live backend. Send it a prompt first (chat_prompt).")
                b.compact()
                "backend"
            }
        }
        return json(JSONObject().apply {
            put("id", conv.id)
            put("agent", conv.agent.name.lowercase())
            put("compacting", true)
            put("route", route)
        })
    }

    /** A waiting request's identity: its chat and step or tool-call id, so two requests of one tool stay apart. */
    private fun waitingKey(chatId: String, step: Int?, id: String): String = "$chatId|${step ?: id}"

    /** The step a pending key names ("agy:<chat>:<step>", "attention:<chat>:<step>"), null for other keys. */
    private fun stepOf(p: JarvisController.Perm): Int? = listOf("agy:", "attention:")
        .firstOrNull { p.key.startsWith("$it${p.chatId}:") }
        ?.let { p.key.removePrefix("$it${p.chatId}:").toIntOrNull() }

    /** [waitingKey] for a pending approval: one identity for its agy:, attention: and message forms. */
    private fun waitingKey(p: JarvisController.Perm): String =
        stepOf(p)?.let { waitingKey(p.chatId, it, p.key) } ?: "${p.chatId}|${p.key}"

    /** [waitingKey] for one step of the drawer/hub state. */
    private fun waitingKey(chatId: String, item: ai.antigem.data.attention.AttentionHub.Item): String =
        waitingKey(chatId, item.id.toIntOrNull(), item.id.ifBlank { "hub:${item.tool}" })

    /** Every approval and waiting question in a chat's subtree. */
    private suspend fun pending(vm: ChatViewModel, args: JSONObject): JSONObject {
        val conv = resolve(vm, args) ?: return error("No chat with that id. chat_list gives the ids.")
        val tree = chatTree(vm)
        val ids = (listOf(conv.id) + tree.subtree(conv.id)).distinct()
        val known = ids.toSet()
        val approvals = JSONArray()
        val approvalKeys = HashSet<String>()
        JarvisController.allPending().filter { it.chatId in known && knownChat(vm, it.chatId)?.agent != AgentKind.AGY }.forEach { p ->
            // the agy:, attention: and message forms of one request share a key
            if (approvalKeys.add(waitingKey(p))) {
                approvals.put(JSONObject().put("chat_id", p.chatId).put("tool", p.tool)
                    .put("risk", p.risk.name.lowercase()).put("summary", p.summary))
            }
        }
        val questions = JSONArray()
        var live = 0
        ids.forEach { chatId ->
            if (knownChat(vm, chatId)?.agent == AgentKind.AGY) {
                vm.agyWorkers.status(chatId).pending.forEach { approvals.put(permissionJson(it).put("chat_id", chatId)) }
                live++
                return@forEach
            }
            val msgs = pendingMessages(vm, chatId) ?: return@forEach
            live++
            waitingQuestions(msgs).forEach { t ->
                questionsJson(t.questionnaire, QUESTION_CHARS)?.let { qs ->
                    questions.put(JSONObject().put("chat_id", chatId).put("tool", t.name).put("id", t.id).put("questions", qs))
                }
            }
            // an off-screen AGY approval the pending list has not scanned
            msgs.forEach { m ->
                m.toolCalls.filter { it.status == "PENDING_APPROVAL" && it.toolType != ai.antigem.domain.model.ToolType.ASK_CHOICE }
                    .forEach { t ->
                        if (approvalKeys.add(waitingKey(chatId, t.stepIndex, t.id))) {
                            approvals.put(JSONObject().put("chat_id", chatId).put("tool", t.name)
                                .put("risk", "unknown").put("summary", t.command.ifBlank { t.output }.take(200)))
                        }
                    }
            }
        }
        return json(JSONObject().apply {
            put("id", conv.id)
            put("chats", ids.size)
            put("live_scanned", live)
            put("approvals", approvals)
            put("questions", questions)
            put("note", "Questions come from live chats. AGY reports ACP permissions only.")
        })
    }

    private fun pendingMessages(vm: ChatViewModel, chatId: String) = liveMessages(vm, chatId)

    private fun permissionJson(p: ai.antigem.data.agent.agy.AgyRemotePermission) =
        JSONObject().put("key", p.key).put("tool", p.tool).put("summary", p.title.take(300))
            .put("risk", "unknown").put("kind", "permission")

    /** The tree blackboard: get, set, list or delete one entry, scoped to the root of the named chat's tree. */
    private fun kv(context: Context, vm: ChatViewModel, args: JSONObject): JSONObject {
        val op = args.optString("op").trim().lowercase()
        if (op !in setOf("get", "set", "list", "delete")) return error("Pass op: get, set, list or delete.")
        val named = resolveId(args.optString("root").trim().ifBlank { vm.currentConversation.value?.id.orEmpty() })
        if (named.isBlank()) return error("Pass root: a chat id in the tree (or open a chat, so it can name the tree).")
        val root = chatTree(vm).rootOf(named)
        if (op == "list") {
            val keys = ChatKv.list(context, root)
            return json(JSONObject().put("root", root).put("count", keys.size).put("keys", JSONArray(keys)))
        }
        val key = args.optString("key").trim()
        ChatKv.keyProblem(key)?.let { return error(it) }
        return when (op) {
            "get" -> {
                val value = ChatKv.get(context, root, key)
                json(JSONObject().apply {
                    put("root", root)
                    put("key", key)
                    put("found", value != null)
                    if (value != null) {
                        put("value", value)
                        val t = value.trim()
                        // a handoff note is often JSON: give it back parsed as well as text
                        if (t.startsWith("{") || t.startsWith("[")) runCatching { put("json", org.json.JSONTokener(t).nextValue()) }
                    }
                })
            }
            "set" -> {
                val raw = args.opt("value")
                val value = when (raw) {
                    null, JSONObject.NULL -> return error("Pass value: what to store.")
                    is String -> raw
                    else -> raw.toString()
                }
                ChatKv.set(context, root, key, value)?.let { return error(it) }
                json(JSONObject().put("root", root).put("key", key).put("stored", true).put("chars", value.length))
            }
            else -> json(JSONObject().put("root", root).put("key", key).put("deleted", ChatKv.delete(context, root, key)))
        }
    }

    /** The latest assistant message of each chat, with its state. */
    private suspend fun results(vm: ChatViewModel, args: JSONObject): JSONObject {
        val arr = args.optJSONArray("ids") ?: return error("Pass ids: the chats to read.")
        val ids = (0 until arr.length()).map { resolveId(arr.optString(it).trim()) }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return error("Pass ids: the chats to read.")
        if (ids.size > 20) return error("At most 20 ids per call.")
        val max = args.optInt("max_chars", 800).coerceIn(100, 30_000)
        val out = JSONArray()
        ids.forEach { id ->
            val conv = vm.allConversations.value.firstOrNull { it.id == id } ?: created[id]
            if (conv == null) {
                out.put(JSONObject().put("id", id).put("error", "No chat with that id."))
                return@forEach
            }
            val acp = if (conv.agent == AgentKind.AGY) vm.agyWorkers.status(id) else null
            val msgs = if (acp != null) vm.agyWorkers.history(id)
                else runCatching { JarvisController.readChat(id) }.getOrDefault(emptyList())
            val last = msgs.asReversed().firstOrNull {
                it.role == MessageRole.ASSISTANT && (it.content.isNotBlank() || it.toolCalls.isNotEmpty())
            }
            out.put(JSONObject().apply {
                put("id", id)
                put("title", conv.title)
                put("agent", conv.agent.name.lowercase())
                put("busy", acp?.busy ?: (JarvisDriver.isBusy(id) || conv.isRunning || conv.notFullyIdle))
                if (acp != null) put("state", acp.state)
                put("waiting", waitingJson(vm, id))
                if (last != null) put("reply", JSONObject().apply {
                    val whole = JarvisText.report(last.content)
                    put("text", if (whole.length > max) whole.take(max) + "…" else whole)
                    if (whole.length > max) put("cut", true)
                    if (last.toolCalls.isNotEmpty()) put("tools", JSONArray().apply {
                        last.toolCalls.forEach { t -> put(JSONObject().put("name", t.name).put("status", t.status)) }
                    })
                    if (last.isStreaming) put("streaming", true)
                    put("time", ago(last.createdAt))
                })
            })
        }
        return json(JSONObject().put("results", out))
    }

    /** Waits on several chats, returning as soon as one settles (idle or waiting). */
    private suspend fun wait(vm: ChatViewModel, args: JSONObject): JSONObject {
        val arr = args.optJSONArray("ids") ?: return error("Pass ids: the chats to watch.")
        val ids = (0 until arr.length()).map { resolveId(arr.optString(it).trim()) }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return error("Pass ids: the chats to watch.")
        val seconds = args.optDouble("timeout", 10.0).coerceIn(0.0, WAIT_MAX_SECONDS)
        val timeoutMs = (seconds * 1000).toLong()
        val start = System.currentTimeMillis()
        var states = ids.map { stateOf(vm, it) }
        while (states.all { it.optString("state") == "running" } && System.currentTimeMillis() - start < timeoutMs) {
            delay(500)
            states = ids.map { stateOf(vm, it) }
        }
        val settled = states.any { it.optString("state") != "running" }
        return json(JSONObject().apply {
            put("waited_ms", System.currentTimeMillis() - start)
            put("settled", settled)
            put("timed_out", !settled)
            put("states", JSONArray().apply { states.forEach { put(it) } })
        })
    }

    /**
     * Approvals and questions waiting in [id]: its pending approval keys and live question keys, plus the
     * hub/drawer items an off-screen AGY chat reports (its steps are not loaded here). One request has one
     * [waitingKey], so the same request in two sources is counted once.
     */
    private fun waitingFrom(id: String, pendingKeys: Set<String>, questionKeys: Set<String>): Pair<Int, Int> {
        val hub = ai.antigem.data.attention.AttentionHub.chats.value[id]?.waiting.orEmpty()
        val approvals = pendingKeys.size + hub.count {
            it.kind != ai.antigem.data.attention.AttentionHub.QUESTION && waitingKey(id, it) !in pendingKeys
        }
        val questions = questionKeys.size + hub.count {
            it.kind == ai.antigem.data.attention.AttentionHub.QUESTION && waitingKey(id, it) !in questionKeys
        }
        return approvals to questions
    }

    /** What chat [id] waits on now, read from memory: the fallback when a caller has no snapshot. */
    private fun waitingOf(vm: ChatViewModel, id: String): Pair<Int, Int> = waitingFrom(
        id,
        JarvisController.allPending().filter { it.chatId == id }.mapTo(HashSet()) { waitingKey(it) },
        waitingQuestions(liveMessages(vm, id).orEmpty()).mapTo(HashSet()) { waitingKey(id, it.stepIndex, it.id) }
    )

    /** One chat's state right now, from what is already in memory. */
    private suspend fun stateOf(vm: ChatViewModel, id: String): JSONObject {
        val conv = vm.allConversations.value.firstOrNull { it.id == id } ?: created[id]
        if (conv?.agent == AgentKind.AGY) {
            val acp = vm.agyWorkers.status(id)
            return JSONObject().put("id", id).put("state", acp.state).put("busy", acp.busy)
                .put("waiting_approval", acp.pending.size).put("waiting_question", 0)
        }
        val pendingKeys = JarvisController.allPending().filter { it.chatId == id }.mapTo(HashSet()) { waitingKey(it) }
        val questionKeys = waitingQuestions(liveMessages(vm, id).orEmpty())
            .mapTo(HashSet()) { waitingKey(id, it.stepIndex, it.id) }
        val (approvals, questions) = waitingFrom(id, pendingKeys, questionKeys)
        val busy = JarvisDriver.isBusy(id) || conv?.isRunning == true || conv?.notFullyIdle == true
        return JSONObject().apply {
            put("id", id)
            put("busy", busy)
            put("waiting_approval", approvals)
            put("waiting_question", questions)
            put("state", when {
                approvals > 0 || questions > 0 -> "waiting"
                busy -> "running"
                conv == null -> "unknown"
                else -> "idle"
            })
        }
    }

    /** What a chat waits on now: approvals and choice questions, live or from the hub/drawer state. */
    private fun waitingJson(vm: ChatViewModel, id: String): JSONArray = JSONArray().apply {
        if (knownChat(vm, id)?.agent == AgentKind.AGY) {
            vm.agyWorkers.cached(id)?.pending?.forEach { put(permissionJson(it)) }
            return@apply
        }
        val seen = HashSet<String>()
        JarvisController.allPending().filter { it.chatId == id }.forEach {
            if (seen.add(waitingKey(it))) {
                put(JSONObject().put("tool", it.tool).put("risk", it.risk.name.lowercase()).put("summary", it.summary))
            }
        }
        waitingQuestions(liveMessages(vm, id).orEmpty()).forEach { t ->
            seen.add(waitingKey(id, t.stepIndex, t.id))
            put(JSONObject().put("tool", t.name).put("kind", "question").apply {
                // the prompts and options a callback or chat_results may quote
                questionsJson(t.questionnaire, QUESTION_CHARS)?.let { put("questions", it) }
            })
        }
        // an off-screen AGY chat's waiting steps: what the drawer's badge shows
        ai.antigem.data.attention.AttentionHub.chats.value[id]?.waiting.orEmpty().forEach { w ->
            if (seen.add(waitingKey(id, w))) {
                put(JSONObject().put("tool", w.tool)
                    .put("kind", if (w.kind == ai.antigem.data.attention.AttentionHub.QUESTION) "question" else "approval")
                    .put("summary", w.text))
            }
        }
    }

    // ---------------- reply_to callbacks

    /** Active watches, one per target/reply_to pair: a newer watch replaces the older one. */
    private val watches = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val watchSeq = java.util.concurrent.atomic.AtomicLong()

    /** Per-target generation bumped on every successful prompt, new chat start, or stop; obsoletes older watches. */
    private val targetGeneration = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun bumpTargetGeneration(targetId: String): Long = synchronized(aliasLock) {
        val canonical = resolveIdLocked(targetId)
        val next = (targetGeneration[canonical] ?: 0L) + 1L
        targetGeneration[canonical] = next
        next
    }

    private fun currentTargetGenerationLocked(targetId: String): Long =
        targetGeneration[resolveIdLocked(targetId)] ?: 0L

    internal fun clearLoopGuardForExplicitDispatch(targetId: String, senderId: String?) {
        if (senderId.isNullOrBlank()) return
        synchronized(aliasLock) {
            val liveTarget = resolveIdLocked(targetId)
            val liveSender = resolveIdLocked(senderId)
            val woken = callbackWoken[liveTarget]
            if (woken != null && resolveIdLocked(woken.first) == liveSender) {
                callbackWoken.remove(liveTarget, woken)
            }
        }
    }

    internal fun callbackIdentity(
        phase: String,
        target: String,
        state: String,
        waitingApproval: Int,
        waitingQuestion: Int,
        waiting: String,
        reply: String,
        messageCount: Int,
        lastAssistantId: String,
        promptSeq: String = "",
        doneSeq: String = ""
    ): String = buildString {
        append(phase)
        append('|').append(target)
        append('|').append(state)
        append('|').append(waitingApproval)
        append('|').append(waitingQuestion)
        append('|').append(waiting)
        append('|').append(reply)
        append('|').append(messageCount)
        append('|').append(lastAssistantId)
        if (promptSeq.isNotEmpty() || doneSeq.isNotEmpty()) {
            append('|').append(promptSeq)
            append('|').append(doneSeq)
        }
    }

    /** The chat a callback last prompted, and when: a callback is not answered by a callback back into it too soon. */
    private val callbackWoken = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** The state a callback last reported per pair, and when: a replacement does not report the same settle again. */
    private val callbackDelivered = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** One callback prompt and the identity of the state it reports (for the duplicate check). */
    private data class CallbackPrompt(val text: String, val identity: String, val title: String)
    internal data class PendingCallback(val receiver: String, val title: String)
    private val pending = MutableStateFlow<Map<Any, PendingCallback>>(emptyMap())
    internal val pendingCallbacks: kotlinx.coroutines.flow.StateFlow<Map<Any, PendingCallback>> = pending

    /** The canonical endpoints and guard of one delivery attempt. */
    private data class Delivery(val target: String, val replyTo: String, val guard: CallbackGuard)

    /** What one target/reply pair shares: the lock that orders watch registration and callback delivery. */
    private class CallbackGuard {
        val lock = Mutex()
        /** Watches using it; the entry goes with the last one. */
        var users = 0
    }

    private val callbackGuards = java.util.concurrent.ConcurrentHashMap<String, CallbackGuard>()

    private fun keepGuard(key: String): CallbackGuard =
        callbackGuards.compute(key) { _, g -> (g ?: CallbackGuard()).also { it.users++ } }!!

    private fun dropGuard(key: String, g: CallbackGuard) {
        callbackGuards.compute(key) { _, cur ->
            when {
                cur !== g -> cur
                --g.users <= 0 -> null
                else -> g
            }
        }
    }

    // Each admission owns its receipt. Pair guards serialize delivery across siblings.
    private fun phoneCallback(vm: ChatViewModel, chat: Conversation, receiver: String, event: String): AgyQueueCallback {
        val target = chat.id
        val agent = checkNotNull(knownChat(vm, receiver)).agent
        val box = vm.isBoxChatId(receiver, agent)
        val remote = vm.dshPrefs.remoteUrl.value
        val hostGeneration = ai.antigem.data.preferences.AuthPreferences.bridgeHostGeneration
        val host = ai.antigem.data.preferences.AuthPreferences.currentBridgeHttpUrl
        val receiverGeneration = vm.agyBackend.queueGeneration(host, receiver)
        return AgyQueueCallback { connection ->
            val phone = agent == AgentKind.AGY && !box
            val receiverScope = if (phone) connection.ticket(receiver).scope else null
            fun current() = resolveId(target) == target && resolveId(receiver) == receiver &&
                hostGeneration == ai.antigem.data.preferences.AuthPreferences.bridgeHostGeneration &&
                !vm.remoteAgyBackend.isBoxChat(target) && !vm.agyBackend.isSavedHistory(target) &&
                (knownChat(vm, target)?.agent == AgentKind.AGY || vm.agyBackend.ownsLocal(target)) &&
                knownChat(vm, receiver)?.agent == agent && vm.isBoxChatId(receiver, agent) == box &&
                (!box || vm.dshPrefs.remoteUrl.value == remote) &&
                (!phone || (!vm.agyBackend.isSavedHistory(receiver) &&
                    vm.agyBackend.queueGeneration(host, receiver) == receiverGeneration))
            AgyTurnListener(::current) { queueId ->
                val dispatch = workerConfig(vm, target, AgentKind.AGY, null, vm.agyWorkers.model(target))
                    .asDispatch(event)
                if (queueId != null) dispatch.put("queue_id", queueId)
                phoneDelivery(vm, chat, receiver, phone, host, receiverScope, dispatch)
            }
        }
    }

    private fun phoneDelivery(
        vm: ChatViewModel, chat: Conversation, receiver: String, phone: Boolean,
        host: String, receiverScope: String?, dispatch: JSONObject
    ) = AgyDelivery { client, turn, valid, waiting ->
        val target = chat.id
        val key = "$target->$receiver"
        val guard = synchronized(aliasLock) { keepGuard(key) }
        val deliveryId = Any()
        fun waitingForReceiver() {
            val item = PendingCallback(receiver, chat.title.ifBlank { target })
            pending.update { it + (deliveryId to item) }
        }
        try {
            guard.lock.withLock {
                val receipt = turn.copy(done = 0, reply = "", replySeq = 0, stopReason = "", error = "")
                val details = JSONObject(dispatch.toString()).put("prompt_seq", turn.prompt)
                if (turn.done > 0) details.put("done_seq", turn.done)
                if (turn.replySeq > 0) details.put("reply_seq", turn.replySeq)
                if (turn.stopReason.isNotBlank()) details.put("stop_reason", turn.stopReason)
                val terminalStatus = when {
                    turn.stopReason.equals("cancelled", ignoreCase = true) -> "cancelled"
                    turn.error.isNotBlank() || (turn.stopReason.isNotBlank() && turn.stopReason != "end_turn") -> "failed"
                    else -> "completed"
                }
                if (terminalStatus != "completed") details.put("error_kind", turn.stopReason.ifBlank { terminalStatus })
                val metadata = JSONObject().put("dispatch", details)
                val reply = JarvisText.reply(turn.reply).text.trim()
                while (valid()) {
                    val busy = if (phone) {
                        val (status, permissions) = readTurnState(valid) { client.session(receiver).getOrThrow() }
                        workerStatus(receiver, status, permissions).busy
                    } else JarvisDriver.isBusy(receiver)
                    if (busy) {
                        if (waiting.isNotEmpty() && readTurnState(valid) { client.completion(receipt) } != null)
                            return@withLock
                        waitingForReceiver()
                        delay(CALLBACK_POLL_MS)
                        continue
                    }
                    val ticket = if (phone) readTurnState(valid) { client.ticket(receiver) }
                        .also { check(it.scope == receiverScope) } else null
                    val pending = if (waiting.isEmpty()) emptyList() else {
                        val (status, permissions) = readTurnState(valid) { client.session(target).getOrThrow() }
                        workerStatus(target, status, permissions).pending.filter { it.key in waiting }
                    }
                    // Read the receipt after permissions so a later turn cannot supply a notice.
                    val completed = readTurnState(valid) { client.completion(receipt) }
                    if (waiting.isEmpty()) check(completed == turn)
                    else if (completed != null || pending.isEmpty()) return@withLock
                    val text = buildString {
                        append(senderTag(AgentKind.AGY, target)).append(" [callback] settled: ").append(chat.title)
                        append("\nchat: ").append(target).append("\nstatus: ")
                        append(if (pending.isEmpty()) terminalStatus else "waiting (busy)")
                        append("\nworker: ").append(metadata)
                        if (turn.error.isNotBlank()) append("\nerror: ").append(turn.error.take(300))
                        for (request in pending) append("\nwaiting: approval ").append(request.key)
                            .append(" ").append(request.title.ifBlank { request.tool }.take(200))
                        if (reply.isNotBlank()) append("\nlatest reply: ").append(replyPreview(reply))
                        append("\nDetails: chat_status with id ").append(target)
                        if (reply.length > CALLBACK_REPLY_CHARS) {
                            append("; chat_messages with id ").append(target).append(" for the full reply")
                        }
                        append("; continue: chat_prompt with id ").append(target).append(".")
                    }
                    currentCoroutineContext().ensureActive()
                    if (!valid()) return@withLock
                    val now = System.currentTimeMillis()
                    val woken = callbackWoken[target]
                    if (woken?.first == receiver && now - woken.second < CALLBACK_LOOP_WINDOW_MS) return@withLock
                    if (ticket != null) {
                        try {
                            client.trackedPrompt(ticket, JarvisDriver.identified(receiver, text), emptyList(), valid)
                        } catch (e: IllegalStateException) {
                            if (!e.receiverBusy(receiver)) throw e
                            waitingForReceiver()
                            delay(CALLBACK_POLL_MS)
                            continue
                        }
                        if (valid()) vm.agyWorkers.observePhoneAdmission(receiver, host)
                    } else {
                        val sent = JarvisDriver.send(receiver, text, emptyList(), callbackValid = valid)
                        val failure = sent.exceptionOrNull()
                        val agyBusy = failure is IllegalStateException && JarvisDriver.agentOf(receiver) == AgentKind.AGY &&
                            (failure.receiverBusy(receiver) || failure.message == "AGY is busy. Wait for the turn to finish.")
                        if (failure is JarvisDriver.ReceiverBusy || agyBusy) {
                            waitingForReceiver()
                            delay(CALLBACK_POLL_MS)
                            continue
                        }
                        sent.getOrThrow()
                    }
                    callbackWoken[receiver] = target to now
                    break
                }
            }
        } finally {
            pending.update { it - deliveryId }
            synchronized(aliasLock) { dropGuard(key, guard) }
        }
    }

    /** Watches [target] and, when it settles, prompts [replyTo] with what happened. One callback per watch. */
    private fun watchCallback(vm: ChatViewModel, target: String, replyTo: String, dispatch: WatchedDispatch) {
        val token = watchSeq.incrementAndGet()
        // registration, ownership and the guard all use the canonical key under one lock: a remap cannot split them
        val gen = synchronized(aliasLock) {
            val key = pairKeyLocked(target, replyTo)
            // reserved now and atomically (merge keeps the max): concurrent watches never overwrite a newer token
            watches.merge(key, token) { a, b -> if (a >= b) a else b }
            currentTargetGenerationLocked(target)
        }
        // old entries are only a short-lived guard: let them go under the alias lock, like their migration
        val now = System.currentTimeMillis()
        synchronized(aliasLock) {
            callbackDelivered.entries.toList().forEach { (k, v) ->
                if (now - v.second > CALLBACK_LOOP_WINDOW_MS) callbackDelivered.remove(k, v)
            }
        }
        JarvisController.scopeForDrivers.launch {
            val guard = synchronized(aliasLock) {
                // a remap may have moved the pair since registration: take the guard of where it is now
                val key = pairKeyLocked(target, replyTo)
                if (watches[key] != token || currentTargetGenerationLocked(target) != gen) return@launch
                keepGuard(key)
            }
            try {
                watchLoop(vm, target, replyTo, token, gen, guard, dispatch)
            } finally {
                // the pair key may have moved with a remap: the token identifies this watch, not the key
                synchronized(aliasLock) {
                    watches.entries.toList().forEach { (k, v) -> if (v == token) watches.remove(k, token) }
                    callbackGuards.entries.firstOrNull { it.value === guard }?.let { (k, g) -> dropGuard(k, g) }
                }
            }
        }
    }

    private suspend fun watchLoop(
        vm: ChatViewModel, rawTarget: String, rawReplyTo: String, token: Long, gen: Long, guard: CallbackGuard, dispatch: WatchedDispatch
    ) {
        val start = System.currentTimeMillis()
        var sawTurn = false
        var waitingReported = false
        // when a seen turn stopped running: a step boundary dips to idle, only a held idle is the end
        var notRunningSince: Long? = null
        while (true) {
            // the chat may be remapped mid-watch: resolve and check ownership under the same lock as the migration
            val (target, replyTo, _) = synchronized(aliasLock) {
                val t = resolveIdLocked(rawTarget)
                val r = resolveIdLocked(rawReplyTo)
                val k = "$t->$r"
                if (watches[k] != token || currentTargetGenerationLocked(rawTarget) != gen) return
                Triple(t, r, k)
            }
            val state = try {
                stateOf(vm, target)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - start >= CALLBACK_TIMEOUT_MS) return
                delay(CALLBACK_POLL_MS)
                continue
            }
            val name = state.optString("state")
            if (name == "running" || name == "waiting") {
                if (!sawTurn && name == "running") {
                    // a confirmed new busy turn: under the pair's lock, drop a delivery from before it (only while this watch is current)
                    guard.lock.withLock {
                        synchronized(aliasLock) {
                            val nowKey = pairKeyLocked(rawTarget, rawReplyTo)
                            if (watches[nowKey] == token && currentTargetGenerationLocked(rawTarget) == gen) {
                                callbackDelivered.remove(nowKey)
                            }
                        }
                    }
                }
                sawTurn = true
                // both running and waiting are active: waiting must not start settle grace or kill the watch
                notRunningSince = null
                if (name == "running") {
                    waitingReported = false
                } else if (!waitingReported) {
                    waitingReported = true
                    deliverCallback(vm, target, replyTo, timedOut = false, token, gen, guard, dispatch, waitingNotice = true)
                }
            } else if (sawTurn && notRunningSince == null) {
                notRunningSince = System.currentTimeMillis()
            }
            val elapsed = System.currentTimeMillis() - start
            // a turn seen working, then not running for the whole grace: its end.
            val settledFor = notRunningSince?.let { System.currentTimeMillis() - it }
            if (settledFor != null && settledFor >= CALLBACK_GRACE_MS) {
                deliverCallback(vm, target, replyTo, timedOut = false, token, gen, guard, dispatch)
                return
            }
            // fast-finished turn before first poll: settle only once the dispatched turn's assistant reply is observed
            if (!sawTurn && elapsed >= CALLBACK_GRACE_MS) {
                val conv = vm.allConversations.value.firstOrNull { it.id == target } ?: created[target]
                val agent = conv?.agent ?: JarvisDriver.agentOf(target)
                val history = liveMessages(vm, target)?.takeUnless { agent == AgentKind.AGY }?.takeIf { it.isNotEmpty() }
                    ?: runCatching { if (conv != null) chatMessagesFor(vm, conv) else JarvisController.readChat(target) }
                        .getOrDefault(emptyList())
                val turnMessages = dispatch.boundary.execution(history.filter { resolveId(it.conversationId) == target })
                if (turnMessages.any { it.role == MessageRole.ASSISTANT }) {
                    deliverCallback(vm, target, replyTo, timedOut = false, token, gen, guard, dispatch)
                    return
                }
                if (conv != null && elapsed >= CALLBACK_START_MS) {
                    deliverCallback(vm, target, replyTo, timedOut = false, token, gen, guard, dispatch)
                    return
                }
            }
            if (elapsed >= CALLBACK_TIMEOUT_MS) {
                deliverCallback(vm, target, replyTo, timedOut = true, token, gen, guard, dispatch)
                return
            }
            delay(CALLBACK_POLL_MS)
        }
    }

    /** The safety ceiling in words ("2 h", "10 min"). */
    private fun callbackCap(): String =
        if (CALLBACK_TIMEOUT_MS >= 3_600_000L) "${CALLBACK_TIMEOUT_MS / 3_600_000L} h" else "${CALLBACK_TIMEOUT_MS / 60_000L} min"

    /** Sends one compact callback prompt into [replyTo], unless that would answer a callback with a callback. */
    private suspend fun deliverCallback(
        vm: ChatViewModel, rawTarget: String, rawReplyTo: String, timedOut: Boolean, token: Long, gen: Long,
        guard: CallbackGuard, dispatch: WatchedDispatch, waitingNotice: Boolean = false
    ) {
        val deliveryId = Any()
        try {
            attemptDelivery(vm, rawTarget, rawReplyTo, timedOut, token, gen, guard, dispatch, deliveryId, waitingNotice)
        } finally {
            pending.update { it - deliveryId }
        }
    }

    private suspend fun attemptDelivery(
        vm: ChatViewModel, rawTarget: String, rawReplyTo: String, timedOut: Boolean,
        token: Long, gen: Long, guard: CallbackGuard, dispatch: WatchedDispatch, deliveryId: Any,
        waitingNotice: Boolean = false
    ) {
        val deliveryDeadline = System.currentTimeMillis() + CALLBACK_TIMEOUT_MS
        var retryBackoffMs = 2_000L
        while (System.currentTimeMillis() < deliveryDeadline) {
            // resolve the pair and its guard together: a remap cannot split them
            val start = synchronized(aliasLock) {
                val target = resolveIdLocked(rawTarget)
                val replyTo = resolveIdLocked(rawReplyTo)
                val key = "$target->$replyTo"
                if (watches[key] != token || currentTargetGenerationLocked(rawTarget) != gen) return
                Delivery(target, replyTo, callbackGuards[key] ?: guard)
            }
            if (waitingNotice && stateOf(vm, start.target).optString("state") != "waiting") return
            val prompt = callbackPrompt(vm, start.target, start.replyTo, timedOut, dispatch, waitingNotice)
            // take the canonical guard first, then validate the pair and check delivery rules in one aliasLock section
            val outcome = start.guard.lock.withLock {
                deliverCallbackLocked(rawTarget, rawReplyTo, start, token, gen, prompt)
            }
            when (outcome) {
                DeliveryOutcome.SENT -> return
                // the pair moved while the prompt was generated or the guard was awaited: regenerate for the new one
                DeliveryOutcome.MOVED -> continue
                DeliveryOutcome.STOP -> return
                DeliveryOutcome.BUSY -> {
                    pending.update { it + (deliveryId to PendingCallback(start.replyTo, prompt.title)) }
                    // replyTo may be mid-turn with no queue: wait for it to go idle (no lock held), re-resolving every poll
                    while (System.currentTimeMillis() < deliveryDeadline) {
                        val replyTo = synchronized(aliasLock) {
                            val target = resolveIdLocked(rawTarget)
                            val reply = resolveIdLocked(rawReplyTo)
                            if (watches["$target->$reply"] != token || currentTargetGenerationLocked(rawTarget) != gen) return
                            reply
                        }
                        if (!JarvisDriver.isBusy(replyTo)) break
                        delay(2_000)
                    }
                    delay(retryBackoffMs.coerceAtMost(10_000L))
                    retryBackoffMs = (retryBackoffMs * 2).coerceAtMost(10_000L)
                }
                DeliveryOutcome.RETRY -> {
                    pending.update { it + (deliveryId to PendingCallback(start.replyTo, prompt.title)) }
                    delay(retryBackoffMs)
                    retryBackoffMs = (retryBackoffMs * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    /** The callback prompt: what the watched chat did and what it waits on, with the identity of that state. */
    private fun resolveCallbackModel(vm: ChatViewModel, id: String, agent: AgentKind, modelId: String): String {
        val trimmed = modelId.trim()
        if (agent != AgentKind.AGY && !trimmed.startsWith("MODEL_", ignoreCase = true)) return trimmed
        val models = if (vm.remoteAgyBackend.isBoxChat(id)) vm.remoteAgyBackend.availableModels.value
            else vm.agyBackend.availableModels.value + vm.agyBackend.enabledModels.value
        val match = models.firstOrNull {
            it.id.equals(trimmed, ignoreCase = true) ||
                (it.key.isNotBlank() && it.key.equals(trimmed, ignoreCase = true))
        }
        return match?.displayName?.takeIf { it.isNotBlank() } ?: trimmed
    }

    private suspend fun callbackPrompt(
        vm: ChatViewModel, rawTarget: String, replyTo: String, timedOut: Boolean, dispatch: WatchedDispatch,
        waitingNotice: Boolean = false
    ): CallbackPrompt {
        val target = resolveId(rawTarget)
        val state = stateOf(vm, target)
        val conv = vm.allConversations.value.firstOrNull { it.id == target } ?: created[target]
        val agent = conv?.agent ?: JarvisDriver.agentOf(target)
        val title = conv?.title?.takeIf { it.isNotBlank() } ?: target
        val history = liveMessages(vm, target)?.takeUnless { agent == AgentKind.AGY }?.takeIf { it.isNotEmpty() }
            ?: runCatching { if (conv != null) chatMessagesFor(vm, conv) else JarvisController.readChat(target) }
                .getOrDefault(emptyList())
        val messages = dispatch.boundary.execution(history.filter { resolveId(it.conversationId) == target })
        val replyMessage = messages.lastOrNull { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
        val raw = replyMessage?.content.orEmpty()
        val reply = JarvisText.reply(raw).text.trim()
        val lastAssistant = messages.lastOrNull { it.role == MessageRole.ASSISTANT }
        val rawModel = replyMessage?.tokenUsage?.model?.takeIf { it.isNotBlank() } ?: replyMessage?.modelId
        val model = rawModel?.let { resolveCallbackModel(vm, target, agent, it) }
        val waiting = waitingJson(vm, target)
        val phase = when {
            timedOut -> "timeout"
            waitingNotice -> "waiting"
            else -> "settled"
        }
        // the same settle/waiting state is not reported twice: status, waits, reply and the turn that produced them
        val identity = callbackIdentity(
            phase = phase,
            target = target,
            state = state.optString("state"),
            waitingApproval = state.optInt("waiting_approval"),
            waitingQuestion = state.optInt("waiting_question"),
            waiting = waiting.toString(),
            reply = reply,
            messageCount = messages.size,
            lastAssistantId = lastAssistant?.id.orEmpty(),
            promptSeq = dispatch.metadata.optString("prompt_seq"),
            doneSeq = dispatch.metadata.optString("done_seq")
        )
        val text = buildString {
            append(senderTag(agent, target))
            append(" [callback] ")
            append(when {
                timedOut -> "still busy after ${callbackCap()}: "
                waitingNotice -> "waiting for input: "
                else -> "settled: "
            })
            append(title)
            append("\nchat: ").append(target)
            append("\nstatus: ").append(state.optString("state"))
            if (state.optBoolean("busy")) append(" (busy)")
            val metadata = JSONObject().apply {
                if (!model.isNullOrBlank()) put("model", model)
                put("dispatch", dispatch.metadata)
                dispatch.metadata.optString("effort").takeIf { it.isNotBlank() }?.let { put("configured_effort", it) }
                replyMessage?.id?.let { put("reply_id", it) }
            }
            if (metadata.length() > 0) append("\nworker: ").append(metadata)
            if (waiting.length() > 0) {
                append("\nwaiting: ")
                append((0 until waiting.length()).joinToString("; ") { i ->
                    val w = waiting.optJSONObject(i) ?: return@joinToString ""
                    buildString {
                        append(w.optString("kind").ifBlank { "approval" }).append(" \"").append(w.optString("tool")).append("\"")
                        if (w.has("summary")) append(": ").append(w.optString("summary").take(200))
                        w.optJSONArray("questions")?.optJSONObject(0)?.optString("prompt")?.takeIf { it.isNotBlank() }
                            ?.let { append(" - ").append(it.take(200)) }
                    }
                })
            }
            if (reply.isNotBlank()) {
                append("\nlatest reply: ").append(replyPreview(reply))
            }
            // a failure an orchestrator can act on without parsing the reply prose: the card's explicit
            // error field, or the reply text only when it starts with a known error prefix
            val parsed = JarvisText.reply(raw)
            val errorKind = parsed.error?.let { classifyChatError(it, explicitError = true) }
                ?: parsed.text.takeIf { it.isNotBlank() }?.let { classifyChatError(it) }
            errorKind?.let { append("\nerror_kind: ").append(it) }
            append("\nDetails: chat_status with id ").append(target)
            // a cut reply says where the rest is, so a short callback is never mistaken for a short turn
            if (reply.length > CALLBACK_REPLY_CHARS) {
                append("; chat_messages with id ").append(target).append(" for the full reply")
            }
            append("; continue: chat_prompt with id ").append(target).append(".")
        }
        return CallbackPrompt(text, identity, title)
    }

    /** Treat the envelope as untrusted. Only read a known peer of the displayed conversation. */
    internal suspend fun callbackHistory(receiver: String, sender: String, agent: AgentKind): List<ChatMessage> {
        val source = resolveId(sender)
        val destination = resolveId(receiver)
        if (source == destination) return emptyList()
        val vm = listOfNotNull(ChatViewModelHolder.peek(), ChatViewModelHolder.peekFloating())
            .firstOrNull { candidate ->
                candidate.currentConversation.value?.id?.let { resolveId(it) } == destination
            } ?: return emptyList()
        val conversation = vm.allConversations.value.firstOrNull { it.id == source }
            ?: vm.jarvisConversations.value.firstOrNull { it.id == source }
            ?: created[source]
        if (conversation?.agent != agent) return emptyList()
        val tree = chatTree(vm)
        if (tree.rootOf(source) != tree.rootOf(destination)) return emptyList()
        // Keep turn boundaries from the same authorized snapshot. Never return prompt text.
        val history = if (agent == AgentKind.AGY) vm.agyWorkers.history(source) else JarvisController.readChat(source)
        if (history.any { it.conversationId != source }) return emptyList()
        return history.mapNotNull { message ->
            when (message.role) {
                MessageRole.ASSISTANT, MessageRole.TOOL -> message
                MessageRole.USER -> if (ai.antigem.data.jarvis.JarvisEvents.isEventMessage(message.content)) null
                    else ChatMessage(id = message.id, conversationId = source, role = MessageRole.USER,
                        content = "", createdAt = message.createdAt)
                else -> null
            }
        }
    }

    internal fun matchesCallbackPreview(reply: String, preview: String): Boolean =
        reply.length > CALLBACK_REPLY_CHARS && replyPreview(reply) == preview

    /**
     * The reply text in a callback: whole when it fits, else its start and its end, because a multi-step turn's
     * verdict is at the end. The omission marker names the count and where the full reply is.
     */
    private fun replyPreview(reply: String): String {
        if (reply.length <= CALLBACK_REPLY_CHARS) return reply
        var headTarget = 120
        var tailTarget = CALLBACK_REPLY_CHARS - headTarget
        while (true) {
            val head = headSafely(reply, headTarget)
            val tail = tailSafely(reply, tailTarget)
            // the count is what is actually left out after surrogate-safe trimming, never the requested lengths
            val omitted = (reply.length - head.length - tail.length).coerceAtLeast(0)
            val marker = omissionMarker(omitted)
            val excess = head.length + marker.length + tail.length - CALLBACK_REPLY_CHARS
            if (excess <= 0) return head + marker + tail
            // a wider marker (digit rollover) or a split surrogate took the room: shrink and recompute
            when {
                tailTarget > 0 -> tailTarget = (tailTarget - excess).coerceAtLeast(0)
                headTarget > 0 -> headTarget = (headTarget - excess).coerceAtLeast(0)
                else -> return head + marker + tail
            }
        }
    }

    private fun omissionMarker(omitted: Int): String =
        "\n[… $omitted chars omitted; call chat_messages for the full reply …]\n"

    /** The first [n] UTF-16 units, backed off so a surrogate pair is never split. */
    private fun headSafely(s: String, n: Int): String {
        if (n >= s.length) return s
        var end = n.coerceAtLeast(0)
        if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
        return s.substring(0, end)
    }

    /** The last [n] UTF-16 units, advanced so a surrogate pair is never split. */
    private fun tailSafely(s: String, n: Int): String {
        if (n >= s.length) return s
        var start = (s.length - n).coerceAtLeast(0)
        if (start < s.length && Character.isLowSurrogate(s[start])) start++
        return s.substring(start)
    }

    private enum class DeliveryOutcome { SENT, MOVED, STOP, BUSY, RETRY }

    /** One send under the pair's lock; validates pair/guard and delivery rules in a single [aliasLock] section. */
    private suspend fun deliverCallbackLocked(
        rawTarget: String, rawReplyTo: String, expected: Delivery, token: Long, gen: Long, prompt: CallbackPrompt
    ): DeliveryOutcome {
        val now = System.currentTimeMillis()
        // pair/guard validation, delivery lookup, pruning and the loop check are one critical section with migration
        var sendTo: String? = null
        val preflight = synchronized(aliasLock) {
            val liveTarget = resolveIdLocked(rawTarget)
            val liveReplyTo = resolveIdLocked(rawReplyTo)
            val key = "$liveTarget->$liveReplyTo"
            val canonicalGuard = callbackGuards[key]
            // a newer watch for the same pair or a newer prompt/stop on the target obsoleted this watch
            if (watches[key] != token || currentTargetGenerationLocked(rawTarget) != gen) {
                return@synchronized DeliveryOutcome.STOP
            }
            // the pair or its canonical guard moved while prompt was built or lock was awaited: regenerate prompt
            if (liveTarget != expected.target || liveReplyTo != expected.replyTo ||
                (canonicalGuard != null && canonicalGuard !== expected.guard)
            ) return@synchronized DeliveryOutcome.MOVED
            // the exact same settle/waiting state was already reported for this pair: a replacement does not report it again
            if (callbackDelivered[key]?.first == prompt.identity) return@synchronized DeliveryOutcome.STOP
            // old entries are only a loop guard: let them go
            callbackWoken.entries.toList().forEach { (k, v) ->
                if (now - v.second > CALLBACK_LOOP_WINDOW_MS) callbackWoken.remove(k, v)
            }
            callbackDelivered.entries.toList().forEach { (k, v) ->
                if (now - v.second > CALLBACK_LOOP_WINDOW_MS) callbackDelivered.remove(k, v)
            }
            val woken = callbackWoken[liveTarget]
            if (woken != null && woken.first == liveReplyTo && now - woken.second < CALLBACK_LOOP_WINDOW_MS) {
                return@synchronized DeliveryOutcome.STOP
            }
            sendTo = liveReplyTo
            null
        }
        if (preflight != null) return preflight
        val valid: () -> Boolean = {
            synchronized(aliasLock) {
                val liveTarget = resolveIdLocked(rawTarget)
                val liveReplyTo = resolveIdLocked(rawReplyTo)
                val key = "$liveTarget->$liveReplyTo"
                watches[key] == token && currentTargetGenerationLocked(rawTarget) == gen
            }
        }
        val sent = JarvisDriver.send(sendTo!!, prompt.text, attachments = emptyList(), callbackValid = valid)
        val failure = sent.exceptionOrNull()
        if (failure != null) {
            if (!valid()) return DeliveryOutcome.STOP
            val agyBusy = failure is IllegalStateException && JarvisDriver.agentOf(sendTo!!) == AgentKind.AGY &&
                (failure.receiverBusy(sendTo!!) || failure.message == "AGY is busy. Wait for the turn to finish.")
            return if (failure is JarvisDriver.ReceiverBusy || agyBusy) DeliveryOutcome.BUSY else DeliveryOutcome.RETRY
        }
        synchronized(aliasLock) {
            val liveTarget = resolveIdLocked(rawTarget)
            val liveReplyTo = resolveIdLocked(rawReplyTo)
            callbackWoken[liveReplyTo] = liveTarget to now
            callbackDelivered["$liveTarget->$liveReplyTo"] = prompt.identity to now
        }
        return DeliveryOutcome.SENT
    }

    /**
     * The image attachments [raw] names: each an absolute, readable regular file, at most [MAX_IMAGES], shrunk the way
     * a picked image is (the attachment carries both its path and the model-sized base64). A failure says which path
     * and why.
     */
    private suspend fun imageAttachments(raw: JSONArray?): Result<List<ChatAttachment>> {
        if (raw == null || raw.length() == 0) return Result.success(emptyList())
        if (raw.length() > MAX_IMAGES) {
            return Result.failure(IllegalArgumentException("At most $MAX_IMAGES images per prompt (got ${raw.length()})."))
        }
        val out = ArrayList<ChatAttachment>(raw.length())
        for (i in 0 until raw.length()) {
            val path = raw.optString(i).trim()
            if (path.isBlank()) return Result.failure(IllegalArgumentException("images[$i] is empty: pass an absolute file path."))
            val file = java.io.File(path)
            if (!file.isAbsolute) return Result.failure(IllegalArgumentException("images[$i] \"$path\" is not an absolute path."))
            if (!file.exists()) return Result.failure(IllegalArgumentException("images[$i] \"$path\" does not exist."))
            if (!file.isFile) return Result.failure(IllegalArgumentException("images[$i] \"$path\" is not a regular file."))
            if (!file.canRead()) return Result.failure(IllegalArgumentException("images[$i] \"$path\" is not readable."))
            if (file.length() <= 0) return Result.failure(IllegalArgumentException("images[$i] \"$path\" is empty."))
            if (file.length() > MAX_IMAGE_BYTES) {
                return Result.failure(IllegalArgumentException("images[$i] \"$path\" is too large (${file.length()} bytes; the limit is $MAX_IMAGE_BYTES)."))
            }
            val declared = ai.antigem.data.files.AttachedFiles.mimeOf(file.name)
            // the extension when it names an image, else let the decoder decide (an image without one)
            val mime = if (declared.startsWith("image/")) declared else "image/*"
            val shrunk = withContext(Dispatchers.IO) { ai.antigem.data.files.ImageShrinker.fromFile(file, mime) }
                ?: return Result.failure(IllegalArgumentException("images[$i] \"$path\" is not an image Android can read."))
            out.add(ChatAttachment(
                name = ai.antigem.data.files.ImageShrinker.nameFor(file.name, shrunk),
                path = file.absolutePath,
                isImage = true,
                localUri = android.net.Uri.fromFile(file).toString(),
                size = shrunk.bytes.size.toLong(),
                mimeType = shrunk.mimeType,
                base64 = android.util.Base64.encodeToString(shrunk.bytes, android.util.Base64.NO_WRAP),
                // a real file the agent may open, with its shrunk copy: the hub never takes the original path as media
                reference = true
            ))
        }
        return Result.success(out)
    }

    /** The chat [args] names, else the chat on screen (null: neither). */
    private fun resolve(vm: ChatViewModel, args: JSONObject): Conversation? {
        // a temporary id an agent has since replaced still names its chat
        val id = resolveId(args.optString("id").trim())
        if (id.isBlank()) return vm.currentConversation.value
        val listed = vm.allConversations.value.firstOrNull { it.id == id }
        if (listed != null) {
            created.remove(id)
            return listed
        }
        // a chat chat_new started is kept here until the list picks it up
        return created[id]
    }

    /** A chat the app knows by id: listed, one of Jarvis' chats, or one chat_new started that the list has not picked up. */
    private fun knownChat(vm: ChatViewModel, id: String): Conversation? {
        val resolved = resolveId(id)
        return vm.allConversations.value.firstOrNull { it.id == resolved }
            ?: vm.jarvisConversations.value.firstOrNull { it.id == resolved }
            ?: created[resolved]
    }

    /** The compact first line of a delivered prompt: which agent and chat sent it. */
    private fun senderTag(agent: AgentKind, chatId: String) = "[from ${agent.name.lowercase()} chat $chatId]"

    private fun row(
        vm: ChatViewModel,
        c: Conversation,
        known: Tree? = null,
        waitingCounts: Pair<Int, Int>? = null,
        pinnedIds: Set<String>? = null,
        unstarted: Boolean = false
    ) = JSONObject().apply {
        val tree = known ?: chatTree(vm)
        put("id", c.id)
        put("title", c.title)
        put("agent", c.agent.name.lowercase())
        put("target", if (c.agent == AgentKind.DSH || vm.isBoxChatId(c.id, c.agent)) "cloud" else "phone")
        put("running", if (c.agent == AgentKind.AGY) vm.agyWorkers.cached(c.id)?.busy ?: c.isRunning else c.isRunning)
        if (c.workspaceUri.isNotBlank()) {
            val workspace = workspacePath(c.workspaceUri)
            put("project", workspace.split('/').lastOrNull { it.isNotEmpty() }.orEmpty())
            put("workspace", workspace)
        }
        if (c.modelId.isNotBlank()) put("model", c.modelId)
        put("updated", ago(c.updatedAt))
        put("updated_at_ms", c.updatedAt)
        put("archived", c.archived)
        put("pinned", if (pinnedIds != null) c.id in pinnedIds else isPinned(vm, c.id))
        // either lock counts: an agent's own read-only chat, or one an orchestrator marked
        put("read_only", c.readOnly || ChatReadOnly.isReadOnly(c.id))
        tree.parentOf[c.id]?.let { put("parent", it) }
        put("child_count", tree.childrenOf[c.id]?.size ?: 0)
        put("on_screen", vm.currentConversation.value?.id == c.id)
        // approvals and questions, the hub's off-screen AGY items included (a caller may pass a snapshot)
        val (approvals, questions) = waitingCounts ?: vm.agyWorkers.cached(c.id)?.let { it.pending.size to 0 } ?: waitingOf(vm, c.id)
        if (approvals > 0) put("waiting", approvals)
        if (questions > 0) put("waiting_question", true)
        if (unstarted) put("unstarted", true)
    }

    /** A workspace URI as a plain path: decoded (`%20`), Windows drives normalized and both separators as '/'. */
    private fun workspacePath(uri: String): String =
        ai.antigem.data.remote.HostFileUri.toPath(uri).replace('\\', '/').trimEnd('/')

    /** Whether [c]'s workspace is the project [query] names: its folder, full path, or a path suffix (case-insensitive). */
    private fun inProject(c: Conversation, query: String): Boolean {
        if (c.workspaceUri.isBlank()) return false
        val path = workspacePath(c.workspaceUri).lowercase()
        val wanted = query.replace('\\', '/').trimEnd('/').lowercase()
        if (wanted.isEmpty()) return false
        return path.split('/').lastOrNull { it.isNotEmpty() } == wanted ||
            path == wanted ||
            path.endsWith("/$wanted")
    }

    /** An argument with the wrong JSON type: [list] turns it into an error reply instead of coercing it. */
    private class BadArgument(message: String) : Exception(message)

    /**
     * An optional boolean argument: null when it is absent or JSON null, and a non-boolean is refused
     * (a string "false" or an object never silently reads as false).
     */
    private fun boolArg(args: JSONObject, name: String): Boolean? {
        if (!args.has(name) || args.isNull(name)) return null
        return args.opt(name) as? Boolean ?: throw BadArgument("$name must be a boolean (true or false).")
    }

    /** An optional whole-number argument (epoch ms): null when absent or JSON null; a string, object or fraction is refused. */
    private fun longArg(args: JSONObject, name: String): Long? {
        if (!args.has(name) || args.isNull(name)) return null
        val value = args.opt(name) as? Number ?: throw BadArgument("$name must be a number (epoch ms).")
        val d = value.toDouble()
        if (!d.isFinite()) throw BadArgument("$name must be a finite number.")
        if (d % 1.0 != 0.0) throw BadArgument("$name must be a whole number (epoch ms).")
        return value.toLong()
    }

    /** An optional decimal argument: null when absent or JSON null; a string or object is refused, as is NaN or infinity. */
    private fun doubleArg(args: JSONObject, name: String): Double? {
        if (!args.has(name) || args.isNull(name)) return null
        val value = args.opt(name) as? Number ?: throw BadArgument("$name must be a number.")
        val d = value.toDouble()
        if (!d.isFinite()) throw BadArgument("$name must be a finite number.")
        return d
    }

    /** Whether the sidebar shows chat [id] pinned (the app-level pin store is loaded once). */
    private fun isPinned(vm: ChatViewModel, id: String): Boolean {
        ai.antigem.data.preferences.PinnedChats.init(vm.getApplication())
        return ai.antigem.data.preferences.PinnedChats.isPinned(id)
    }

    /**
     * A chat's messages from wherever it runs: the screen's routed feed when it is on screen fully loaded,
     * the routed backend for a cloud OpenCode/Codex chat (never the local phone backend), else the shared reader.
     */
    private suspend fun chatMessagesFor(vm: ChatViewModel, conv: Conversation): List<ChatMessage> = when {
        conv.agent == AgentKind.AGY -> vm.agyWorkers.history(conv.id)
        vm.currentConversation.value?.id == conv.id && !vm.hasOlderMessages(conv.id) -> vm.messages.value
        conv.agent == AgentKind.OPENCODE && vm.isBoxChatId(conv.id, conv.agent) -> vm.loadOpenCodeMessages(conv.id)
        conv.agent == AgentKind.CODEX && vm.isBoxChatId(conv.id, conv.agent) -> vm.loadCodexMessages(conv.id)
        else -> JarvisController.readChat(conv.id)
    }

    /** A chat's messages if they are already in memory: on screen, or a live backend's. No agent load. */
    private fun liveMessages(vm: ChatViewModel, id: String): List<ChatMessage>? =
        if (vm.currentConversation.value?.id == id) vm.messages.value
        else JarvisController.liveMessagesOf(id)

    /** Whether a choice question waits in chat [id], read from messages already in memory (no agent load). */
    private fun hasWaitingQuestion(vm: ChatViewModel, id: String): Boolean =
        waitingQuestions(liveMessages(vm, id).orEmpty()).isNotEmpty()

    private fun paged(key: String, items: List<JSONObject>, args: JSONObject): JSONObject {
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val offset = args.optInt("offset", 0).coerceAtLeast(0)
        val slice = items.drop(offset).take(limit)
        val more = offset + slice.size < items.size
        return JSONObject().apply {
            put("total", items.size)
            put("offset", offset)
            put("limit", limit)
            put("has_more", more)
            if (more) put("next_offset", offset + slice.size)
            put(key, JSONArray().apply { slice.forEach { put(it) } })
        }
    }

    /** The choice questions still waiting in [msgs], one per tool call. */
    private fun waitingQuestions(msgs: List<ChatMessage>): List<ToolCall> =
        msgs.asSequence()
            .flatMap { it.toolCalls.asSequence() }
            .filter { it.status == "AWAITING_CHOICE" && it.questionnaire?.questions?.isNotEmpty() == true }
            .distinctBy { it.id }
            .toList()

    /** A waiting question's prompts and the options an answer can name, cut to [max] characters. */
    private fun questionsJson(q: ChoiceQuestionnaire?, max: Int): JSONArray? {
        if (q == null || q.questions.isEmpty()) return null
        return JSONArray().apply {
            q.questions.forEach { question ->
                put(JSONObject().apply {
                    put("prompt", question.prompt.take(max))
                    if (!question.description.isNullOrBlank()) put("description", question.description.take(max))
                    put("multi_select", question.isMultiSelect)
                    put("options", JSONArray().apply {
                        question.options.forEach { o ->
                            put(JSONObject().put("id", o.id).put("label", o.label.take(max)).apply {
                                if (!o.description.isNullOrBlank()) put("description", o.description.take(max))
                            })
                        }
                    })
                })
            }
        }
    }

    /**
     * The sidebar's tree: a chat's parent (its agent's own first, then a summon link) and its children.
     * Built from what the app lists now, plus chats chat_new started that the list has not picked up yet.
     */
    private class Tree(val parentOf: Map<String, String>, val childrenOf: Map<String, List<String>>) {
        /** Edges between [id] and the top of its tree. */
        fun depth(id: String): Int {
            var n = 0
            var cur = parentOf[id]
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur)) { n++; cur = parentOf[cur] }
            return n
        }

        /** The top chat above [id] (itself when it has no parent). */
        fun rootOf(id: String): String {
            var cur = id
            val seen = HashSet<String>()
            while (true) {
                val p = parentOf[cur] ?: return cur
                if (!seen.add(p)) return cur
                cur = p
            }
        }

        /** Every chat under [id], all levels ([id] itself is not in it). */
        fun subtree(id: String): List<String> {
            val out = ArrayList<String>()
            val queue = ArrayDeque<String>()
            val seen = HashSet<String>().apply { add(id) }
            queue.add(id)
            while (queue.isNotEmpty()) {
                for (child in childrenOf[queue.removeFirst()].orEmpty()) {
                    if (seen.add(child)) { out.add(child); queue.add(child) }
                }
            }
            return out
        }
    }

    private fun chatTree(vm: ChatViewModel): Tree {
        val store = ai.antigem.data.preferences.SummonedChatLinks
        store.init(vm.getApplication())
        val byId = (vm.allConversations.value + vm.jarvisConversations.value + created.values)
            .distinctBy { it.id }.associateBy { it.id }
        val links = store.links.value
        val parentOf = buildMap {
            byId.forEach { (id, conv) ->
                val parent = conv.parentConversationId?.takeIf { it != id && it in byId }
                    ?: links[id]?.takeIf { it != id && it in byId }
                if (parent != null) put(id, parent)
            }
        }
        return Tree(parentOf, parentOf.entries.groupBy({ it.value }, { it.key }))
    }

    /** The live backend attached to chat [id], if any: the screen's for the open chat, else the chat's own. */
    private fun claudeOf(vm: ChatViewModel, id: String) =
        (if (vm.currentConversation.value?.id == id && vm.currentConversation.value?.agent == AgentKind.CLAUDE) vm.claudeBackend
        else JarvisDriver.claudeOf(id) ?: JarvisTasks.backendOf(id))
            ?.takeIf { it.currentConversation.value?.id == id }

    private fun openCodeOf(vm: ChatViewModel, id: String) =
        (if (vm.currentConversation.value?.id == id && vm.currentConversation.value?.agent == AgentKind.OPENCODE) vm.openCodeBackendFor(id)
        else JarvisDriver.openCodeOf(id) ?: JarvisTasks.openCodeBackendOf(id))
            ?.takeIf { it.currentConversation.value?.id == id }

    private fun codexOf(vm: ChatViewModel, id: String) =
        (if (vm.currentConversation.value?.id == id && vm.currentConversation.value?.agent == AgentKind.CODEX) vm.codexBackendFor(id)
        else JarvisDriver.codexOf(id) ?: JarvisTasks.codexBackendOf(id))
            ?.takeIf { it.currentConversation.value?.id == id }

    private fun dshOf(vm: ChatViewModel, id: String) =
        (if (vm.currentConversation.value?.id == id && vm.currentConversation.value?.agent == AgentKind.DSH) vm.dshBackend
        else JarvisDriver.dshOf(id) ?: JarvisTasks.dshBackendOf(id))
            ?.takeIf { it.currentConversation.value?.id == id }

    /** The live backend's context reading for [conv] (used tokens, window), when it has one. */
    private fun contextOf(vm: ChatViewModel, conv: Conversation): Pair<Long, Long>? = when (conv.agent) {
        AgentKind.OPENCODE -> openCodeOf(vm, conv.id)?.contextUsage?.value?.let { it.used to it.limit }
        AgentKind.CLAUDE -> claudeOf(vm, conv.id)?.contextUsage?.value?.let { it.totalTokens to it.maxTokens }
        AgentKind.CODEX -> codexOf(vm, conv.id)?.contextReading?.value?.let { it.used to (it.limit ?: 0L) }
        AgentKind.DSH -> dshOf(vm, conv.id)?.contextInfo?.value?.takeIf { it.tokens > 0 || it.window > 0 }
            ?.let { it.tokens to it.window }
        AgentKind.AGY -> if (vm.currentConversation.value?.id == conv.id) {
            val reading = if (vm.remoteAgyBackend.isBoxChat(conv.id)) vm.remoteAgyBackend.contextUsage.value
                else vm.agyBackend.contextUsage.value
            reading?.takeIf { it.conversationId == conv.id }?.usage
                ?.let { it.estimated_tokens_used.toLong() to it.max_context_tokens.toLong() }
        } else null
        AgentKind.LOCAL -> if (vm.currentConversation.value?.id == conv.id) {
            vm.localBackend.contextUsed.value.takeIf { it > 0 }?.let { it.toLong() to 0L }
        } else null
    }

    /** Waits up to [timeoutMs] for [done], then says whether it held. */
    private suspend fun await(timeoutMs: Long, done: () -> Boolean): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (done()) return true
            kotlinx.coroutines.delay(100)
        }
        return done()
    }

    /**
     * The chat's failure kind when [text] (an error field or a reply that carries an explicit error signal)
     * names an actionable one, or null. Ordinary assistant prose is never classified: only text with an
     * explicit error field or starting with a known error prefix counts (an error card's extracted line
     * from [JarvisText.reply] is one). An Orchestrator reads this to fail over at once: quota (free usage
     * limit / rate limit), cooldown (InstaBox machine_cooldown), auth (401 / unauthorized / sign in), offline.
     */
    internal fun classifyChatError(text: String?, explicitError: Boolean = false): String? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (!explicitError && !hasErrorSignal(raw)) return null
        val lower = raw.lowercase()
        return when {
            listOf(
                "free usage limit", "usage limit reached", "quotaexceeded", "quota exceeded",
                "rate limit", "insufficient_quota"
            ).any { it in lower } -> "quota"
            "machine_cooldown" in lower || "cooling down until" in lower -> "cooldown"
            listOf("401", "unauthorized", "sign in", "rejected the token").any { it in lower } -> "auth"
            listOf("server is not running", "connection refused", "failed to connect", "bridge_offline")
                .any { it in lower } -> "offline"
            else -> null
        }
    }

    /** Whether [raw] starts with one of the known error prefixes or carries an error card marker. */
    private fun hasErrorSignal(raw: String): Boolean {
        if (raw.contains("<!-- error")) return true
        return ERROR_PREFIXES.any { raw.startsWith(it, ignoreCase = true) }
    }

    private val ERROR_PREFIXES = listOf(
        "Error:", "Provider error", "Could not ", "Failed ", "{\"error\":",
        "HTTP 401", "HTTP 409", "HTTP 429", "HTTP 50"
    )

    /**
     * The box an optional `box` argument names, or the active box when it is blank. Null when the registry
     * holds no box at all (the old single-box slots are then the fallback). An exact box id wins over a
     * machine name; two boxes sharing a machine name are an error, never a silent first match.
     */
    private fun resolveBox(context: Context, args: JSONObject): Result<Box?> {
        val registry = BoxRegistry.of(context)
        val raw = args.optString("box").trim()
        if (raw.isEmpty()) return Result.success(registry.active.value)
        val boxes = registry.boxes.value
        boxes.firstOrNull { it.id.equals(raw, ignoreCase = true) }?.let { return Result.success(it) }
        val byMachine = boxes.filter { it.instaboxMachine.equals(raw, ignoreCase = true) }
        return when {
            byMachine.size == 1 -> Result.success(byMachine.first())
            byMachine.size > 1 -> Result.failure(IllegalArgumentException(
                "Box \"$raw\" is ambiguous: ${byMachine.size} boxes use that InstaBox machine name; pass the box id instead."
            ))
            else -> Result.failure(IllegalArgumentException("Unknown box \"$raw\": pass a box id or its InstaBox machine name."))
        }
    }

    /** The Cloud Desktop machine and key for [box] (null: the old single-box slots when no box exists). */
    private fun cloudTarget(context: Context, box: Box?): Pair<String, String>? {
        if (box != null) {
            val machine = box.instaboxMachine.trim().ifBlank { CloudDesktopPrefs.DEFAULT_MACHINE }
            val key = BoxRegistry.of(context).loadInstaBoxKey(box.id)?.trim().orEmpty()
            return if (key.isBlank()) null else machine to key
        }
        return CloudDesktopPrefs.machine(context).trim().takeIf { it.isNotBlank() }
            ?.let { machine -> CloudDesktopPrefs.loadKey(context)?.trim()?.takeIf { it.isNotBlank() }?.let { machine to it } }
    }

    /** ISO-8601 → epoch ms; null when the stamp is missing or unreadable. */
    private fun isoMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { java.time.Instant.parse(iso.trim()).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(iso.trim()).toInstant().toEpochMilli() }
            .getOrNull()
    }

    /** `cloud_status`: the machine's live state, uptime, remaining session cap and cooldown (read only). */
    private suspend fun cloudStatus(context: Context, args: JSONObject): JSONObject {
        val box = resolveBox(context, args).getOrElse { return error(it.message ?: "Unknown box.") }
        val (machine, apiKey) = cloudTarget(context, box)
            ?: return error("Cloud InstaBox machine or API key is not configured.")
        val status = try {
            withContext(Dispatchers.IO) { CloudDesktopServer.fetchMachineStatus(machine, apiKey) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return error("Could not read the Cloud machine's status: ${e.message ?: "InstaBox unreachable"}")
        }
        val state = status.state.lowercase()
        // the same machine+host key the relay uses, so the Cloud tab reads one cooldown per box
        val hostKey = CloudCooldownTracker.boxKeyFor(machine, box?.dshUrl ?: DshPreferences(context).remoteUrl.value)
        CloudCooldownTracker.recordUntilIso(status.cooldownUntil, hostKey)
        val uptime = if (state == "running") isoMillis(status.runStartedAt)
            ?.let { ((System.currentTimeMillis() - it).coerceAtLeast(0L)) / 60_000L } else null
        val cap = status.maxRunMinutes?.takeIf { it > 0 }
        val remaining = if (cap != null && uptime != null) (cap - uptime).coerceAtLeast(0L) else null
        val cooldownMs = status.cooldownUntil?.let { isoMillis(it) }?.takeIf { it > System.currentTimeMillis() }
        return json(JSONObject().apply {
            put("machine", machine)
            put("state", state)
            put("run_started_at", status.runStartedAt ?: JSONObject.NULL)
            put("uptime_minutes", uptime ?: JSONObject.NULL)
            put("max_run_minutes", cap ?: JSONObject.NULL)
            put("remaining_minutes", remaining ?: JSONObject.NULL)
            put("cooldown_until", status.cooldownUntil ?: JSONObject.NULL)
            put("cooldown_active", cooldownMs != null)
        })
    }

    /** `cloud_sleep`: suspends the machine, waiting (bounded) for a transitional state to settle. */
    private suspend fun cloudSleep(context: Context, args: JSONObject): JSONObject {
        val box = resolveBox(context, args).getOrElse { return error(it.message ?: "Unknown box.") }
        val (machine, apiKey) = cloudTarget(context, box)
            ?: return error("Cloud InstaBox machine or API key is not configured.")
        val wait = args.optBoolean("wait", true)
        var status = try {
            withContext(Dispatchers.IO) { CloudDesktopServer.suspendMachine(machine, apiKey) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return error("Could not suspend the Cloud machine: ${e.message ?: "InstaBox unreachable"}")
        }
        if (wait) {
            // a suspend answers while still suspending/stopping/pending: poll (1.5s, at most 30s) until it settles
            val transitional = setOf("suspending", "stopping", "pending")
            val deadline = System.currentTimeMillis() + 30_000L
            while (status.state.lowercase() in transitional && System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                delay(1_500L)
                status = withContext(Dispatchers.IO) {
                    runCatching { CloudDesktopServer.fetchMachineStatus(machine, apiKey) }.getOrNull()
                } ?: status
            }
        }
        val state = status.state.lowercase()
        return json(JSONObject().apply {
            put("machine", machine)
            put("state", state)
            put("suspended", state == "suspended")
        })
    }

    /**
     * Pulls one file from the Cloud box into the phone's public Downloads folder. remote_path must be an
     * absolute /data/ path without ".." segments, and must stat as a regular file on the box (not a folder,
     * and not a symlink resolving outside /data/). dest_name is rejected (not silently stripped) when it is
     * not a plain file name. An existing destination is only overwritten with overwrite=true. Returns the
     * local path, byte length, verified SHA-256 hex digest and a markdown link, or a structured error.
     */
    private suspend fun pullCloudFile(context: Context, args: JSONObject): JSONObject {
        val remote = args.optString("remote_path").trim()
        val invalid = when {
            remote.isBlank() -> "remote_path is required."
            !remote.startsWith("/data/") -> "remote_path must be an absolute path under /data/ (got \"$remote\")."
            remote.split('/').any { it == ".." } -> "remote_path must not contain \"..\" segments."
            remote.any { it == '\u0000' || it.isISOControl() } -> "remote_path must not contain control characters."
            else -> null
        }
        if (invalid != null) return json(JSONObject().put("error", invalid))
        val rawName = args.optString("dest_name").trim().ifBlank { remote.substringAfterLast('/') }
        val nameInvalid = when {
            rawName.isBlank() -> "dest_name must not be blank."
            rawName.contains('/') || rawName.contains('\\') -> "dest_name must be a plain file name (it must not contain '/' or '\\')."
            rawName.contains("..") || rawName == "." -> "dest_name must not contain \"..\"."
            rawName.any { it == '\u0000' || it.isISOControl() } -> "dest_name must not contain control characters."
            else -> null
        }
        if (nameInvalid != null) return json(JSONObject().put("error", nameInvalid))
        val safeName = rawName
        // stat first: a folder, an unreadable file or a symlink escaping /data/ is never downloaded
        val statRes = withContext(Dispatchers.IO) { FileExplorerApi.cloud.stat(remote) }
        val stat = statRes.getOrElse { return json(JSONObject().put("error", "Could not inspect the remote file: ${it.message ?: "stat failed"}.")) }
        if (stat.isDir) return json(JSONObject().put("error", "remote_path is a folder; cloud_pull_file only downloads files."))
        val target = stat.symlinkTarget.trim()
        if (target.isNotBlank()) {
            val resolved = if (target.startsWith("/")) target else remote.substringBeforeLast('/', "") + "/" + target
            val cleaned = java.io.File(resolved).normalize().path
            if (cleaned != "/data" && !cleaned.startsWith("/data/")) {
                return json(JSONObject().put("error", "remote_path is a symlink resolving outside /data/."))
            }
        }
        val downloads = pullDownloadsDir()
        val destFile = File(downloads, safeName)
        val overwrite = args.optBoolean("overwrite", false)
        if (destFile.exists() && !overwrite) {
            return json(JSONObject().put("error", "Destination file already exists; pass overwrite=true or choose another dest_name"))
        }
        // the single-use verified route on the box: streams with X-Content-Sha256 so the phone can prove the bytes
        val box = resolveBox(context, args).getOrElse {
            return json(JSONObject().put("error", it.message ?: "Unknown box."))
        }
        // the same box the other cloud tools act on; with no box at all, the old single-box slots
        val (remoteUrlRaw, remoteTokenRaw) = box?.let { it.dshUrl to it.dshToken }
            ?: (DshPreferences.legacyRemoteUrl(context) to DshPreferences.legacyRemoteToken(context))
        val base = dshRemoteBaseUrl(remoteUrlRaw)
        val token = remoteTokenRaw.trim()
        if (base == null || token.isBlank()) {
            return json(JSONObject().put("error", "Remote cloud host is not configured. Set the Remote URL and Bridge token in DSH settings first."))
        }
        val url = dshRemoteUrl(base, "/api/cloud-pull", listOf("path" to remote)).toString()
        val request = dshApplyAuth(Request.Builder().url(url), base, token).get().build()
        var staged: File? = null
        var committed = false
        try {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    cloudPullClient.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            val text = resp.body?.string().orEmpty()
                            return@withContext Result.failure<Pair<String, Long>>(
                                Exception(text.takeIf { it.isNotBlank() }?.take(200) ?: "HTTP ${resp.code}")
                            )
                        }
                        val expected = resp.header("X-Content-Sha256")?.trim()?.lowercase().orEmpty()
                        if (expected.isEmpty()) {
                            return@withContext Result.failure(Exception("Cloud box did not send X-Content-Sha256; update dsh-bridge."))
                        }
                        val body = resp.body ?: return@withContext Result.failure(Exception("Empty response from the Cloud box."))
                        val tmp = File.createTempFile(".kirino-pull-", ".tmp", downloads)
                        staged = tmp
                        body.byteStream().use { input -> tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) } }
                        val bytes = tmp.length()
                        val actual = pullSha256(tmp)
                            ?: return@withContext Result.failure(Exception("Could not compute the SHA-256 digest of the downloaded file."))
                        if (!actual.equals(expected, ignoreCase = true)) {
                            return@withContext Result.failure(Exception("Downloaded file failed SHA-256 verification (expected $expected, got $actual)."))
                        }
                        try {
                            if (overwrite) Files.move(tmp.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            else Files.move(tmp.toPath(), destFile.toPath())
                            committed = true
                            Result.success(actual to bytes)
                        } catch (e: FileAlreadyExistsException) {
                            Result.failure(Exception("Destination file already exists; pass overwrite=true or choose another dest_name"))
                        } catch (e: Exception) {
                            Result.failure(Exception("Could not save the downloaded file: ${e.message ?: e.javaClass.simpleName}"))
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(Exception(e.message ?: "Could not download the file from the Cloud box."))
                }
            }
            val (sha, bytes) = outcome.getOrElse { return json(JSONObject().put("error", it.message ?: "Could not download the file from the Cloud box.")) }
            return json(JSONObject().apply {
                put("ok", true)
                put("path", destFile.absolutePath)
                put("bytes", bytes)
                put("sha256", sha)
                put("markdown_link", "[$safeName](${destFile.absolutePath})")
            })
        } finally {
            if (!committed) staged?.let { runCatching { it.delete() } }
        }
    }

    /** Streams a large pulled file: generous read timeout, no body buffering in memory. */
    private val cloudPullClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private fun pullSha256(file: File): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** The public Downloads folder on this phone (falling back to the app's own folder when unavailable). */
    private fun pullDownloadsDir(): File {
        val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        if (dir.isDirectory || dir.mkdirs()) return dir
        return File(android.os.Environment.getExternalStorageDirectory(), android.os.Environment.DIRECTORY_DOWNLOADS).also { it.mkdirs() }
    }

    /**
     * Before starting a Cloud chat: checks the InstaBox machine of [box] (null: the old single-box slots).
     * A box that is no longer active is refused here, before anything is woken, because the chat itself is
     * created on the active backend; a switch during the wake wait aborts the same way. A machine still in
     * cooldown answers a structured cooldown error (never waits or fails slowly); a suspended machine is
     * resumed (a resume failure is a structured error, never swallowed) and its status is then polled until
     * it reports running (failing cleanly on cooldown or timeout) so the chat starts on a live box. An
     * unconfigured box or an unreachable InstaBox falls through to the normal flow.
     */
    private suspend fun cloudBoxGate(context: Context, box: Box?): JSONObject? {
        val activeId = BoxRegistry.of(context).activeId.value
        if (box != null && box.id != activeId) {
            return error("Box \"${box.name}\" is not active. Make it active in Settings → DeepSeek Harness → Server before starting a chat on it.")
        }
        val (machine, apiKey) = cloudTarget(context, box) ?: return null
        fun switchedError() = error("The active box changed while the Cloud box was waking. Retry the chat on the box that is active now.")
        fun activeChanged(): Boolean {
            val requested = box ?: return false
            return BoxRegistry.of(context).activeId.value != requested.id
        }
        fun cooldownError(until: String) = json(JSONObject().apply {
            put("error", "Cloud box is cooling down until $until")
            put("error_kind", "cooldown")
            put("cooldown_until", until)
        })
        fun isFuture(until: String): Boolean {
            val untilMs = runCatching { java.time.Instant.parse(until).toEpochMilli() }.getOrNull()
            return untilMs != null && untilMs > System.currentTimeMillis()
        }
        val status = withContext(Dispatchers.IO) {
            runCatching { ai.antigem.ui.cloud.CloudDesktopServer.fetchMachineStatus(machine, apiKey) }.getOrNull()
        } ?: return null
        if (activeChanged()) return switchedError()
        val cooldown = status.cooldownUntil?.trim().orEmpty()
        if (cooldown.isNotBlank() && isFuture(cooldown)) return cooldownError(cooldown)
        if (status.state.equals("running", ignoreCase = true)) return null
        if (status.state.equals("suspended", ignoreCase = true)) {
            val wake = withContext(Dispatchers.IO) {
                runCatching { ai.antigem.ui.cloud.CloudDesktopServer.resumeMachine(machine, apiKey) }
            }
            wake.exceptionOrNull()?.let { e ->
                return json(JSONObject().apply {
                    put("error", "Could not wake the Cloud box: ${e.message ?: e.javaClass.simpleName}")
                    put("error_kind", "offline")
                })
            }
        }
        // wait for the machine to actually come up (at most ~30s; 1500ms between checks)
        val deadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < deadline) {
            if (activeChanged()) return switchedError()
            val now = withContext(Dispatchers.IO) {
                runCatching { ai.antigem.ui.cloud.CloudDesktopServer.fetchMachineStatus(machine, apiKey) }.getOrNull()
            }
            if (now == null) {
                delay(1_500)
                continue
            }
            val cd = now.cooldownUntil?.trim().orEmpty()
            if (cd.isNotBlank() && isFuture(cd)) return cooldownError(cd)
            if (now.state.equals("running", ignoreCase = true)) return null
            delay(1_500)
        }
        return json(JSONObject().apply {
            put("error", "Cloud box did not become ready in time (state: ${status.state.ifBlank { "unknown" }}).")
            put("error_kind", "offline")
        })
    }

    /** The agent an argument names (null: no agent goes by that name). */
    private fun agentOf(raw: String): AgentKind? = when (raw) {
        "claude" -> AgentKind.CLAUDE
        "agy", "antigravity" -> AgentKind.AGY
        "opencode" -> AgentKind.OPENCODE
        "codex" -> AgentKind.CODEX
        "dsh", "deepseek", "deepseek harness" -> AgentKind.DSH
        "local" -> AgentKind.LOCAL
        else -> null
    }

    private fun roleName(m: ChatMessage) = when (m.role) {
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
        else -> m.role.name.lowercase()
    }

    private fun ago(ms: Long): String {
        if (ms <= 0) return "unknown"
        val s = (System.currentTimeMillis() - ms) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> "${s / 3600} h ago"
            else -> "${s / 86400} days ago"
        }
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}

internal inline fun dispatchTranscript(
    live: List<ChatMessage>?,
    belongs: (ChatMessage) -> Boolean,
    fallback: () -> List<ChatMessage>?
): List<ChatMessage>? = live?.takeIf { it.any(belongs) } ?: fallback()

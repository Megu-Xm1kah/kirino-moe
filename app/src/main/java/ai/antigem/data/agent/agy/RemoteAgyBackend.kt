package ai.antigem.data.agent.agy

import android.app.Application
import android.content.Context
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.CloudBoxScope
import ai.antigem.data.agent.CloudBoxScopeTracker
import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.CloudSnapshotCache
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteBaseUrl
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.agent.dsh.dshRouteParts
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.remote.HostFileUri
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.data.preferences.ContextFeed
import ai.antigem.data.preferences.ContextScope
import ai.antigem.data.preferences.contextRevision
import ai.antigem.data.preferences.contextTarget
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.chat.PendingToolApproval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** AGY on the Cloud host is turned off there, or the bridge has no AGY support yet. */
class RemoteAgyUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

internal fun Conversation.afterBoxSnapshot(chat: String, authoritative: Boolean, current: Boolean): Conversation =
    if (current && authoritative && id == chat && agent == AgentKind.AGY && readOnly) copy(readOnly = false) else this

/** `GET /api/agy/status`: the AGY CLI on the Cloud host and its process. */
@Serializable
data class AgyRemoteStatus(
    val success: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    /** The user pressed Stop: nothing starts it again until Start. */
    val stopped: Boolean = false,
    val version: String = "",
    val logs: List<String> = emptyList(),
    val error: String? = null,
    val verified: Boolean = false,
    /** Null when an older bridge does not advertise the auto-approve setting. */
    val skipPermissions: Boolean? = null
)

internal val AgyRemoteStatus.acpReady: Boolean
    get() = success && installed && verified && !stopped

// A listing alone cannot prove where a pre-migration ID originated.
internal fun agyOwnerMatches(known: Boolean, owner: String?, host: String): Boolean =
    host.isNotBlank() && (if (known) owner == host else owner == null || owner == host)

internal fun List<AgyRemotePermission>.afterReply(request: AgyRemotePermission, reply: Result<Unit>) =
    if (reply.isSuccess) filterNot { it == request } else this

/** One AGY session on the Cloud host (`GET /api/agy/sessions`, the bridge's cloudmcp.Session). */
@Serializable
data class AgyRemoteSession(
    val id: String = "",
    val agent: String = "",
    val title: String = "",
    val directory: String = "",
    val model: String = "",
    val updated_at: Long = 0,
    val parent: String = "",
    val effort: String = ""
)

/** One session's state (`GET /api/agy/sessions/{id}`): cloudmcp.Status plus its pending permissions. */
@Serializable
data class AgyRemoteSessionStatus(
    val id: String = "",
    val agent: String = "",
    val title: String = "",
    val directory: String = "",
    val model: String = "",
    val updated_at: Long = 0,
    /** "running", "waiting", "idle" or "error". */
    val state: String = "",
    val waiting_on: String = "",
    val options: List<String> = emptyList(),
    val context_used: Long = -1,
    val context_limit: Long = 0,
    val effort: String = ""
)

@Serializable
data class AgyRemotePermissionOption(val optionId: String = "", val name: String = "", val kind: String = "")

/** One pending `session/request_permission`, answered by [key]. */
@Serializable
data class AgyRemotePermission(
    val key: String = "",
    val session_id: String = "",
    val tool: String = "",
    val title: String = "",
    val options: List<AgyRemotePermissionOption> = emptyList()
) {
    private fun singleOption(kind: String): AgyRemotePermissionOption? =
        options.singleOrNull { it.kind == kind }?.takeIf { option ->
            option.optionId.isNotBlank() && option.optionId != "cancelled" &&
                options.count { it.optionId == option.optionId } == 1
        }

    fun allowOption() = singleOption("allow_once")
    fun rejectOption() = singleOption("reject_once")
}

/** One transcript entry (`GET /api/agy/sessions/{id}/messages`): text only. */
@Serializable
data class AgyRemoteMessage(val role: String = "", val text: String = "", val time: Long = 0)

@Serializable
data class AgyRemoteModel(val modelId: String = "", val name: String = "")

@Serializable
data class AgyRemoteModelResult(val id: String = "", val model: String = "", val effort: String = "")

/** One limit of a usage group (`fiveHour` or `weekly`) from `GET /api/agy/usage`. */
@Serializable
data class AgyRemoteUsageWindow(val remainingPercent: Double? = null, val resetsAt: String? = null)

/** One quota group from `GET /api/agy/usage` ("Gemini Models": its 5h and weekly limits). */
@Serializable
data class AgyRemoteUsageGroup(
    val title: String = "",
    val fiveHour: AgyRemoteUsageWindow? = null,
    val weekly: AgyRemoteUsageWindow? = null
)

/** `GET /api/agy/usage`: the account signed in on the Cloud host and its quota groups. */
data class AgyRemoteUsage(val account: String = "", val groups: List<AgyRemoteUsageGroup> = emptyList())

@Serializable
private data class StatusAnswer(val success: Boolean = false, val error: String? = null, val status: AgyRemoteSessionStatus? = null, val permissions: List<AgyRemotePermission> = emptyList())

@Serializable
private data class SessionAnswer(val success: Boolean = false, val error: String? = null, val session: AgyRemoteSession? = null)

@Serializable
private data class SessionsAnswer(val success: Boolean = false, val error: String? = null, val sessions: List<AgyRemoteSession> = emptyList())

@Serializable
private data class ModelsAnswer(val success: Boolean? = null, val error: String? = null, val models: List<AgyRemoteModel> = emptyList(), val current: String = "")

@Serializable
private data class MessagesAnswer(val success: Boolean = false, val error: String? = null, val messages: List<AgyRemoteMessage> = emptyList())

@Serializable
private data class ModelAnswer(val success: Boolean = false, val error: String? = null, val result: AgyRemoteModelResult? = null)

@Serializable
private data class UsageAnswer(
    val success: Boolean? = null,
    val error: String? = null,
    val account: String = "",
    val groups: List<AgyRemoteUsageGroup>? = null
)

@Serializable
private data class SimpleAnswer(val success: Boolean = false, val error: String? = null)

@Serializable
private data class PermissionsAnswer(
    val success: Boolean = false,
    val error: String? = null,
    val skipPermissions: Boolean = false
)

/**
 * Talks to the remote dsh-bridge's `/api/agy/` surface (the AGY manager over ACP): status, start/stop, models,
 * sessions, prompt, cancel, messages, model, permission and close. The host is the active box's bridge
 * ([DshPreferences.remoteUrl] / [DshPreferences.remoteToken]), so a box switch moves it like the other remote
 * harnesses. It never touches the phone hub's login or URL.
 */
class RemoteAgyClient private constructor(
    private val prefs: DshPreferences?,
    private val pinnedHost: String?,
    private val pinnedToken: String?,
    private val pinnedBridge: okhttp3.OkHttpClient?
) {
    constructor(prefs: DshPreferences? = null) : this(prefs, null, null, null)

    private fun host() = prefs?.remoteUrl?.value ?: ai.antigem.data.preferences.AuthPreferences.currentBridgeHttpUrl
    internal val boxKey = if (prefs != null && pinnedHost != null) CloudCooldownTracker.canonicalKeyFor(pinnedHost) else ""
    @Volatile private var verifiedSession = false

    // Keep the endpoint and its authentication together, including for cleanup after a switch.
    internal fun pinned(expected: String): RemoteAgyClient {
        check(host() == expected) { "AGY host changed" }
        val result = if (prefs != null) RemoteAgyClient(prefs, expected, remoteToken(), null)
        else {
            val framed = ai.antigem.data.preferences.AuthPreferences.currentFramedHeader
            val edge = ai.antigem.data.preferences.AuthPreferences.edgeHeader()
            val fixed = bridge.newBuilder().apply {
                // Replace the bridge's dynamic authentication interceptor.
                interceptors().removeAt(0)
                interceptors().add(0, okhttp3.Interceptor { chain ->
                    val request = chain.request().newBuilder().header(framed, "true")
                    edge?.let { (name, value) -> request.header(name, value) }
                    chain.proceed(request.build())
                })
            }.build()
            RemoteAgyClient(null, expected, null, fixed)
        }
        check(host() == expected) { "AGY host changed" }
        return result
    }
    private val bridge by lazy {
        // Reuse the framed bridge authentication and edge headers, including over SSH.
        ai.antigem.data.remote.AgyBridgeService.instance.client.newBuilder()
            .readTimeout(150, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(false).build()
    }
    private val jsonType = "application/json".toMediaType()

    /** A cold agy start plus one ACP call can take a couple of minutes (the bridge bounds it at 2). */
    private val client = CloudHttpPool.client(
        connectTimeoutSec = 15, readTimeoutSec = 300, writeTimeoutSec = 60
    )

    /** Quick reads (/status) fail in seconds on a suspended box instead of waiting out the chat timeout. */
    private val quickClient = client.newBuilder()
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private fun remoteBase(): HttpUrl = dshRemoteBaseUrl(pinnedHost ?: host())
        ?: throw RemoteAgyUnavailableException("Remote AGY is not configured: set the Cloud host in Settings → DeepSeek Harness.", disabled = true)

    private fun remoteToken(): String = pinnedToken ?: requireNotNull(prefs).remoteToken.value.trim().takeIf { it.isNotBlank() }
        ?: throw RemoteAgyUnavailableException("Remote AGY has no bridge token: set it in Settings → DeepSeek Harness.", disabled = true)

    private fun url(path: String): String {
        if (prefs == null) return (pinnedHost ?: host()).trimEnd('/') + "/api/agy" + path
        val (routePath, routeQuery) = dshRouteParts(path)
        return dshRemoteUrl(remoteBase(), "/api/agy$routePath", routeQuery).toString()
    }

    // A cancelled long poll must release its socket even if AGY emits no further events.
    private suspend fun eventBody(call: okhttp3.Call): String =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            val body = it.body?.string().orEmpty()
                            if (!it.isSuccessful) error("AGY events HTTP ${it.code}")
                            body
                        }
                    })
                }
            })
        }

    private suspend fun execute(request: Request, quick: Boolean = false, allowed: () -> Boolean = { true }): String = withContext(Dispatchers.IO) {
        val prompt = request.url.encodedPath.endsWith("/prompt")
        val cleanup = request.url.encodedPath.endsWith("/close")
        if (prefs != null && !cleanup && request.url.encodedPath.substringAfterLast("/api/agy/").startsWith("sessions")) {
            check(pinnedHost != null) { "AGY Box session requires a pinned host" }
            if (!verifiedSession || prompt) {
                check(status().getOrThrow().acpReady) { "Start AGY on a verified ACP bridge before using Box chats." }
                verifiedSession = true
            }
            check(boxKey == CloudCooldownTracker.canonicalKeyFor(host())) { "AGY Box changed" }
        }
        fun transport(base: okhttp3.OkHttpClient) = if (prompt)
            base.newBuilder().retryOnConnectionFailure(false).followRedirects(false).build() else base
        coroutineContext.ensureActive()
        check((pinnedHost == null || pinnedHost == host() || request.url.encodedPath.endsWith("/close")) && allowed()) {
            "AGY target changed or send cancelled"
        }
        if (prefs == null) {
            val call = transport(pinnedBridge ?: bridge).newCall(request)
            if (request.url.encodedPath.endsWith("/events")) return@withContext eventBody(call)
            return@withContext call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("AGY HTTP ${response.code}: " +
                    runCatching { DshJson.parseToJsonElement(body).obj()?.str("error") }.getOrNull().orEmpty())
                body
            }
        }
        ai.antigem.data.agent.dsh.DshMcpRelayClient.noteCloudActivity()
        val authed = dshApplyAuth(request.newBuilder(), remoteBase(), remoteToken()).build()
        transport(if (quick) quickClient else client).newCall(authed).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (resp.code == 401) {
                throw RemoteAgyUnavailableException("Remote AGY rejected the bridge token (401). Check it in Settings → DeepSeek Harness.", disabled = true)
            }
            if (resp.code == 404 && !isJson) {
                throw RemoteAgyUnavailableException("This server has no AGY support yet. Update and restart the server.", outdated = true)
            }
            if (resp.code == 503) {
                val msg = runCatching { DshJson.parseToJsonElement(text).obj().str("error") }.getOrNull().orEmpty()
                if (msg.contains("not available", true) || msg.contains("disabled", true) || msg.contains("turned off", true)) {
                    throw RemoteAgyUnavailableException("AGY is not available on the server: restart it with AGY turned on.", disabled = true)
                }
            }
            if (!resp.isSuccessful) {
                val msg = runCatching { DshJson.parseToJsonElement(text).obj() }.getOrNull()
                    ?.let { it.str("error") ?: it.o("error")?.str("message") ?: it.str("message") }
                    ?: text.trim().take(200)
                error(msg.ifBlank { "HTTP ${resp.code}" })
            }
            text
        }
    }

    private suspend fun answer(request: Request, allowed: () -> Boolean = { true }): JsonObject =
        DshJson.parseToJsonElement(execute(request, allowed = allowed)).obj() ?: error("bad answer from the server")

    private fun checked(o: JsonObject, what: String): JsonObject {
        if (o.str("success") != "true") error(o.str("error")?.take(400) ?: what)
        return o
    }

    private fun get(path: String) = Request.Builder().url(url(path)).get().build()

    private fun post(path: String, body: JsonObject = JsonObject(emptyMap())): Request {
        val json = DshJson.encodeToString(JsonObject.serializer(), body).toRequestBody(jsonType)
        // A retryable HTTP response must not replay a prompt whose acceptance is unknown.
        val payload = if (!path.endsWith("/prompt")) json else object : okhttp3.RequestBody() {
            override fun isOneShot() = true
            override fun contentType() = json.contentType()
            override fun contentLength() = json.contentLength()
            override fun writeTo(sink: okio.BufferedSink) = json.writeTo(sink)
        }
        return Request.Builder().url(url(path)).post(payload).build()
    }

    suspend fun status(): Result<AgyRemoteStatus> = runCatching {
        DshJson.decodeFromString<AgyRemoteStatus>(execute(get("/status"), quick = true)).also { if (!it.success) error(it.error ?: "AGY status failed") }
    }

    suspend fun start(): Result<Unit> = runCatching {
        checked(answer(post("/start")), "AGY did not start on the server")
        Unit
    }

    suspend fun stop(): Result<Unit> = runCatching {
        checked(answer(post("/stop")), "AGY did not stop on the server")
        Unit
    }

    /** `POST /api/agy/permissions`: process-wide AGY auto-approve. */
    suspend fun setSkipPermissions(enabled: Boolean): Result<Boolean> = runCatching {
        val a = DshJson.decodeFromString<PermissionsAnswer>(execute(post("/permissions", buildJsonObject {
            put("skipPermissions", enabled)
        })))
        if (!a.success) error(a.error ?: "AGY did not update auto-approve")
        a.skipPermissions
    }

    suspend fun models(): Result<Pair<List<AgyRemoteModel>, String>> = runCatching {
        val a = DshJson.decodeFromString<ModelsAnswer>(execute(get("/models")))
        if (a.success != true) error(a.error ?: "AGY did not list its models")
        a.models to a.current
    }

    /** `GET /api/agy/usage`: the account signed in on the host and its quota groups. */
    suspend fun usage(force: Boolean = false): Result<AgyRemoteUsage> = runCatching {
        val a = DshJson.decodeFromString<UsageAnswer>(execute(get(if (force) "/usage?force=true" else "/usage")))
        if (a.success != true) error(a.error ?: "AGY did not report its usage")
        AgyRemoteUsage(account = a.account, groups = a.groups.orEmpty())
    }

    suspend fun sessions(): Result<List<AgyRemoteSession>> = runCatching {
        val a = DshJson.decodeFromString<SessionsAnswer>(execute(get("/sessions")))
        if (!a.success) error(a.error ?: "AGY did not list its chats")
        a.sessions
    }

    suspend fun newSession(workspace: String, title: String, model: String, effort: String = "", parent: String = ""): Result<AgyRemoteSession> = runCatching {
        val body = buildJsonObject {
            if (parent.isNotBlank()) put("parent", parent)
            if (workspace.isNotBlank()) put("workspace", workspace)
            if (title.isNotBlank() && title != "New Chat") put("title", title)
            if (model.isNotBlank()) put("model", model)
            if (effort.isNotBlank()) put("effort", effort)
        }
        val a = DshJson.decodeFromString<SessionAnswer>(execute(post("/sessions", body)))
        if (!a.success) error(a.error ?: "AGY did not start a chat")
        a.session?.takeIf { it.id.isNotBlank() } ?: error("AGY did not return the chat's id")
    }

    suspend fun forkSession(id: String): Result<String> = runCatching {
        val reply = checked(answer(post("/sessions/${enc(id)}/fork")), "AGY could not fork the chat")
        reply.str("id")?.takeIf { it.isNotBlank() } ?: error("AGY returned no fork ID")
    }

    suspend fun session(id: String): Result<Pair<AgyRemoteSessionStatus?, List<AgyRemotePermission>>> = runCatching {
        val a = DshJson.decodeFromString<StatusAnswer>(execute(get("/sessions/${enc(id)}")))
        if (!a.success) error(a.error ?: "AGY did not read the chat")
        a.status to a.permissions
    }

    internal suspend fun events(id: String, after: Long, wait: Int): AcpPage {
        val result = execute(get("/sessions/${enc(id)}/events?after=$after&limit=200&wait=$wait"))
        return decodeAcpPage(result)
    }

    internal suspend fun cli(loginId: String? = null) =
        checked(answer(get(if (loginId == null) "/cli" else "/cli?id=$loginId")), "AGY CLI unavailable")

    internal suspend fun cliAction(action: String) =
        checked(answer(post("/cli/$action")), "AGY CLI action failed")

    internal suspend fun submitLoginCode(id: String, code: String) {
        checked(answer(post("/cli/login/code", buildJsonObject {
            put("id", id)
            put("code", code)
        })), "AGY could not receive the code")
    }

    internal suspend fun loginStatus() = checked(answer(get("/cli/login")), "AGY login status unavailable")

    private suspend fun turn(request: Request, allowed: () -> Boolean = { true }): AgyTurn {
        val body = checked(answer(request, allowed), "AGY turn unavailable")
        return DshJson.decodeFromString<AgyTurn>(body["turn"]?.toString() ?: error("Missing AGY turn receipt"))
    }

    internal suspend fun ticket(id: String): AgyTurn =
        turn(get("/sessions/${enc(id)}/turns")).ticketFor(id)

    internal suspend fun trackedPrompt(ticket: AgyTurn, text: String, files: List<ChatAttachment>,
                                       allowed: () -> Boolean): AgyTurn {
        val blocks = withContext(Dispatchers.IO) { acpAttachments(files) }
        return ticket.acceptedBy(turn(post("/sessions/${enc(ticket.id)}/turns/prompt", buildJsonObject {
            put("text", text)
            put("attachments", blocks)
            put("scope", ticket.scope)
            put("ticket", ticket.ticket)
        }), allowed))
    }

    internal suspend fun completion(receipt: AgyTurn): AgyTurn? = receipt.completion(turn(get(
        "/sessions/${enc(receipt.id)}/turns?scope=${receipt.scope}&ticket=${receipt.ticket}&prompt=${receipt.prompt}"
    )))

    suspend fun prompt(id: String, text: String, attachments: List<ChatAttachment> = emptyList(), allowed: () -> Boolean = { true }): Result<Unit> = runCatching {
        val blocks = withContext(Dispatchers.IO) { acpAttachments(attachments) }
        checked(answer(post("/sessions/${enc(id)}/prompt", buildJsonObject {
            put("text", text)
            put("attachments", blocks)
        }), allowed), "AGY did not take the message")
        Unit
    }

    suspend fun cancel(id: String): Result<Unit> = runCatching {
        checked(answer(post("/sessions/${enc(id)}/cancel")), "AGY did not stop")
        Unit
    }

    suspend fun messages(id: String, limit: Int = 0, maxChars: Int = 0): Result<List<AgyRemoteMessage>> = runCatching {
        val a = DshJson.decodeFromString<MessagesAnswer>(
            execute(get("/sessions/${enc(id)}/messages?limit=$limit&maxChars=$maxChars"))
        )
        if (!a.success) error(a.error ?: "AGY did not send the chat's messages")
        a.messages
    }

    suspend fun setModel(id: String, model: String, effort: String = ""): Result<AgyRemoteModelResult> = runCatching {
        val a = DshJson.decodeFromString<ModelAnswer>(execute(post("/sessions/${enc(id)}/model", buildJsonObject {
            if (model.isNotBlank()) put("model", model)
            if (effort.isNotBlank()) put("effort", effort)
        })))
        if (!a.success) error(a.error ?: "AGY did not switch the model")
        a.result?.takeIf { it.id == id } ?: error("Missing or mismatched AGY model result")
    }

    suspend fun setMode(id: String, modeId: String): Result<String> = runCatching {
        val raw = execute(post("/sessions/${enc(id)}/mode", buildJsonObject {
            put("modeId", modeId)
        }))
        val obj = DshJson.parseToJsonElement(raw).jsonObject
        val ok = (obj["success"] as? JsonPrimitive)?.booleanOrNull == true
        if (!ok) error((obj["error"] as? JsonPrimitive)?.contentOrNull ?: "AGY did not switch the mode")
        (obj["mode"] as? JsonPrimitive)?.contentOrNull ?: modeId
    }

    suspend fun permission(id: String, key: String, optionId: String, allowed: () -> Boolean = { true }): Result<Unit> = runCatching {
        checked(answer(post("/sessions/${enc(id)}/permission", buildJsonObject {
            put("key", key)
            put("optionId", optionId)
        }), allowed), "AGY did not take the permission answer")
        Unit
    }

    suspend fun close(id: String): Result<Unit> = runCatching {
        checked(answer(post("/sessions/${enc(id)}/close")), "AGY did not close the chat")
        Unit
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}

/** Whether AGY on the Cloud host can be used, as the Cloud tab shows it. */
enum class RemoteAgyState { CHECKING, READY, NOT_INSTALLED, OFFLINE, ERROR }

/**
 * AGY as a Cloud harness: the same ACP agent as the phone's Antigravity, driven through the active box's
 * dsh-bridge `/api/agy` instead of the phone hub. It is fully independent of [AgyChatBackend] (no hub URL, no
 * login, no shared model choice); only the chat-on-screen store is shared, like the remote OpenCode/Codex
 * backends. Chats it creates are pinned by id (kept in its own prefs), so opening one later routes back here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteAgyBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: DshPreferences
) : AgentChatBackend {

    override val kind = AgentKind.AGY

    val client = RemoteAgyClient(prefs)

    // ---- its own small store: pinned chat ids, hidden chats, local titles, model
    private val local = application.applicationContext.getSharedPreferences("remote_agy", Context.MODE_PRIVATE)
    private val localLock = Any()

    private fun loadIds(key: String): Set<String> =
        local.getString(key, "").orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun saveIds(key: String, ids: Set<String>) {
        local.edit().putString(key, ids.joinToString("\n")).apply()
    }

    private val _boxChatIds = MutableStateFlow(loadIds(KEY_CHAT_IDS))
    /** Every AGY chat that lives on the Cloud host (pinned when created or listed). */
    val boxChatIds: StateFlow<Set<String>> = _boxChatIds.asStateFlow()

    fun isBoxChat(id: String): Boolean = id.isNotBlank() && id in _boxChatIds.value

    // Registry rows can disappear on a switch. Keep their routing identity across pulls.
    fun pinBoxChat(id: String, boxKey: String) {
        pinOwned(id, boxKey)
    }

    private fun pinOwned(id: String, key: String): Boolean = synchronized(localLock) {
        val known = isBoxChat(id)
        if (id.isBlank() || !agyOwnerMatches(known, local.getString("owner_$id", null), key)) return false
        if (!known) {
            val next = _boxChatIds.value + id
            local.edit().putString("owner_$id", key).putString(KEY_CHAT_IDS, next.joinToString("\n")).apply()
            _boxChatIds.value = next
        }
        true
    }

    internal fun ownsBox(id: String, key: String): Boolean = synchronized(localLock) {
        isBoxChat(id) && agyOwnerMatches(true, local.getString("owner_$id", null), key)
    }

    internal fun boxConnection(id: String, host: String = prefs.remoteUrl.value): RemoteAgyClient =
        client.pinned(host).also {
            check(ownsBox(id, it.boxKey)) { "AGY chat belongs to another Box or has no verified Box owner." }
        }

    private fun connectionFor(id: String) = runCatching { boxConnection(id) }
        .onFailure { _conversationError.value = it.message }.getOrNull()

    private fun unpin(id: String) {
        synchronized(localLock) {
            val current = _boxChatIds.value
            if (id !in current) return
            val next = current - id
            saveIds(KEY_CHAT_IDS, next)
            _boxChatIds.value = next
        }
    }

    private val _hiddenIds = MutableStateFlow(loadIds(KEY_HIDDEN_IDS))

    private fun hide(id: String) {
        synchronized(localLock) {
            val next = _hiddenIds.value + id
            saveIds(KEY_HIDDEN_IDS, next)
            _hiddenIds.value = next
        }
    }

    // ---- AgentChatBackend state
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()

    private val _contextUsage = MutableStateFlow<AgyChatBackend.ContextUsage?>(null)
    internal val contextUsage = _contextUsage.asStateFlow()
    internal val contextFeed = ContextFeed<exa.language_server_pb.ContextWindowUsage>()
    private val contextOwner = MutableStateFlow<Pair<String, String>?>(null)
    internal val contextAccount = contextOwner.asStateFlow()

    internal fun contextScope(
        id: String, model: String = selectedModelId.value, owner: Pair<String, String>? = contextOwner.value,
        rows: List<ChatMessage> = messages.value,
    ): ContextScope {
        val host = hostKey()
        return ContextScope(AgentKind.AGY, owner?.takeIf { it.first == host }?.second.orEmpty(),
            contextTarget(host), id, model, contextRevision(id, rows))
    }
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()

    private val _conversationError = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()

    // ---- the AGY process on the host
    private val _state = MutableStateFlow(RemoteAgyState.CHECKING)
    @Volatile private var readyBox: String? = null
    val state: StateFlow<RemoteAgyState> = _state.asStateFlow()
    private val _status = MutableStateFlow<AgyRemoteStatus?>(null)
    val status: StateFlow<AgyRemoteStatus?> = _status.asStateFlow()

    // ---- models
    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    private val _selectedModelId = MutableStateFlow(local.getString(KEY_MODEL, "").orEmpty())
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()
    private val _modelsError = MutableStateFlow<String?>(null)
    val modelsError: StateFlow<String?> = _modelsError.asStateFlow()
    private val _modelsLoaded = MutableStateFlow(false)
    /** `/api/agy/models` answered at least once: an empty list is then "no models", not "still loading". */
    val modelsLoaded: StateFlow<Boolean> = _modelsLoaded.asStateFlow()

    // ---- usage (the account signed in on the host and its quota groups, from /api/agy/usage)
    private val _usage = MutableStateFlow<AgyRemoteUsage?>(null)
    val usage: StateFlow<AgyRemoteUsage?> = _usage.asStateFlow()
    private val _usageLoaded = MutableStateFlow(false)
    /** `/api/agy/usage` answered at least once: empty groups are then "no usage", not "still loading". */
    val usageLoaded: StateFlow<Boolean> = _usageLoaded.asStateFlow()
    private val _usageError = MutableStateFlow<String?>(null)
    val usageError: StateFlow<String?> = _usageError.asStateFlow()
    private val _isRefreshingUsage = MutableStateFlow(false)
    val isRefreshingUsage: StateFlow<Boolean> = _isRefreshingUsage.asStateFlow()
    @Volatile private var usageFetchedAtMs = 0L
    @Volatile private var usageHostKey: String = hostKey()
    private val usageRefreshLock = Any()
    private var usageRefreshHost: String? = null
    private var usageRefreshGen = 0L

    // ---- approvals (the bridge's pending permissions, shown in the app's approval panel)
    private val _permissions = MutableStateFlow<List<AgyRemotePermission>>(emptyList())
    val permissions: StateFlow<List<AgyRemotePermission>> = _permissions.asStateFlow()
    private val _pendingApprovals = MutableStateFlow<List<PendingToolApproval>>(emptyList())
    val pendingApprovals: StateFlow<List<PendingToolApproval>> = _pendingApprovals.asStateFlow()

    /**
     * The chat on screen as one state: a pending approval or question wins, then the running stream ([isStreaming]).
     * The question is an ask_choice step waiting in the messages, as in the hub backend.
     */
    override val activity: StateFlow<ChatActivity> = combine(
        _isStreaming,
        _pendingApprovals,
        _messages
    ) { streaming, approvals, msgs ->
        val question = msgs.any { m ->
            m.toolCalls.any {
                it.toolType == ToolType.ASK_CHOICE &&
                    (it.status == "AWAITING_CHOICE" || it.status == "PENDING_APPROVAL")
            }
        }
        ChatActivity.of(streaming, approval = approvals.isNotEmpty(), question = question)
    }.stateIn(backendScope, SharingStarted.Eagerly, ChatActivity.IDLE)

    // ---- worker state
    private val worker = Dispatchers.Default.limitedParallelism(1)
    @Volatile private var attachedId: String? = null
    private var pollJob: Job? = null
    private var loopJob: Job? = null
    private var autoConnectJob: Job? = null
    private var hostJob: Job? = null
    /** The box and attachment generation the open chat belongs to: a late answer from another box is dropped. */
    private val boxScope = CloudBoxScopeTracker { CloudCooldownTracker.canonicalKeyFor(prefs.remoteUrl.value) }
    @Volatile private var attachedScope: CloudBoxScope? = null
    private val localConversations = LinkedHashMap<String, Conversation>()
    private var lastServerList: List<Conversation> = emptyList()
    /** Optimistic messages the bridge's transcript does not have yet. */
    private val pendingIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Volatile private var catalogGeneration = 0L
    internal fun modelOwner() = hostKey() to catalogGeneration

    private fun clearCatalog() {
        catalogGeneration++
        _availableModels.value = emptyList()
        _modelsLoaded.value = false
        _selectedModelId.value = ""
        _contextUsage.value = null
        contextFeed.detach()
    }

    private fun resetHostUsage(host: String = hostKey()) {
        clearCatalog()
        usageHostKey = host
        contextFeed.detach()
        _contextUsage.value = null
        contextOwner.value = null
        _usage.value = null
        _usageLoaded.value = false
        usageFetchedAtMs = 0L
        synchronized(usageRefreshLock) {
            usageRefreshHost = null
            usageRefreshGen++
            _isRefreshingUsage.value = false
        }
    }

    private fun syncHostUsage(host: String = hostKey()): Boolean {
        if (host == usageHostKey) return false
        readyBox = null
        _state.value = RemoteAgyState.CHECKING
        _status.value = null
        resetHostUsage(host)
        return true
    }

    private fun hasVerifiedOwner(host: String = hostKey()): Boolean {
        val owner = contextOwner.value ?: return false
        return owner.first == host && owner.second.isNotBlank()
    }

    private fun ensureContextOwner() {
        val host = hostKey()
        syncHostUsage(host)
        if (host.isBlank() || hasVerifiedOwner(host)) return
        backendScope.launch { refreshUsage(force = false) }
    }

    // ------------------------------------------------------------------ lifecycle

    /** AGY is enabled on the Cloud tab: check the host and keep its chat list fresh. */
    override fun start() {
        if (hostJob?.isActive != true) {
            hostJob = backendScope.launch {
                prefs.remoteUrl.collect { syncHostUsage(CloudCooldownTracker.canonicalKeyFor(it)) }
            }
        }
        // Auto-connect Cloud off: never dial the box in the background (it is also what keeps a
        // suspended box asleep); turning it back on restarts the loop, turning it off stops it.
        if (autoConnectJob?.isActive != true) {
            autoConnectJob = backendScope.launch {
                prefs.autoConnectCloud.collect { on ->
                    if (on) startLoop() else { loopJob?.cancel(); loopJob = null }
                }
            }
        }
        startLoop()
    }

    /** The status/session poller, only while Auto-connect Cloud is on (idempotent). */
    private fun startLoop() {
        if (!prefs.autoConnectCloud.value || loopJob?.isActive == true) return
        loopJob = backendScope.launch {
            if (CloudCooldownTracker.remainingMs(hostKey()) <= 0L) {
                refreshStatus()
                if (_state.value == RemoteAgyState.READY) {
                    refreshModels()
                    refreshSessions()
                }
            }
            while (isActive) {
                delay(if (_state.value == RemoteAgyState.READY) 60_000L else 15_000L)
                if (!prefs.autoConnectCloud.value) break
                // a box cooling down asked to be left alone: skip this probe, never hammer it
                if (CloudCooldownTracker.remainingMs(hostKey()) > 0L) continue
                if (_state.value != RemoteAgyState.READY) refreshStatus() else refreshSessions()
            }
        }
    }

    /** Stops this backend's loops and forgets the listed chats (the pinned ids stay for routing). */
    override fun stop() {
        hostJob?.cancel(); hostJob = null
        autoConnectJob?.cancel(); autoConnectJob = null
        loopJob?.cancel(); loopJob = null
        detach()
        resetHostUsage()
        _conversations.value = emptyList()
        backendScope.launch(worker) {
            localConversations.clear()
            lastServerList = emptyList()
        }
    }

    /** Stop observing. Permission requests belong to the session, including while offscreen. */
    override fun detach() {
        contextFeed.detach()
        pollJob?.cancel(); pollJob = null
        boxScope.detach()
        attachedScope = null
        attachedId = null
        _isStreaming.value = false
        _isLoadingConversation.value = false
        _pendingApprovals.value = emptyList()
        _permissions.value = emptyList()
        _messages.value = emptyList()
    }

    override fun retryConnections() {
        syncHostUsage()
        // a redial (or a box switch) opens a new generation: answers of the old requests are dropped
        val id = attachedId?.takeIf { !isDraft(it) }
        if (id != null) {
            pollJob?.cancel()
            attachedScope = if (ownsBox(id, hostKey())) boxScope.attach() else null
            if (attachedScope == null) {
                _isStreaming.value = false
                _conversationError.value = "Reconnect to the original AGY Box to use this chat."
            }
        }
        backendScope.launch {
            refreshStatus(showProgress = true)
            refreshModels()
            refreshUsage(force = true)
            refreshSessions()
            if (id != null) {
                refreshSessionNow(id)
                startPolling(id)
            }
        }
    }

    override fun onAppForegrounded() {
        val id = attachedId
        if (id == null || isDraft(id)) {
            if (!prefs.autoConnectCloud.value) return
            if (CloudCooldownTracker.remainingMs(hostKey()) > 0L) return
            backendScope.launch {
                refreshStatus()
                if (_state.value == RemoteAgyState.READY) refreshSessions()
            }
            return
        }
        backendScope.launch {
            refreshStatus()
            refreshSessionNow(id)
            startPolling(id)
        }
    }

    /** `GET /api/agy/status`: does the host have AGY, and is it running? */
    suspend fun refreshStatus(showProgress: Boolean = false) {
        val host = hostKey()
        syncHostUsage(host)
        if (showProgress && _state.value != RemoteAgyState.READY) _state.value = RemoteAgyState.CHECKING
        runCatching { client.pinned(prefs.remoteUrl.value).status().getOrThrow() }
            .onSuccess { st ->
                if (host != hostKey()) return@onSuccess
                val wasReady = _state.value == RemoteAgyState.READY
                readyBox = host.takeIf { st.acpReady }
                _status.value = when {
                    st.installed && !st.verified -> st.copy(error = "Update the Box bridge for verified ACP support.")
                    st.stopped -> st.copy(error = "AGY is stopped.")
                    else -> st
                }
                _state.value = when {
                    st.acpReady -> RemoteAgyState.READY
                    !st.installed -> RemoteAgyState.NOT_INSTALLED
                    st.stopped -> RemoteAgyState.OFFLINE
                    else -> RemoteAgyState.ERROR
                }
                if (_state.value == RemoteAgyState.READY && (!wasReady || !hasVerifiedOwner(host))) {
                    ensureContextOwner()
                }
            }
            .onFailure { e ->
                if (host != hostKey()) return@onFailure
                readyBox = null
                _state.value = when {
                    e is RemoteAgyUnavailableException -> if (e.disabled || e.outdated) RemoteAgyState.ERROR else RemoteAgyState.OFFLINE
                    e is java.io.IOException -> RemoteAgyState.OFFLINE
                    else -> RemoteAgyState.ERROR
                }
                _status.value = AgyRemoteStatus(error = e.message)
            }
    }

    /** Starts AGY on the host (the lazy start of a Cloud chat or the Cloud tab's play button). */
    fun startServer() {
        _state.value = RemoteAgyState.CHECKING
        backendScope.launch {
            client.start()
                .onFailure { _status.value = AgyRemoteStatus(error = it.message) }
            refreshStatus()
        }
    }

    fun stopServer() {
        backendScope.launch {
            client.stop().onFailure { _status.value = AgyRemoteStatus(error = it.message) }
            refreshStatus()
        }
    }

    fun restartServer() {
        _state.value = RemoteAgyState.CHECKING
        backendScope.launch {
            client.stop()
            client.start().onFailure { _status.value = AgyRemoteStatus(error = it.message) }
            refreshStatus()
            refreshSessions()
        }
    }

    /** `GET /api/agy/models`: the catalog AGY last answered, with the current model. */
    suspend fun refreshModels() {
        syncHostUsage()
        val owner = modelOwner()
        if (!_isRefreshingModels.compareAndSet(false, true)) return
        _modelsError.value = null
        try {
            client.models()
                .onSuccess { (models, current) ->
                    if (owner != modelOwner()) return@onSuccess
                    if (models.isEmpty() && _availableModels.value.isNotEmpty() && hasVerifiedOwner()) return@onSuccess
                    _modelsLoaded.value = true
                    _availableModels.value = models.mapNotNull {
                        val id = it.modelId.trim()
                        if (id.isEmpty()) return@mapNotNull null
                        val effort = effortVariantOf(id)
                        AiModel(
                            id = id,
                            displayName = it.name.ifBlank { id },
                            description = "AGY Cloud",
                            key = id,
                            baseName = effort?.family ?: it.name.ifBlank { id },
                            tier = effort?.label,
                            groupKey = effort?.family.orEmpty(),
                            levelKey = effort?.level.orEmpty(),
                            supportsThinking = effort != null
                        )
                    }.distinctBy { it.id }
                    if (_selectedModelId.value.isBlank() && attachedId?.let { !isDraft(it) } != true) {
                        setModelValue(current.ifBlank { _availableModels.value.firstOrNull()?.id.orEmpty() })
                    }
                }
                .onFailure { if (owner == modelOwner()) _modelsError.value = it.message ?: "Could not read the models from the Cloud host." }
        } finally {
            _isRefreshingModels.value = false
        }
    }

    /** `GET /api/agy/usage`: the host's signed-in account and quota groups (cached briefly unless [force]). */
    suspend fun refreshUsage(force: Boolean = false) {
        val host = hostKey()
        syncHostUsage(host)
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && _usageLoaded.value && now - usageFetchedAtMs < USAGE_TTL_MS) return
        val gen = synchronized(usageRefreshLock) {
            if (_isRefreshingUsage.value && usageRefreshHost == host) return
            _isRefreshingUsage.value = true
            usageRefreshHost = host
            ++usageRefreshGen
        }
        _usageError.value = null
        try {
            client.usage()
                .onSuccess {
                    if (host != hostKey() || gen != usageRefreshGen) return@onSuccess
                    usageHostKey = host
                    if (_usage.value?.account?.trim()?.let { old -> old != it.account.trim() } == true) clearCatalog()
                    contextOwner.value = host to it.account.trim()
                    _usage.value = it
                    _usageLoaded.value = true
                    usageFetchedAtMs = android.os.SystemClock.elapsedRealtime()
                }
                .onFailure {
                    if (host == hostKey() && gen == usageRefreshGen) {
                        contextOwner.value = null
                        _usageError.value = it.message ?: "Could not read the usage from the Cloud host."
                    }
                }
        } finally {
            synchronized(usageRefreshLock) {
                if (usageRefreshGen == gen) {
                    usageRefreshHost = null
                    _isRefreshingUsage.value = false
                }
            }
        }
    }

    /** A model id's thinking-level variant ("gemini-4-neon-high"): its family, level and shown label. */
    private data class EffortVariant(val family: String, val level: String, val label: String)

    private fun effortVariantOf(id: String): EffortVariant? {
        // longest / most specific first, so "xhigh" is never read as "high"
        val suffixes = listOf(
            "xhigh" to "Extra High",
            "minimal" to "Minimal",
            "medium" to "Medium",
            "high" to "High",
            "low" to "Low",
            "max" to "Max",
            "med" to "Medium"
        )
        val lower = id.lowercase()
        val hit = suffixes.firstOrNull { (suffix, _) -> lower.endsWith("-$suffix") } ?: return null
        val family = id.dropLast(hit.first.length + 1)
        if (family.isBlank()) return null
        return EffortVariant(family = family, level = hit.first, label = hit.second)
    }

    private fun setModelValue(id: String) {
        if (id.isBlank() || id == _selectedModelId.value) return
        _selectedModelId.value = id
        local.edit().putString(KEY_MODEL, id).apply()
    }

    /** The model picker's choice: remembered for new chats and applied to the open chat. */
    override fun selectModel(modelId: String) {
        if (modelId.isBlank()) return
        if (modelId != selectedModelId.value) attachedId?.let { contextFeed.invalidate(contextScope(it)) }
        val id = attachedId?.takeIf { !isDraft(it) } ?: return setModelValue(modelId)
        val owner = modelOwner()
        val scope = attachedScope ?: return
        fun current() = modelOwner() == owner && attachedId == id && boxScope.isCurrent(scope)
        backendScope.launch {
            if (!current()) return@launch
            connectionFor(id)?.setModel(id, modelId)
                ?.onSuccess { result ->
                    if (current()) {
                        val chosen = agyModelId(result.model, result.effort, availableModels.value)
                        setModelValue(chosen)
                        workerModel(id, chosen)
                    }
                }
                ?.onFailure { if (current()) _conversationError.value = it.message }
        }
    }

    /** `GET /api/agy/sessions`: the host's AGY chats as sidebar rows. */
    internal suspend fun registerWorker(session: AgyRemoteSession, key: String) = kotlinx.coroutines.withContext(worker) {
        check(key == hostKey() && pinOwned(session.id, key)) { "AGY worker Box ownership conflict" }
        localConversations[session.id] = conversationOf(session)
        publishConversations()
    }

    internal fun workerState(id: String, busy: Boolean) {
        _conversations.update { rows -> rows.map { if (it.id == id) it.copy(isRunning = busy) else it } }
        if (attachedId == id) _isStreaming.value = busy
    }

    internal fun workerModel(id: String, model: String) {
        _conversations.update { rows -> rows.map { if (it.id == id) it.copy(modelId = model) else it } }
        if (attachedId == id) {
            _selectedModelId.value = model
            store.currentConversation.update { if (it?.id == id) it.copy(modelId = model) else it }
        }
    }

    suspend fun refreshSessions() {
        val connection = runCatching { client.pinned(prefs.remoteUrl.value) }.getOrNull() ?: return
        connection.sessions()
            .onSuccess { sessions ->
                kotlinx.coroutines.withContext(worker) {
                    if (connection.boxKey != hostKey()) return@withContext
                    val rows = sessions.filter { it.id !in _hiddenIds.value }.map {
                        conversationOf(it).copy(readOnly = !pinOwned(it.id, connection.boxKey))
                    }
                    val serverIds = rows.mapTo(HashSet()) { it.id }
                    localConversations.keys.removeAll(serverIds)
                    publishConversations(rows)
                }
            }
            .onFailure { e ->
                if (e is RemoteAgyUnavailableException) _status.value = _status.value?.copy(error = e.message) ?: AgyRemoteStatus(error = e.message)
            }
    }

    private fun publishConversations(serverList: List<Conversation>? = null) {
        if (serverList != null) lastServerList = serverList
        val merged = (localConversations.values + lastServerList)
            .filter { it.id !in _hiddenIds.value }
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAt }
        _conversations.value = merged
    }

    private fun conversationOf(s: AgyRemoteSession): Conversation {
        val savedTitle = local.getString(KEY_TITLE_PREFIX + s.id, null)
        val title = savedTitle?.takeIf { it.isNotBlank() }
            ?: s.title.takeIf { it.isNotBlank() }
                ?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it) }?.takeIf { it.isNotBlank() }
            ?: "New Chat"
        val updated = s.updated_at.takeIf { it > 0 } ?: System.currentTimeMillis()
        return Conversation(
            id = s.id,
            title = title,
            modelId = agyModelId(s.model, s.effort, availableModels.value),
            sessionId = s.id,
            parentConversationId = s.parent.takeIf { it.isNotBlank() },
            createdAt = updated,
            updatedAt = updated,
            workspaceUri = s.directory.takeIf { it.isNotBlank() }?.let { HostFileUri.of(it) } ?: "",
            agent = AgentKind.AGY,
            archived = local.getBoolean(KEY_ARCHIVED_PREFIX + s.id, false)
        )
    }

    // ------------------------------------------------------------------ AgentChatBackend

    override fun startNewChat() {
        syncHostUsage()
        val key = hostKey()
        if (key.isBlank()) {
            _conversationError.value = "Select an AGY Box first."
            return
        }
        pollJob?.cancel(); pollJob = null
        // drop the previous unsent draft: only the new chat is pinned and listed
        localConversations.keys.filter { isDraft(it) }.forEach { unpin(it); localConversations.remove(it) }
        val id = DRAFT_PREFIX + UUID.randomUUID()
        val conv = Conversation(
            id = id,
            title = "New Chat",
            modelId = _selectedModelId.value,
            sessionId = id,
            workspaceUri = store.currentConversation.value?.workspaceUri.orEmpty(),
            agent = AgentKind.AGY
        )
        if (!pinOwned(id, key)) return
        store.currentConversation.value = conv
        _conversationError.value = null
        _isLoadingConversation.value = false
        _isStreaming.value = false
        _pendingApprovals.value = emptyList()
        _permissions.value = emptyList()
        attachedId = id
        attachedScope = boxScope.attach()
        if (_state.value == RemoteAgyState.READY) ensureContextOwner()
        pollJob?.cancel(); pollJob = null
        backendScope.launch(worker) {
            pendingIds.clear()
            _messages.value = emptyList()
            // another draft may have been added by a racing startNewChat: keep only the newest
            localConversations.keys.filter { it != id && isDraft(it) }.forEach { unpin(it); localConversations.remove(it) }
            localConversations[id] = conv
            publishConversations()
        }
    }

    /** The folder of the fresh chat (nothing sent yet): the Box workspace picked in the app. */
    override fun setWorkspaceOfNewChat(uri: String) {
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.AGY || uri.isBlank() || !isDraft(conv.id)) return
        store.currentConversation.value = conv.copy(workspaceUri = uri)
    }

    /** The box this backend talks to now. */
    private fun hostKey(): String = CloudCooldownTracker.canonicalKeyFor(prefs.remoteUrl.value)

    /** The snapshot cache key of a Cloud AGY chat: its box (host) and the AGY harness, never another's. */
    private fun snapshotKey(boxKey: String, id: String): String = CloudSnapshotCache.key(boxKey, "agy", id)

    /** Shows [list] for [id] while [scope] is still live, and keeps it for the next open (stale-while-revalidate). */
    private fun publishMessages(id: String, scope: CloudBoxScope, list: List<ChatMessage>, authoritative: Boolean) {
        if (attachedId != id || !boxScope.isCurrent(scope)) return
        val prev = _messages.value
        if (list.isEmpty() && prev.any { it.conversationId == id }) return
        val prevSummaryId = prev.lastOrNull { it.conversationId == id && it.role == MessageRole.SUMMARY }?.id
        val nextSummaryId = list.lastOrNull { it.conversationId == id && it.role == MessageRole.SUMMARY }?.id
        if (prev.isNotEmpty() && nextSummaryId != null && nextSummaryId != prevSummaryId) {
            _contextUsage.value = null
            contextFeed.invalidate(contextScope(id))
        }
        _messages.value = list
        CloudSnapshotCache.putAuthoritative(snapshotKey(scope.boxKey, id), list)
        // An authoritative non-empty transcript proves this is a live session
        // on the box, not a stale snapshot: reopen sends instead of leaving
        // the chat stuck read-only until an event tail happens to arrive.
        if (list.isNotEmpty()) store.currentConversation.update {
            it?.afterBoxSnapshot(id, authoritative, attachedId == id && boxScope.isCurrent(scope))
        }
    }

    override fun selectConversation(id: String) {
        if (attachedId != id) contextFeed.detach()
        syncHostUsage()
        if (attachedId != id) {
            pollJob?.cancel(); pollJob = null
        }
        val conv = _conversations.value.find { it.id == id }
            ?: Conversation(id = id, title = "New Chat", sessionId = id, agent = AgentKind.AGY)
        store.currentConversation.value = conv
        _selectedModelId.value = conv.modelId
        _conversationError.value = null
        _pendingApprovals.value = emptyList()
        _permissions.value = emptyList()
        // a chat opened again shows its last snapshot at once; the network refresh updates it in place
        val scope = boxScope.attach()
        attachedScope = scope
        _messages.value = CloudSnapshotCache.get(snapshotKey(scope.boxKey, id))?.messages.orEmpty()
        if (_messages.value.isNotEmpty()) store.currentConversation.update {
            if (it?.id == id) it.copy(readOnly = true) else it
        }
        pendingIds.clear()
        attachedId = id
        pollJob?.cancel(); pollJob = null
        val connection = connectionFor(id)
        if (connection == null) {
            store.currentConversation.update { if (it?.id == id) it.copy(readOnly = true) else it }
            _isLoadingConversation.value = false
            return
        }
        if (isDraft(id)) {
            _isLoadingConversation.value = false
            if (_state.value == RemoteAgyState.READY) ensureContextOwner()
            return
        }
        ensureContextOwner()
        _isLoadingConversation.value = true
        backendScope.launch(worker) {
            if (attachedId != id || !boxScope.isCurrent(scope)) return@launch
            if (_availableModels.value.isEmpty()) refreshModels()
            connection.messages(id)
                .onSuccess { msgs ->
                    // checked before incomingMessages() folds the answer into the pending ids
                    if (attachedId == id && boxScope.isCurrent(scope)) {
                        publishMessages(id, scope, incomingMessages(id, msgs, streaming = false), msgs.isNotEmpty())
                    }
                }
                .onFailure { if (attachedId == id) _conversationError.value = it.message }
            if (attachedId == id) _isLoadingConversation.value = false
            startPolling(id)
        }
    }

    override fun sendMessage(content: String) {
        val atts = store.attachments.value
        if (content.isBlank() && atts.isEmpty()) return
        if (sendNow(content, atts)) store.attachments.value = emptyList()
    }

    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (store.currentConversation.value?.readOnly == true) return false
        if (content.isBlank() && attachments.isEmpty()) return false
        return sendNow(content, attachments)
    }

    override fun compactNow() {
        val conv = store.currentConversation.value ?: return
        if (conv.readOnly || isDraft(conv.id) || _isStreaming.value) return
        sendMessage("/${ai.antigem.data.remote.SlashCommandsCache.COMPACT}", emptyList())
    }

    private fun sendNow(content: String, atts: List<ChatAttachment>): Boolean {
        val conv = store.currentConversation.value ?: return false
        val host = prefs.remoteUrl.value
        val scope = attachedScope ?: return false
        if (conv.readOnly || conv.agent != AgentKind.AGY || attachedId != conv.id || !boxScope.isCurrent(scope)) return false
        if (readyBox != scope.boxKey || _state.value != RemoteAgyState.READY) {
            _conversationError.value = _status.value?.error?.takeIf { it.isNotBlank() }
                ?: "Checking the AGY Box. Retry when it is ready."
            backendScope.launch { refreshStatus(showProgress = true) }
            return false
        }
        val connection = runCatching { boxConnection(conv.id, host) }.getOrElse {
            _conversationError.value = it.message
            return false
        }
        val text = content
        if (!_isStreaming.compareAndSet(false, true)) {
            _conversationError.value = "AGY is still running this chat's turn."
            return false
        }
        _conversationError.value = null
        backendScope.launch(worker) {
            val ready = ensureSession(conv, connection, host)
            if (host != prefs.remoteUrl.value || connection.boxKey != hostKey()) return@launch
            if (ready == null) {
                if (attachedId == conv.id) _isStreaming.value = false
                return@launch
            }
            val id = ready.id
            // the user left this chat while its session was being made: send the prompt on the host,
            // but never move the chat on screen (or its streaming state) to it
            if (!boxScope.isCurrent(scope) || (attachedId != conv.id && attachedId != id)) {
                connection.prompt(id, text, atts) { ownsBox(id, connection.boxKey) }
                return@launch
            }
            attachedId = id
            _selectedModelId.value = ready.modelId
            val user = ChatMessage(conversationId = id, role = MessageRole.USER, content = text)
            val assistant = ChatMessage(conversationId = id, role = MessageRole.ASSISTANT, content = "", isStreaming = true)
            pendingIds.add(user.id)
            pendingIds.add(assistant.id)
            _messages.value = _messages.value.filterNot { it.isStreaming } + user + assistant
            connection.prompt(id, text, atts) { ownsBox(id, connection.boxKey) }
                .onFailure { e ->
                    if (!boxScope.isCurrent(scope)) return@launch
                    _isStreaming.value = false
                    _conversationError.value = e.message ?: "AGY did not take the message."
                    pendingIds.remove(assistant.id)
                    _messages.value = _messages.value.filterNot { it.id == assistant.id }
                }
            if (boxScope.isCurrent(scope)) startPolling(id)
        }
        return true
    }

    /** The bridge session behind [conv]: a fresh chat is created on the host before its first message. */
    private suspend fun ensureSession(conv: Conversation, connection: RemoteAgyClient, host: String): Conversation? {
        if (!isDraft(conv.id)) return conv
        val created = connection.newSession(
            workspace = HostFileUri.toPath(conv.workspaceUri).trim(),
            title = conv.title,
            model = _selectedModelId.value
        ).getOrElse { e ->
            _conversationError.value = e.message ?: "Could not start an AGY Cloud chat."
            return null
        }
        if (host != prefs.remoteUrl.value) {
            connection.close(created.id)
            return null
        }
        val row = conversationOf(created).let { r ->
            r.copy(
                title = conv.title.takeIf { it.isNotBlank() && it != "New Chat" } ?: r.title,
                workspaceUri = conv.workspaceUri.ifBlank { r.workspaceUri }
            )
        }
        if (!pinOwned(row.id, connection.boxKey)) {
            _conversationError.value = "AGY returned a session with conflicting Box ownership."
            return null
        }
        unpin(conv.id)
        localConversations.remove(conv.id)
        localConversations[row.id] = row
        publishConversations()
        if (conv.id != row.id) {
            ai.antigem.data.context.GlobalContext.rename(conv.id, row.id)
            ai.antigem.data.memory.AgentMemory.rename(conv.id, row.id)
        }
        if (store.currentConversation.value?.id == conv.id) store.currentConversation.value = row
        // the new session's answer carried the model catalog: fill the picker
        if (_availableModels.value.isEmpty()) refreshModels()
        ensureContextOwner()
        return row
    }

    private fun startPolling(id: String) {
        if (isDraft(id) || attachedId != id) return
        val scope = attachedScope ?: return
        val connection = connectionFor(id) ?: return
        pollJob?.cancel()
        pollJob = backendScope.launch {
            val transcript = AcpTranscript(id)
            var history: List<AgyRemoteMessage>? = null
            var knownUsageRows: List<ChatMessage> = withContext(Dispatchers.IO) {
                ai.antigem.ui.chat.ChatTails.cachedMessages(AgentKind.AGY, id)
            }
            var permissionSince = 0L
            var failures = 0
            var more = false
            while (isActive && attachedId == id && boxScope.isCurrent(scope)) {
                connection.session(id)
                    .onSuccess { (st, perms) ->
                        failures = 0
                        if (attachedId != id || !boxScope.isCurrent(scope)) return@onSuccess
                        applyStatus(id, st, perms)
                        runCatching { connection.events(id, transcript.next, 0) }.onSuccess { page ->
                            if (attachedId != id || !boxScope.isCurrent(scope)) return@launch
                            transcript.applyPage(page)
                            if (page.reset) history = null
                            if (page.truncated && history == null) history = connection.messages(id).getOrNull()
                            if (attachedId != id || !boxScope.isCurrent(scope)) return@launch
                            more = page.more
                            if (!page.more) {
                                val tail = transcript.messages(page.busy)
                                val rawRows = history?.let { restoreAcpHistory(id, it, tail, transcript.historyBefore) } ?: tail
                                val rows = preserveAcpTokenUsage(knownUsageRows, rawRows)
                                if (rows.any { it.tokenUsage != null }) knownUsageRows = rows
                                publishMessages(id, scope, rows,
                                    tail.isNotEmpty() || !history.isNullOrEmpty())
                                _permissions.value = page.permissions
                                _pendingApprovals.value = approvalsOf(page.permissions)
                                ai.antigem.data.attention.AttentionHub.onAcpPermissions(id, page.permissions)
                                if (page.lastError.isNotBlank()) _conversationError.value = page.lastError
                            }
                        }.onFailure { more = false; _conversationError.value = it.message }
                        if (_permissions.value.isNotEmpty()) {
                            if (permissionSince == 0L) permissionSince = System.currentTimeMillis()
                            // never stall silently: after this long the request is safely denied
                            else if (System.currentTimeMillis() - permissionSince > PERMISSION_WAIT_MS) {
                                denyAllPermissions()
                                permissionSince = 0L
                            }
                        } else permissionSince = 0L
                    }
                    .onFailure { e ->
                        failures++
                        if (failures >= 3) {
                            _conversationError.value = e.message
                            // the box may be unreachable: a stuck streaming flag would refuse sends and Stop
                            // until it answers again
                            _isStreaming.value = false
                        }
                    }
                if (!more || failures > 0) delay(if (_isStreaming.value) 1_000L else 15_000L)
            }
        }
    }

    private fun applyStatus(id: String, st: AgyRemoteSessionStatus?, perms: List<AgyRemotePermission>) {
        if (st != null && st.id == id && attachedId == id) {
            val model = agyModelId(st.model, st.effort, availableModels.value)
            if (model != selectedModelId.value) workerModel(id, model)
            val validReading = if (st.context_limit in 1..Int.MAX_VALUE.toLong() &&
                st.context_used in 0..Int.MAX_VALUE.toLong() && (st.id.isBlank() || st.id == id)
            ) AgyChatBackend.ContextUsage(id, exa.language_server_pb.ContextWindowUsage(
                estimated_tokens_used = st.context_used.toInt(),
                max_context_tokens = st.context_limit.toInt()
            )) else null
            if (validReading != null) {
                _contextUsage.value = validReading
                val scope = contextScope(id, model)
                // A status without the session's model cannot establish a reusable reading.
                contextFeed.publish(scope, validReading.usage, persistable = st.model.isNotBlank() && st.id == id)
            } else if (_contextUsage.value?.conversationId != id) {
                _contextUsage.value = null
                contextFeed.detach()
            }
            val running = st.state == "running" || st.state == "waiting"
            _isStreaming.value = running
            if (st.state == "error" && _conversationError.value == null) {
                _conversationError.value = st.waiting_on.takeIf { it.isNotBlank() } ?: "AGY reported an error."
            }
            localConversations[id]?.let { row ->
                localConversations[id] = row.copy(
                    modelId = model,
                    title = st.title.takeIf { it.isNotBlank() && it != "Conversation" } ?: row.title,
                    isRunning = running
                )
            }
            lastServerList = lastServerList.map {
                if (it.id == id) it.copy(
                    modelId = model,
                    title = st.title.takeIf { t -> t.isNotBlank() && t != "Conversation" } ?: it.title,
                    isRunning = running
                ) else it
            }
            _conversations.value = _conversations.value.map {
                if (it.id == id) it.copy(
                    modelId = model,
                    title = st.title.takeIf { t -> t.isNotBlank() && t != "Conversation" } ?: it.title,
                    isRunning = running
                ) else it
            }
        }
        _permissions.value = perms
        _pendingApprovals.value = approvalsOf(perms)
    }

    private fun approvalsOf(perms: List<AgyRemotePermission>): List<PendingToolApproval> = perms.mapIndexed { index, p ->
        val label = p.title.ifBlank { p.tool.ifBlank { "Permission requested" } }
        PendingToolApproval(
            toolCall = ToolCall(
                id = p.key,
                name = p.tool.ifBlank { "permission" },
                toolType = toolTypeOf(p),
                command = label,
                status = "PENDING_APPROVAL",
                stepIndex = index,
                interactionType = "permission"
            ),
            messageId = _messages.value.lastOrNull { it.role == MessageRole.ASSISTANT }?.id.orEmpty(),
            acp = p,
            boxScope = attachedScope
        )
    }

    private fun toolTypeOf(p: AgyRemotePermission): ToolType {
        val s = (p.tool + " " + p.title).lowercase()
        return when {
            s.contains("command") || s.contains("shell") || s.contains("terminal") || s.contains("bash") -> ToolType.BASH
            s.contains("edit") || s.contains("write") || s.contains("replace") -> ToolType.EDIT_FILE
            s.contains("read") || s.contains("view") || s.contains("list") || s.contains("grep") || s.contains("find") -> ToolType.VIEW_FILE
            s.contains("web") || s.contains("fetch") || s.contains("url") -> ToolType.READ_URL
            s.contains("mcp") -> ToolType.MCP
            else -> ToolType.UNKNOWN
        }
    }

    /**
     * The bridge's messages folded into the app's: the same index keeps its message id (so a growing
     * assistant chunk updates one bubble), and optimistic messages the bridge does not have yet stay.
     */
    private fun incomingMessages(id: String, incoming: List<AgyRemoteMessage>, streaming: Boolean): List<ChatMessage> {
        val localList = _messages.value
        val out = ArrayList<ChatMessage>(maxOf(localList.size, incoming.size))
        for ((index, m) in incoming.withIndex()) {
            val role = if (m.role == "user") MessageRole.USER else MessageRole.ASSISTANT
            val prev = localList.getOrNull(index)
            val messageId = if (prev != null && prev.role == role) prev.id else "agy-$id-$index-${m.time}"
            out.add(
                ChatMessage(
                    id = messageId,
                    conversationId = id,
                    role = role,
                    content = m.text,
                    createdAt = m.time.takeIf { it > 0 } ?: System.currentTimeMillis()
                )
            )
        }
        // keep only the optimistic tail the bridge has not caught up with (a just-sent message):
        // a shorter authoritative answer means the rest was rolled back or deleted, never resurrect it
        if (incoming.size < localList.size) {
            for (i in incoming.size until localList.size) {
                val m = localList[i]
                if (m.id in pendingIds) out.add(m)
            }
        }
        val tailIds = localList.drop(incoming.size).mapTo(HashSet()) { it.id }
        pendingIds.retainAll(tailIds)
        if (streaming) {
            val last = out.indexOfLast { it.role == MessageRole.ASSISTANT }
            if (last >= 0) out[last] = out[last].copy(isStreaming = true)
        }
        return out
    }

    override fun stopStreaming() {
        val id = attachedId?.takeIf { !isDraft(it) }
        if (id == null) {
            // nothing attached (the box went away mid-send): Stop still has to unlock the chat
            _isStreaming.value = false
            return
        }
        backendScope.launch {
            val connection = connectionFor(id) ?: return@launch
            connection.cancel(id).onFailure {
                _conversationError.value = it.message
                // the box never confirmed the cancel: don't keep the chat locked on a dead turn
                _isStreaming.value = false
                _messages.value = _messages.value.map { m -> if (m.isStreaming) m.copy(isStreaming = false) else m }
            }
        }
    }

    override fun deleteConversation(id: String) {
        val connection = connectionFor(id) ?: return
        // the /api/agy surface has no delete: close ends the session on the host, and the id is hidden here
        if (store.currentConversation.value?.id == id) startNewChat()
        if (!isDraft(id)) backendScope.launch { connection.close(id) }
        hide(id)
        unpin(id)
        CloudSnapshotCache.invalidate(snapshotKey(hostKey(), id))
        backendScope.launch(worker) {
            localConversations.remove(id)
            lastServerList = lastServerList.filterNot { it.id == id }
            publishConversations()
        }
    }

    override fun forkConversation(id: String) {
        backendScope.launch(worker) {
            val connection = connectionFor(id) ?: return@launch
            connection.forkSession(id)
                .onSuccess { forkId ->
                    if (connection.boxKey != hostKey() || !pinOwned(forkId, connection.boxKey)) {
                        _conversationError.value = "AGY fork Box ownership conflict."
                        return@onSuccess
                    }
                    refreshSessions()
                    selectConversation(forkId)
                }
                .onFailure { _conversationError.value = it.message ?: "AGY could not fork the chat" }
        }
    }

    /** AGY on the host has no rename endpoint: the title is kept here and shown over the bridge's. */
    override fun renameConversation(id: String, title: String) {
        val t = title.trim()
        local.edit().putString(KEY_TITLE_PREFIX + id, t).apply()
        fun apply(c: Conversation): Conversation = if (c.id == id) c.copy(title = t.takeIf { it.isNotBlank() } ?: c.title) else c
        _conversations.value = _conversations.value.map(::apply)
        store.currentConversation.value?.let { if (it.id == id) store.currentConversation.value = apply(it) }
    }

    override fun setArchived(id: String, archived: Boolean) {
        local.edit().putBoolean(KEY_ARCHIVED_PREFIX + id, archived).apply()
        fun apply(c: Conversation): Conversation = if (c.id == id) c.copy(archived = archived) else c
        _conversations.value = _conversations.value.map(::apply)
        store.currentConversation.value?.let { if (it.id == id) store.currentConversation.value = apply(it) }
    }

    /** Re-sends the prompt of [messageId] (or of the user message before it). */
    fun retryMessage(messageId: String) {
        val msgs = _messages.value
        val target = msgs.firstOrNull { it.id == messageId }
        val prompt = when {
            target?.role == MessageRole.USER -> target.content
            else -> msgs.takeWhile { it.id != messageId }.lastOrNull { it.role == MessageRole.USER }?.content
        } ?: return
        sendNow(prompt, emptyList())
    }

    fun editNotSupported() {
        _conversationError.value = "Editing a sent message is not supported in an AGY Cloud chat."
    }

    // ------------------------------------------------------------------ permissions

    fun approve(toolCall: ToolCall, scope: String? = null) {
        if (scope != null && scope != "PERMISSION_SCOPE_ONCE") return
        val request = pendingApprovals.value.singleOrNull { it.toolCall === toolCall } ?: return
        replyOnce(request, true)
    }

    fun reject(toolCall: ToolCall, reason: String? = null) {
        val request = pendingApprovals.value.singleOrNull { it.toolCall === toolCall } ?: return
        replyOnce(request, false)
    }

    fun replyOnce(request: PendingToolApproval, allow: Boolean) {
        val perm = request.acp ?: return
        if (request.boxScope == null || request.boxScope != attachedScope || request !in pendingApprovals.value) return
        if (allow && perm.allowOption() == null) return
        answerPermission(perm, perm.once(allow))
    }

    private val answering = java.util.concurrent.ConcurrentHashMap.newKeySet<Triple<String, String, String>>()

    private fun answerPermission(perm: AgyRemotePermission, optionId: String, timeout: Boolean = false) {
        val id = attachedId ?: return
        val scope = attachedScope ?: return
        val connection = connectionFor(id) ?: return
        if (!boxScope.isCurrent(scope) || perm.session_id != id || perm.key.isBlank()) {
            _conversationError.value = "AGY permission target changed. Refresh and retry."
            return
        }
        val key = Triple(connection.boxKey, id, perm.key)
        backendScope.launch(worker) {
            if (perm !in _permissions.value || !boxScope.isCurrent(scope) || !answering.add(key)) return@launch
            try {
                val reply = connection.permission(id, perm.key, optionId)
                if (attachedId != id || !boxScope.isCurrent(scope)) return@launch
                _permissions.update { it.afterReply(perm, reply) }
                _pendingApprovals.value = approvalsOf(_permissions.value)
                if (reply.isFailure) {
                    val action = if (timeout) "Timeout denial" else "Permission reply"
                    _conversationError.value = "$action failed. Retry the request. ${reply.exceptionOrNull()?.message.orEmpty()}"
                } else if (timeout && _conversationError.value == null) {
                    _conversationError.value = "No answer in time. The request was denied."
                }
            } finally {
                answering.remove(key)
            }
        }
    }

    /** Deny unanswered requests at the on-screen timeout. */
    private fun denyAllPermissions() {
        for (p in _permissions.value) answerPermission(p, p.once(false), timeout = true)
    }

    /** One read of a session's state and transcript (Refresh / re-open). */
    private suspend fun refreshSessionNow(id: String) {
        val scope = attachedScope ?: return
        val connection = connectionFor(id) ?: return
        connection.session(id).onSuccess { (st, perms) ->
            if (attachedId != id || !boxScope.isCurrent(scope)) return@onSuccess
            applyStatus(id, st, perms)
        }
        connection.messages(id).onSuccess { msgs ->
            // checked before incomingMessages() folds the answer into the pending ids
            if (attachedId == id && boxScope.isCurrent(scope)) {
                publishMessages(id, scope, incomingMessages(id, msgs, streaming = _isStreaming.value), msgs.isNotEmpty())
            }
        }
    }

    fun dispose() {
        stop()
    }

    private fun isDraft(id: String): Boolean = id.startsWith(DRAFT_PREFIX)

    private companion object {
        const val DRAFT_PREFIX = "agy-cloud-"
        const val KEY_CHAT_IDS = "chat_ids"
        const val KEY_HIDDEN_IDS = "hidden_ids"
        const val KEY_MODEL = "model"
        const val KEY_TITLE_PREFIX = "title_"
        const val KEY_ARCHIVED_PREFIX = "archived_"
        /** How long a usage answer is reused before the sheet asks the bridge again. */
        const val USAGE_TTL_MS = 30_000L
        /** How long a pending permission is shown before it is safely denied (the turn never hangs forever). */
        const val PERMISSION_WAIT_MS = 10 * 60_000L
    }
}

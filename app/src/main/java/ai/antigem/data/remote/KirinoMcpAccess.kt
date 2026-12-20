package ai.antigem.data.remote

import android.content.Context
import ai.antigem.data.preferences.SecretAtRest
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Separate credentials and tool grants for the unified Kirino endpoint of each agent. */
internal object KirinoMcpAccess {
    enum class Profile(val route: String) { OPENCODE("opencode"), CODEX("codex"), DSH("dsh"), AGY("agy") }

    const val SERVER_NAME = "kirino"
    /** What the aggregated endpoint calls itself to the agent; the config id stays [SERVER_NAME]. */
    const val MCP_NAME = "kirino_ultra_max"
    const val TOKEN_HEADER = "X-Kirino-Mcp-Key"

    /** The servers of the featured Orchestrator template: chats, agents, automation and files working together. */
    val ORCHESTRATOR_SERVERS = setOf("chat_mcp", "agents_mcp", "automation_mcp", "files_mcp")

    /**
     * Groups that are strictly opt-in: no bulk preset (Read only, App control, Orchestrator) turns them on, each
     * tool has to be picked by name. mcp_mcp rewrites the MCP configs of every harness and the Kirino grants.
     */
    val OPT_IN_SERVERS = setOf("mcp_mcp")

    fun profileFor(path: String): Profile? = Profile.entries.firstOrNull { path == "/kirino/${it.route}" }

    fun url(profile: Profile): String =
        "http://127.0.0.1:${AndroidLocalBridgeServer.instance.boundPort}/kirino/${profile.route}"

    fun ownsUrl(profile: Profile, url: String?): Boolean {
        val uri = url?.let { runCatching { java.net.URI(it) }.getOrNull() } ?: return false
        return uri.scheme == "http" && uri.host == "127.0.0.1" &&
            uri.rawPath == "/kirino/${profile.route}" && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null
    }

    private fun prefs(context: Context) = context.getSharedPreferences("kirino_mcp", Context.MODE_PRIVATE)

    @Synchronized
    fun credential(context: Context, profile: Profile): String {
        val store = prefs(context)
        val key = "${profile.route}_key"
        return SecretAtRest.read(store, key).ifEmpty {
            (UUID.randomUUID().toString() + UUID.randomUUID().toString()).also {
                store.edit().putString(key, SecretAtRest.encrypt(it)).apply()
            }
        }
    }

    fun authenticates(context: Context, profile: Profile, supplied: String?): Boolean {
        val expected = SecretAtRest.read(prefs(context), "${profile.route}_key")
        if (expected.isEmpty() || supplied == null) return false
        return MessageDigest.isEqual(expected.toByteArray(), supplied.toByteArray())
    }

    fun allowed(context: Context, profile: Profile): Set<String> =
        prefs(context).getStringSet("${profile.route}_tools", emptySet()).orEmpty().toSet()

    fun save(context: Context, profile: Profile, tools: Set<String>) {
        prefs(context).edit().putStringSet("${profile.route}_tools", tools.toSet()).apply()
    }

    /** Compact MCP mode: the 3 meta-tools exposed instead of every full schema. */
    const val COMPACT_SEARCH = "kirino_search"
    const val COMPACT_CALL = "kirino_call"
    const val COMPACT_BATCH = "kirino_batch"

    /** Whether this profile's aggregated endpoint lists only the 3 compact meta-tools (default false). */
    fun isCompactMode(context: Context, profile: Profile): Boolean =
        prefs(context).getBoolean("${profile.route}_compact", false)

    fun setCompactMode(context: Context, profile: Profile, enabled: Boolean) {
        prefs(context).edit().putBoolean("${profile.route}_compact", enabled).apply()
    }

    /** Tools that only read, by name: their schema says so too (annotations.readOnlyHint). */
    private val READ_ONLY_TOOLS = setOf(
        "app_screen", "app_state", "app_wait", "app_ui_snapshot", "app_ui_find", "app_ui_wait",
        "chat_list", "chat_status", "chat_messages", "chat_search", "chat_models",
        "agent_list", "model_quota",
        "schedule_list", "cloud_status"
    )

    /**
     * Tools that act on the user's chats or projects beyond changing a page: approving or rejecting tool calls,
     * deleting a chat, scheduling work and restoring checkpoints. Marked sensitive, so the App control preset never
     * grants them and each one has to be picked by name.
     */
    val SENSITIVE_TOOLS = setOf("schedule_create", "checkpoint_restore", "chat_approve", "chat_reject", "chat_delete", "cloud_pull_file", "cloud_sleep")

    /** The part of the app a tool works: the app itself, its chats, or the screen. */
    fun surfaceOf(name: String): String = when {
        name.startsWith("app_ui_") -> "screen"
        name == "cloud_pull_file" || name == "cloud_status" || name == "cloud_sleep" || name.startsWith("chat_") -> "chats"
        else -> "app"
    }

    /**
     * Adds what a tool is to its schema: readOnlyHint for the ones that only read, and the surface it works
     * (`x-kirino-surface`). One place, so the picker and every client read the same truth.
     */
    fun annotate(tools: JSONArray): JSONArray = JSONArray().apply {
        for (i in 0 until tools.length()) {
            val tool = tools.optJSONObject(i) ?: continue
            val name = tool.optString("name")
            val tagged = JSONObject(tool.toString())
            if (name in READ_ONLY_TOOLS) {
                tagged.put("annotations", JSONObject(tagged.optJSONObject("annotations")?.toString() ?: "{}").put("readOnlyHint", true))
            }
            tagged.put("x-kirino-surface", surfaceOf(name))
            put(tagged)
        }
    }

    data class Tool(
        val server: String,
        val name: String,
        val description: String,
        val readOnly: Boolean,
        /** Runs commands, drives the phone or reads private data: never granted by default. */
        val sensitive: Boolean = false,
        /** `app`, `chats` or `screen`, from the tool's own schema. */
        val surface: String? = null,
    ) {
        val id: String get() = "$server/$name"

        /** R reads, W changes app state, C controls the phone, S is sensitive data or secrets. */
        val tier: String get() = when {
            readOnly -> "R"
            sensitive -> "S"
            name.startsWith("app_ui_") || name.startsWith("android_") || name.startsWith("terminal_") -> "C"
            else -> "W"
        }
    }

    /**
     * Every readable tool plus the groups that could not be read right now. A broken group is reported,
     * never allowed to hide the healthy ones.
     */
    data class Catalog(val tools: List<Tool>, val unavailable: List<UnavailableGroup>)

    data class UnavailableGroup(val server: String, val reason: String)
}

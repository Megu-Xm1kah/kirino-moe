package ai.antigem.data.remote

import android.content.Context
import java.security.MessageDigest
import java.util.UUID

/** Separate credentials and tool grants for the unified Kirino endpoint of each agent. */
internal object KirinoMcpAccess {
    enum class Profile(val route: String) { OPENCODE("opencode"), CODEX("codex"), DSH("dsh"), AGY("agy") }

    const val SERVER_NAME = "kirino"
    /** What the aggregated endpoint calls itself to the agent; the config id stays [SERVER_NAME]. */
    const val MCP_NAME = "kirino_ultra_max"
    const val TOKEN_HEADER = "X-Kirino-Mcp-Key"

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
        return store.getString(key, null) ?: (UUID.randomUUID().toString() + UUID.randomUUID().toString()).also {
            store.edit().putString(key, it).apply()
        }
    }

    fun authenticates(context: Context, profile: Profile, supplied: String?): Boolean {
        val expected = prefs(context).getString("${profile.route}_key", null) ?: return false
        return supplied != null && MessageDigest.isEqual(expected.toByteArray(), supplied.toByteArray())
    }

    fun allowed(context: Context, profile: Profile): Set<String> =
        prefs(context).getStringSet("${profile.route}_tools", emptySet()).orEmpty().toSet()

    fun save(context: Context, profile: Profile, tools: Set<String>) {
        prefs(context).edit().putStringSet("${profile.route}_tools", tools.toSet()).apply()
    }

    data class Tool(
        val server: String,
        val name: String,
        val description: String,
        val readOnly: Boolean,
        /** Runs commands, drives the phone or reads private data: never granted by default. */
        val sensitive: Boolean = false,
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

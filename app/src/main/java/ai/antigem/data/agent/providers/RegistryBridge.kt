package ai.antigem.data.agent.providers

import android.content.Context
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.preferences.SecretAtRest

/**
 * Loopback only (`127.0.0.1`, `localhost`, `::1`): the address of this phone's own bridge, never a LAN host, a
 * Box or a tunnel-looking name.
 */
internal fun registryIsPhoneHost(host: String): Boolean {
    val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
    return h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1"
}

/**
 * The phone bridge URL the registry may dial. The configured one is used only while it is this phone's loopback
 * address and remote mode (a PC, an SSH tunnel or a server) is off; otherwise [defaultLocalUrl] (the Go
 * bridge's own loopback default) is used when it is loopback too. A remote URL is never returned, so the
 * phone's credential never leaves this phone, and a custom local port is kept when it is the configured one.
 */
internal fun registryPhoneBridgeUrl(url: String, remoteMode: Boolean, defaultLocalUrl: String = ""): String {
    fun loopbackOf(value: String): String? {
        val candidate = value.trim()
        if (candidate.isEmpty()) return null
        val host = runCatching { java.net.URI(candidate).host }.getOrNull().orEmpty()
        return candidate.takeIf { registryIsPhoneHost(host) }
    }
    if (!remoteMode) loopbackOf(url)?.let { return it }
    return loopbackOf(defaultLocalUrl) ?: ""
}

/** Connection settings for the selected registry host. */
class RegistryBridge(context: Context, val remote: Boolean = false) {
    private val appContext = context.applicationContext
    private val registry: BoxRegistry get() = BoxRegistry.of(appContext)

    /** The active Box's bridge URL/token, or the legacy single-box slots while no Box exists. */
    private fun boxBridge(): Pair<String, String> {
        val box = registry.active.value
        if (box != null && box.dshUrl.isNotBlank()) return box.dshUrl.trim() to box.dshToken.trim()
        return DshPreferences.legacyRemoteUrl(appContext).trim() to DshPreferences.legacyRemoteToken(appContext).trim()
    }

    fun bridgeTarget(): Pair<String, String> =
        if (remote) boxBridge() else phoneBridgeUrl() to ""

    /**
     * This phone's own bridge URL: the configured loopback one, else the Go bridge's loopback default. A
     * remote-mode URL (PC, SSH tunnel, server) is never dialed with the phone's credential.
     */
    private fun phoneBridgeUrl(): String =
        registryPhoneBridgeUrl(
            AuthPreferences.currentBridgeHttpUrl,
            AuthPreferences.currentRemoteMode,
            AuthPreferences.DEFAULT_BRIDGE_HTTP_URL
        )

    private val syncPrefs by lazy {
        appContext.getSharedPreferences("anti_gem_sync_prefs", Context.MODE_PRIVATE)
    }

    /**
     * The framed header of this phone bridge's own token: a PC override's token is never sent to it. The
     * token is read from the slot AuthPreferences saves, without constructing another AuthPreferences
     * (whose init would republish global settings). Blank when no phone token is saved.
     */
    fun phoneFramedHeader(): String {
        // a token saved before SecretAtRest is plain text: read() encrypts it in place and returns it unchanged
        val token = SecretAtRest.read(syncPrefs, "security_token")
        if (token.isBlank()) return ""
        return AuthPreferences.buildFramedHeader(token)
    }
}

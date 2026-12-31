package ai.antigem.data.agent.agy

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.i18n.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder

/** `GET /api/agy/web`: a one-time login link to agy's own web UI (through the bridge's proxy), opening a chat. */
data class AgyWebLink(
    val success: Boolean,
    val webEnabled: Boolean,
    /** false: the hub is not running (the link would show an error page) */
    val hubOnline: Boolean,
    val url: String,
    val error: String?
)

/**
 * Browser access to Antigravity's web UI. agy is patched to accept only the app's secret header, which its web page
 * cannot send, so the bridge serves the page through a proxy that adds it, open only to a browser that used a
 * one-time link from here (agy_ide_bridge/pkg/hub/webproxy.go).
 */
object AgyWebAccess {
    private val jsonType = "application/json".toMediaType()

    private val _enabled = MutableStateFlow<Boolean?>(null)
    /** The bridge's setting (null until read). */
    val enabled: StateFlow<Boolean?> = _enabled.asStateFlow()

    private fun base() = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')

    private suspend fun execute(request: Request): JSONObject = withContext(Dispatchers.IO) {
        AgyBridgeService.instance.client.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val isJson = text.trimStart().startsWith("{")
            when {
                r.code == 404 && !isJson -> error(L.agent.agyWebAccess.thisServerIsOlderThanThe)
                !isJson -> error(text.trim().take(200).ifBlank { L.agent.agyWebAccess.theServerAnsweredHttpCode(r.code.toString()) })
                else -> JSONObject(text)
            }
        }
    }

    /** A login link opening chat [cascadeId] (null: the web UI's home). "Off" and "hub not running" are answers, not failures. */
    suspend fun link(cascadeId: String?): Result<AgyWebLink> = runCatching {
        check(AgyHubFeatures.available) { AgyHubFeatures.reason("AGY web access") }
        val q = cascadeId?.takeIf { it.isNotBlank() }?.let { "?cascade=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        val o = execute(Request.Builder().url(base() + "/api/agy/web" + q).get().build())
        val link = AgyWebLink(
            success = o.optBoolean("success"),
            webEnabled = o.optBoolean("web_enabled"),
            hubOnline = o.optBoolean("hub_online", true),
            url = o.optString("url"),
            error = o.optString("error").ifBlank { null }
        )
        _enabled.value = link.webEnabled
        link
    }

    /** Reads the setting. */
    suspend fun refresh(): Result<Boolean> = runCatching {
        check(AgyHubFeatures.available) { AgyHubFeatures.reason("AGY web access") }
        val o = execute(Request.Builder().url(base() + "/api/agy/web/settings").get().build())
        if (!o.optBoolean("success")) error(o.optString("error").ifBlank { "the server did not answer" })
        o.optBoolean("enabled").also { _enabled.value = it }
    }

    /** Turns browser access on or off (off signs every browser out). */
    suspend fun setEnabled(on: Boolean): Result<Boolean> = runCatching {
        check(AgyHubFeatures.available) { AgyHubFeatures.reason("AGY web access") }
        val body = JSONObject().put("enabled", on).toString().toRequestBody(jsonType)
        val o = execute(Request.Builder().url(base() + "/api/agy/web/settings").post(body).build())
        _enabled.value = o.optBoolean("enabled")
        if (!o.optBoolean("success")) error(o.optString("error").ifBlank { "the server did not answer" })
        o.optBoolean("enabled")
    }
}

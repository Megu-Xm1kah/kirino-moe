package ai.antigem.data.agent.opencode

import ai.antigem.domain.model.ModelQuota
import ai.antigem.domain.model.QuotaWindowUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

data class OpenCodeQuotaWindow(
    val remainingFraction: Float,
    val usedPercentage: Float,
    val remainingCredits: Int? = null,
    val resetAtIso: String? = null
)

data class OpenCodeProviderQuotaSnapshot(
    val providerId: String,
    val tier: String? = null,
    val fiveHour: OpenCodeQuotaWindow? = null,
    val weekly: OpenCodeQuotaWindow? = null
) {
    /** Windows shown under the provider section header in OpenCode's model picker. */
    val windows: List<QuotaWindowUi>
        get() = listOfNotNull(
            fiveHour?.let { QuotaWindowUi("5h", it.remainingFraction, resetIso = it.resetAtIso, oneDecimal = true) },
            weekly?.let { QuotaWindowUi("7d", it.remainingFraction, resetIso = it.resetAtIso, oneDecimal = true) }
        )

    /** Plan quota mapped to the chat composer's model pill for [modelId]. */
    fun toModelQuota(modelId: String): ModelQuota? {
        val primary = fiveHour ?: weekly ?: return null
        val pillIsWeekly = fiveHour == null && weekly != null
        return ModelQuota(
            modelId = modelId,
            remainingFraction = fiveHour?.remainingFraction,
            resetTime = fiveHour?.resetAtIso,
            usedPercentage = fiveHour?.let { String.format(Locale.US, "%.1f%%", it.usedPercentage) },
            weeklyRemainingFraction = weekly?.remainingFraction,
            weeklyUsedPercentage = weekly?.let { String.format(Locale.US, "%.1f%%", it.usedPercentage) },
            pillFraction = primary.remainingFraction,
            pillIsWeekly = pillIsWeekly,
            pillOneDecimal = true
        )
    }
}

/** Fetches optional provider quota snapshots (currently `gemini-web`'s `GET /v1/quota`) for OpenCode. */
object OpenCodeProviderQuota {
    const val GEMINI_WEB_PROVIDER_ID = "gemini-web"

    data class EndpointConfig(val providerId: String, val quotaUrl: String, val apiKey: String?)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    /** Strips `//` and `/* ... */` JSONC comments while preserving string literals (including `https://`). */
    internal fun stripJsoncComments(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                out.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
                continue
            }
            if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                i += 2
                while (i < raw.length && raw[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < raw.length && raw[i + 1] == '*') {
                i += 2
                while (i + 1 < raw.length && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                i = (i + 2).coerceAtMost(raw.length)
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** Reads the `gemini-web` provider base URL and resolved API key from OpenCode's user config. */
    fun readGeminiWebEndpoint(homeDir: File): EndpointConfig? {
        val configFile = listOf(
            File(homeDir, ".config/opencode/opencode.jsonc"),
            File(homeDir, ".config/opencode/opencode.json")
        ).firstOrNull { it.isFile && it.canRead() } ?: return null

        val root = runCatching {
            json.parseToJsonElement(stripJsoncComments(configFile.readText())).jsonObject
        }.getOrNull() ?: return null

        val providers = root["providers"] as? JsonObject ?: return null
        val entry = providers[GEMINI_WEB_PROVIDER_ID] as? JsonObject ?: return null
        val settings = entry["settings"] as? JsonObject ?: return null
        val baseUrl = (settings["baseURL"] as? JsonPrimitive)?.contentOrNull?.trim()?.trimEnd('/')
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: return null

        val quotaUrl = if (baseUrl.endsWith("/v1")) "$baseUrl/quota" else "$baseUrl/v1/quota"
        val rawKey = (settings["apiKey"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val resolvedKey = resolveKeyValue(rawKey, homeDir)?.takeIf { it.isNotBlank() }
        return EndpointConfig(GEMINI_WEB_PROVIDER_ID, quotaUrl, resolvedKey)
    }

    internal fun resolveKeyValue(raw: String, homeDir: File): String? {
        if (raw.isBlank()) return null
        if (raw.startsWith("{file:") && raw.endsWith("}")) {
            val pathSpec = raw.removePrefix("{file:").removeSuffix("}").trim()
            val file = when {
                pathSpec.startsWith("~/") -> File(homeDir, pathSpec.removePrefix("~/"))
                pathSpec == "~" -> homeDir
                else -> File(pathSpec)
            }
            return runCatching { file.readText().trim() }.getOrNull()
        }
        return raw
    }

    /** Parses the JSON body of `GET /v1/quota` into a [OpenCodeProviderQuotaSnapshot]. */
    fun parseQuotaResponse(providerId: String, body: String): OpenCodeProviderQuotaSnapshot? {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val tier = (obj["tier"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val fiveHour = parseWindow(obj["five_hour"] as? JsonObject)
        val weekly = parseWindow(obj["weekly"] as? JsonObject)
        if (fiveHour == null && weekly == null) return null
        return OpenCodeProviderQuotaSnapshot(
            providerId = providerId,
            tier = tier,
            fiveHour = fiveHour,
            weekly = weekly
        )
    }

    private fun parseWindow(obj: JsonObject?): OpenCodeQuotaWindow? {
        if (obj == null) return null
        val remaining = (obj["remaining_fraction"] as? JsonPrimitive)?.doubleOrNull?.toFloat()?.coerceIn(0f, 1f)
            ?: return null
        val used = (obj["used_percentage"] as? JsonPrimitive)?.doubleOrNull?.toFloat()
            ?: ((1f - remaining) * 100f)
        val credits = (obj["remaining_credits"] as? JsonPrimitive)?.intOrNull
        val resetAt = (obj["reset_at"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return OpenCodeQuotaWindow(
            remainingFraction = remaining,
            usedPercentage = used.coerceIn(0f, 100f),
            remainingCredits = credits,
            resetAtIso = resetAt
        )
    }

    /** Fetches `gemini-web`'s quota if configured; returns null silently when unconfigured or unreachable. */
    suspend fun fetchGeminiWebQuota(homeDir: File, refresh: Boolean = false): OpenCodeProviderQuotaSnapshot? =
        withContext(Dispatchers.IO) {
            val cfg = readGeminiWebEndpoint(homeDir) ?: return@withContext null
            val url = if (refresh) "${cfg.quotaUrl}?refresh=1" else cfg.quotaUrl
            val req = Request.Builder().url(url).get().apply {
                if (!cfg.apiKey.isNullOrBlank()) header("Authorization", "Bearer ${cfg.apiKey}")
            }.build()
            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    parseQuotaResponse(cfg.providerId, body)
                }
            }.getOrNull()
        }
}

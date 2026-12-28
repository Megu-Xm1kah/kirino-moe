package ai.antigem.data.agent.opencode

import ai.antigem.domain.model.ModelQuota
import ai.antigem.domain.model.QuotaWindowUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
    val weekly: OpenCodeQuotaWindow? = null,
    val balanceText: String? = null
) {
    /** Windows shown under the provider section header in OpenCode's model picker. */
    val windows: List<QuotaWindowUi>
        get() = listOfNotNull(
            fiveHour?.let { QuotaWindowUi("5h", it.remainingFraction, resetIso = it.resetAtIso, oneDecimal = true) },
            weekly?.let { QuotaWindowUi("7d", it.remainingFraction, resetIso = it.resetAtIso, oneDecimal = true) }
        )

    /** Plan quota or USD balance mapped to the chat composer's model pill for [modelId]. */
    fun toModelQuota(modelId: String): ModelQuota? {
        if (balanceText != null && fiveHour == null && weekly == null) {
            return ModelQuota(
                modelId = modelId,
                pillTextOverride = balanceText
            )
        }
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
            pillOneDecimal = true,
            pillTextOverride = balanceText
        )
    }
}

/** Fetches optional provider quota and USD balance snapshots for OpenCode providers. */
object OpenCodeProviderQuota {
    const val GEMINI_WEB_PROVIDER_ID = "gemini-web"
    const val CHATGPT_WEB_PROVIDER_ID = "chatgpt-web"
    val WEB_QUOTA_PROVIDER_IDS = setOf(GEMINI_WEB_PROVIDER_ID, CHATGPT_WEB_PROVIDER_ID)

    data class EndpointConfig(val providerId: String, val quotaUrl: String, val apiKey: String?)
    data class ProviderEndpoint(
        val providerId: String, val baseUrl: String, val apiKey: String,
        val bridgeHeaders: Map<String, String> = emptyMap()
    )

    private const val CACHE_TTL_MS = 60_000L
    private val lastFetchMs = AtomicLong(0L)
    @Volatile private var cachedSnapshots: Map<String, OpenCodeProviderQuotaSnapshot> = emptyMap()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val emptyJsonBody = "{}".toRequestBody("application/json".toMediaType())
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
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

    /** Reads all configured providers with a baseURL and resolved API key from OpenCode's user config. */
    fun readAllEndpoints(homeDir: File): List<ProviderEndpoint> {
        val configFile = listOf(
            File(homeDir, ".config/opencode/opencode.jsonc"),
            File(homeDir, ".config/opencode/opencode.json")
        ).firstOrNull { it.isFile && it.canRead() } ?: return emptyList()

        val root = runCatching {
            json.parseToJsonElement(stripJsoncComments(configFile.readText())).jsonObject
        }.getOrNull() ?: return emptyList()

        val providers = root["providers"] as? JsonObject ?: return emptyList()
        val originals by lazy {
            runCatching {
                val file = File(homeDir, ".config/privacy-gateway/originals.json")
                json.parseToJsonElement(file.readText()).jsonObject
            }.getOrNull()
        }
        return providers.entries.mapNotNull { (pid, element) ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val settings = (entry["settings"] as? JsonObject) ?: (entry["options"] as? JsonObject) ?: return@mapNotNull null
            val configured = ((settings["baseURL"] ?: settings["baseUrl"] ?: settings["base_url"]) as? JsonPrimitive)
                ?.contentOrNull?.trim() ?: return@mapNotNull null
            val source = if (configured.startsWith("http://127.0.0.1:8787/") ||
                configured.startsWith("http://localhost:8787/")) {
                val slug = configured.substringAfter(":8787/").substringBefore('/').substringBefore('?')
                (originals?.get(pid) as? JsonObject) ?: (originals?.get(slug) as? JsonObject) ?: settings
            } else settings
            val baseUrl = ((source["baseURL"] ?: source["baseUrl"] ?: source["base_url"]) as? JsonPrimitive)
                ?.contentOrNull?.trim()?.trimEnd('/')
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return@mapNotNull null
            val rawKey = ((source["apiKey"] ?: source["api_key"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val resolvedKey = resolveKeyValue(rawKey, homeDir)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val url = baseUrl.toHttpUrlOrNull() ?: return@mapNotNull null
            val headers = mutableMapOf<String, String>()
            if (url.host in setOf("127.0.0.1", "localhost", "::1") &&
                (url.encodedPath == "/api/gemini-web" || url.encodedPath.startsWith("/api/gemini-web/"))) {
                val token = runCatching {
                    File(homeDir, ".antigem_bridge/csrf_token.txt").readText().trim()
                }.getOrNull()?.takeIf { it.length == 12 }
                (settings["headers"] as? JsonObject)?.forEach { (name, value) ->
                    val framed = name.startsWith("x-ag", true) && name.endsWith("_9qx", true)
                    if (!name.equals("Authorization", true) && (!framed || token == null)) {
                        (value as? JsonPrimitive)?.contentOrNull?.let { headers[name] = it }
                    }
                }
                if (token != null) headers["x-ag${token}_9qx"] = "1"
            }
            ProviderEndpoint(pid, baseUrl, resolvedKey, headers)
        }
    }

    /** Reads the `gemini-web` provider base URL and resolved API key from OpenCode's user config. */
    fun readGeminiWebEndpoint(homeDir: File): EndpointConfig? {
        val ep = readAllEndpoints(homeDir).firstOrNull { it.providerId == GEMINI_WEB_PROVIDER_ID } ?: return null
        val quotaUrl = if (ep.baseUrl.endsWith("/v1")) "${ep.baseUrl}/quota" else "${ep.baseUrl}/v1/quota"
        return EndpointConfig(GEMINI_WEB_PROVIDER_ID, quotaUrl, ep.apiKey)
    }

    internal fun resolveKeyValue(raw: String, homeDir: File): String? {
        if (raw.isBlank()) return null
        if (raw.startsWith("{env:") && raw.endsWith("}")) {
            return System.getenv(raw.removePrefix("{env:").removeSuffix("}").trim())?.trim()
        }
        if (raw.startsWith("{file:") && raw.endsWith("}")) {
            val pathSpec = raw.removePrefix("{file:").removeSuffix("}").trim()
            val file = when {
                pathSpec.startsWith("~/") -> File(homeDir, pathSpec.removePrefix("~/"))
                pathSpec == "~" -> homeDir
                else -> File(pathSpec)
            }
            return runCatching {
                val target = file.canonicalFile
                val home = homeDir.canonicalFile
                val bridge = File(homeDir, ".antigem_bridge").canonicalFile
                if (!target.startsWith(home) || target.startsWith(bridge) || !target.isFile) {
                    return@runCatching null
                }
                target.readText().trim()
            }.getOrNull()
        }
        return raw
    }

    internal fun formatUsd(amount: Double): String = String.format(Locale.US, "$%.2f", amount.coerceAtLeast(0.0))

    /** Parses the JSON body of `GET /v1/quota` (Gemini Web) into a [OpenCodeProviderQuotaSnapshot]. */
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

    /** Parses provider-specific balance JSON responses into a USD (or currency) balance snapshot. */
    fun parseBalanceResponse(providerId: String, body: String, centsScale: Boolean = false): OpenCodeProviderQuotaSnapshot? {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null

        // Sail: {"object":"usage.summary","balance":368.76,...} (fractional USD cents)
        // CoralBricks: {"object":"credits","currency":"USD","balance":9.85}
        (obj["balance"] as? JsonPrimitive)?.doubleOrNull?.let { bal ->
            val usd = if (centsScale) bal / 100.0 else bal
            return OpenCodeProviderQuotaSnapshot(providerId = providerId, balanceText = formatUsd(usd))
        }

        // Apinex: {"object":"balance","balance_usd":0,...}
        (obj["balance_usd"] as? JsonPrimitive)?.doubleOrNull?.let { usd ->
            return OpenCodeProviderQuotaSnapshot(providerId = providerId, balanceText = formatUsd(usd))
        }

        // NanoGPT: {"usd_balance":"1.23"} or {"usd_balance":1.23}
        (obj["usd_balance"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { usd ->
            return OpenCodeProviderQuotaSnapshot(providerId = providerId, balanceText = formatUsd(usd))
        }

        // OpenRouter / Voight / RunComputer: {"data":{"total_credits":10,"total_usage":2,"currency":"USD"}}
        (obj["data"] as? JsonObject)?.let { data ->
            val total = (data["total_credits"] as? JsonPrimitive)?.doubleOrNull
            val used = (data["total_usage"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            if (total != null) {
                val rem = (total - used).coerceAtLeast(0.0)
                val currency = (data["currency"] as? JsonPrimitive)?.contentOrNull?.uppercase(Locale.US)
                val text = if (currency == null || currency == "USD") formatUsd(rem) else "$currency ${String.format(Locale.US, "%.0f", rem)}"
                return OpenCodeProviderQuotaSnapshot(providerId = providerId, balanceText = text)
            }
        }

        // One-API / FlyRouter: {"hard_limit_usd":...} (skip synthetic 1e8 unlimited placeholder)
        (obj["hard_limit_usd"] as? JsonPrimitive)?.doubleOrNull?.let { limit ->
            if (limit in 0.0..999_999.0) {
                return OpenCodeProviderQuotaSnapshot(providerId = providerId, balanceText = formatUsd(limit))
            }
        }

        return null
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

    private fun originOf(baseUrl: String): String {
        val idx = baseUrl.indexOf("://")
        if (idx < 0) return baseUrl
        val slash = baseUrl.indexOf('/', idx + 3)
        return if (slash < 0) baseUrl else baseUrl.substring(0, slash)
    }

    private fun fetchOne(ep: ProviderEndpoint, refresh: Boolean): OpenCodeProviderQuotaSnapshot? {
        val host = runCatching { java.net.URI(ep.baseUrl).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        val origin = originOf(ep.baseUrl)
        val v1Base = if (ep.baseUrl.endsWith("/v1")) ep.baseUrl else "${ep.baseUrl}/v1"

        return when {
            ep.providerId in WEB_QUOTA_PROVIDER_IDS -> {
                val url = if (refresh) "$v1Base/quota?refresh=1" else "$v1Base/quota"
                getJson(url, ep.apiKey, ep.bridgeHeaders)?.let { parseQuotaResponse(ep.providerId, it) }
            }
            host == "sailresearch.com" || host.endsWith(".sailresearch.com") -> {
                getJson("$origin/v2/usage/summary?range=30d", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it, centsScale = true) }
            }
            host == "coralbricks.ai" || host.endsWith(".coralbricks.ai") -> {
                getJson("$v1Base/quota", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            host.startsWith("apinex.") || ".apinex." in host -> {
                getJson("$v1Base/balance", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            host.startsWith("voight.") || ".voight." in host || host.startsWith("runcomputer.") || ".runcomputer." in host -> {
                getJson("$v1Base/credits", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            host == "openrouter.ai" || host.endsWith(".openrouter.ai") -> {
                getJson("$origin/api/v1/credits", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            host == "nano-gpt.com" || host.endsWith(".nano-gpt.com") -> {
                postJson("$origin/api/check-balance", ep.apiKey, headerName = "x-api-key")
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            host.startsWith("flyrouter.") || ".flyrouter." in host -> {
                getJson("$v1Base/dashboard/billing/subscription", ep.apiKey)
                    ?.let { parseBalanceResponse(ep.providerId, it) }
            }
            else -> null
        }
    }

    private fun getJson(url: String, apiKey: String, headers: Map<String, String> = emptyMap()): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            res.body?.string()
        }
    }.getOrNull()

    private fun postJson(url: String, apiKey: String, headerName: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header(headerName, apiKey)
            .post(emptyJsonBody)
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            res.body?.string()
        }
    }.getOrNull()

    /** Fetches quotas/balances for all supported providers in parallel (60s cache unless [refresh] is true). */
    suspend fun fetchAllProviderQuotas(homeDir: File, refresh: Boolean = false): Map<String, OpenCodeProviderQuotaSnapshot> {
        val now = System.currentTimeMillis()
        return withContext(Dispatchers.IO) {
            val endpoints = readAllEndpoints(homeDir)
            val activeIds = endpoints.map { it.providerId }.toSet()
            cachedSnapshots = cachedSnapshots.filterKeys { it in activeIds }
            if (activeIds.isEmpty() || (!refresh && cachedSnapshots.isNotEmpty() && now - lastFetchMs.get() < CACHE_TTL_MS)) {
                return@withContext cachedSnapshots
            }
            val results = coroutineScope {
                endpoints.map { ep -> async { fetchOne(ep, refresh) } }.awaitAll()
            }.filterNotNull().associateBy { it.providerId }
            cachedSnapshots = cachedSnapshots.filterKeys { it in activeIds } + results
            if (results.isNotEmpty()) {
                lastFetchMs.set(System.currentTimeMillis())
            }
            cachedSnapshots
        }
    }

    suspend fun fetchGeminiWebQuota(homeDir: File, refresh: Boolean = false): OpenCodeProviderQuotaSnapshot? =
        withContext(Dispatchers.IO) {
            val ep = readAllEndpoints(homeDir).firstOrNull { it.providerId == GEMINI_WEB_PROVIDER_ID }
                ?: return@withContext null
            fetchOne(ep, refresh)
        }
}

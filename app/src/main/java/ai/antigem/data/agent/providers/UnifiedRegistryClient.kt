package ai.antigem.data.agent.providers

import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.fxIsPhoneHost
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** The bridge refused or could not answer a registry call; [message] is safe to show and never holds a key. */
class UnifiedRegistryException(message: String) : Exception(message)

/** One provider as `GET /api/providers` returns it: never a key, only whether one is configured. */
@Serializable
data class UnifiedProvider(
    val id: String,
    val label: String = "",
    @SerialName("base_url") val baseUrl: String = "",
    val models: List<String> = emptyList(),
    @SerialName("has_key") val hasKey: Boolean = false
)

/** One ACP harness as `GET /api/acp/harnesses` returns it: no command, args or env names. */
@Serializable
data class UnifiedHarness(
    val id: String,
    val name: String = "",
    val installed: Boolean = false
)

/**
 * One provider to write with `POST /api/providers`. [apiKey] is sent once and never kept: the client does
 * not store it, log it or return it, and a blank one leaves the stored key alone (the registry keeps it
 * while the base URL is unchanged).
 */
data class UnifiedProviderDraft(
    val id: String,
    val label: String = "",
    val baseUrl: String,
    val models: List<String> = emptyList(),
    val apiKey: String = ""
)

@Serializable
private data class UnifiedProviderPayload(
    val id: String,
    val label: String = "",
    @SerialName("base_url") val baseUrl: String,
    val models: List<String> = emptyList(),
    @SerialName("api_key") val apiKey: String? = null
)

@Serializable
private data class ProvidersAnswer(
    val success: Boolean = false,
    val providers: List<UnifiedProvider> = emptyList(),
    val provider: UnifiedProvider? = null,
    val error: String? = null
)

@Serializable
private data class HarnessesAnswer(
    val success: Boolean = false,
    val harnesses: List<UnifiedHarness> = emptyList(),
    val error: String? = null
)

@Serializable
private data class ActionAnswer(val success: Boolean = false, val error: String? = null)

internal val UnifiedJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
    isLenient = true
}

/** The bridge's own error text of an answer, or null. Only the `error` field is read, never the body. */
internal fun unifiedBridgeError(body: String): String? =
    runCatching { UnifiedJson.parseToJsonElement(body) }.getOrNull()
        ?.let { (it as? JsonObject)?.get("error") }
        ?.let { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.isNotBlank() }

internal fun parseUnifiedProviders(body: String): List<UnifiedProvider> {
    val answer = runCatching { UnifiedJson.decodeFromString<ProvidersAnswer>(body) }.getOrElse {
        throw UnifiedRegistryException("The bridge sent an unreadable provider list")
    }
    if (!answer.success) {
        throw UnifiedRegistryException(answer.error?.takeIf { it.isNotBlank() } ?: "The bridge sent no provider list")
    }
    return answer.providers
}

internal fun parseUnifiedProvider(body: String): UnifiedProvider {
    val answer = runCatching { UnifiedJson.decodeFromString<ProvidersAnswer>(body) }.getOrElse {
        throw UnifiedRegistryException("The bridge sent an unreadable provider answer")
    }
    if (!answer.success) {
        throw UnifiedRegistryException(answer.error?.takeIf { it.isNotBlank() } ?: "The bridge saved no provider")
    }
    return answer.provider ?: throw UnifiedRegistryException("The bridge saved no provider")
}

internal fun parseUnifiedHarnesses(body: String): List<UnifiedHarness> {
    val answer = runCatching { UnifiedJson.decodeFromString<HarnessesAnswer>(body) }.getOrElse {
        throw UnifiedRegistryException("The bridge sent an unreadable harness list")
    }
    if (!answer.success) {
        throw UnifiedRegistryException(answer.error?.takeIf { it.isNotBlank() } ?: "The bridge sent no harness list")
    }
    return answer.harnesses
}

internal fun parseUnifiedAction(body: String) {
    val answer = runCatching { UnifiedJson.decodeFromString<ActionAnswer>(body) }.getOrElse {
        throw UnifiedRegistryException("The bridge sent an unreadable answer")
    }
    if (!answer.success) {
        throw UnifiedRegistryException(answer.error?.takeIf { it.isNotBlank() } ?: "The bridge did not confirm the change")
    }
}

/** The id shape the registry accepts: 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit. */
internal val UNIFIED_PROVIDER_ID = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

/**
 * Whether two base URLs name the same endpoint, mirroring `sameEndpoint` in `registry.go`: the same scheme,
 * host (with port) and escaped path. The registry keeps a saved key only for the same endpoint, so a changed
 * URL means the key is dropped unless a new one is sent.
 */
internal fun unifiedSameEndpoint(a: String, b: String): Boolean {
    val ua = runCatching { java.net.URI(a.trim()) }.getOrNull()
    val ub = runCatching { java.net.URI(b.trim()) }.getOrNull()
    if (ua == null || ub == null) return a.trim() == b.trim()
    return ua.scheme == ub.scheme && ua.authority == ub.authority && ua.rawPath == ub.rawPath
}

/**
 * Light client-side check mirroring `registry.go`: the id shape, and a base URL that is https anywhere or
 * plain http only on loopback, with no credentials, query or fragment. Null when the draft is fine.
 */
internal fun unifiedProviderError(draft: UnifiedProviderDraft): String? {
    if (!UNIFIED_PROVIDER_ID.matches(draft.id.trim())) {
        return "Use 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit."
    }
    if (draft.label.contains('\u0000')) return "The label contains an invalid character."
    val raw = draft.baseUrl.trim()
    if (raw.isEmpty()) return "Base URL is required."
    val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return "Base URL is not a valid URL."
    val scheme = uri.scheme?.lowercase().orEmpty()
    val host = uri.host?.lowercase().orEmpty()
    if (host.isEmpty()) return "Base URL needs a host."
    if (uri.userInfo != null) return "Base URL must not embed credentials."
    if (uri.rawQuery != null || uri.rawFragment != null) return "Base URL must not contain a query or a fragment."
    if (scheme != "https" && !(scheme == "http" && (host == "127.0.0.1" || host == "localhost"))) {
        return "Use https://, or http://127.0.0.1 / http://localhost."
    }
    if (draft.models.any { it.contains('\u0000') }) return "A model name contains an invalid character."
    return null
}

/**
 * The Stage 2 unified registry on the bridge: `GET`/`POST`/`DELETE /api/providers` and
 * `GET /api/acp/harnesses`, authenticated exactly like the fx ACP socket (this phone's framed header, or
 * the Box's bearer token) over the shared Cloud HTTP pool.
 *
 * No API key is ever logged: request bodies are never printed, and a POST's key lives only in the local
 * request string until it is sent.
 */
class UnifiedRegistryClient(private val prefs: FxPreferences) {

    private val http: OkHttpClient = CloudHttpPool.client(15L, 30L, 30L).newBuilder()
        // a redirect is never followed with the bridge's credential attached
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun listProviders(): Result<List<UnifiedProvider>> = call {
        parseUnifiedProviders(request("GET", "/api/providers"))
    }

    suspend fun upsertProvider(draft: UnifiedProviderDraft): Result<UnifiedProvider> = call {
        unifiedProviderError(draft)?.let { throw UnifiedRegistryException(it) }
        val payload = UnifiedProviderPayload(
            id = draft.id.trim(),
            label = draft.label.trim(),
            baseUrl = draft.baseUrl.trim(),
            models = draft.models.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            // blank: omitted, so the registry keeps the stored key while the endpoint is unchanged
            apiKey = draft.apiKey.takeIf { it.isNotBlank() }
        )
        parseUnifiedProvider(request("POST", "/api/providers", body = UnifiedJson.encodeToString(payload)))
    }

    suspend fun deleteProvider(id: String): Result<Unit> = call {
        val clean = id.trim()
        if (!UNIFIED_PROVIDER_ID.matches(clean)) throw UnifiedRegistryException("Invalid provider id.")
        // serveDelete takes the id as ?id=<id>, never a path segment
        parseUnifiedAction(request("DELETE", "/api/providers", query = listOf("id" to clean)))
    }

    suspend fun listHarnesses(): Result<List<UnifiedHarness>> = call {
        parseUnifiedHarnesses(request("GET", "/api/acp/harnesses"))
    }

    private suspend fun <T> call(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: kotlinx.coroutines.CancellationException) {
            // a cancelled load is not an error to show: let the caller's job die
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun request(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        body: String? = null
    ): String {
        // one snapshot: URL and token always belong to the same machine
        val (bridgeUrl, bridgeToken) = prefs.bridgeTarget()
        val base = bridgeUrl.toHttpUrlOrNull()
            ?: throw UnifiedRegistryException("The bridge is not configured: set the server URL and token in Settings.")
        val url = dshRemoteUrl(base, path, query)
        val builder = Request.Builder().url(url)
            .method(method, body?.toRequestBody(JSON_MEDIA_TYPE))
        // never the other machine's credential
        val framed = if (prefs.remote || !fxIsPhoneHost(base.host)) "" else prefs.phoneFramedHeader()
        if (prefs.remote) {
            dshApplyAuth(builder, base, bridgeToken)
        } else if (framed.isNotBlank()) {
            builder.header(framed, "true")
        }
        val call = http.newCall(builder.build())
        return suspendCancellableCoroutine { continuation ->
            // cancelling the screen's job also aborts the request instead of letting it finish unobserved
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) {
                call.cancel()
                return@suspendCancellableCoroutine
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!continuation.isActive) return
                        val text = try {
                            it.body?.string().orEmpty()
                        } catch (e: Throwable) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                            return
                        }
                        if (!it.isSuccessful) {
                            continuation.resumeWithException(
                                UnifiedRegistryException(unifiedBridgeError(text) ?: "The bridge answered HTTP ${it.code}")
                            )
                        } else {
                            continuation.resume(text)
                        }
                    }
                }
            })
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

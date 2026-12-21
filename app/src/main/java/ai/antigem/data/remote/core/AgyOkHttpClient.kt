package ai.antigem.data.remote.core

import ai.antigem.data.preferences.AuthPreferences
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shared singleton OkHttpClient provider for gRPC-Web and Wire transport.
 * Configured with high multiplexing dispatcher, connection pooling, timeouts, and dynamic CSRF token evaluation.
 */
object AgyOkHttpClient {
    // how long a request waits for the hub's CSRF token when the hub is starting / just came up
    private const val CSRF_WAIT_MS = 10_000L

    @Volatile
    private var cached: Pair<String, OkHttpClient>? = null

    /**
     * The client for the current hub URL. Protocol, ping interval and interceptors are read from that URL, so a hub
     * switch (another PC, local ↔ remote) builds a new client instead of keeping the first URL's config forever.
     */
    val client: OkHttpClient
        get() {
            val hubUrl = AuthPreferences.currentHubUrl
            cached?.let { (url, client) -> if (url == hubUrl) return client }
            synchronized(this) {
                cached?.let { (url, client) -> if (url == hubUrl) return client }
                val built = buildClient(hubUrl)
                // the old hub's idle connections are useless now; calls still running keep theirs until they end
                cached?.second?.let { old -> runCatching { old.connectionPool.evictAll() } }
                cached = hubUrl to built
                return built
            }
        }

    private fun buildClient(hubUrl: String): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 256
            maxRequestsPerHost = 256
        }
        val connectionPool = ConnectionPool(32, 5, TimeUnit.MINUTES)

        // A hub on this phone (or an http:// address) speaks HTTP/2 without TLS ("prior knowledge"). A hub behind
        // nginx/Apache on https:// negotiates HTTP/2 through TLS (ALPN) like any web server, so it needs the
        // normal protocol list. OkHttp does not allow mixing the two.
        val hubIsTls = hubUrl.startsWith("https://", ignoreCase = true)
        val hubIsRemote = !AuthPreferences.isLoopbackHost(AuthPreferences.hostOf(hubUrl))

        val builder = OkHttpClient.Builder().proxySelector(ai.antigem.data.remote.core.LocalDirectProxySelector)
            .dispatcher(dispatcher)
            .connectionPool(connectionPool)
            .protocols(
                if (hubIsTls) listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1)
                else listOf(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE)
            )
            // keeps the long gRPC streams alive across NATs, proxies and mobile networks
            .pingInterval(if (hubIsRemote) 25 else 0, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // Indefinite read timeout for streaming
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

        if (ai.antigem.data.remote.inspector.NetworkInspectorManager.isEnabled) {
            builder.addInterceptor(ai.antigem.data.remote.inspector.NetworkInspectorInterceptor("AGY Daemon (gRPC)"))
        }

        return builder.addInterceptor { chain ->
            val requestHubUrl = AuthPreferences.currentHubUrl
            val token = resolveCsrfToken()

            val requestBuilder = chain.request().newBuilder()
                .header("User-Agent", "antiGem-Android-Native")
                .header("X-Grpc-Web", "1")
                .header(AuthPreferences.currentFramedHeader, token.ifBlank { "true" })
            // Connect to PC: VS Code runs the standard agy (not patched like this app's), which reads the usual header
            if (AuthPreferences.pcOverride != null && token.isNotBlank()) requestBuilder.header("x-codeium-csrf-token", token)
            AuthPreferences.edgeHeader()?.let { (n, v) -> requestBuilder.header(n, v) }
            val request = requestBuilder.build()

            val response = chain.proceed(request)

            // Check for CSRF expiry (HTTP 401/403 or gRPC status 16 UNAUTHENTICATED)
            val isCsrfError = response.code == 401 || response.code == 403 || response.header("grpc-status") == "16"
            if (isCsrfError) {
                AgyCsrfManager.instance.notifyCsrfExpired(hubUrl, chain.request().url.encodedPath, usedToken = token)
            }

            response
        }.build()
    }

    private val csrfLock = Any()

    /** The token resolution in flight, shared by every request waiting at the same time (one status call, not N). */
    private var csrfPending: kotlinx.coroutines.CompletableDeferred<String>? = null

    /**
     * The hub's CSRF token for a request (blocking: call it off the main thread). Shared by the gRPC requests above and
     * the calls over the hub's WebSocket (hubws), which carry it inside each call instead of as an HTTP header.
     */
    fun resolveCsrfToken(): String {
        AgyCsrfManager.instance.token.let { if (it.isNotBlank()) return it }
        val pending: kotlinx.coroutines.CompletableDeferred<String>
        val leader: Boolean
        synchronized(csrfLock) {
            val current = csrfPending
            if (current != null && !current.isCompleted) {
                pending = current
                leader = false
            } else {
                pending = kotlinx.coroutines.CompletableDeferred()
                csrfPending = pending
                leader = true
            }
        }
        if (!leader) {
            // the same answer as the leader: no second status round trip and no second 10 s wait
            return try {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(CSRF_WAIT_MS + 20_000L) { pending.await() }
                } ?: AgyCsrfManager.instance.token
            } catch (_: Exception) {
                AgyCsrfManager.instance.token
            }
        }
        var token = ""
        try {
            token = resolveCsrfTokenOnce()
        } finally {
            pending.complete(token)
        }
        return token
    }

    private fun resolveCsrfTokenOnce(): String {
        var token = AgyCsrfManager.instance.token
        if (token.isBlank()) {
            try {
                val status = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                    ai.antigem.data.remote.AgyBridgeService.instance.fetchServerStatus(AuthPreferences.currentBridgeHttpUrl)
                }
                if (!status?.csrfToken.isNullOrBlank()) {
                    token = status.csrfToken
                }
            } catch (_: Exception) {}
        }
        if (token.isBlank()) {
            // App launch: the hub is (nearly) up but its token has not arrived yet. Sending without it is
            // always rejected (the CSRF errors shown at launch), so wait a moment for it instead. Not when
            // the hub is down or failed: then the request fails right away as before.
            val hubState = ai.antigem.data.remote.AgyBridgeService.instance.hubStatus.value.status
            if (hubState == "starting" || hubState == "online" || hubState == "idle") {
                token = try {
                    kotlinx.coroutines.runBlocking { AgyCsrfManager.instance.awaitToken(CSRF_WAIT_MS) }
                } catch (_: Exception) { "" }
            }
        }
        return token
    }
}

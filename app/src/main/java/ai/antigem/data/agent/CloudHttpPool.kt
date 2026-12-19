package ai.antigem.data.agent

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * The one connection pool and dispatcher every Cloud request shares: DSH, remote AGY, and the Box's
 * OpenCode and Codex clients all derive their [OkHttpClient] from here, so a TCP/TLS connection (and
 * an HTTP/2 route) opened for one harness is reused by the next instead of redialed per client.
 *
 * Each derived client keeps its own timeouts; the pool ([IDLE_CONNECTIONS] idle connections, kept
 * [KEEP_ALIVE_MINUTES] minutes) and the dispatcher are the same instances for all of them.
 */
object CloudHttpPool {
    private const val IDLE_CONNECTIONS = 8
    private const val KEEP_ALIVE_MINUTES = 5L

    /** Shared by every derived client: connections stay open across harnesses and chats. */
    private val connectionPool = ConnectionPool(IDLE_CONNECTIONS, KEEP_ALIVE_MINUTES, TimeUnit.MINUTES)

    /** Shared by every derived client: one thread pool and one set of per-host limits. */
    private val dispatcher = Dispatcher()

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(connectionPool)
            .dispatcher(dispatcher)
            .build()
    }

    /** A Cloud HTTP client with these timeouts (seconds), on the shared pool and dispatcher. */
    fun client(connectTimeoutSec: Long, readTimeoutSec: Long, writeTimeoutSec: Long): OkHttpClient =
        base.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .build()

    /**
     * A Cloud WebSocket client (for the bridge's event sockets), on the same shared pool: the ping
     * keeps the tunnel alive and the connect timeout bounds a cold box.
     */
    fun webSocketClient(connectTimeoutSec: Long = 15, pingIntervalSec: Long = 20): OkHttpClient =
        base.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .pingInterval(pingIntervalSec, TimeUnit.SECONDS)
            .build()
}

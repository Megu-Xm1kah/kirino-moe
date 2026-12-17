package ai.antigem.ui.cloud

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ai.antigem.data.box.BoxRegistry
import java.util.concurrent.Executors

/** In-process desktop sessions shared by the setup/viewer Recents windows, plus ticket-lifetime constants. */


enum class CloudViewerState { Idle, Starting, Ready, Failed }

/**
 * Owns one provider's local server for as long as its session runs, shared in-process by the
 * setup and viewer windows (all activities run in the `:clouddesktop` process). InstaBox has
 * one holder per box ([CloudDesktopSessions]) and Colab its own, so several desktops can run
 * side by side in separate Recents windows. Opening runs on a background thread; closing is immediate (the
 * server's close only closes sockets and workers, it does not wait for a start). The UI only
 * sees [state], [baseUrl] and [error]. [stop] alone never closes the viewer window (the
 * viewer's own ticket renewal stops and restarts); [stopAndCloseViewer] also finishes it via
 * the callback registered with [registerViewer].
 */
open class CloudDesktopSessionHolder(
    private val threadName: String,
    private val buildServer: (Context) -> CloudDesktopServer
) {
    var state by mutableStateOf(CloudViewerState.Idle)
        private set
    var baseUrl by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** SystemClock.elapsedRealtime() when the current server became ready; 0 while none runs. */
    var startedAtElapsed by mutableStateOf(0L)
        private set

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }
    private var generation = 0
    private var server: CloudDesktopServer? = null
    private val viewerFinishes = mutableSetOf<() -> Unit>()

    /** Registers the viewer window's finish callback; unregistered in its onDestroy. */
    fun registerViewer(finish: () -> Unit) {
        synchronized(lock) { viewerFinishes.add(finish) }
    }

    fun unregisterViewer(finish: () -> Unit) {
        synchronized(lock) { viewerFinishes.remove(finish) }
    }

    /** Optional setup-side sink for backend build/repair progress (worker → main thread). */
    @Volatile
    var backendProgressCallback: ((String) -> Unit)? = null

    fun currentGeneration(): Int = synchronized(lock) { generation }

    /**
     * Forwards one backend progress line captured during connection [generation] to the UI,
     * but only while that generation is still current — checked both before posting and
     * again inside the main-thread callback, so late progress from a stopped/superseded
     * connection can never resurrect connecting/busy state in setup.
     */
    fun publishBackendProgress(generation: Int, message: String) {
        if (!isCurrent(generation)) return
        val callback = backendProgressCallback ?: return
        main.post {
            if (!isCurrent(generation)) return@post
            runCatching { callback(message) }
        }
    }

    fun start(context: Context) {
        if (state == CloudViewerState.Starting || state == CloudViewerState.Ready) return
        val app = context.applicationContext
        val generation = synchronized(lock) { ++this.generation }
        state = CloudViewerState.Starting
        error = null
        baseUrl = null
        startedAtElapsed = 0L
        worker.execute { open(app, generation) }
    }

    private fun isCurrent(generation: Int): Boolean =
        synchronized(lock) { this.generation == generation }

    private fun open(app: Context, generation: Int) {
        // stop() may have cancelled this before it started: do not even build a server.
        if (!isCurrent(generation)) return
        val created = runCatching { buildServer(app) }.getOrElse { e ->
            publish(generation) {
                error = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not start the desktop connection."
                state = CloudViewerState.Failed
            }
            return
        }

        val kept = synchronized(lock) {
            if (this.generation == generation) {
                server = created
                true
            } else {
                false
            }
        }
        if (!kept || !isCurrent(generation)) {
            runCatching { created.close() }
            return
        }

        try {
            val url = created.start()
            publish(generation) {
                baseUrl = url
                startedAtElapsed = SystemClock.elapsedRealtime()
                state = CloudViewerState.Ready
            }
        } catch (e: Throwable) {
            synchronized(lock) { if (server === created) server = null }
            runCatching { created.close() }
            publish(generation) {
                error = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not start the desktop connection."
                state = CloudViewerState.Failed
            }
        }
    }

    /**
     * Ends the session. The server is closed right here (its close only closes sockets and
     * workers, it does not wait for a start); the UI thread is not blocked by it.
     */
    fun stop() {
        val running = synchronized(lock) {
            generation++
            server.also { server = null }
        }
        baseUrl = null
        error = null
        startedAtElapsed = 0L
        state = CloudViewerState.Idle
        runCatching { running?.close() }
    }

    /** Stops the session and finishes the viewer window if it is open (End desktop, Power off). */
    fun stopAndCloseViewer() {
        stop()
        val finishes = synchronized(lock) { viewerFinishes.toList() }
        finishes.forEach { runCatching { it() } }
    }

    private fun publish(generation: Int, block: () -> Unit) {
        main.post {
            val current = synchronized(lock) { this.generation == generation }
            if (current) block()
        }
    }
}

/**
 * The InstaBox sessions: one holder per box, so two boxes can each keep a desktop running
 * (each in its own Recents task) without sharing a local server.
 */
object CloudDesktopSessions {
    private val holders = mutableMapOf<String, CloudDesktopSessionHolder>()

    /** The session holder for [boxId], created on first use. */
    fun holder(boxId: String): CloudDesktopSessionHolder {
        val id = boxId.trim().ifEmpty { CloudDesktopPrefs.DEFAULT_MACHINE }
        return synchronized(holders) {
            holders.getOrPut(id) {
                CloudDesktopSessionHolder("cloud-desktop-instabox-$id") { app ->
                    instaBoxServer(app, id)
                }
            }
        }
    }

    /** The active box's holder: what the setup screen shows and controls. */
    fun activeHolder(context: Context): CloudDesktopSessionHolder =
        holder(BoxRegistry.of(context).activeId.value)
}

/** The InstaBox backend for [boxId]: that box's machine and its own encrypted key. */
private fun instaBoxServer(app: Context, boxId: String): CloudDesktopServer {
    val registry = BoxRegistry.of(app)
    val box = registry.boxes.value.firstOrNull { it.id == boxId }
    val machine = box?.instaboxMachine?.trim()?.takeIf { it.isNotEmpty() }
        // No boxes at all: the old single-box slots are the fallback the registry documents.
        ?: if (registry.boxes.value.isEmpty()) CloudDesktopPrefs.machine(app)
        else CloudDesktopPrefs.DEFAULT_MACHINE
    val key = registry.loadInstaBoxKey(boxId)
        ?: if (registry.boxes.value.isEmpty()) CloudDesktopPrefs.loadKey(app) else null
        ?: throw IllegalStateException("The saved private key can't be read. Enter it again in Settings.")
    return CloudDesktopServer(app, CloudDesktopBackend.InstaBox(machine, key))
}

/**
 * The setup screen's InstaBox session: the active box's holder. The setup code has always
 * called this object, so it stays as a thin facade over the per-box holders; [bind] points
 * it at the active box (CloudDesktopActivity calls it before showing setup and on resume).
 */
object CloudDesktopSessionManager {
    private var bound by mutableStateOf<CloudDesktopSessionHolder?>(null)

    private val holder: CloudDesktopSessionHolder
        get() = bound ?: CloudDesktopSessions.holder(CloudDesktopPrefs.DEFAULT_MACHINE)

    /** Points setup at the active box's session and returns that holder. */
    fun bind(context: Context): CloudDesktopSessionHolder {
        val next = CloudDesktopSessions.activeHolder(context)
        if (bound !== next) bound = next
        return next
    }

    val state: CloudViewerState get() = holder.state
    val baseUrl: String? get() = holder.baseUrl
    val error: String? get() = holder.error
    val startedAtElapsed: Long get() = holder.startedAtElapsed

    var backendProgressCallback: ((String) -> Unit)?
        get() = holder.backendProgressCallback
        set(value) { holder.backendProgressCallback = value }

    fun start(context: Context) = holder.start(context)
    fun stop() = holder.stop()
    fun stopAndCloseViewer() = holder.stopAndCloseViewer()
    fun registerViewer(finish: () -> Unit) = holder.registerViewer(finish)
    fun unregisterViewer(finish: () -> Unit) = holder.unregisterViewer(finish)
    fun currentGeneration(): Int = holder.currentGeneration()
    fun publishBackendProgress(generation: Int, message: String) =
        holder.publishBackendProgress(generation, message)
}

/** The Colab session: the same holder behaviour with Colab's authenticated VNC proxy backend. */
object ColabDesktopSessionManager : CloudDesktopSessionHolder("cloud-desktop-colab", { app ->
    val gen = ColabDesktopSessionManager.currentGeneration()
    CloudDesktopServer(
        app,
        ColabDesktopBridge.buildBackend(
            app,
            CloudDesktopPrefs.colabSession(app),
            CloudDesktopPrefs.colabPort(app),
            CloudDesktopPrefs.colabCustomUrl(app),
            autoRepairTunnel = true,
            onProgress = { msg -> ColabDesktopSessionManager.publishBackendProgress(gen, msg) }
        )
    )
})

/** The server's ticket lasts 30 minutes; renew it 5 minutes early so no request hits a dead link. */
internal const val SERVER_LIFETIME_MS = 30 * 60_000L
internal const val RENEW_MARGIN_MS = 5 * 60_000L
internal const val RENEW_AFTER_MS = SERVER_LIFETIME_MS - RENEW_MARGIN_MS
internal const val EXPIRE_AFTER_MS = SERVER_LIFETIME_MS + 5_000L

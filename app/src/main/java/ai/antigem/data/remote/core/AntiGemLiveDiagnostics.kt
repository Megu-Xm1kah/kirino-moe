package ai.antigem.data.remote.core

import ai.antigem.data.daemon.IdeApiClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DiagnosticsSnapshot(
    val activeJvmThreads: Int = 0,
    val threadGroupSummary: String = "",
    val agyRunning: Int = 0,
    val agyQueued: Int = 0,
    val agyConns: Int = 0,
    val agyIdleConns: Int = 0,
    val ideRunning: Int = 0,
    val ideQueued: Int = 0,
    val ideConns: Int = 0,
    val ideIdleConns: Int = 0,
    val ioLagMs: Long = 0,
    val isLagging: Boolean = false,
    val topBlockedThreads: List<String> = emptyList()
)

object AntiGemLiveDiagnostics {
    private val _snapshot = MutableStateFlow(DiagnosticsSnapshot())
    val snapshot: StateFlow<DiagnosticsSnapshot> = _snapshot.asStateFlow()

    private var monitorJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    fun start() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive) {
                try {
                    updateSnapshot()
                } catch (_: Exception) {}
                // 2 s: a diagnostics card does not need to enumerate threads twice a second
                delay(2_000)
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
    }

    private suspend fun updateSnapshot() {
        // Measure Dispatchers.IO responsiveness
        val startProbe = System.currentTimeMillis()
        var lag = 0L
        try {
            withContext(Dispatchers.IO) {
                lag = System.currentTimeMillis() - startProbe
            }
        } catch (_: Exception) {
            lag = -1L
        }

        val threads = liveThreads()
        val totalThreads = threads.size

        val summary = threads.groupBy { t ->
            when {
                t.name.startsWith("OkHttp") -> "OkHttp"
                t.name.startsWith("DefaultDispatcher-worker") -> "Coroutines-IO"
                t.name.startsWith("pool-") -> "Executors"
                t.name.contains("Bridge") -> "Bridge"
                else -> "Other"
            }
        }.map { (group, list) -> "$group: ${list.size}" }.joinToString(" | ")

        // Identify any thread blocked or waiting in socket read. Only these few get their stack read:
        // Thread.getAllStackTraces() captured every thread's stack for the same list.
        val blockedList = mutableListOf<String>()
        for (t in threads) {
            if (!t.name.startsWith("DefaultDispatcher") && !t.name.startsWith("OkHttp")) continue
            val stack = runCatching { t.stackTrace }.getOrDefault(emptyArray())
            val hasSocketRead = stack.any { it.methodName.contains("read", ignoreCase = true) || it.className.contains("Socket", ignoreCase = true) }
            if (hasSocketRead) {
                val frame = stack.firstOrNull { !it.className.startsWith("java.") && !it.className.startsWith("kotlin.") }
                blockedList.add("${t.name} -> ${frame?.className?.substringAfterLast('.') ?: "Socket"}.${frame?.methodName ?: "read"}:${frame?.lineNumber ?: 0}")
            }
        }

        val agyDisp = AgyOkHttpClient.client.dispatcher
        val agyPool = AgyOkHttpClient.client.connectionPool

        val ideDisp = IdeApiClient.okHttpClient.dispatcher
        val idePool = IdeApiClient.okHttpClient.connectionPool

        _snapshot.value = DiagnosticsSnapshot(
            activeJvmThreads = totalThreads,
            threadGroupSummary = summary,
            agyRunning = agyDisp.runningCallsCount(),
            agyQueued = agyDisp.queuedCallsCount(),
            agyConns = agyPool.connectionCount(),
            agyIdleConns = agyPool.idleConnectionCount(),
            ideRunning = ideDisp.runningCallsCount(),
            ideQueued = ideDisp.queuedCallsCount(),
            ideConns = idePool.connectionCount(),
            ideIdleConns = idePool.idleConnectionCount(),
            ioLagMs = lag,
            isLagging = lag > 150,
            topBlockedThreads = blockedList.take(6)
        )
    }

    /** Every live thread, from the root group (cheap: no stack capture). */
    private fun liveThreads(): List<Thread> {
        var group = Thread.currentThread().threadGroup
        while (true) {
            val parent = group?.parent ?: break
            group = parent
        }
        val root = group ?: return emptyList()
        val list = ArrayList<Thread>()
        val slots = arrayOfNulls<Thread>(root.activeCount() + 16)
        val n = root.enumerate(slots, true)
        for (i in 0 until n) slots[i]?.let { list.add(it) }
        return list
    }
}

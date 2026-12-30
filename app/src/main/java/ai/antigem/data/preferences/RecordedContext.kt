package ai.antigem.data.preferences

import ai.antigem.domain.model.AgentKind
import android.content.Context
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Use stable opaque IDs, including provider in model and host/box in target.
 * revision must survive restart and change on model switches, compaction and recreation.
 * Pass null to the display helper when identity or revision is unknown.
 */
internal data class ContextScope(
    val harness: AgentKind,
    val account: String,
    val target: String,
    val conversation: String,
    val model: String,
    val revision: String,
) {
    internal fun key(): ContextKey? {
        if (harness !in setOf(AgentKind.CODEX, AgentKind.OPENCODE, AgentKind.AGY) ||
            listOf(account, target, conversation, model, revision).any { it.isBlank() }
        ) return null
        return ContextKey(digest(harness.name, account, target, conversation), digest(model, revision))
    }

    private fun digest(vararg parts: String): String {
        val bytes = parts.joinToString("") { "${it.length}:$it" }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }
    }
}

internal data class ContextKey(val chat: String, val version: String)

internal const val CONTEXT_TTL_MS = 24 * 60 * 60 * 1000L

internal data class ContextRecord(val version: String, val used: Long, val limit: Long, val at: Long) {
    // Empty version is an invalidation barrier against late observations.
    fun fresh(now: Long) = at > 0 && at <= now && now - at < CONTEXT_TTL_MS
    fun matches(key: ContextKey, now: Long) =
        version == key.version && used > 0 && limit > 0 && fresh(now)

    fun encode() = "$version:$used:$limit:$at"

    companion object {
        fun decode(raw: Any?): ContextRecord? {
            val p = (raw as? String)?.split(':', limit = 5) ?: return null
            if (p.size != 4) return null
            return ContextRecord(p[0], p[1].toLongOrNull() ?: return null,
                p[2].toLongOrNull() ?: return null, p[3].toLongOrNull() ?: return null)
        }
    }
}

internal fun Map<String, ContextRecord>.updated(
    key: ContextKey, next: ContextRecord, now: Long,
): Map<String, ContextRecord> {
    if (!next.fresh(now) || (next.version.isNotEmpty() && !next.matches(key, now))) return this
    val old = get(key.chat)
    if (old != null && old.fresh(now) &&
        (old.at > next.at || (old.at == next.at && next.version.isNotEmpty()))
    ) return this
    return (this + (key.chat to next)).entries.filter { it.value.fresh(now) }
        .sortedByDescending { it.value.at }.take(64).associate { it.toPair() }
}

/** One process-wide writer so leaving composition cannot cancel a pending save. */
internal object RecordedContext {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val entries = MutableStateFlow<Map<String, ContextRecord>?>(null)
    val records = entries.asStateFlow()
    private var pending: Job? = null

    fun load(context: Context) = submit(context, null, null)

    fun record(context: Context, key: ContextKey, reading: ContextRecord) =
        submit(context, key, reading)

    /** Call before dropping the old identity on delete, compact or model change. */
    fun invalidate(context: Context, scope: ContextScope) {
        val key = scope.key() ?: return
        submit(context, key, ContextRecord("", 0, 0, System.currentTimeMillis()))
    }

    private fun submit(context: Context, key: ContextKey?, reading: ContextRecord?) {
        val app = context.applicationContext
        io.launch {
            lock.withLock {
                val prefs = app.getSharedPreferences("context_display_v1", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val current = entries.value ?: prefs.all.mapNotNull { (id, raw) ->
                    ContextRecord.decode(raw)?.takeIf { it.fresh(now) }?.let { id to it }
                }.sortedByDescending { it.second.at }.take(64).toMap()
                val result = if (key != null && reading != null) current.updated(key, reading, now)
                    else current
                entries.value = result
                if (result == current) return@withLock
                pending?.cancel()
                pending = io.launch {
                    if (reading?.version != "") delay(400)
                    lock.withLock {
                        if (entries.value == result) {
                            val editor = prefs.edit().clear()
                            result.forEach { (id, row) -> editor.putString(id, row.encode()) }
                            editor.commit()
                        }
                    }
                }
            }
        }
    }
}

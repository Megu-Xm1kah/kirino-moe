package ai.antigem.data.preferences

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import android.content.Context
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only message metadata. Assistant text and tool deltas must not renew a sample. */
internal fun contextRevision(id: String, messages: List<ChatMessage>): String {
    val anchor = messages.lastOrNull {
        it.role == MessageRole.USER || it.role == MessageRole.SUMMARY
    } ?: return ""
    if (anchor.conversationId != id || anchor.id.isBlank() || anchor.id.startsWith("local_")) return ""
    return "${anchor.role}:${anchor.id}:${anchor.createdAt}"
}

internal fun contextTarget(box: String? = null): String = when {
    box != null -> if (box.isBlank()) "" else "box:$box"
    AuthPreferences.pcOverride != null -> "pc:${AuthPreferences.pcOverride?.pcId}"
    AuthPreferences.currentRemoteMode -> "bridge:${AuthPreferences.currentBridgeHttpUrl}"
    else -> "phone"
}

/** Captured by the producer, never by a collector replaying the last value. */
internal data class ContextObservation<T>(
    val scope: ContextScope,
    val value: T,
    val at: Long = System.currentTimeMillis(),
    val persistable: Boolean = true,
) {
    fun current(expected: ContextScope?, now: Long) =
        scope == expected && at > 0 && now >= at && now - at < CONTEXT_TTL_MS

    fun validForDisplay(expected: ContextScope?, now: Long): Boolean {
        if (expected == null || at <= 0 || now < at || now - at >= CONTEXT_TTL_MS) return false
        if (scope == expected) return true
        if (!scope.sameSession(expected)) return false
        if (expected.revision.startsWith("SUMMARY:") && scope.revision != expected.revision) return false
        return true
    }
}

internal class ContextFeed<T> {
    private val latest = MutableStateFlow<ContextObservation<T>?>(null)
    val observation = latest.asStateFlow()
    private val cleared = MutableStateFlow<Pair<ContextScope, Long>?>(null)
    val reset = cleared.asStateFlow()
    private val detaches = MutableStateFlow(0L)
    val detachGen = detaches.asStateFlow()

    fun publish(scope: ContextScope, value: T, persistable: Boolean = true) {
        latest.value = ContextObservation(scope, value, persistable = persistable)
    }

    fun detach() {
        latest.value = null
        detaches.update { it + 1L }
    }

    fun invalidate(scope: ContextScope) {
        detach()
        cleared.value = scope to System.currentTimeMillis()
    }
}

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
    internal fun sameSession(other: ContextScope?): Boolean =
        other != null &&
            harness == other.harness &&
            harness in setOf(AgentKind.CODEX, AgentKind.OPENCODE, AgentKind.AGY) &&
            listOf(account, target, conversation, model).none { it.isBlank() } &&
            account == other.account &&
            target == other.target &&
            conversation == other.conversation &&
            model == other.model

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
    fun invalidate(context: Context, scope: ContextScope, at: Long = System.currentTimeMillis()) {
        // Invalidation addresses the whole chat even when its previous model or turn is gone.
        val key = scope.copy(model = "-", revision = "-").key() ?: return
        submit(context, key, ContextRecord("", 0, 0, at))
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

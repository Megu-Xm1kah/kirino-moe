package ai.antigem.ui.components

import ai.antigem.data.preferences.CONTEXT_TTL_MS
import ai.antigem.data.preferences.ContextRecord
import ai.antigem.data.preferences.ContextScope
import ai.antigem.data.preferences.RecordedContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** Capture scope and wall time at the source event. Never stamp a replay on attachment.
 * Codex contextReadings[id], OpenCode sessionContext.first and AGY conversationId
 * identify a chat only. Require independent evidence of model, revision and owner.
 */
internal data class LiveContextSample(
    val scope: ContextScope,
    val used: Long,
    val limit: Long,
    val observedAtMillis: Long,
)

/** For pill rendering only. Keep all actions and eligibility on backend state. */
internal data class ContextDisplay(
    val fraction: Double,
    val lastRecorded: Boolean,
    val observedAtMillis: Long,
)

/** Null live means temporarily unavailable. For resets invalidate the old scope and
 * supply null scope until a new revision is established. Zero may be a proto default.
 */
@Composable
internal fun rememberContextDisplay(scope: ContextScope?, live: LiveContextSample?): ContextDisplay? {
    val identity = remember(scope) { scope?.key() } ?: return null
    val app = LocalContext.current.applicationContext
    val entries by RecordedContext.records.collectAsState()
    val stored = entries?.get(identity.chat)
    val now = System.currentTimeMillis()
    val sample = live?.takeIf { it.scope == scope }?.let {
        ContextRecord(identity.version, it.used, it.limit, it.observedAtMillis)
    }
    LaunchedEffect(app, identity, sample) {
        if (sample == null) RecordedContext.load(app)
        else RecordedContext.record(app, identity, sample)
    }
    if (entries == null) return null
    val current = sample?.takeIf {
        it.matches(identity, now) && (stored == null || !stored.fresh(now) ||
            it.at > stored.at || it == stored)
    }
    val row = current ?: stored?.takeIf { it.matches(identity, now) } ?: return null
    return key(identity, row) {
        var expired by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(CONTEXT_TTL_MS - (System.currentTimeMillis() - row.at))
            expired = true
        }
        if (expired) null else ContextDisplay(
            (row.used.toDouble() / row.limit).coerceIn(0.0, 1.0),
            lastRecorded = current == null,
            observedAtMillis = row.at,
        )
    }
}

package ai.antigem.ui.components

import ai.antigem.data.preferences.CONTEXT_TTL_MS
import ai.antigem.data.preferences.ContextFeed
import ai.antigem.data.preferences.ContextRecord
import ai.antigem.i18n.L
import ai.antigem.ui.chat.LocalStudioReadOnly
import androidx.compose.material3.Text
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

/** Captured at the source event, never on attachment. */
internal data class LiveContextSample(
    val scope: ContextScope,
    val used: Long,
    val limit: Long,
    val observedAtMillis: Long,
)

/** Display only. Keep all actions and eligibility on backend state. */
internal data class ContextDisplay(
    val used: Long,
    val limit: Long,
    val fraction: Double,
    val lastRecorded: Boolean,
    val observedAtMillis: Long,
)

internal data class HarnessContext<T>(val live: T?, val restored: ContextDisplay?)

@Composable
internal fun <T : Any> rememberHarnessContext(
    scope: ContextScope?, feed: ContextFeed<T>, tokens: (T) -> Pair<Long, Long>,
): HarnessContext<T> = key(feed) {
    val observation by feed.observation.collectAsState()
    val reset by feed.reset.collectAsState()
    val studio = LocalStudioReadOnly.current
    val app = LocalContext.current.applicationContext
    val barrier = reset
    LaunchedEffect(studio, barrier) {
        if (!studio && barrier != null) RecordedContext.invalidate(app, barrier.first, barrier.second)
    }
    val now = System.currentTimeMillis()
    val clearedAt = barrier?.takeIf {
        it.first.conversation == scope?.conversation && it.first.account == scope?.account &&
            it.first.target == scope?.target
    }?.second ?: 0L
    val source = observation?.takeIf { it.at > clearedAt && it.current(scope, now) }
    var expired by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source) {
        if (source != null) {
            delay(CONTEXT_TTL_MS - (System.currentTimeMillis() - source.at))
            expired = true
        }
    }
    val current = source?.takeUnless { expired }
    val sample = current?.let {
        val (used, limit) = tokens(it.value)
        LiveContextSample(it.scope, used, limit, it.at)
    }
    val display = rememberContextDisplay(scope?.takeUnless { current?.persistable == false }, sample)
    val restored = display?.takeIf {
        it.lastRecorded && it.observedAtMillis > clearedAt &&
            (current == null || it.observedAtMillis > current.at)
    }
    HarnessContext(current?.value?.takeIf { restored == null }, restored)
}

@Composable
internal fun RestoredContextText(display: ContextDisplay) {
    val format = java.text.NumberFormat.getIntegerInstance()
    Text("~" + L.claude.chatControls.compacttokensOfCompacttokens2TokensUsed(
        format.format(display.used), format.format(display.limit), (display.fraction * 100).toInt()
    ))
}

/** Null live means temporarily unavailable. For resets invalidate the old scope and
 * supply null scope until a new revision is established. Zero may be a proto default.
 */
@Composable
internal fun rememberContextDisplay(scope: ContextScope?, live: LiveContextSample?): ContextDisplay? {
    if (LocalStudioReadOnly.current) return null
    val identity = remember(scope) { scope?.key() } ?: return null
    val app = LocalContext.current.applicationContext
    val entries by RecordedContext.records.collectAsState()
    val stored = entries?.get(identity.chat)
    val now = System.currentTimeMillis()
    val sample = live?.takeIf { it.scope == scope }?.let {
        ContextRecord(identity.version, it.used, it.limit, it.observedAtMillis)
    }
    LaunchedEffect(app, identity, sample) {
        when {
            sample == null -> RecordedContext.load(app)
            sample.used <= 0 || sample.limit <= 0 -> RecordedContext.invalidate(app, requireNotNull(scope), sample.at)
            else -> RecordedContext.record(app, identity, sample)
        }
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
            row.used, row.limit,
            (row.used.toDouble() / row.limit).coerceIn(0.0, 1.0),
            lastRecorded = current == null,
            observedAtMillis = row.at,
        )
    }
}

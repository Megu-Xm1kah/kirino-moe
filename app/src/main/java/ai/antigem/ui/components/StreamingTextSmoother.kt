package ai.antigem.ui.components

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    val setting = Settings.Global.ANIMATOR_DURATION_SCALE
    fun read() = runCatching { Settings.Global.getFloat(resolver, setting, 1f) == 0f }.getOrDefault(false)
    var reduced by remember(resolver) { mutableStateOf(read()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced = read() }
        }
        runCatching { resolver.registerContentObserver(Settings.Global.getUriFor(setting), false, observer) }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return reduced
}

data class StreamingRevealState(val text: String, val fadeStart: Int, val fadeAlpha: Float)

// Spread a burst over at most ten ticks. Bound the word search for URLs and unspaced scripts.
internal fun thoughtRevealEnd(source: String, start: Int, ticksLeft: Int): Int {
    val remaining = source.length - start
    if (remaining == 0 || ticksLeft <= 1) return source.length
    val minimum = start + 1 + (remaining - 1) / ticksLeft
    var end = minimum
    // Include the next word when a tick would otherwise reveal only whitespace.
    if (source[start].isWhitespace()) {
        while (end < source.length && end - minimum < 12 && source[end].isWhitespace()) end++
    }
    while (end < source.length && end - minimum < 12 && !source[end].isWhitespace()) end++
    if (end < source.length && !source[end].isWhitespace()) end = minimum
    return thoughtBoundary(source, start, end)
}

private val thoughtCharacters = ThreadLocal<BreakIterator>()

private fun thoughtBoundary(text: String, start: Int, candidate: Int): Int {
    if (candidate == text.length) return candidate
    if (text[candidate].code < 128 && text[candidate - 1].code < 128 &&
        !(text[candidate - 1] == '\r' && text[candidate] == '\n')) return candidate

    // Keep the iterator's work and retained text independent of the full reasoning length.
    val left = maxOf(start, candidate - 128)
    val right = minOf(text.length, candidate + 128)
    val iterator = thoughtCharacters.get() ?: BreakIterator.getCharacterInstance(Locale.ROOT)
        .also { thoughtCharacters.set(it) }
    iterator.setText(text.substring(left, right))
    var end = left + iterator.following(candidate - left - 1)
    while (end < right) {
        val before = text.codePointBefore(end)
        val after = text.codePointAt(end)
        // Older character iterators can break at joiners and between regional indicators.
        var splitFlag = false
        if (after in 0x1F1E6..0x1F1FF) {
            var pos = end
            while (pos > left && text.codePointBefore(pos) in 0x1F1E6..0x1F1FF) {
                pos -= 2
                splitFlag = !splitFlag
            }
            if (pos <= left && left > start) return start
        }
        if (!splitFlag && before != 0x200D && after != 0x200D &&
            after !in 0x1F3FB..0x1F3FF && after !in 0xFE00..0xFE0F &&
            Character.getType(after) != Character.NON_SPACING_MARK.toInt()) return end
        end = left + iterator.next()
    }
    // Defer an exceptionally long cluster until a safe boundary or the final flush.
    return if (right == text.length) right else start
}

@Composable
internal fun rememberStreamingThought(target: String, streaming: Boolean): String {
    if (!streaming || rememberReducedMotion()) return target
    val latest by rememberUpdatedState(target)
    var shown by remember { mutableStateOf("") }
    // Corrections replace the visible prefix immediately, including shorter or equal-length edits.
    val replaced = remember(target) { !target.startsWith(shown) }
    if (replaced && shown !== target) {
        SideEffect { shown = target }
        return target
    }
    LaunchedEffect(Unit) {
        while (true) {
            snapshotFlow { latest }.first { it.length > shown.length }
            var ticks = 10
            var nextTick = 0L
            while (shown.length < latest.length) {
                withFrameNanos { now ->
                    if (now >= nextTick) {
                        val source = latest
                        if (source.length <= shown.length) return@withFrameNanos
                        val end = thoughtRevealEnd(source, shown.length, ticks--)
                        shown = source.substring(0, end)
                        nextTick = now + 40_000_000L
                    }
                }
            }
        }
    }
    return shown
}

@Composable
fun rememberSmoothedStreamingText(target: String, isStreaming: Boolean): StreamingRevealState {
    if (!isStreaming || rememberReducedMotion()) return StreamingRevealState(target, target.length, 1f)
    val latest by rememberUpdatedState(target)
    var shown by remember { mutableStateOf(StreamingRevealState("", 0, 1f)) }
    // Only an incoming edit can invalidate the prefix. Reveal and fade frames keep the same target.
    val replacementNeeded = remember(target) { !target.startsWith(shown.text) }
    val effective = if (!replacementNeeded || shown.text === target) shown else {
        val replacement = StreamingRevealState(target, target.length, 1f)
        SideEffect { shown = replacement }
        replacement
    }
    LaunchedEffect(isStreaming) {
        while (true) {
            snapshotFlow { latest }.first { it.length > shown.text.length }
            var previous = 0L
            var deadline = 0L
            var fadeTime = 0L
            while (latest.length > shown.text.length || shown.fadeAlpha < 1f) {
                withFrameNanos { now ->
                    val source = latest
                    val start = shown.text.length
                    val backlog = source.length - start
                    if (backlog > 0) {
                        if (deadline == 0L) deadline = now + 200_000_000L
                        val dt = if (previous == 0L) 1f / 120 else (now - previous) / 1e9f
                        val secondsLeft = ((deadline - now) / 1e9f).coerceAtLeast(dt)
                        val step = ceil(backlog * (dt * maxOf(8f, 1f / secondsLeft)).coerceAtMost(1f))
                            .toInt().coerceIn(1, backlog)
                        var next = start + step
                        if (next < source.length && Character.isLowSurrogate(source[next])) next++
                        shown = StreamingRevealState(source.substring(0, next), start, 0.25f)
                        fadeTime = now
                        if (next == source.length) deadline = 0L
                    } else if (shown.fadeAlpha < 1f) {
                        val progress = ((now - fadeTime) / 150_000_000f).coerceIn(0f, 1f)
                        shown = shown.copy(fadeAlpha = 0.25f + 0.75f * progress)
                    }
                    previous = now
                }
            }
        }
    }
    return effective
}

package ai.antigem.ui.components

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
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
    while (end < source.length && end - minimum < 12 && !source[end].isWhitespace()) end++
    if (end < source.length && !source[end].isWhitespace()) end = minimum
    if (end < source.length && Character.isLowSurrogate(source[end])) end++
    return end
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
                        val end = thoughtRevealEnd(source, shown.length, ticks--)
                        shown = source.substring(0, end)
                        nextTick = now + 30_000_000L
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

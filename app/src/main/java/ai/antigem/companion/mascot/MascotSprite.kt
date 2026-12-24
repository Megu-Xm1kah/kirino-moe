package ai.antigem.companion.mascot

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/**
 * Decoded sprite sheets for one validated pack, keyed by effective state name.
 *
 * [manifest] describes the frame grid and playback; [sheets] holds one horizontal strip per
 * state. Unsupported state names resolve to `idle` through the manifest.
 */
@Immutable
class MascotSpriteSet(
    val manifest: MascotManifest,
    private val sheets: Map<String, ImageBitmap>,
) {
    /** Names of the states that have a decoded sheet (always contains `idle` for a valid pack). */
    val availableStates: Set<String> get() = sheets.keys

    /** Approximate decoded bitmap memory (RGBA, 4 bytes per pixel), counting shared sheets once. */
    val memoryBytes: Long = sheets.values.distinct().sumOf { bitmap ->
        bitmap.width.toLong() * bitmap.height.toLong() * BYTES_PER_PIXEL
    }

    /** The state that will play for [requested], with fallback to `idle` applied. */
    fun stateFor(requested: String): MascotState = manifest.resolve(requested)

    /** The sheet for an effective state name, falling back to the `idle` sheet. */
    fun sheetFor(stateName: String): ImageBitmap? =
        sheets[stateName] ?: sheets[MascotManifest.IDLE_STATE]

    /** Frame snapshot for [requested] at [elapsedMillis] (same math as [MascotPlayback]). */
    fun frameAt(requested: String, elapsedMillis: Long): MascotFrame =
        MascotPlayback.frameAt(manifest, requested, elapsedMillis)

    companion object {
        const val BYTES_PER_PIXEL: Long = 4L
    }
}

/** Default on-screen size of the mascot sprite (the bundled art is 128 x 128 px). */
val MascotSpriteSize = 128.dp

/**
 * Draws one frame of a mascot sprite pack at the manifest frame rate.
 *
 * - Plays [requestedState] at its manifest `fps`, showing one horizontal strip frame at a time with
 *   nearest-neighbour filtering ([FilterQuality.None]) so the pixel art stays crisp.
 * - Unsupported states fall back to `idle` (see [MascotManifest.resolve]).
 * - A non-looping state (e.g. `landing`) plays to its last frame, reports the finished state
 *   through [onStateFinished] and then returns to `idle`.
 * - No clock runs while [playing] is false, while the host lifecycle is not RESUMED, or while
 *   [reducedMotion] is true. Pausing keeps the current frame; reduced motion shows the first
 *   frame of the resolved state.
 * - With a null [sprite] the composable draws nothing and still occupies [modifier]'s size.
 */
@Composable
fun MascotSprite(
    sprite: MascotSpriteSet?,
    modifier: Modifier = Modifier.size(MascotSpriteSize),
    requestedState: String = MascotManifest.IDLE_STATE,
    playing: Boolean = true,
    reducedMotion: Boolean = false,
    contentDescription: String? = null,
    onStateFinished: ((String) -> Unit)? = null,
) {
    val loaded = sprite
    if (loaded == null) {
        Canvas(modifier) {}
        return
    }

    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val clockRunning = playing && resumed && !reducedMotion
    val currentOnStateFinished by rememberUpdatedState(onStateFinished)

    // Resets to the requested state when the caller changes it; a finished non-looping state
    // switches to idle internally without fighting the caller's requestedState.
    var currentState by remember(loaded, requestedState) { mutableStateOf(requestedState) }
    var elapsedMillis by remember(loaded, currentState) { mutableLongStateOf(0L) }

    LaunchedEffect(loaded, currentState, clockRunning) {
        if (!clockRunning) return@LaunchedEffect
        val state = loaded.stateFor(currentState)
        val startedAt = SystemClock.uptimeMillis() - elapsedMillis
        while (isActive) {
            val elapsed = (SystemClock.uptimeMillis() - startedAt).coerceAtLeast(0L)
            elapsedMillis = elapsed
            if (!state.loop && MascotPlayback.isComplete(elapsed, state.frames, state.fps, state.loop)) {
                elapsedMillis = MascotPlayback.durationMillis(state)
                currentOnStateFinished?.invoke(loaded.manifest.effectiveStateName(currentState))
                currentState = MascotPlayback.nextStateAfterFinish(loaded.manifest, currentState)
                break
            }
            delay(MascotPlayback.delayUntilNextFrameMillis(elapsed, state.fps))
        }
    }

    val displayElapsed = if (reducedMotion) 0L else elapsedMillis
    val frame = MascotPlayback.frameAt(loaded.manifest, currentState, displayElapsed)
    val sheet = loaded.sheetFor(frame.state)
    val drawModifier = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }

    Canvas(drawModifier) {
        if (sheet == null) return@Canvas
        val frameWidth = loaded.manifest.frameWidth
        val frameHeight = loaded.manifest.frameHeight
        val srcWidth = frameWidth.coerceAtMost(sheet.width)
        val srcHeight = frameHeight.coerceAtMost(sheet.height)
        if (srcWidth <= 0 || srcHeight <= 0) return@Canvas
        val srcX = (frame.frame * frameWidth).coerceIn(0, (sheet.width - srcWidth).coerceAtLeast(0))
        drawImage(
            image = sheet,
            srcOffset = IntOffset(srcX, 0),
            srcSize = IntSize(srcWidth, srcHeight),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(
                size.width.roundToInt().coerceAtLeast(1),
                size.height.roundToInt().coerceAtLeast(1),
            ),
            filterQuality = FilterQuality.None,
        )
    }
}

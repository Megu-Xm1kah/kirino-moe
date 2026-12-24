package ai.antigem.companion.mascot

/**
 * What to draw for a mascot at one moment in time.
 *
 * [requestedState] is what the caller asked for, [state] is the state that actually plays after
 * falling back to `idle` when the requested state is not part of the pack. [frame] is the 0-based
 * frame index, [finished] is true only when a non-looping state has played all its frames.
 */
data class MascotFrame(
    val requestedState: String,
    val state: String,
    val frame: Int,
    val frames: Int,
    val fps: Int,
    val loop: Boolean,
    val elapsedMillis: Long,
    val finished: Boolean,
)

/**
 * Pure timing for mascot sprite playback. No Android or Compose dependencies so the frame math is
 * directly unit-testable and shared by the Compose renderer and the pack preview.
 *
 * Timing is derived from the manifest: a state with `frames` frames at `fps` plays frame
 * `floor(elapsedMillis * fps / 1000)`. Looping states wrap around; non-looping states clamp to
 * their last frame and report [MascotFrame.finished] once [durationMillis] has elapsed.
 */
object MascotPlayback {
    const val DEFAULT_STATE: String = MascotManifest.IDLE_STATE

    /** Total duration of one pass of [frames] frames at [fps], rounded up to whole milliseconds. */
    fun durationMillis(frames: Int, fps: Int): Long {
        val safeFrames = frames.coerceAtLeast(1)
        val safeFps = fps.coerceAtLeast(1)
        return (safeFrames * 1000L + safeFps - 1) / safeFps
    }

    /** Total duration of one pass of [state]. */
    fun durationMillis(state: MascotState): Long = durationMillis(state.frames, state.fps)

    /**
     * 0-based frame index at [elapsedMillis]. Negative elapsed time is treated as zero.
     * Looping states wrap; non-looping states clamp to the last frame.
     */
    fun frameIndexAt(elapsedMillis: Long, frames: Int, fps: Int, loop: Boolean): Int {
        val safeFrames = frames.coerceAtLeast(1)
        val safeFps = fps.coerceAtLeast(1)
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        val rawIndex = (elapsed * safeFps) / 1000L
        return if (loop) {
            (rawIndex % safeFrames).toInt()
        } else {
            rawIndex.coerceAtMost((safeFrames - 1).toLong()).toInt()
        }
    }

    /** True when a non-looping state has played all of its frames. Always false for looping states. */
    fun isComplete(elapsedMillis: Long, frames: Int, fps: Int, loop: Boolean): Boolean {
        if (loop) return false
        return elapsedMillis.coerceAtLeast(0L) >= durationMillis(frames, fps)
    }

    /** Milliseconds to wait from [elapsedMillis] until the next frame boundary (at least 1 ms). */
    fun delayUntilNextFrameMillis(elapsedMillis: Long, fps: Int): Long {
        val safeFps = fps.coerceAtLeast(1)
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        val currentIndex = (elapsed * safeFps) / 1000L
        val nextIndex = currentIndex + 1L
        val nextStart = (nextIndex * 1000L + safeFps - 1) / safeFps
        return (nextStart - elapsed).coerceAtLeast(1L)
    }

    /** State name that will play for [requested]: the requested name when declared, else `idle`. */
    fun effectiveStateName(manifest: MascotManifest, requested: String): String =
        manifest.effectiveStateName(requested)

    /** The state that will play for [requested], with fallback to `idle` applied. */
    fun stateFor(manifest: MascotManifest, requested: String): MascotState =
        manifest.resolve(requested)

    /** Snapshot of what to draw for [requested] at [elapsedMillis]. */
    fun frameAt(manifest: MascotManifest, requested: String, elapsedMillis: Long): MascotFrame {
        val state = manifest.resolve(requested)
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        return MascotFrame(
            requestedState = requested,
            state = state.name,
            frame = frameIndexAt(elapsed, state.frames, state.fps, state.loop),
            frames = state.frames,
            fps = state.fps,
            loop = state.loop,
            elapsedMillis = elapsed,
            finished = isComplete(elapsed, state.frames, state.fps, state.loop),
        )
    }

    /** State to play after [finishedState] completes: non-looping states return to `idle`. */
    fun nextStateAfterFinish(manifest: MascotManifest, finishedState: String): String =
        if (manifest.hasState(MascotManifest.IDLE_STATE)) MascotManifest.IDLE_STATE else finishedState
}

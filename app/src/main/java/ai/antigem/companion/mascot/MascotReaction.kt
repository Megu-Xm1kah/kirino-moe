package ai.antigem.companion.mascot

/**
 * State names of the Gemini Chan pack.
 *
 * Ongoing/looping states: `idle`, `thinking`, `working`, `waiting`, `approval`.
 * One-shot/non-looping reactions: `success`, `error`.
 * Overlay gesture states: `drag` (looping), `landing` (non-looping), `pet` (non-looping),
 * `wave` (non-looping mount greeting), and `surprised` (non-looping fling reaction).
 * Optional resting posture states: `peek` (looping), `sit` (looping), `sleep` (looping).
 */
object MascotStates {
    const val IDLE = "idle"
    const val DRAG = "drag"
    const val LANDING = "landing"
    const val THINKING = "thinking"
    const val WORKING = "working"
    const val WAITING = "waiting"
    const val APPROVAL = "approval"
    const val SUCCESS = "success"
    const val ERROR = "error"
    const val PEEK = "peek"
    const val SIT = "sit"
    const val PET = "pet"
    const val SLEEP = "sleep"
    const val WAVE = "wave"
    const val SURPRISED = "surprised"
    const val DIZZY = "dizzy"
    const val ANGRY = "angry"
    const val HAPPY_JUMP = "happy_jump"
    const val TWIRL = "twirl"
    const val GIGGLE = "giggle"

    val RANDOM_INTERACTIONS = setOf(HAPPY_JUMP, TWIRL, GIGGLE)

    /** States an external activity can stay in until it changes. */
    val ONGOING: Set<String> = setOf(IDLE, THINKING, WORKING, WAITING, APPROVAL)

    /** States that play once and then return to the latest ongoing state. */
    val ONE_SHOT: Set<String> = setOf(SUCCESS, ERROR) + RANDOM_INTERACTIONS
}

/**
 * A one-shot mascot reaction.
 *
 * [id] keys the event: it must strictly increase for every new event (a monotonically changing
 * counter supplied by the caller). The same id is never shown twice, including after
 * recomposition, rotation or a reduced-motion skip. [state] must belong to [MascotStates.ONE_SHOT].
 */
data class MascotEvent(
    val id: Long,
    val state: String,
)

/**
 * External activity supplied by the host's caller. The default is idle with no event, so
 * callers that do not pass activity keep the original idle/drag/landing behavior.
 *
 * [ongoing] is one of [MascotStates.ONGOING] (`idle`, `thinking`, `working`, `waiting`,
 * `approval`); unknown or unsupported values fall back to `idle`. [event] is an optional
 * one-shot reaction (`success` / `error`).
 */
data class MascotActivity(
    val ongoing: String = MascotStates.IDLE,
    val event: MascotEvent? = null,
) {
    companion object {
        val Idle = MascotActivity()
    }
}

/** Result of resolving what the mascot should show right now. */
data class MascotReactionSnapshot(
    /** Final requested state for [MascotSprite] after precedence and fallbacks. */
    val state: String,
    /** One-shot event that is playing (or should start playing) now, or null. */
    val playingEvent: MascotEvent?,
    /** Newest consumed event id; store this so the same event can never replay. */
    val lastConsumedEventId: Long,
)

/**
 * Pure reaction resolver for external mascot activity. No Android or Compose dependencies so it is
 * unit-testable on the JVM.
 *
 * Precedence: drag/settle > landing > playing one-shot > pending one-shot > ongoing activity.
 * One-shot events that arrive while dragging, landing or playing another one-shot stay pending
 * and play once afterwards; when motion is not allowed they are skipped (and consumed) so a
 * non-looping frame is never left frozen.
 */
object MascotReaction {
    /** Sentinel for "no event consumed yet" (allows any Long id, including 0). */
    const val NO_EVENT_ID: Long = Long.MIN_VALUE

    /** True for idle and the looping activity states: thinking, working, waiting, approval. */
    fun isOngoingState(state: String): Boolean = state in MascotStates.ONGOING

    /** True for the non-looping one-shot reactions: success and error. */
    fun isOneShotState(state: String): Boolean = state in MascotStates.ONE_SHOT

    /** Ongoing state to show, falling back to idle when unknown or missing from [manifest]. */
    fun ongoingState(ongoing: String, manifest: MascotManifest): String =
        if (isOngoingState(ongoing) && manifest.hasState(ongoing)) ongoing else MascotStates.IDLE

    /**
     * Resting posture when no gesture, one-shot, or active external state is playing.
     * Falls back to [MascotStates.IDLE] when the pack does not declare the posture.
     */
    fun restingState(
        dockState: MascotDockState,
        sleeping: Boolean,
        manifest: MascotManifest,
    ): String {
        val preferred = when {
            dockState == MascotDockState.PEEK_LEFT || dockState == MascotDockState.PEEK_RIGHT ->
                MascotStates.PEEK
            dockState == MascotDockState.COMPOSER_PERCH ->
                MascotStates.SIT
            sleeping ->
                MascotStates.SLEEP
            else ->
                MascotStates.IDLE
        }
        return manifest.effectiveStateName(preferred)
    }

    /**
     * One-shot event waiting to be shown once, or null.
     *
     * An event is pending only when its [MascotEvent.id] is strictly greater than
     * [lastConsumedEventId] and its state is a supported one-shot present in [manifest].
     */
    fun pendingEvent(
        activity: MascotActivity,
        lastConsumedEventId: Long,
        manifest: MascotManifest,
    ): MascotEvent? {
        val event = activity.event ?: return null
        if (event.id <= lastConsumedEventId) return null
        if (!isOneShotState(event.state)) return null
        if (!manifest.hasState(event.state)) return null
        return event
    }

    /**
     * Resolves the visible state and the next reaction bookkeeping.
     *
     * Precedence: drag/settle > angry > dizzy > surprised > landing > pet > playing/pending one-shot > active ongoing
     * activity > wave > resting posture (`peek` / `sit` / `sleep` / `idle`).
     *
     * @param dragging true while the sprite is being dragged or is spring-settling after release
     * @param landing true while the non-looping `landing` pose is playing
     * @param playingEvent the one-shot event currently playing, or null
     * @param lastConsumedEventId highest event id already started or skipped
     * @param motionAllowed false while paused/backgrounded, in reduced motion or quiet mode
     * @param petting true while the non-looping `pet` reaction is playing
     * @param dockState current resting dock posture (`FREE`, `PEEK_LEFT`, `PEEK_RIGHT`, `COMPOSER_PERCH`)
     * @param sleeping true when idle long enough to enter the `sleep` posture
     * @param surprised true while the non-looping `surprised` fling reaction is playing
     * @param waving true while the non-looping `wave` app-open greeting is playing
     */
    fun reduce(
        manifest: MascotManifest,
        activity: MascotActivity,
        dragging: Boolean,
        landing: Boolean,
        playingEvent: MascotEvent?,
        lastConsumedEventId: Long,
        motionAllowed: Boolean,
        petting: Boolean = false,
        dockState: MascotDockState = MascotDockState.FREE,
        sleeping: Boolean = false,
        surprised: Boolean = false,
        waving: Boolean = false,
        dizzy: Boolean = false,
        angry: Boolean = false,
    ): MascotReactionSnapshot {
        val impact = if (motionAllowed) manifest.impactState(dizzy, angry) else null
        val activeSurprised = surprised && motionAllowed && manifest.hasState(MascotStates.SURPRISED)
        val activePet = petting && motionAllowed && manifest.hasState(MascotStates.PET)
        val activeWave = waving && motionAllowed && manifest.hasState(MascotStates.WAVE)
        val pending = pendingEvent(activity, lastConsumedEventId, manifest)
        val busy = dragging || impact != null || activeSurprised || landing || activePet || playingEvent != null
        val visibleEvent = when {
            !motionAllowed -> null
            playingEvent != null -> playingEvent
            !busy && pending != null -> pending
            else -> null
        }
        val consumeId = when {
            busy -> lastConsumedEventId
            pending == null -> lastConsumedEventId
            // With motion off the event is skipped, but still consumed so it never replays.
            !motionAllowed -> pending.id
            playingEvent == null -> pending.id
            else -> lastConsumedEventId
        }
        val ongoing = ongoingState(activity.ongoing, manifest)
        val state = when {
            dragging -> MascotStates.DRAG
            impact != null -> impact
            activeSurprised -> MascotStates.SURPRISED
            landing -> MascotStates.LANDING
            activePet -> MascotStates.PET
            visibleEvent != null -> visibleEvent.state
            ongoing != MascotStates.IDLE -> ongoing
            activeWave -> MascotStates.WAVE
            else -> restingState(dockState = dockState, sleeping = sleeping, manifest = manifest)
        }
        return MascotReactionSnapshot(
            state = state,
            playingEvent = visibleEvent,
            lastConsumedEventId = consumeId,
        )
    }
}

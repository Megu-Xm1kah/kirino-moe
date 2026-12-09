package ai.antigem.data.teams.run

/**
 * The state of one watched agent turn, decided in one place for Teams' [TurnRunner] and Jarvis' task loop
 * (docs/teams/02-runtime.md § Ends of a turn).
 */
enum class TurnPhase { STARTING, RUNNING, NEEDS_APPROVAL, NEEDS_ANSWER, STALLED, SETTLING, DONE }

/**
 * @param idleSince when the turn was first seen not running (0: not yet)
 * @param startedAt when the message was sent (Jarvis: the later of the turn and the chat attach)
 * @param progressAt the last visible movement
 * @param startGraceMs a turn that never shows as running within this is taken as finished
 * @param settleMs idle time after running that ends the turn (0: at once)
 * @param stallMs no progress for this long stops it (0: no limit)
 */
fun turnPhase(
    running: Boolean, needsApproval: Boolean, asking: Boolean, seenRunning: Boolean,
    idleSince: Long, now: Long, startedAt: Long, progressAt: Long,
    startGraceMs: Long, settleMs: Long, stallMs: Long
): TurnPhase = when {
    needsApproval -> TurnPhase.NEEDS_APPROVAL
    asking -> TurnPhase.NEEDS_ANSWER
    running && stallMs > 0 && now - progressAt > stallMs -> TurnPhase.STALLED
    running -> TurnPhase.RUNNING
    seenRunning -> if (settleMs == 0L || (idleSince > 0 && now - idleSince >= settleMs)) TurnPhase.DONE else TurnPhase.SETTLING
    now - startedAt > startGraceMs -> TurnPhase.DONE
    else -> TurnPhase.STARTING
}

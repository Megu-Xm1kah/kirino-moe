package ai.antigem.data.teams.run

import ai.antigem.data.teams.engine.EngineSession
import ai.antigem.domain.model.ChatMessage
import kotlinx.coroutines.delay

/**
 * Runs one turn on a member session and waits for it to settle (docs/teams/02-runtime.md § Ends of a turn): sent →
 * seen working → idle for a moment, or never started within the grace time, or no progress for too long.
 */
object TurnRunner {

    data class Outcome(
        /** done | failed | timeout | stopped */
        val status: String,
        val text: String,
        val error: String?,
        val needsApproval: Boolean,
        val startedAt: Long,
        val endedAt: Long,
        /** The messages this turn added (after the prompt it sent), for the chat's feed. */
        val newMessages: List<ChatMessage> = emptyList()
    )

    data class Timing(
        val pollMs: Long = 700,
        /** A turn that never shows as running within this time is taken as finished (or failed when nothing came). */
        val startGraceMs: Long = 25_000,
        /** Idle this long after running = settled. */
        val settleMs: Long = 1_500,
        /** No visible progress for this long = stopped as timed out. */
        val noProgressMs: Long = 20 * 60_000L,
        /** Hard cap for one turn. */
        val maxMs: Long = 60 * 60_000L,
        /** Shortest gap between two live reads of the chat's messages (the feed while it works). */
        val liveMs: Long = 1_000
    )

    suspend fun run(
        s: EngineSession, text: String, timing: Timing = Timing(),
        onSent: () -> Unit = {}, onProgress: (EngineSession.Snapshot) -> Unit = {},
        onNewMessages: (List<ChatMessage>) -> Unit = {}
    ): Outcome {
        val startedAt = System.currentTimeMillis()
        val before = runCatching { s.messages().size }.getOrDefault(s.snapshot().messageCount)
        // the turn starts after this message: anything after it in the list is new, even if its clock is old
        val startId = runCatching { s.messages().lastOrNull()?.id }.getOrNull()
        s.send(text)
        onSent()
        var seenRunning = false
        var lastSig = ""
        var displayedSig: String? = null
        var progressAt = startedAt
        var liveAt = 0L
        var idleSince = 0L
        var needsApproval = false
        while (true) {
            delay(timing.pollMs)
            val now = System.currentTimeMillis()
            val snap = s.snapshot()
            onProgress(snap)
            if (snap.sig != lastSig) {
                lastSig = snap.sig; progressAt = now
            }
            // A change inside the throttle window still needs delivery on the next eligible poll.
            if (snap.sig != displayedSig && now - liveAt >= timing.liveMs) {
                liveAt = now
                runCatching { s.messages() }.getOrNull()?.let { msgs ->
                    onNewMessages(freshAfter(msgs, startId, before, startedAt))
                    displayedSig = snap.sig
                }
            }
            needsApproval = snap.needsApproval
            when (turnPhase(snap.running, snap.needsApproval, asking = false, seenRunning = seenRunning,
                idleSince = idleSince, now = now, startedAt = startedAt, progressAt = progressAt,
                startGraceMs = timing.startGraceMs, settleMs = timing.settleMs, stallMs = timing.noProgressMs)) {
                TurnPhase.NEEDS_APPROVAL -> {
                    seenRunning = true
                    idleSince = 0L
                    // waiting for an approval is not "no progress" (the user decides)
                    progressAt = now
                    // the member's own team tools never wait for the user
                    if (s.approveTeamTools()) continue
                    if (now - startedAt > timing.maxMs) {
                        runCatching { s.stop() }
                        return finish(s, before, startId, "timeout", startedAt, true, "No progress for ${(now - progressAt) / 60_000} min")
                    }
                }
                TurnPhase.STALLED -> {
                    runCatching { s.stop() }
                    return finish(s, before, startId, "timeout", startedAt, needsApproval, "No progress for ${(now - progressAt) / 60_000} min")
                }
                TurnPhase.RUNNING -> {
                    seenRunning = true
                    idleSince = 0L
                    if (now - startedAt > timing.maxMs) {
                        runCatching { s.stop() }
                        return finish(s, before, startId, "timeout", startedAt, needsApproval, "No progress for ${(now - progressAt) / 60_000} min")
                    }
                }
                TurnPhase.SETTLING -> if (idleSince == 0L) idleSince = now
                TurnPhase.DONE -> {
                    // some agents finish before the watcher ever sees them running: a reply after the message counts
                    val r = finish(s, before, startId, "done", startedAt, false, snap.error)
                    return if (!seenRunning && r.text.isBlank() && r.error == null)
                        r.copy(status = "failed", error = "The agent never started the turn") else r
                }
                TurnPhase.NEEDS_ANSWER, TurnPhase.STARTING -> {}
            }
        }
    }

    private suspend fun finish(s: EngineSession, before: Int, startId: String?, status: String, startedAt: Long, needsApproval: Boolean, error: String?): Outcome {
        val msgs = runCatching { s.messages() }.getOrDefault(emptyList())
        val fresh = freshAfter(msgs, startId, before, startedAt)
        val ft = FinalText.of(fresh, 0)
        val err = error ?: ft.error
        val st = if (status == "done" && err != null && ft.text.isBlank()) "failed" else status
        return Outcome(st, ft.text, err, needsApproval, startedAt, System.currentTimeMillis(),
            newMessages = fresh)
    }

    /**
     * The messages this turn made. The count taken before sending is not always reliable (a harness
     * that restarts during the turn reports its whole history afterwards), so the id of the last
     * message at the start is the real marker; a timestamp guard is only the fallback.
     */
    private fun freshAfter(msgs: List<ChatMessage>, startId: String?, before: Int, startedAt: Long): List<ChatMessage> {
        val at = startId?.let { id -> msgs.indexOfLast { it.id == id } } ?: -1
        if (at >= 0) return msgs.drop(at + 1)
        return msgs.drop(before.coerceAtMost(msgs.size))
            .filter { it.createdAt == 0L || it.createdAt >= startedAt - 600_000 }
    }
}

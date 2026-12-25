package ai.antigem.companion.runtime

import ai.antigem.companion.mascot.CompanionAwarenessLevel

/** App and tactile triggers that can emit a zero-LLM-call Gemini Chan speech-cloud quip. */
enum class CompanionMetaTrigger(
    val isHighPriority: Boolean = false,
    val allowedInQuietMode: Boolean = false,
) {
    PETTED(isHighPriority = true),
    DOCKED_EDGE,
    PERCHED_COMPOSER,
    FLUNG,
    SCREEN_TERMINAL,
    SCREEN_IDE,
    SCREEN_BROWSER,
    SCREEN_SETTINGS,
    AGENT_STARTED,
    APPROVAL_WAITING(isHighPriority = true, allowedInQuietMode = true),
    QUESTION_WAITING(isHighPriority = true, allowedInQuietMode = true),
    TASK_COMPLETED,
    TASK_ERROR,
}

/** A single short speech-cloud quip ready for `MascotSpeechBubble`. */
data class CompanionQuip(
    val key: String,
    val text: String,
    val ttlMs: Long,
)

/**
 * Zero-LLM-call quip engine for Gemini Chan.
 *
 * Enforces a global cooldown and per-trigger cooldown, rotates variants without repeating the
 * previous line for a trigger, supports `quietMode`, and lets high-priority triggers bypass the
 * global cooldown while still respecting a short spam throttle.
 */
class CompanionMetaQuipEngine(
    private val cooldownMs: Long = 18_000L,
    private val perTriggerCooldownMs: Long = 45_000L,
    private val highPriorityThrottleMs: Long = 2_000L,
) {
    private var lastAnyQuipAtMs: Long? = null
    private val lastQuipAtByTrigger = HashMap<CompanionMetaTrigger, Long>()
    private val lastVariantIndexByTrigger = HashMap<CompanionMetaTrigger, Int>()

    fun maybeQuip(
        trigger: CompanionMetaTrigger,
        nowMs: Long,
        quietMode: Boolean = false,
        awarenessLevel: CompanionAwarenessLevel = CompanionAwarenessLevel.AWARE,
        inQuietHours: Boolean = false,
    ): CompanionQuip? {
        if (inQuietHours || awarenessLevel == CompanionAwarenessLevel.SILENT) return null
        if (quietMode && !trigger.allowedInQuietMode) return null

        val effectiveCooldownMs = when (awarenessLevel) {
            CompanionAwarenessLevel.EXPRESSIVE -> minOf(cooldownMs, (cooldownMs / 2L).coerceAtLeast(EXPRESSIVE_MIN_COOLDOWN_MS))
            CompanionAwarenessLevel.AWARE,
            CompanionAwarenessLevel.SILENT -> cooldownMs
        }
        val effectivePerTriggerCooldownMs = when (awarenessLevel) {
            CompanionAwarenessLevel.EXPRESSIVE -> minOf(
                perTriggerCooldownMs,
                (perTriggerCooldownMs / 2L).coerceAtLeast(EXPRESSIVE_MIN_COOLDOWN_MS),
            )
            CompanionAwarenessLevel.AWARE,
            CompanionAwarenessLevel.SILENT -> perTriggerCooldownMs
        }

        val lastAny = lastAnyQuipAtMs
        val lastForTrigger = lastQuipAtByTrigger[trigger]

        if (trigger.isHighPriority) {
            if (lastAny != null && nowMs - lastAny < highPriorityThrottleMs) return null
            if (lastForTrigger != null && nowMs - lastForTrigger < highPriorityThrottleMs) return null
        } else {
            if (lastAny != null && nowMs - lastAny < effectiveCooldownMs) return null
            if (lastForTrigger != null && nowMs - lastForTrigger < effectivePerTriggerCooldownMs) return null
        }

        val variants = variantsFor(trigger)
        if (variants.isEmpty()) return null

        val previousIndex = lastVariantIndexByTrigger[trigger]
        val nextIndex = if (previousIndex == null) 0 else (previousIndex + 1) % variants.size

        lastAnyQuipAtMs = nowMs
        lastQuipAtByTrigger[trigger] = nowMs
        lastVariantIndexByTrigger[trigger] = nextIndex

        return CompanionQuip(
            key = "${trigger.name.lowercase()}_$nextIndex",
            text = variants[nextIndex],
            ttlMs = ttlFor(trigger),
        )
    }

    fun reset() {
        lastAnyQuipAtMs = null
        lastQuipAtByTrigger.clear()
        lastVariantIndexByTrigger.clear()
    }

    companion object {
        const val MAX_QUIP_CHARS: Int = 75
        const val EXPRESSIVE_MIN_COOLDOWN_MS: Long = 15_000L

        fun variantsFor(trigger: CompanionMetaTrigger): List<String> = when (trigger) {
            CompanionMetaTrigger.PETTED -> listOf(
                "Hey, that tickles—keep going.",
                "Approved. Headpats accepted.",
                "Focus restored by 12%.",
                "Okay, okay, I'm purring on the inside.",
            )
            CompanionMetaTrigger.DOCKED_EDGE -> listOf(
                "Tucked on the edge. Shout if you need me.",
                "Parked out of the way, eyes on the screen.",
                "Edge mode active. Watching quietly.",
            )
            CompanionMetaTrigger.PERCHED_COMPOSER -> listOf(
                "Perched on the composer. What are we shipping?",
                "Front-row seat for your next prompt.",
                "Ready when you hit send.",
            )
            CompanionMetaTrigger.FLUNG -> listOf(
                "Whoa—smooth landing, 10/10.",
                "Next time warn me before launch!",
                "Gravity checked. Still intact.",
            )
            CompanionMetaTrigger.SCREEN_TERMINAL -> listOf(
                "Terminal open—watch those flags.",
                "Shell time. May your exit codes be zero.",
                "Keep it clean in the shell.",
            )
            CompanionMetaTrigger.SCREEN_IDE -> listOf(
                "Code view! Let's hunt down the clean diff.",
                "Editor open. Small surgical edits win.",
                "Reading the source—always the fastest truth.",
            )
            CompanionMetaTrigger.SCREEN_BROWSER -> listOf(
                "Docs run? Grab the exact version.",
                "Browsing mode—I'll hold down the fort.",
                "Let's see what the live page says.",
            )
            CompanionMetaTrigger.SCREEN_SETTINGS -> listOf(
                "Tuning the cockpit?",
                "Settings check—don't forget to test after.",
                "Dialing things in just right.",
            )
            CompanionMetaTrigger.AGENT_STARTED -> listOf(
                "Agent's off to the races.",
                "Run started—I'll watch for stalls.",
                "Wheels turning. I've got an eye on it.",
            )
            CompanionMetaTrigger.APPROVAL_WAITING -> listOf(
                "Heads up: an agent is waiting on your approval.",
                "Approval needed before the run can continue.",
                "Paused for your go-ahead.",
            )
            CompanionMetaTrigger.QUESTION_WAITING -> listOf(
                "An agent has a quick question for you.",
                "Waiting on your answer to keep moving.",
                "Input needed—check the prompt.",
            )
            CompanionMetaTrigger.TASK_COMPLETED -> listOf(
                "Done! Clean finish.",
                "Task wrapped up—ready for the next one.",
                "All clear. Nice work.",
            )
            CompanionMetaTrigger.TASK_ERROR -> listOf(
                "Hit a snag—let's check the error output.",
                "Something tripped up. Worth a quick look.",
                "Run errored out. We can fix it.",
            )
        }

        private fun ttlFor(trigger: CompanionMetaTrigger): Long = when (trigger) {
            CompanionMetaTrigger.APPROVAL_WAITING,
            CompanionMetaTrigger.QUESTION_WAITING -> 5_500L
            CompanionMetaTrigger.PETTED,
            CompanionMetaTrigger.FLUNG -> 3_200L
            else -> 4_000L
        }
    }
}

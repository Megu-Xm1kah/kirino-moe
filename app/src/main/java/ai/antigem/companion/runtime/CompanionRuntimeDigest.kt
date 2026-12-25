package ai.antigem.companion.runtime

private const val RUNTIME_STATE_OPEN = "<runtime_state>"
private const val RUNTIME_STATE_CLOSE = "</runtime_state>"

/** Character cap of a runtime digest and of its display body when a caller does not ask for another one. */
const val COMPANION_RUNTIME_DIGEST_MAX_CHARS = 900

private val FORBIDDEN_TAG_REGEX = Regex(
    pattern = "</?\\s*(runtime_state|companion_context)\\s*>",
    option = RegexOption.IGNORE_CASE,
)

private val WHITESPACE_RUN_REGEX = Regex("\\s+")

/**
 * Builds a compact, bounded `<runtime_state>` digest describing the user's current Kirino screen,
 * workspace, active agent/model, and live activity snapshot.
 *
 * Blank or null fields are omitted, dynamic values are sanitized so untrusted names cannot break
 * out of `<runtime_state>` or `<companion_context>` blocks, and the output is strictly bounded to
 * [maxChars].
 */
fun buildCompanionRuntimeDigest(
    screenName: String,
    snapshot: CompanionActivitySnapshot?,
    projectName: String? = null,
    activeAgentName: String? = null,
    activeModelName: String? = null,
    maxChars: Int = COMPANION_RUNTIME_DIGEST_MAX_CHARS,
): String {
    if (maxChars <= 0) return ""

    val body = buildCompanionRuntimeDigestBody(
        screenName = screenName,
        snapshot = snapshot,
        projectName = projectName,
        activeAgentName = activeAgentName,
        activeModelName = activeModelName,
        maxChars = Int.MAX_VALUE,
    )
    val full = if (body.isEmpty()) {
        "$RUNTIME_STATE_OPEN\n$RUNTIME_STATE_CLOSE"
    } else {
        "$RUNTIME_STATE_OPEN\n$body\n$RUNTIME_STATE_CLOSE"
    }

    if (full.length <= maxChars) return full

    val wrapperOverhead = RUNTIME_STATE_OPEN.length + RUNTIME_STATE_CLOSE.length + 2
    val bodyBudget = maxChars - wrapperOverhead
    if (bodyBudget <= 0) return full.take(maxChars)

    return "$RUNTIME_STATE_OPEN\n${truncateDigestBody(body, bodyBudget)}\n$RUNTIME_STATE_CLOSE"
}

/**
 * The same structured lines as [buildCompanionRuntimeDigest] without the `<runtime_state>` tags, for
 * showing the live runtime text in the UI. Sanitization and the [maxChars] bound are identical.
 */
fun buildCompanionRuntimeDigestBody(
    screenName: String,
    snapshot: CompanionActivitySnapshot?,
    projectName: String? = null,
    activeAgentName: String? = null,
    activeModelName: String? = null,
    maxChars: Int = COMPANION_RUNTIME_DIGEST_MAX_CHARS,
): String {
    if (maxChars <= 0) return ""
    val body = runtimeDigestLines(
        screenName = screenName,
        snapshot = snapshot,
        projectName = projectName,
        activeAgentName = activeAgentName,
        activeModelName = activeModelName,
    ).joinToString("\n")
    return truncateDigestBody(body, maxChars)
}

private fun runtimeDigestLines(
    screenName: String,
    snapshot: CompanionActivitySnapshot?,
    projectName: String?,
    activeAgentName: String?,
    activeModelName: String?,
): List<String> {
    val lines = ArrayList<String>(8)

    sanitizeDigestField(screenName)?.let { lines += "Screen: $it" }
    sanitizeDigestField(projectName)?.let { lines += "Project: $it" }

    val agent = sanitizeDigestField(activeAgentName)
    val model = sanitizeDigestField(activeModelName)
    when {
        agent != null && model != null -> lines += "Agent: $agent ($model)"
        agent != null -> lines += "Agent: $agent"
        model != null -> lines += "Model: $model"
    }

    if (snapshot != null) {
        val running = snapshot.running.coerceAtLeast(0)
        val approvals = snapshot.approvals.coerceAtLeast(0)
        val questions = snapshot.questions.coerceAtLeast(0)
        val workers = snapshot.activeWorkers.coerceAtLeast(0)
        val status = snapshot.summaryLine ?: "idle"

        lines += "Status: $status"
        lines += "Hub: ${if (snapshot.hubOnline) "online" else "offline"}"
        if (approvals > 0) lines += "Pending approvals: $approvals"
        if (questions > 0) lines += "Pending questions: $questions"
        if (running > 0) {
            val workerSuffix = if (workers > 0) " ($workers active worker${if (workers == 1) "" else "s"})" else ""
            lines += "Streaming: $running$workerSuffix"
        } else if (workers > 0) {
            lines += "Active workers: $workers"
        }
    }

    return lines
}

private fun truncateDigestBody(body: String, budget: Int): String {
    if (body.length <= budget) return body
    return if (budget >= 4) {
        body.take(budget - 3).trimEnd() + "..."
    } else {
        body.take(budget)
    }
}

private fun sanitizeDigestField(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val cleaned = FORBIDDEN_TAG_REGEX
        .replace(raw, "")
        .replace(WHITESPACE_RUN_REGEX, " ")
        .trim()
    return cleaned.takeIf { it.isNotEmpty() }
}

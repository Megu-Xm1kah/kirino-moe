package ai.antigem.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.isGrepNoMatch
import ai.antigem.ui.components.isPreviewImageUri
import ai.antigem.ui.components.singleShellWords
import ai.antigem.ui.components.toolCallHeadline

internal enum class ToolRowOutcome { SUCCESS, NO_MATCHES, FAILED, STOPPED, WAITING, RUNNING, UNKNOWN }

internal val deferredImageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

internal data class ToolDiffTotals(val additions: Int, val deletions: Int)
internal data class ToolFileDiff(
    val path: String?, val totals: ToolDiffTotals, val firstLine: Int, val endExclusive: Int
) {
    fun patch(output: String): String = output.lineSequence().drop(firstLine)
        .take(endExclusive - firstLine).joinToString("\n")
}

/** Null totals mean that the producer did not supply a complete, recognizable patch. */
internal data class ToolRowMetadata(
    val call: ToolCall,
    val target: String?,
    val summary: String,
    val firstLine: Int?,
    val lastLine: Int?,
    val outcome: ToolRowOutcome,
    val isCompoundCommand: Boolean,
    val isTurnDiff: Boolean,
    val files: List<ToolFileDiff>,
    val canGroup: Boolean
) {
    val id get() = call.id
    val type get() = call.toolType
    val exitCode get() = call.exitCode
    val durationMs get() = call.durationMs?.takeIf { it >= 0 }
    val lineRange: IntRange? get() = if (firstLine != null && lastLine != null) firstLine..lastLine else null
    val totals = files.takeIf { it.isNotEmpty() }?.let { rows ->
        ToolDiffTotals(rows.sumOf { it.totals.additions }, rows.sumOf { it.totals.deletions })
    }
}

private val rangeSuffix = Regex("""\s+\(lines? (\d+)(?:[-–](\d+))?\)$""")
private val sedRange = Regex("""(\d+)(?:,(\d+))?p""")
private val imagePath = Regex("""file://.*\.(png|jpe?g|webp|gif)(\?.*)?$""", RegexOption.IGNORE_CASE)

private fun MatchResult.validRange(): IntRange? {
    val first = groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val last = groupValues[2].ifEmpty { groupValues[1] }.toIntOrNull() ?: return null
    return (first..last).takeIf { last >= first }
}

internal fun outcomeOf(call: ToolCall) = when {
    call.status == "RUNNING" -> ToolRowOutcome.RUNNING
    call.status in listOf("PENDING_APPROVAL", "AWAITING_CHOICE", "PENDING", "WAITING") -> ToolRowOutcome.WAITING
    call.status in listOf("TERMINATED", "REJECTED", "STOPPED", "CANCELLED", "CANCELED", "INTERRUPTED", "ABORTED") -> ToolRowOutcome.STOPPED
    isGrepNoMatch(call) -> ToolRowOutcome.NO_MATCHES
    call.status == "FAILED" || (call.exitCode != null && call.exitCode != 0) -> ToolRowOutcome.FAILED
    call.status == "SUCCESS" -> ToolRowOutcome.SUCCESS
    else -> ToolRowOutcome.UNKNOWN
}

internal fun ToolCall.isTurnDiffSummary(): Boolean = toolType == ToolType.EDIT_FILE &&
    (name == "files_changed" || id.startsWith("turn_diff_") && interactionType == "codex")

/** Each call revision owns its result. A replaced effect can only publish to its old state. */
internal class ToolRowSnapshot(private val call: ToolCall, private val project: String?) {
    private val state = mutableStateOf(deriveMetadata(call, project, parsePatch = false))
    val row get() = state.value
    val needsPatch = call.toolType == ToolType.EDIT_FILE && row.outcome == ToolRowOutcome.SUCCESS &&
        !call.detailPending && call.output.length in 1..2_000_000

    suspend fun resolve() {
        if (!needsPatch) return
        state.value = withContext(Dispatchers.Default) { toolRowMetadata(call, project) }
    }
}

@Composable
internal fun rememberToolRow(call: ToolCall, project: String?): ToolRowMetadata {
    val snapshot = remember(call, project) { ToolRowSnapshot(call, project) }
    if (snapshot.needsPatch) LaunchedEffect(snapshot) { snapshot.resolve() }
    return snapshot.row
}

internal fun toolRowMetadata(call: ToolCall, project: String? = null): ToolRowMetadata =
    deriveMetadata(call, project, parsePatch = true)

private fun deriveMetadata(call: ToolCall, project: String?, parsePatch: Boolean): ToolRowMetadata {
    val type = call.toolType
    val outcome = outcomeOf(call)
    val edit = type == ToolType.EDIT_FILE
    val aggregate = call.isTurnDiffSummary()
    val shell = type == ToolType.BASH || call.name == "shell"
    val words = if (shell) singleShellWords(call.command) else emptyList()
    val command = call.command.trim()
    val suffix = if (type == ToolType.VIEW_FILE || edit) rangeSuffix.find(command) else null
    val sed = if (type == ToolType.VIEW_FILE && words?.size == 4 &&
        words[0].substringAfterLast('/') == "sed" && words[1] == "-n") sedRange.matchEntire(words[2])?.validRange() else null
    val range = sed ?: suffix?.validRange()
    val first = range?.first ?: call.firstLine?.takeIf { it > 0 }
    val last = range?.last ?: if (first != null && type == ToolType.VIEW_FILE && !call.detailPending &&
        outcome == ToolRowOutcome.SUCCESS && call.output.isNotEmpty()) {
        val count = call.output.count { it == '\n' } + if (call.output.endsWith('\n')) 0 else 1
        (first.toLong() + count - 1).takeIf { it <= Int.MAX_VALUE }?.toInt()
    } else null
    val path = call.filePath?.takeIf { it.isNotBlank() } ?: when {
        sed != null -> words?.last()
        words?.size == 2 && words.first().substringAfterLast('/') in listOf("cat", "ls") &&
            !words.last().startsWith('-') -> words.last()
        else -> null
    }
    val files = if (parsePatch && edit && outcome == ToolRowOutcome.SUCCESS && !call.detailPending)
        parseToolPatch(call, path) else emptyList()
    val target = path ?: files.singleOrNull()?.path ?: when {
        aggregate || files.size > 1 || type == ToolType.MCP -> null
        else -> command.removeSuffix(suffix?.value.orEmpty()).trim().takeIf { it.isNotEmpty() }
    }
    // Codex's read action carries a shell command, not a filePath. Keep the original call intact.
    val headline = if (path != null && call.filePath == null && type == ToolType.VIEW_FILE)
        call.copy(filePath = path, command = path + (range?.let { " (lines " + it.first + "-" + it.last + ")" } ?: ""))
    else call
    return ToolRowMetadata(call, target, toolCallHeadline(headline, project), first, last, outcome,
        words == null, aggregate, files, canGroupTool(call, outcome))
}

// Feed folding needs only eligibility. Defer path, shell and patch parsing until a row is shown.
internal fun canGroupTool(call: ToolCall, outcome: ToolRowOutcome = outcomeOf(call)): Boolean {
    val ordinary = when (call.toolType) {
        ToolType.VIEW_FILE, ToolType.EDIT_FILE, ToolType.BASH, ToolType.FIND, ToolType.GREP_SEARCH,
        ToolType.LIST_DIR, ToolType.READ_URL, ToolType.SEARCH_WEB, ToolType.MATH -> true
        else -> false
    }
    return ordinary && outcome == ToolRowOutcome.SUCCESS && call.id.isNotBlank() &&
        !call.isTurnDiffSummary() &&
        call.questionnaire == null && call.linkedConversationId == null && call.images.isEmpty() &&
        !(call.detailPending && call.toolType == ToolType.VIEW_FILE &&
            call.filePath?.substringAfterLast('.', "")?.lowercase() in deferredImageExtensions) &&
        call.name != "system_notice" && !isPreviewImageUri(call.output, call.name) &&
        !(call.output.startsWith("file://") && imagePath.matches(call.output))
}

private val hunkHeader = Regex("""@@ -\d+(?:,(\d+))? \+\d+(?:,(\d+))? @@.*""")

/** Git patches, OpenCode/Codex file sections and signed lines from the hub. Never request detail here. */
private fun parseToolPatch(call: ToolCall, fallback: String?): List<ToolFileDiff> {
    if (call.output.length !in 1..2_000_000 || '\u0000' in call.output) return emptyList()
    val files = mutableListOf<ToolFileDiff>()
    var path = fallback
    var added = 0
    var removed = 0
    var oldLeft = 0
    var newLeft = 0
    var hunk = false
    var section = false
    var git = false
    var oldPath: String? = null
    var headers = false
    var context = false
    val codex = call.interactionType == "codex"
    val hub = call.interactionType == "permission" || call.trajectoryId != null
    var start = 0
    var lineIndex = 0
    fun finish(): Boolean {
        if (oldLeft != 0 || newLeft != 0 || oldPath != null || added + removed == 0) return false
        if (!hunk && (git || headers || !(hub || call.createdFile && removed == 0 ||
                codex && !context && (added == 0 || removed == 0)))) return false
        files += ToolFileDiff(path, ToolDiffTotals(added, removed), start, lineIndex)
        start = lineIndex
        added = 0
        removed = 0
        hunk = false
        context = false
        headers = false
        return true
    }
    for (line in call.output.removeSuffix("\n").removeSuffix("\r").lineSequence()) {
        val inside = oldLeft > 0 || newLeft > 0
        when {
            line == "\\ No newline at end of file" -> Unit
            line.startsWith("▸ ") || line.startsWith("diff --git ") -> {
                if ((section || hunk || added + removed > 0 || headers || oldPath != null) && !finish()) return emptyList()
                git = line.startsWith("diff --git ")
                section = true
                path = if (git) null else line.drop(2).takeIf { it.isNotBlank() } ?: return emptyList()
            }
            !inside && line.startsWith("--- ") -> {
                if (headers && !finish()) return emptyList()
                if (oldPath != null || hunk || added + removed > 0) return emptyList()
                oldPath = line.drop(4).substringBefore('\t')
            }
            !inside && line.startsWith("+++ ") -> {
                val before = oldPath ?: return emptyList()
                val after = line.drop(4).substringBefore('\t')
                path = if (after == "/dev/null") before.removePrefix("a/") else after.removePrefix("b/")
                if (path.isNullOrBlank() || path == "/dev/null") return emptyList()
                oldPath = null
                headers = true
            }
            line.startsWith("@@") -> {
                if (inside || oldPath != null || git && !headers || !hunk && added + removed > 0) return emptyList()
                val header = hunkHeader.matchEntire(line) ?: return emptyList()
                oldLeft = header.groupValues[1].ifEmpty { "1" }.toIntOrNull() ?: return emptyList()
                newLeft = header.groupValues[2].ifEmpty { "1" }.toIntOrNull() ?: return emptyList()
                hunk = true
            }
            git && !headers && (line.startsWith("index ") || line.startsWith("new file mode ") ||
                line.startsWith("deleted file mode ") || line.startsWith("old mode ") || line.startsWith("new mode ") ||
                line.startsWith("similarity index ") || line.startsWith("rename from ") || line.startsWith("rename to ")) -> Unit
            else -> {
                if (oldPath != null || hunk && !inside || headers && !hunk) return emptyList()
                when (line.firstOrNull()) {
                    '+' -> { added++; if (hunk) newLeft-- }
                    '-' -> { removed++; if (hunk) oldLeft-- }
                    ' ' -> { context = true; if (hunk) { oldLeft--; newLeft-- } }
                    else -> return emptyList()
                }
                if (oldLeft < 0 || newLeft < 0) return emptyList()
            }
        }
        lineIndex++
    }
    return if (finish()) files else emptyList()
}

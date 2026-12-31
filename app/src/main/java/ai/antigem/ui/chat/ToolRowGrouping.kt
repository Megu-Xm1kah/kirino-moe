package ai.antigem.ui.chat

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.MarkdownBlock

internal data class ToolRowSummary(
    val toolCount: Int,
    val thoughtCount: Int?,
    val outcomes: Map<ToolRowOutcome, Int>,
    val totals: ToolDiffTotals?,
    /** Sum of recorded call durations, never elapsed wall time for parallel tools. */
    val summedDurationMs: Long?
)

/** A Codex turn_diff is a presentation of edits, never another execution.
 * Without a turn ID on the individual calls we cannot safely substitute it for missing patches.
 */
internal fun summarizeToolRows(rows: List<ToolRowMetadata>, thoughts: Int = 0): ToolRowSummary {
    val calls = rows.filterNot { it.isTurnDiff }
    val edits = calls.filter { it.type == ToolType.EDIT_FILE }
    val totals = when {
        rows.size == 1 && rows.first().isTurnDiff -> rows.first().totals
        edits.isEmpty() || edits.any { it.totals == null || it.id.isBlank() } -> null
        edits.distinctBy { it.id }.size != edits.size -> null
        else -> {
            val additions = edits.sumOf { checkNotNull(it.totals).additions.toLong() }
            val deletions = edits.sumOf { checkNotNull(it.totals).deletions.toLong() }
            if (additions > Int.MAX_VALUE || deletions > Int.MAX_VALUE) null
            else ToolDiffTotals(additions.toInt(), deletions.toInt())
        }
    }
    var duration: Long? = if (calls.isEmpty()) null else 0L
    for (row in calls) {
        val ms = row.durationMs
        val sum = duration ?: break
        duration = if (ms == null || ms > Long.MAX_VALUE - sum) null else sum + ms
    }
    return ToolRowSummary(calls.size, thoughts.takeIf { it > 0 },
        calls.groupingBy { it.outcome }.eachCount(), totals, duration)
}

/** Original items retain feed keys, selection targets and expansion order, including non-tool barriers. */
internal class ToolRowGroup(
    val items: List<ChatFeedItem>,
    private val calls: List<ToolCall>,
    project: String?
) {
    val tools by lazy { calls.map { toolRowMetadata(it, project) } }
    val grouped get() = calls.size >= 3
    val type get() = calls.firstOrNull()?.toolType
    val summary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        summarizeToolRows(tools, items.count {
            it is ChatFeedItem.AssistantThinking ||
                it is ChatFeedItem.AssistantBlock && it.block is MarkdownBlock.AgentThought
        })
    }
}

/** Supply chronological feed items before any filtering. A missing block also breaks a run. */
internal fun groupToolRows(items: List<ChatFeedItem>, project: String? = null): List<ToolRowGroup> = buildList {
    val pending = ArrayList<ChatFeedItem.AssistantBlock>()
    val tools = ArrayList<ToolCall>()
    val ids = hashSetOf<String>()
    fun flush() {
        if (tools.size >= 3) {
            add(ToolRowGroup(pending.toList(), tools.toList(), project))
        } else {
            for (i in tools.indices) add(ToolRowGroup(listOf(pending[i]), listOf(tools[i]), project))
        }
        pending.clear()
        tools.clear()
        ids.clear()
    }
    for (item in items) {
        val block = item as? ChatFeedItem.AssistantBlock
        val call = (block?.block as? MarkdownBlock.AgentTool)?.toolCall
        if (block == null || call == null || !canGroupTool(call)) {
            flush()
            add(ToolRowGroup(listOf(item), listOfNotNull(call), project))
            continue
        }
        val previous = pending.lastOrNull()
        if (previous != null && (call.toolType != tools.last().toolType || call.id in ids ||
                call.createdFile != tools.last().createdFile ||
                previous.messageId == block.messageId && block.blockIndex != previous.blockIndex + 1)) {
            flush()
        }
        pending.add(block)
        tools.add(call)
        ids.add(call.id)
    }
    flush()
}

internal fun List<ChatFeedItem>.foldToolRuns(enabled: Boolean, open: Set<String>): List<ChatFeedItem> {
    if (!enabled || size < 3) return this
    // An expanded activity already owns its disclosure, totals and individual rows.
    val visibleSteps = asSequence().filterIsInstance<ChatFeedItem.StepGroup>()
        .filter { it.expanded }.flatMap { it.steps.asSequence() }.map { it.key }.toHashSet()
    return buildList {
        for (run in groupToolRows(this@foldToolRuns)) {
            if (!run.grouped || run.items.any { it.key in visibleSteps }) {
                addAll(run.items)
                continue
            }
            val steps = run.items.filterIsInstance<ChatFeedItem.AssistantBlock>()
            val id = "tools_" + steps.first().key
            val expanded = "steps_$id" in open
            val continues = steps.last().timelineEnd == false
            add(ChatFeedItem.StepGroup(id, steps, expanded, false, 0L, 0L,
                connectedAbove = steps.first().timelineEnd != null, connectedBelow = continues))
            if (expanded) steps.forEachIndexed { index, step ->
                add(step.copy(timelineEnd = !continues && index == steps.lastIndex))
            }
        }
    }
}

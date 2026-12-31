package ai.antigem.ui.chat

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
internal data class ToolRowGroup(
    val items: List<ChatFeedItem>,
    val tools: List<ToolRowMetadata>
) {
    val grouped get() = tools.size >= 3
    val type get() = tools.firstOrNull()?.type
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
    val tools = ArrayList<ToolRowMetadata>()
    val ids = hashSetOf<String>()
    fun flush() {
        if (tools.size >= 3) {
            add(ToolRowGroup(pending.toList(), tools.toList()))
        } else {
            for (i in tools.indices) add(ToolRowGroup(listOf(pending[i]), listOf(tools[i])))
        }
        pending.clear()
        tools.clear()
        ids.clear()
    }
    for (item in items) {
        val block = item as? ChatFeedItem.AssistantBlock
        val call = (block?.block as? MarkdownBlock.AgentTool)?.toolCall
        val row = call?.let { toolRowMetadata(it, project) }
        if (block == null || row == null || !row.canGroup) {
            flush()
            add(ToolRowGroup(listOf(item), listOfNotNull(row)))
            continue
        }
        val previous = pending.lastOrNull()
        if (previous != null && (row.type != tools.last().type || row.id in ids ||
                row.call.createdFile != tools.last().call.createdFile ||
                previous.messageId == block.messageId && block.blockIndex != previous.blockIndex + 1)) {
            flush()
        }
        pending.add(block)
        tools.add(row)
        ids.add(row.id)
    }
    flush()
}

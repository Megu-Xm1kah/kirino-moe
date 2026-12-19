package ai.antigem.data.nativecore

import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.ui.components.AlertType
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.StemKind
import ai.antigem.ui.components.TableAlignment
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native Markdown block parser (`rust/kirino-core`) behind JNI.
 *
 * The Rust core mirrors `parseMarkdownBlocks` in `MarkdownContent.kt` and returns the blocks in a compact binary
 * format (see `rust/kirino-core/src/wire.rs`). Blocks that need Kotlin data are finished here: tool call cards are
 * resolved against the chat's [ToolCall]s, error payloads go through [parseError], and the default titles are the
 * localized `L` strings. When the library is missing (armeabi-v7a, host tests) or anything goes wrong, [parseBlocks]
 * returns null and the caller uses the Kotlin parser.
 */
object NativeMarkdown {
    /** Magic and format version of the wire format: "KMD" + version 1. Must match `wire::MAGIC`. */
    private const val MAGIC = 0x4B4D4401

    /** Magic and format version of the inline span format: "KMI" + version 1. Must match `inline::INLINE_MAGIC`. */
    private const val INLINE_MAGIC = 0x4B4D4901

    // Block tags, ToolRef kinds and enum codes: must match rust/kirino-core/src/wire.rs.
    private const val TAG_PARAGRAPH = 0
    private const val TAG_ALERT = 1
    private const val TAG_AGENT_ERROR_RAW = 2
    private const val TAG_AGENT_TOOL_REF = 3
    private const val TAG_AGENT_THOUGHT = 4
    private const val TAG_HEADER = 5
    private const val TAG_BULLET = 6
    private const val TAG_NUMBERED = 7
    private const val TAG_TASK = 8
    private const val TAG_BLOCKQUOTE = 9
    private const val TAG_CODE = 10
    private const val TAG_MATH = 11
    private const val TAG_MERMAID = 12
    private const val TAG_STEM = 13
    private const val TAG_INTERACTIVE_UI = 14
    private const val TAG_MEMORY_CHIP = 15
    private const val TAG_IMAGE = 16
    private const val TAG_VIDEO = 17
    private const val TAG_YOUTUBE_VIDEO = 18
    private const val TAG_DETAILS = 19
    private const val TAG_TABLE = 20
    private const val TAG_HORIZONTAL_RULE = 21

    private const val TOOL_MARKER = 0
    private const val TOOL_UNIFIED = 1
    private const val TOOL_CHOICE = 2
    private const val TOOL_EXEC_CMD = 3
    private const val TOOL_WEB_SEARCH = 4
    private const val TOOL_READ_URL = 5

    /** True when the native library could be loaded for this ABI. */
    val isAvailable: Boolean = KirinoCoreLib.isAvailable

    @JvmStatic
    private external fun nativeParseBlocks(input: String): ByteArray?

    @JvmStatic
    private external fun nativeParseInlineSpans(input: String): ByteArray?

    /**
     * Parses [rawText] with the Rust core. [toolCalls] resolves the tool markers the text embeds (exactly like the
     * Kotlin parser) and [parseError] turns an error payload into its card. Returns null when the library is not
     * available or the payload cannot be decoded, so the caller falls back to the Kotlin parser.
     */
    fun parseBlocks(
        rawText: String,
        toolCalls: List<ToolCall>,
        parseError: (String) -> MarkdownBlock.AgentError
    ): List<MarkdownBlock>? {
        if (!isAvailable) return null
        val bytes = runCatching { nativeParseBlocks(rawText) }.getOrNull() ?: return null
        return runCatching { decode(bytes, toolCalls, parseError) }.getOrNull()
    }

    /**
     * One inline Markdown token: [kind] is a code of `inline::InlineKind` and [start]/[end] are UTF-16 indices
     * in the source text (the indices Android's AnnotatedString uses).
     */
    data class InlineSpan(val kind: Int, val start: Int, val end: Int)

    /**
     * Tokenizes inline Markdown (links, code, math, emphasis, HTML tags) with the Rust core. Returns null when
     * the library is missing or the payload cannot be decoded, so the caller keeps its Kotlin formatting.
     */
    fun parseInlineSpans(text: String): List<InlineSpan>? {
        if (!isAvailable) return null
        val bytes = runCatching { nativeParseInlineSpans(text) }.getOrNull() ?: return null
        return runCatching { decodeInlineSpans(bytes) }.getOrNull()
    }

    private fun decodeInlineSpans(bytes: ByteArray): List<InlineSpan>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != INLINE_MAGIC) return null
        val count = buffer.int
        // every span takes nine bytes, so a count larger than the payload is corrupt
        if (count < 0 || count > bytes.size / 9) return null
        val spans = ArrayList<InlineSpan>(count)
        repeat(count) {
            val kind = buffer.get().toInt() and 0xFF
            val start = buffer.int
            val end = buffer.int
            if (start < 0 || end < start) return null
            spans.add(InlineSpan(kind, start, end))
        }
        if (buffer.hasRemaining()) return null
        return spans
    }

    // -----------------------------------------------------------------------------------------------------------
    // Wire decoding
    // -----------------------------------------------------------------------------------------------------------

    /** A tool card waiting for [resolve]: the Rust core does not know the chat's tool calls. */
    private data class ToolRef(
        val kind: Int,
        val name: String,
        val command: String,
        val resolve: Boolean,
        /** Parse invocation path: [] is the top-level parse, [1] its first nested parse, [1, 2] ... */
        val path: List<Int>
    )

    private sealed interface WireBlock {
        data class Plain(val block: MarkdownBlock) : WireBlock
        data class Tool(val reference: ToolRef) : WireBlock
    }

    private fun plain(block: MarkdownBlock): WireBlock = WireBlock.Plain(block)

    private fun decode(
        bytes: ByteArray,
        toolCalls: List<ToolCall>,
        parseError: (String) -> MarkdownBlock.AgentError
    ): List<MarkdownBlock>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return null
        val count = buffer.int
        // Every block takes at least one byte, so a count larger than the payload is corrupt.
        if (count < 0 || count > bytes.size) return null
        val raw = ArrayList<WireBlock>(count)
        repeat(count) { raw.add(readBlock(buffer, parseError)) }
        if (buffer.hasRemaining()) return null
        return resolve(raw, toolCalls)
    }

    private fun readBlock(
        buffer: ByteBuffer,
        parseError: (String) -> MarkdownBlock.AgentError
    ): WireBlock {
        return when (val tag = buffer.get().toInt() and 0xFF) {
            TAG_PARAGRAPH -> plain(MarkdownBlock.Paragraph(buffer.readString()))
            TAG_ALERT -> {
                val type = AlertType.entries.getOrNull(buffer.get().toInt()) ?: AlertType.NOTE
                val title = buffer.readOptString()
                plain(MarkdownBlock.Alert(type = type, title = title, text = buffer.readString()))
            }
            TAG_AGENT_ERROR_RAW -> plain(parseError(buffer.readString()))
            TAG_AGENT_TOOL_REF -> {
                val kind = buffer.get().toInt()
                val name = buffer.readString()
                val command = buffer.readString()
                val resolve = buffer.readBool()
                val pathCount = buffer.readCount(4)
                val path = ArrayList<Int>(pathCount)
                repeat(pathCount) { path.add(buffer.int) }
                WireBlock.Tool(ToolRef(kind, name, command, resolve, path))
            }
            TAG_AGENT_THOUGHT -> {
                val thought = buffer.readString()
                val duration = buffer.readOptLong()
                val streaming = buffer.readBool()
                // An empty thought is the "still thinking" placeholder.
                plain(MarkdownBlock.AgentThought(thought.ifEmpty { L.components.markdown.thinking }, duration, streaming))
            }
            TAG_HEADER -> plain(MarkdownBlock.Header(buffer.int, buffer.readString()))
            TAG_BULLET -> plain(MarkdownBlock.Bullet(buffer.int, buffer.readString()))
            TAG_NUMBERED -> plain(MarkdownBlock.Numbered(buffer.readString(), buffer.readString()))
            TAG_TASK -> plain(MarkdownBlock.Task(buffer.readBool(), buffer.readString()))
            TAG_BLOCKQUOTE -> plain(MarkdownBlock.Blockquote(buffer.readString()))
            TAG_CODE -> plain(MarkdownBlock.Code(buffer.readString(), buffer.readString()))
            TAG_MATH -> plain(MarkdownBlock.Math(buffer.readString(), buffer.readBool()))
            TAG_MERMAID -> plain(MarkdownBlock.Mermaid(buffer.readString()))
            TAG_STEM -> {
                val kind = StemKind.entries.getOrNull(buffer.get().toInt()) ?: StemKind.SMILES
                plain(MarkdownBlock.Stem(kind, buffer.readString()))
            }
            TAG_INTERACTIVE_UI -> {
                val htmlCode = buffer.readString()
                val title = buffer.readString().ifEmpty { L.components.markdown.interactiveApp }
                val entry = buffer.readString()
                val fileCount = buffer.readCount(8)
                val files = LinkedHashMap<String, String>(fileCount)
                repeat(fileCount) { files[buffer.readString()] = buffer.readString() }
                val sitePath = buffer.readString()
                val complete = buffer.readBool()
                plain(
                    MarkdownBlock.InteractiveUi(
                        htmlCode = htmlCode,
                        title = title,
                        entry = entry,
                        files = files,
                        sitePath = sitePath,
                        complete = complete
                    )
                )
            }
            TAG_MEMORY_CHIP -> plain(MarkdownBlock.MemoryChip(buffer.readString(), buffer.readBool()))
            TAG_IMAGE -> plain(MarkdownBlock.Image(buffer.readString(), buffer.readString()))
            TAG_VIDEO -> plain(MarkdownBlock.Video(buffer.readString(), buffer.readString()))
            TAG_YOUTUBE_VIDEO -> {
                val videoId = buffer.readString()
                val originalUrl = buffer.readString()
                val title = buffer.readOptString() ?: L.components.markdown.youtubeVideo
                val thumbnail = buffer.readOptString()
                plain(MarkdownBlock.YouTubeVideo(videoId, originalUrl, title, thumbnail))
            }
            TAG_DETAILS -> {
                val summary = buffer.readString().ifEmpty { L.common.details }
                val body = buffer.readString()
                val defaultOpen = buffer.readBool()
                plain(MarkdownBlock.Details(summary, body, defaultOpen))
            }
            TAG_TABLE -> {
                val headers = buffer.readStrings()
                val rowCount = buffer.readCount(4)
                val rows = ArrayList<List<String>>(rowCount)
                repeat(rowCount) { rows.add(buffer.readStrings()) }
                val alignmentCount = buffer.readCount(1)
                val alignments = ArrayList<TableAlignment>(alignmentCount)
                repeat(alignmentCount) {
                    alignments.add(TableAlignment.entries.getOrNull(buffer.get().toInt()) ?: TableAlignment.LEFT)
                }
                plain(MarkdownBlock.Table(headers, rows, alignments))
            }
            TAG_HORIZONTAL_RULE -> plain(MarkdownBlock.HorizontalRule)
            else -> error("unknown block tag $tag")
        }
    }

    // -----------------------------------------------------------------------------------------------------------
    // Tool card resolution (the Kotlin parser's inline matching, in block order)
    // -----------------------------------------------------------------------------------------------------------

    private fun resolve(blocks: List<WireBlock>, toolCalls: List<ToolCall>): List<MarkdownBlock> {
        val out = ArrayList<MarkdownBlock>(blocks.size)
        // One handled-ids set per parse invocation: nested parses (text after </details>) have their own, and their
        // cards join the parent's set once the nested parse is over. Paths identify invocations, so two sibling
        // nested parses never share a set, just like two Kotlin recursive calls.
        val scopeSets = HashMap<List<Int>, MutableSet<String>>()
        var currentPath: List<Int> = emptyList()
        fun scopeSet(path: List<Int>): MutableSet<String> {
            var common = 0
            while (common < currentPath.size && common < path.size && currentPath[common] == path[common]) common++
            // Close the invocations that are not ancestors of this one, handing their ids to their parent.
            for (depth in currentPath.size downTo common + 1) {
                val closing = currentPath.subList(0, depth).toList()
                val ids = scopeSets.remove(closing) ?: HashSet()
                scopeSets.getOrPut(closing.subList(0, depth - 1).toList()) { HashSet() }.addAll(ids)
            }
            // Open this invocation's chain.
            for (depth in 0..path.size) {
                scopeSets.getOrPut(path.subList(0, depth).toList()) { HashSet() }
            }
            currentPath = path
            return scopeSets.getOrPut(path.toList()) { HashSet() }
        }
        for (wire in blocks) {
            when (wire) {
                is WireBlock.Plain -> out.add(wire.block)
                is WireBlock.Tool -> {
                    val reference = wire.reference
                    val handled = scopeSet(reference.path)
                    val calls = if (reference.resolve) toolCalls else emptyList()
                    val tool = resolveTool(reference, calls, handled) ?: continue
                    handled.add(tool.id)
                    out.add(MarkdownBlock.AgentTool(tool))
                }
            }
        }
        // Tool calls the text did not place get their card at the end.
        val handledTools = out.filterIsInstance<MarkdownBlock.AgentTool>().map { it.toolCall }
        val handledIds = handledTools.map { it.id }.toSet()
        toolCalls.filter { it.id !in handledIds }.forEach { orphan ->
            val orphanNorm = AgyHubClient.normalizeToolName(orphan.name)
            val alreadyCovered = handledTools.any {
                AgyHubClient.normalizeToolName(it.name) == orphanNorm &&
                    (it.command == orphan.command || it.command.isBlank() || orphan.command.isBlank())
            }
            if (!alreadyCovered) out.add(MarkdownBlock.AgentTool(orphan))
        }
        return out
    }

    private fun resolveTool(reference: ToolRef, calls: List<ToolCall>, handledIds: Set<String>): ToolCall? =
        when (reference.kind) {
            TOOL_MARKER -> {
                val toolId = reference.name
                val targetStep = toolId.substringAfterLast("_")
                calls.find { it.id == toolId }
                    ?: calls.find { it.id !in handledIds && it.id.substringAfterLast("_") == targetStep }
                    ?: calls.find {
                        it.id !in handledIds &&
                            AgyHubClient.normalizeToolName(it.name) ==
                            AgyHubClient.normalizeToolName(toolId.substringBefore("_").removePrefix("tool_"))
                    }
            }
            TOOL_UNIFIED -> calls.find { it.command == reference.command }
                ?: ToolCall(
                    name = reference.name,
                    command = reference.command,
                    status = if (reference.name == "ask_choices") "AWAITING_CHOICE" else "RUNNING"
                )
            TOOL_CHOICE -> calls.find {
                it.command == reference.command && (it.name == "ask_choices" || it.name == "user_choice")
            } ?: ToolCall(name = "ask_choices", command = reference.command, status = "AWAITING_CHOICE")
            TOOL_EXEC_CMD -> calls.find { it.command == reference.command }
                ?: ToolCall(command = reference.command, status = "RUNNING")
            TOOL_WEB_SEARCH -> calls.find { it.command == reference.command && it.name == "web_search" }
                ?: ToolCall(name = "web_search", command = reference.command, status = "RUNNING")
            TOOL_READ_URL -> calls.find { it.command == reference.command && it.name == "read_url" }
                ?: ToolCall(name = "read_url", command = reference.command, status = "RUNNING")
            else -> null
        }

    // -----------------------------------------------------------------------------------------------------------
    // ByteBuffer readers
    // -----------------------------------------------------------------------------------------------------------

    private fun ByteBuffer.readBool(): Boolean = get().toInt() != 0

    private fun ByteBuffer.readString(): String {
        val length = int
        require(length >= 0 && length <= remaining()) { "bad string length $length" }
        val bytes = ByteArray(length)
        get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun ByteBuffer.readOptString(): String? = if (readBool()) readString() else null

    private fun ByteBuffer.readOptLong(): Long? = if (readBool()) long else null

    /** A count that still fits the payload (each item takes at least [minBytes]). */
    private fun ByteBuffer.readCount(minBytes: Int): Int {
        val count = int
        require(count >= 0 && count.toLong() * minBytes <= remaining()) { "bad count $count" }
        return count
    }

    private fun ByteBuffer.readStrings(): List<String> {
        val count = readCount(4)
        val values = ArrayList<String>(count)
        repeat(count) { values.add(readString()) }
        return values
    }
}

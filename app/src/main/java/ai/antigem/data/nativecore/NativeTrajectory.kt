package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native trajectory scanner (`rust/kirino-core/src/trajectory.rs`) behind JNI: tool-name aliases, the last user
 * step index with per-step summaries, text attachment markers, and step error fields.
 *
 * Payloads are versioned little-endian buffers (see the encoders in `trajectory.rs`). Null when the library is
 * missing (armeabi-v7a, host tests) or a payload is invalid, so `TrajectoryParser` falls back to its Kotlin code.
 */
object NativeTrajectory {
    /** Magic and format version of the attachment list: "KTA" + version 1. Must match `trajectory::ATTACHMENTS_MAGIC`. */
    private const val ATTACHMENTS_MAGIC = 0x4B544101

    /** Magic and format version of the step summary list: "KTS" + version 1. Must match `trajectory::SUMMARIES_MAGIC`. */
    private const val SUMMARIES_MAGIC = 0x4B545301

    /** Magic and format version of the step error payload: "KTE" + version 1. Must match `trajectory::STEP_ERROR_MAGIC`. */
    private const val STEP_ERROR_MAGIC = 0x4B544501

    // Attachment kinds: must match trajectory::AttachmentKind.
    const val ATTACHMENT_IMAGE = 0
    const val ATTACHMENT_FILE = 1

    // Error title kinds: must match trajectory::ErrorTitle.
    const val TITLE_AGENT_EXECUTION = 0
    const val TITLE_AUTHENTICATION = 1
    const val TITLE_QUOTA = 2
    const val TITLE_MODEL_CONFIGURATION = 3
    const val TITLE_NETWORK = 4

    @JvmStatic
    private external fun nativeNormalizeToolName(name: String): String?

    @JvmStatic
    private external fun nativeSummarizeSteps(stepsJson: String): ByteArray?

    @JvmStatic
    private external fun nativeExtractAttachments(userText: String): ByteArray?

    @JvmStatic
    private external fun nativeExtractStepError(stepJson: String): ByteArray?

    /** One text attachment marker, [kind] is one of the `ATTACHMENT_*` codes. */
    data class TextAttachment(val kind: Int, val name: String, val path: String)

    /** One step of a trajectory payload. */
    data class StepSummary(
        val position: Int,
        val stepIndex: Int,
        val isUser: Boolean,
        val stepType: String,
        val userText: String,
        val thought: String,
        val response: String
    )

    /** The steps of one payload and the index of its last user step (-1 when none). */
    data class StepSummaries(val lastUserStepIndex: Int, val steps: List<StepSummary>)

    /** The fields of one step error; [title] is one of the `TITLE_*` codes. */
    data class StepError(
        val title: Int,
        val userMessage: String,
        val shortError: String,
        val fullError: String,
        val errorCode: Int?,
        val errorId: String,
        val rawJson: String?
    )

    /** `TrajectoryParser.normalizeToolName` in Rust. */
    fun normalizeToolName(name: String): String? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeNormalizeToolName(name) }.getOrNull()
    }

    /** One pass over a steps JSON array. [stepsJson] must be the array itself. */
    fun summarizeSteps(stepsJson: String): StepSummaries? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeSummarizeSteps(stepsJson) }.getOrNull() ?: return null
        return runCatching { decodeSummaries(bytes) }.getOrNull()
    }

    /** The `[Attached Image: …]` and `[Attached File: …]` markers of a user message, images first. */
    fun extractAttachments(userText: String): List<TextAttachment>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeExtractAttachments(userText) }.getOrNull() ?: return null
        return runCatching { decodeAttachments(bytes) }.getOrNull()
    }

    /** The error fields of one trajectory step, or null when it has no error. */
    fun extractStepError(stepJson: String): StepError? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeExtractStepError(stepJson) }.getOrNull() ?: return null
        return runCatching { decodeStepError(bytes) }.getOrNull()
    }

    // -----------------------------------------------------------------------------------------------------------
    // Wire decoding
    // -----------------------------------------------------------------------------------------------------------

    private fun ByteBuffer.readString(): String? {
        if (remaining() < 4) return null
        val length = int
        if (length < 0 || length > remaining()) return null
        val bytes = ByteArray(length)
        get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun decodeAttachments(bytes: ByteArray): List<TextAttachment>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != ATTACHMENTS_MAGIC) return null
        val count = buffer.int
        // every attachment takes at least a kind and two string lengths
        if (count < 0 || count > bytes.size / 9) return null
        val attachments = ArrayList<TextAttachment>(count)
        repeat(count) {
            val kind = buffer.get().toInt() and 0xFF
            if (kind != ATTACHMENT_IMAGE && kind != ATTACHMENT_FILE) return null
            val name = buffer.readString() ?: return null
            val path = buffer.readString() ?: return null
            attachments.add(TextAttachment(kind, name, path))
        }
        if (buffer.hasRemaining()) return null
        return attachments
    }

    internal fun decodeSummaries(bytes: ByteArray): StepSummaries? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != SUMMARIES_MAGIC) return null
        val lastUserStepIndex = buffer.int
        val count = buffer.int
        // every step takes at least two ints, a flag and four string lengths
        if (count < 0 || count > bytes.size / 25) return null
        val steps = ArrayList<StepSummary>(count)
        repeat(count) {
            val position = buffer.int
            val stepIndex = buffer.int
            val isUser = buffer.get().toInt() != 0
            val stepType = buffer.readString() ?: return null
            val userText = buffer.readString() ?: return null
            val thought = buffer.readString() ?: return null
            val response = buffer.readString() ?: return null
            steps.add(StepSummary(position, stepIndex, isUser, stepType, userText, thought, response))
        }
        if (buffer.hasRemaining()) return null
        return StepSummaries(lastUserStepIndex, steps)
    }

    private fun decodeStepError(bytes: ByteArray): StepError? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != STEP_ERROR_MAGIC) return null
        val title = buffer.get().toInt() and 0xFF
        if (title !in TITLE_AGENT_EXECUTION..TITLE_NETWORK) return null
        val userMessage = buffer.readString() ?: return null
        val shortError = buffer.readString() ?: return null
        val fullError = buffer.readString() ?: return null
        val hasErrorCode = buffer.get().toInt() != 0
        val errorCode = if (hasErrorCode) buffer.int else null
        val errorId = buffer.readString() ?: return null
        val hasRawJson = buffer.get().toInt() != 0
        val rawJson = if (hasRawJson) buffer.readString() ?: return null else null
        if (buffer.hasRemaining()) return null
        return StepError(title, userMessage, shortError, fullError, errorCode, errorId, rawJson)
    }
}

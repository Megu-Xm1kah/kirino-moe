package ai.antigem.data.nativecore

/**
 * The native secret scrubber and safety command matcher (`rust/kirino-core/src/scrub.rs`) behind JNI.
 *
 * [scrub] mirrors `CrashReportScrubber` and [isOutward]/[isRisky] mirror the command rules in `Policy`. Null when
 * the library is missing or the call fails, so callers use their Kotlin implementation. Inputs are never logged.
 */
object NativeScrub {
    @JvmStatic
    private external fun nativeScrub(report: String, packageName: String): String?

    @JvmStatic
    private external fun nativeIsOutward(tool: String, text: String): Int

    @JvmStatic
    private external fun nativeIsRisky(text: String): Int

    /** Takes private details out of a crash report. */
    fun scrub(report: String, packageName: String): String? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeScrub(report, packageName) }.getOrNull()
    }

    /** Whether a command leaves the machine (or an MCP tool name sends/publishes). */
    fun isOutward(tool: String, text: String): Boolean? {
        if (!KirinoCoreLib.isAvailable) return null
        return when (runCatching { nativeIsOutward(tool, text) }.getOrDefault(-1)) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    /** Whether a command is destructive or privileged. */
    fun isRisky(text: String): Boolean? {
        if (!KirinoCoreLib.isAvailable) return null
        return when (runCatching { nativeIsRisky(text) }.getOrDefault(-1)) {
            0 -> false
            1 -> true
            else -> null
        }
    }
}

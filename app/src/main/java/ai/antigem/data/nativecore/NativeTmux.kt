package ai.antigem.data.nativecore

/**
 * The native terminal byte-stream helpers (`rust/kirino-core/src/tmux.rs`) behind JNI.
 *
 * Every function returns null when the library is missing (32-bit phones, host tests), the range is invalid or
 * the call fails; `TmuxControlParser` then runs its own Kotlin implementation.
 */
object NativeTmux {
    @JvmStatic
    private external fun nativeDecodeOctalBytes(input: ByteArray, offset: Int, length: Int): ByteArray?

    @JvmStatic
    private external fun nativeEncodeToHex(input: ByteArray, offset: Int, count: Int): String?

    @JvmStatic
    private external fun nativeStripScreenTitle(input: ByteArray): ByteArray?

    /** Decodes tmux `-CC` octal escapes in `input[offset until offset + length]`. */
    fun decodeOctalBytes(input: ByteArray, offset: Int = 0, length: Int = input.size): ByteArray? =
        if (!KirinoCoreLib.isAvailable) null
        else runCatching { nativeDecodeOctalBytes(input, offset, length) }.getOrNull()

    /** Space-separated hex pairs ("1b 5b 41") of `input[offset until offset + count]`. */
    fun encodeToHex(input: ByteArray, offset: Int = 0, count: Int = input.size): String? =
        if (!KirinoCoreLib.isAvailable) null
        else runCatching { nativeEncodeToHex(input, offset, count) }.getOrNull()

    /** Strips `ESC k <title>` window-title sequences. */
    fun stripScreenTitle(input: ByteArray): ByteArray? =
        if (!KirinoCoreLib.isAvailable) null
        else runCatching { nativeStripScreenTitle(input) }.getOrNull()
}

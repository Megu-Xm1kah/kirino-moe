package ai.antigem.data.nativecore

/**
 * The native checkpoint hashing and compression (`rust/kirino-core/src/checkpoint.rs`) behind JNI.
 *
 * Hashes are 32 raw BLAKE3 bytes (see [hashHex]); compression is a size-prepended LZ4 block whose declared
 * length is checked against [maxSize] before anything is allocated. Every function returns null when the
 * library is missing or the call fails, so the checkpoint package keeps its Kotlin/Go path.
 */
object NativeCheckpoint {
    /** Absolute ceiling of one decompressed checkpoint; mirrors `checkpoint::MAX_DECOMPRESSED`. */
    const val MAX_DECOMPRESSED = 64 * 1024 * 1024

    @JvmStatic
    private external fun nativeHashBytes(input: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativeHashFile(path: String): ByteArray?

    @JvmStatic
    private external fun nativeHashDirectory(path: String, maxEntries: Int): ByteArray?

    @JvmStatic
    private external fun nativeCompress(input: ByteArray): ByteArray?

    @JvmStatic
    private external fun nativeDecompress(input: ByteArray, maxSize: Int): ByteArray?

    /** BLAKE3 of [input], 32 raw bytes. */
    fun hashBytes(input: ByteArray): ByteArray? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeHashBytes(input) }.getOrNull()
    }

    /** BLAKE3 of [input] as lowercase hex, or null. */
    fun hashHex(input: ByteArray): String? = hashBytes(input)?.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }

    /** BLAKE3 of one file, streamed. */
    fun hashFile(path: String): ByteArray? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeHashFile(path) }.getOrNull()
    }

    /** BLAKE3 of the sorted directory manifest (ignored folders skipped, at most [maxEntries] files). */
    fun hashDirectory(path: String, maxEntries: Int = 50_000): ByteArray? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeHashDirectory(path, maxEntries) }.getOrNull()
    }

    /** Compresses [input] into the checkpoint format; null above [MAX_DECOMPRESSED], which could never be read back. */
    fun compress(input: ByteArray): ByteArray? {
        if (!KirinoCoreLib.isAvailable || input.size > MAX_DECOMPRESSED) return null
        return runCatching { nativeCompress(input) }.getOrNull()
    }

    /** Decompresses a block from [compress], refusing a declared size above [maxSize] (capped at [MAX_DECOMPRESSED]). */
    fun decompress(input: ByteArray, maxSize: Int = MAX_DECOMPRESSED): ByteArray? {
        if (!KirinoCoreLib.isAvailable || maxSize <= 0) return null
        return runCatching { nativeDecompress(input, maxSize) }.getOrNull()
    }
}

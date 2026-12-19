package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native file scanner and prober (`rust/kirino-core/src/fs_scan.rs`) behind JNI.
 *
 * Directory listings and walks come back as one versioned little-endian buffer; the probe answers text or
 * binary with the same rule as `FileProbe.kt`. Every function returns null when the library is missing (32-bit
 * phones, host tests) or a payload is invalid, so callers keep their Kotlin implementation.
 */
object NativeFsScan {
    /** Mirrors `fs_scan::MAX_ENTRIES`. */
    const val MAX_ENTRIES = 50_000

    /** Magic and format version: "KML" + version 1. Must match `fs_scan::LIST_MAGIC`. */
    private const val LIST_MAGIC = 0x4B4D4C01

    /** Magic and format version: "KMW" + version 1. Must match `fs_scan::WALK_MAGIC`. */
    private const val WALK_MAGIC = 0x4B4D5701

    /** One file or folder: a name, whether it is a folder, its size and mtime (milliseconds, -1 unknown). */
    data class Entry(val name: String, val isDir: Boolean, val size: Long, val modifiedMs: Long)

    @JvmStatic
    private external fun nativeListDir(path: String, maxEntries: Int): ByteArray?

    @JvmStatic
    private external fun nativeWalk(root: String, maxEntries: Int): ByteArray?

    @JvmStatic
    private external fun nativeProbeBytes(input: ByteArray, offset: Int, length: Int): Int

    @JvmStatic
    private external fun nativeProbeFile(path: String): Int

    /** One directory, ignored folders skipped, folders first, at most [maxEntries]. */
    fun listDir(path: String, maxEntries: Int = MAX_ENTRIES): List<Entry>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeListDir(path, maxEntries) }.getOrNull() ?: return null
        return runCatching { decode(bytes, LIST_MAGIC) }.getOrNull()
    }

    /** Every entry below [root], ignored folders skipped, at most [maxEntries]. */
    fun walk(root: String, maxEntries: Int = MAX_ENTRIES): List<Entry>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeWalk(root, maxEntries) }.getOrNull() ?: return null
        return runCatching { decode(bytes, WALK_MAGIC) }.getOrNull()
    }

    /**
     * Whether `bytes[offset until offset + length]` looks like text: no NUL byte and valid UTF-8, where an
     * incomplete character at the end of a cut sample is fine. Null means "ask the Kotlin fallback".
     */
    fun probeBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Boolean? {
        if (!KirinoCoreLib.isAvailable) return null
        return when (runCatching { nativeProbeBytes(bytes, offset, length) }.getOrDefault(-1)) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    /** Whether the start of [path] looks like text. Null means "ask the Kotlin fallback". */
    fun probeFile(path: String): Boolean? {
        if (!KirinoCoreLib.isAvailable) return null
        return when (runCatching { nativeProbeFile(path) }.getOrDefault(-1)) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    /** Decodes `magic, count, then per entry: name length, name, isDir, size, mtime`. */
    private fun decode(bytes: ByteArray, expectedMagic: Int): List<Entry>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.remaining() < 8 || buffer.int != expectedMagic) return null
        val count = buffer.int
        if (count < 0 || count > MAX_ENTRIES) return null
        val entries = ArrayList<Entry>(count)
        repeat(count) {
            if (buffer.remaining() < 4) return null
            val nameLength = buffer.int
            // the name, then isDir (1) + size (8) + mtime (8)
            if (nameLength < 0 || nameLength > buffer.remaining() - 17) return null
            val name = ByteArray(nameLength).also { buffer.get(it) }.toString(Charsets.UTF_8)
            val isDir = buffer.get().toInt() != 0
            val size = buffer.long
            val modifiedMs = buffer.long
            entries.add(Entry(name, isDir, size, modifiedMs))
        }
        return entries
    }
}

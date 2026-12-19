package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native in-process `.git` reader (`rust/kirino-core/src/git.rs`) behind JNI.
 *
 * Reads `HEAD` (symbolic branch or detached id), resolves refs through loose files and `packed-refs`, and parses
 * `.git/index` v2/v3 entry paths, modes, sizes and mtimes, without spawning the `git` CLI. Null when the
 * library is missing, there is no repository, or a payload is invalid; callers fall back to the Go daemon.
 */
object NativeGit {
    /** Mirrors `git::MAX_INDEX_ENTRIES`. */
    const val MAX_INDEX_ENTRIES = 100_000

    /** Magic and format version: "KMG" + version 1. Must match `git::HEAD_MAGIC`. */
    private const val HEAD_MAGIC = 0x4B4D4701

    /** Magic and format version: "KMI" + version 1. Must match `git::INDEX_MAGIC`. */
    private const val INDEX_MAGIC = 0x4B4D4901

    /** One resolved `HEAD`. [oid] is a 40/64-char lowercase hex id when known. */
    data class Head(val reference: String?, val oid: String?, val detached: Boolean) {
        /** `main` for `refs/heads/main`, null when detached. */
        val branch: String? get() = reference?.removePrefix("refs/heads/")
    }

    /** One index entry: a path, a 40-char hex object id, mode, size, mtime and merge stage. */
    data class IndexEntry(
        val path: String,
        val oid: String,
        val mode: Int,
        val size: Int,
        val mtimeSeconds: Int,
        val mtimeNanos: Int,
        val stage: Int,
    )

    @JvmStatic
    private external fun nativeRepoRoot(path: String): String?

    @JvmStatic
    private external fun nativeHead(path: String): ByteArray?

    @JvmStatic
    private external fun nativeIndex(path: String, maxEntries: Int): ByteArray?

    /** The checkout root for [path] (worktree root, or the bare repository), or null. */
    fun repoRoot(path: String): String? {
        if (!KirinoCoreLib.isAvailable) return null
        return runCatching { nativeRepoRoot(path) }.getOrNull()
    }

    /** The resolved `HEAD` of the repository containing [path], or null. */
    fun head(path: String): Head? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeHead(path) }.getOrNull() ?: return null
        return runCatching { decodeHead(bytes) }.getOrNull()
    }

    /** The index entries of the repository containing [path], or null. */
    fun index(path: String, maxEntries: Int = MAX_INDEX_ENTRIES): List<IndexEntry>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeIndex(path, maxEntries) }.getOrNull() ?: return null
        return runCatching { decodeIndex(bytes) }.getOrNull()
    }

    /** Decodes `magic, flags, oid length, oid, reference length, reference`. */
    private fun decodeHead(bytes: ByteArray): Head? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.remaining() < 9 || buffer.int != HEAD_MAGIC) return null
        val flags = buffer.get().toInt() and 0xFF
        val oid = readString(buffer) ?: return null
        val reference = readString(buffer) ?: return null
        return Head(reference = reference.ifEmpty { null }, oid = oid.ifEmpty { null }, detached = flags and 1 != 0)
    }

    /** Decodes `magic, count, then per entry: path, oid, mode, size, mtime seconds, mtime nanos, stage`. */
    internal fun decodeIndex(bytes: ByteArray): List<IndexEntry>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.remaining() < 8 || buffer.int != INDEX_MAGIC) return null
        val count = buffer.int
        // the shortest entry is 41 bytes (4 path length + empty path + 20-byte oid + four ints + stage)
        if (count < 0 || count > MAX_INDEX_ENTRIES || count > bytes.size / 41) return null
        val entries = ArrayList<IndexEntry>(count)
        repeat(count) {
            if (buffer.remaining() < 4) return null
            val pathLength = buffer.int
            // after the path length, the fixed part is 37 bytes: oid(20) + mode, size, mtime, nanos (4x4) + stage
            if (pathLength < 0 || pathLength > buffer.remaining() - 37) return null
            val path = ByteArray(pathLength).also { buffer.get(it) }.toString(Charsets.UTF_8)
            val oid = ByteArray(20).also { buffer.get(it) }.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }
            entries.add(
                IndexEntry(
                    path = path,
                    oid = oid,
                    mode = buffer.int,
                    size = buffer.int,
                    mtimeSeconds = buffer.int,
                    mtimeNanos = buffer.int,
                    stage = buffer.get().toInt() and 0xFF,
                )
            )
        }
        return entries
    }

    private fun readString(buffer: ByteBuffer): String? {
        if (buffer.remaining() < 4) return null
        val length = buffer.int
        if (length < 0 || length > buffer.remaining()) return null
        return ByteArray(length).also { buffer.get(it) }.toString(Charsets.UTF_8)
    }
}

package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native VT100 screen grid (`rust/kirino-core/src/term_grid.rs`, the `vte` parser) behind JNI.
 *
 * One bounded engine per handle (at most eight alive), created, fed, resized and destroyed by the terminal UI.
 * [snapshot] returns the screen, cursor and scrollback as one versioned buffer decoded into [Snapshot].
 * Everything returns null/false/0 when the library is missing, a handle is unknown or a payload is invalid, so
 * the terminal keeps drawing with its Kotlin state.
 */
object NativeTermGrid {
    /** Mirrors `term_grid::MAX_COLS`. */
    const val MAX_COLS = 512

    /** Mirrors `term_grid::MAX_ROWS`. */
    const val MAX_ROWS = 256

    /** Mirrors `term_grid::MAX_SCROLLBACK_LINES`. */
    const val MAX_SCROLLBACK_LINES = 20_000

    /** Magic and format version: "KMT" + version 1. Must match `term_grid::SNAPSHOT_MAGIC`. */
    private const val SNAPSHOT_MAGIC = 0x4B4D5401

    // Colors: must match term_grid::COLOR_*.
    const val COLOR_DEFAULT = 0
    const val COLOR_INDEXED_TAG = 0x01000000
    const val COLOR_RGB_TAG = 0x02000000

    // Cell attributes: must match term_grid::ATTR_*.
    const val ATTR_BOLD = 1
    const val ATTR_DIM = 2
    const val ATTR_ITALIC = 4
    const val ATTR_UNDERLINE = 8
    const val ATTR_BLINK = 16
    const val ATTR_INVERSE = 32
    const val ATTR_HIDDEN = 64
    const val ATTR_STRIKE = 128

    // One wire cell: codePoint, fg, bg (4 bytes each) and attrs (1 byte).
    private const val CELL_BYTES = 13

    /** One cell: a Unicode code point plus its colors and attributes. */
    data class Cell(val codePoint: Int, val fg: Int, val bg: Int, val attrs: Int) {
        /** The cell as a string (one code point, at most two UTF-16 units). */
        val text: String get() = if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else " "
    }

    /** A decoded screen: the visible grid, the cursor and the scrollback (oldest line first). */
    class Snapshot(
        val cols: Int,
        val rows: Int,
        val cursorX: Int,
        val cursorY: Int,
        val cursorVisible: Boolean,
        val altScreen: Boolean,
        val screen: List<Cell>,
        val scrollback: List<List<Cell>>,
    ) {
        fun cell(x: Int, y: Int): Cell? =
            if (x in 0 until cols && y in 0 until rows) screen.getOrNull(y * cols + x) else null
    }

    @JvmStatic
    private external fun nativeCreate(cols: Int, rows: Int, scrollback: Int): Long

    @JvmStatic
    private external fun nativeFeed(handle: Long, input: ByteArray): Boolean

    @JvmStatic
    private external fun nativeResize(handle: Long, cols: Int, rows: Int): Boolean

    @JvmStatic
    private external fun nativeSnapshot(handle: Long): ByteArray?

    @JvmStatic
    private external fun nativeDestroy(handle: Long)

    /** Creates a grid, or 0 when the library is missing, the size is invalid or eight grids already exist. */
    fun create(cols: Int, rows: Int, scrollback: Int = MAX_SCROLLBACK_LINES): Long {
        if (!KirinoCoreLib.isAvailable || cols <= 0 || rows <= 0) return 0
        return runCatching { nativeCreate(cols, rows, scrollback) }.getOrDefault(0)
    }

    /** Feeds terminal bytes; the parser keeps its state, so split escape sequences still work. */
    fun feed(handle: Long, input: ByteArray): Boolean =
        if (!KirinoCoreLib.isAvailable || handle == 0L) false
        else runCatching { nativeFeed(handle, input) }.getOrDefault(false)

    /** Resizes the screen (clamped to [MAX_COLS] x [MAX_ROWS]). */
    fun resize(handle: Long, cols: Int, rows: Int): Boolean =
        if (!KirinoCoreLib.isAvailable || handle == 0L || cols <= 0 || rows <= 0) false
        else runCatching { nativeResize(handle, cols, rows) }.getOrDefault(false)

    /** The current screen, cursor and scrollback, or null when the handle is unknown or the payload is bad. */
    fun snapshot(handle: Long): Snapshot? {
        if (!KirinoCoreLib.isAvailable || handle == 0L) return null
        val bytes = runCatching { nativeSnapshot(handle) }.getOrNull() ?: return null
        return runCatching { decode(bytes) }.getOrNull()
    }

    /** Releases the engine behind [handle]. Safe to call twice or with 0. */
    fun destroy(handle: Long) {
        if (!KirinoCoreLib.isAvailable || handle == 0L) return
        runCatching { nativeDestroy(handle) }
    }

    /** Decodes `magic, cols, rows, cursor, flags, scrollback count, screen cells, then per line: count, cells`. */
    private fun decode(bytes: ByteArray): Snapshot? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // header: magic (4) + four shorts (8) + flags (1) + scrollback count (4)
        if (buffer.remaining() < 17 || buffer.int != SNAPSHOT_MAGIC) return null
        val cols = buffer.short.toInt() and 0xFFFF
        val rows = buffer.short.toInt() and 0xFFFF
        val cursorX = buffer.short.toInt() and 0xFFFF
        val cursorY = buffer.short.toInt() and 0xFFFF
        val flags = buffer.get().toInt() and 0xFF
        val scrollbackCount = buffer.int
        if (cols !in 1..MAX_COLS || rows !in 1..MAX_ROWS || cursorX >= cols || cursorY >= rows) return null
        if (scrollbackCount < 0 || scrollbackCount > MAX_SCROLLBACK_LINES) return null
        val screenCells = cols.toLong() * rows
        if (screenCells * CELL_BYTES > buffer.remaining()) return null
        val screen = ArrayList<Cell>(screenCells.toInt())
        repeat(screenCells.toInt()) { screen.add(readCell(buffer) ?: return null) }
        val scrollback = ArrayList<List<Cell>>(scrollbackCount)
        repeat(scrollbackCount) {
            if (buffer.remaining() < 4) return null
            val lineLength = buffer.int
            if (lineLength < 0 || lineLength > MAX_COLS || lineLength.toLong() * CELL_BYTES > buffer.remaining()) return null
            val line = ArrayList<Cell>(lineLength)
            repeat(lineLength) { line.add(readCell(buffer) ?: return null) }
            scrollback.add(line)
        }
        return Snapshot(
            cols = cols,
            rows = rows,
            cursorX = cursorX,
            cursorY = cursorY,
            cursorVisible = flags and 1 != 0,
            altScreen = flags and 2 != 0,
            screen = screen,
            scrollback = scrollback,
        )
    }

    private fun readCell(buffer: ByteBuffer): Cell? {
        if (buffer.remaining() < CELL_BYTES) return null
        return Cell(buffer.int, buffer.int, buffer.int, buffer.get().toInt() and 0xFF)
    }
}

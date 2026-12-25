package ai.antigem.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decoding and private source storage for wallpapers.
 *
 * The private source picture is an upright, metadata-free JPEG whose longest side is bounded by [MAX_SOURCE_SIDE]
 * and whose encoded bytes are bounded by [MAX_SOURCE_BYTES] (within the limits accepted by theme bundle v1). It is
 * deliberately re-encoded from decoded pixels: EXIF, GPS and other source metadata never reach the private file or a
 * later theme bundle export. On-screen decoding is screen-aware and off the main thread, keeps its result in a small
 * byte-bounded LRU cache, and never allocates the full resolution of an oversized source picture.
 */
object WallpaperDecoder {
    /** Longest side of the private source picture (high quality for modern screens, still bounded). */
    const val MAX_SOURCE_SIDE = 4096
    /** Longest side decoded for a GUI surface, even on a very large or bogus display report. */
    const val MAX_DISPLAY_SIDE = 4096
    /** Largest private source file written; matches ThemeBundleAssets.MAX_WALLPAPER_BYTES (12 MB). */
    const val MAX_SOURCE_BYTES = 12L * 1024L * 1024L
    /** The soft copy for the Soften option: this many times smaller than the decoded picture. */
    const val SOFT_DIVISOR = 12
    const val MIN_SOFT_SIDE = 8
    /** Default side for theme picker thumbnails when no explicit minimum is asked. */
    const val DEFAULT_THUMBNAIL_SIDE = 320

    /** JPEG qualities tried in order until the encoded bytes fit [MAX_SOURCE_BYTES]. */
    private val JPEG_QUALITIES = intArrayOf(90, 85, 80, 75, 70, 60, 55, 50, 45, 40)

    /** Bound on decoded bitmaps kept by this object (sharp pictures plus thumbnails). */
    private const val MAX_CACHE_BYTES = 32L * 1024L * 1024L
    private const val MAX_CACHE_ENTRIES = 16
    private const val MODE_SCALED = 0
    private const val MODE_THUMBNAIL = 1

    data class PixelSize(val width: Int, val height: Int)

    private data class CacheKey(
        val path: String,
        val lastModified: Long,
        val length: Long,
        val mode: Int,
        val size: Int
    )

    private class CacheEntry(val bitmap: Bitmap, val bytes: Long)

    private val cacheLock = Any()
    private val cache = LinkedHashMap<CacheKey, CacheEntry>(0, 0.75f, true)
    private var cacheBytes = 0L

    // -------------------------------------------------------------------------------------------- pure sizing helpers

    /** The largest side to decode for a screen, capped to [MAX_DISPLAY_SIDE]. */
    internal fun displayMaxSide(screenWidth: Int, screenHeight: Int): Int {
        val longest = max(screenWidth, screenHeight)
        if (longest <= 0) return MAX_DISPLAY_SIDE
        return longest.coerceAtMost(MAX_DISPLAY_SIDE)
    }

    /** [width] x [height] scaled down to fit inside [maxSide] on its longest side, preserving aspect ratio. */
    internal fun fitWithin(width: Int, height: Int, maxSide: Int): PixelSize {
        if (width <= 0 || height <= 0 || maxSide <= 0) return PixelSize(0, 0)
        val longest = max(width, height)
        if (longest <= maxSide) return PixelSize(width, height)
        val scale = maxSide.toDouble() / longest.toDouble()
        val w = (width * scale).roundToInt().coerceIn(1, maxSide)
        val h = (height * scale).roundToInt().coerceIn(1, maxSide)
        return PixelSize(w, h)
    }

    /**
     * The power-of-two [BitmapFactory.Options.inSampleSize] for decoding a picture whose longest side will be at
     * least [targetMaxSide] and below twice it (or the original size when it is smaller than the target).
     */
    internal fun sampleSizeFor(width: Int, height: Int, targetMaxSide: Int): Int {
        if (width <= 0 || height <= 0 || targetMaxSide <= 0) return 1
        val longest = max(width, height).toLong()
        val target = targetMaxSide.toLong()
        var sample = 1
        while (sample < (1 shl 29) && longest / (sample.toLong() * 2L) >= target) sample *= 2
        return sample
    }

    /** Size of the tiny copy used by Soften (at least [MIN_SOFT_SIDE] px on each side). */
    internal fun softSize(width: Int, height: Int): PixelSize {
        if (width <= 0 || height <= 0) return PixelSize(0, 0)
        return PixelSize(
            (width / SOFT_DIVISOR).coerceAtLeast(MIN_SOFT_SIDE),
            (height / SOFT_DIVISOR).coerceAtLeast(MIN_SOFT_SIDE)
        )
    }

    /** Degrees clockwise to rotate for an EXIF orientation tag. */
    internal fun rotationForOrientation(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSPOSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270,
        ExifInterface.ORIENTATION_TRANSVERSE -> 270
        else -> 0
    }

    /** Whether an EXIF orientation tag asks for a horizontal mirror after rotation. */
    internal fun flipHorizontalForOrientation(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

    /** Whether an EXIF orientation tag asks for a vertical mirror. */
    internal fun flipVerticalForOrientation(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL

    /** Whether an EXIF orientation tag swaps width and height. */
    internal fun swapsDimensionsForOrientation(orientation: Int): Boolean = when (orientation) {
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270 -> true
        else -> false
    }

    /** Whether the EXIF orientation tag is a known non-normal transform. */
    internal fun isKnownOrientation(orientation: Int): Boolean = orientation in 1..8

    // ------------------------------------------------------------------------------------------ JPEG metadata scan

    /**
     * Whether [bytes] carry JPEG metadata that must not leave the app: APP1-APP15 (EXIF/GPS, XMP, ICC, IPTC…),
     * COM comments, a non-JFIF APP0, or trailing bytes after EOI. Malformed input counts as needing sanitization
     * (callers fail closed when sanitization cannot complete).
     */
    internal fun containsJpegMetadata(bytes: ByteArray): Boolean {
        val scan = scanJpeg(bytes) ?: return true
        return scan.metadataRanges.isNotEmpty() || scan.eoiEnd < bytes.size
    }

    /**
     * Removes metadata segments and trailing bytes without touching the compressed pixel data. Returns [bytes]
     * itself when it is already clean, or null when the JPEG structure is malformed.
     */
    internal fun stripJpegMetadata(bytes: ByteArray): ByteArray? {
        val scan = scanJpeg(bytes) ?: return null
        if (scan.metadataRanges.isEmpty() && scan.eoiEnd == bytes.size) return bytes
        return try {
            val out = ByteArrayOutputStream(max(16, scan.eoiEnd))
            var cursor = 0
            for (range in scan.metadataRanges) {
                if (range.first > cursor) out.write(bytes, cursor, range.first - cursor)
                if (range.last + 1 > cursor) cursor = range.last + 1
            }
            if (cursor < scan.eoiEnd) out.write(bytes, cursor, scan.eoiEnd - cursor)
            out.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    private class JpegScan(val metadataRanges: List<IntRange>, val eoiEnd: Int)

    private fun scanJpeg(bytes: ByteArray): JpegScan? {
        if (bytes.size < 4 || u8(bytes[0]) != 0xFF || u8(bytes[1]) != 0xD8) return null
        val metadata = ArrayList<IntRange>()
        var i = 2
        while (i < bytes.size) {
            val start = i
            if (u8(bytes[i]) != 0xFF) return null
            while (i < bytes.size && u8(bytes[i]) == 0xFF) i++
            if (i >= bytes.size) return null
            val marker = u8(bytes[i])
            i++
            if (marker == 0x00 || marker == 0xD8) return null
            if (marker == 0xD9) return JpegScan(metadata, i)
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (i + 2 > bytes.size) return null
            val length = (u8(bytes[i]) shl 8) or u8(bytes[i + 1])
            if (length < 2) return null
            val payloadStart = i + 2
            val segmentEnd = i + length
            if (segmentEnd > bytes.size) return null
            if (isMetadataSegment(marker, bytes, payloadStart, segmentEnd)) {
                metadata.add(start until segmentEnd)
            }
            i = segmentEnd
            if (marker == 0xDA) {
                // SOI...SOS headers are done: skip entropy-coded bytes up to the next real marker.
                while (i < bytes.size) {
                    if (u8(bytes[i]) != 0xFF) {
                        i++
                        continue
                    }
                    var j = i + 1
                    while (j < bytes.size && u8(bytes[j]) == 0xFF) j++
                    if (j >= bytes.size) return null
                    val next = u8(bytes[j])
                    if (next == 0x00 || next in 0xD0..0xD7) {
                        i = j + 1
                        continue
                    }
                    break
                }
                if (i >= bytes.size) return null
            }
        }
        return null
    }

    private fun isMetadataSegment(marker: Int, bytes: ByteArray, payloadStart: Int, segmentEnd: Int): Boolean =
        when (marker) {
            0xE0 -> !isJfifApp0(bytes, payloadStart, segmentEnd)
            in 0xE1..0xEF -> true
            0xFE -> true
            else -> false
        }

    /** A plain JFIF APP0 header is the only APP0 accepted as metadata-free. */
    private fun isJfifApp0(bytes: ByteArray, start: Int, end: Int): Boolean {
        if (end - start < 5) return false
        return u8(bytes[start]) == 'J'.code &&
            u8(bytes[start + 1]) == 'F'.code &&
            u8(bytes[start + 2]) == 'I'.code &&
            u8(bytes[start + 3]) == 'F'.code &&
            u8(bytes[start + 4]) == 0
    }

    private fun u8(value: Byte): Int = value.toInt() and 0xFF

    // --------------------------------------------------------------------------------------------- decoding

    /**
     * Decodes [uri] as a high-quality source picture: bounded to [MAX_SOURCE_SIDE], turned upright from its EXIF
     * orientation (all 8 variants) and returned as a plain Bitmap. Null when it cannot be read.
     */
    suspend fun decodeSource(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val resolver = context.applicationContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            (resolver.openInputStream(uri) ?: return@withContext null).use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return@withContext null
            val sample = sampleSizeFor(width, height, MAX_SOURCE_SIDE)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return@withContext null
            val orientation = readOrientation(resolver, uri)
            val swap = swapsDimensionsForOrientation(orientation)
            val orientedWidth = if (swap) height else width
            val orientedHeight = if (swap) width else height
            val target = fitWithin(orientedWidth, orientedHeight, MAX_SOURCE_SIDE)
            transform(decoded, orientation, target)
        } catch (_: Throwable) {
            // unreadable picture or out of memory (including the media store refusing the URI)
            null
        }
    }

    /**
     * Returns [bytes] unchanged when the JPEG has no metadata (so clean pictures are never recompressed again).
     * Otherwise removes metadata; when EXIF asks for a non-normal orientation the picture is decoded upright with
     * the safe bounded path and re-encoded as a metadata-free JPEG. Returns null when sanitization cannot be
     * completed safely (callers fail closed and must not share the original bytes).
     */
    fun sanitizeForBundle(bytes: ByteArray): ByteArray? {
        return try {
            if (!containsJpegMetadata(bytes)) return bytes
            val orientation = readOrientationOrNull(bytes) ?: return null
            if (orientation == ExifInterface.ORIENTATION_UNDEFINED || orientation == ExifInterface.ORIENTATION_NORMAL) {
                return stripJpegMetadata(bytes)
            }
            if (!isKnownOrientation(orientation)) return null
            val decoded = decodeBytesForSource(bytes, orientation) ?: return null
            try {
                val encoded = encodeBoundedJpeg(decoded) ?: return null
                if (containsJpegMetadata(encoded)) null else encoded
            } finally {
                decoded.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decodes a saved private picture upright and scaled to fit [maxSide] on its longest side, for drawing on screen.
     * Results are kept in a bounded cache keyed by file identity and requested size.
     */
    fun decodeForDisplay(file: File, maxSide: Int): Bitmap? {
        val side = maxSide.coerceIn(1, MAX_DISPLAY_SIDE)
        return decodeCached(file, MODE_SCALED, side)
    }

    /**
     * Decodes a saved private picture upright without scaling below [MAX_SOURCE_SIDE], used when duplicating a theme
     * picture before writing a fresh metadata-free copy.
     */
    fun decodeSourceFile(file: File): Bitmap? = decodeCached(file, MODE_SCALED, MAX_SOURCE_SIDE)

    /**
     * Decodes a small copy for a theme picker card: its longest side is at least [minSide] and below twice that
     * (the native size when smaller). Results are kept in the bounded cache.
     */
    fun decodeThumbnail(file: File, minSide: Int = DEFAULT_THUMBNAIL_SIDE): Bitmap? {
        val side = minSide.coerceIn(1, MAX_DISPLAY_SIDE)
        return decodeCached(file, MODE_THUMBNAIL, side)
    }

    private fun decodeCached(file: File, mode: Int, size: Int): Bitmap? {
        if (!file.isFile) return null
        val key = CacheKey(
            path = file.absolutePath,
            lastModified = file.lastModified(),
            length = file.length(),
            mode = mode,
            size = size
        )
        synchronized(cacheLock) {
            cache[key]?.let { return it.bitmap }
        }
        val decoded = try {
            if (mode == MODE_THUMBNAIL) decodeThumbnailFile(file, size)
            else decodeScaledFile(file, size)
        } catch (_: Throwable) {
            // OutOfMemoryError included: a plain card/background beats a crash
            null
        }
        if (decoded != null) cachePut(key, decoded)
        return decoded
    }

    private fun decodeScaledFile(file: File, maxSide: Int): Bitmap? {
        val bounds = boundsOf(file) ?: return null
        val sample = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
        val decoded = decodeFile(file, sample) ?: return null
        val orientation = readOrientation(file)
        val swapped = swapsDimensionsForOrientation(orientation)
        val orientedWidth = if (swapped) bounds.outHeight else bounds.outWidth
        val orientedHeight = if (swapped) bounds.outWidth else bounds.outHeight
        val target = fitWithin(orientedWidth, orientedHeight, maxSide)
        return transform(decoded, orientation, target)
    }

    private fun decodeThumbnailFile(file: File, minSide: Int): Bitmap? {
        val bounds = boundsOf(file) ?: return null
        val sample = sampleSizeFor(bounds.outWidth, bounds.outHeight, minSide)
        val decoded = decodeFile(file, sample) ?: return null
        return transform(decoded, readOrientation(file), null)
    }

    private fun boundsOf(file: File): BitmapFactory.Options? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.takeIf { it.outWidth > 0 && it.outHeight > 0 }
    }

    private fun decodeFile(file: File, sample: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun readOrientationOrNull(bytes: ByteArray): Int? = try {
        ByteArrayInputStream(bytes).use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    } catch (_: Throwable) {
        null
    }

    private fun decodeBytesForSource(bytes: ByteArray, orientation: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        val sample = sampleSizeFor(width, height, MAX_SOURCE_SIDE)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val swapped = swapsDimensionsForOrientation(orientation)
        val orientedWidth = if (swapped) height else width
        val orientedHeight = if (swapped) width else height
        val target = fitWithin(orientedWidth, orientedHeight, MAX_SOURCE_SIDE)
        return transform(decoded, orientation, target)
    }

    private fun readOrientation(resolver: android.content.ContentResolver, uri: Uri): Int = try {
        resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Throwable) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun readOrientation(file: File): Int = try {
        ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: Throwable) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /**
     * Turns [source] upright for its EXIF [orientation] and, when [target] is given, scales it to that exact size.
     * Recycles [source] when a new bitmap is returned; never recycles a bitmap returned as-is.
     */
    private fun transform(source: Bitmap, orientation: Int, target: PixelSize?): Bitmap {
        val swap = swapsDimensionsForOrientation(orientation)
        val orientedWidth = if (swap) source.height else source.width
        val orientedHeight = if (swap) source.width else source.height
        val destination = target?.takeIf { it.width > 0 && it.height > 0 }
        val needsScale = destination != null &&
            (orientedWidth != destination.width || orientedHeight != destination.height)
        val matrix = orientationMatrix(orientation)
        if (matrix == null && !needsScale) return source
        val transform = matrix ?: Matrix()
        if (destination != null && (orientedWidth != destination.width || orientedHeight != destination.height)) {
            transform.postScale(
                destination.width.toFloat() / orientedWidth.toFloat(),
                destination.height.toFloat() / orientedHeight.toFloat()
            )
        }
        val out = Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, true)
        if (out !== source) source.recycle()
        return out
    }

    private fun orientationMatrix(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return null
        }
        return matrix
    }

    /** The tiny Soften copy, scaled in two steps for a smoother result; null when it cannot be made. */
    fun softCopy(source: Bitmap): Bitmap? = try {
        val target = softSize(source.width, source.height)
        val midWidth = max(target.width, source.width / 3)
        val midHeight = max(target.height, source.height / 3)
        val half = if (midWidth != source.width || midHeight != source.height) {
            Bitmap.createScaledBitmap(source, midWidth, midHeight, true)
        } else source
        val small = if (half.width != target.width || half.height != target.height) {
            Bitmap.createScaledBitmap(half, target.width, target.height, true)
        } else half
        if (half !== source && half !== small) half.recycle()
        small
    } catch (_: Throwable) {
        null
    }

    // --------------------------------------------------------------------------------------------- private saves

    /**
     * Encodes [bitmap] as a metadata-free JPEG (a plain pixel re-encode, no EXIF/GPS) bounded by [MAX_SOURCE_BYTES]
     * and replaces [target] atomically. Returns false when it cannot be written.
     */
    suspend fun saveAtomically(bitmap: Bitmap, target: File): Boolean = withContext(Dispatchers.IO) {
        var tmp: File? = null
        try {
            val parent = target.parentFile ?: return@withContext false
            if (!parent.exists() && !parent.mkdirs()) return@withContext false
            val bytes = encodeBoundedJpeg(bitmap) ?: return@withContext false
            tmp = File.createTempFile(".${target.name}.", ".tmp", parent)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            val moved = moveAtomically(tmp, target)
            if (moved) evict(target.absolutePath)
            moved
        } catch (_: Throwable) {
            false
        } finally {
            tmp?.let { file ->
                runCatching { if (file.exists()) file.delete() }
            }
        }
    }

    private fun encodeBoundedJpeg(bitmap: Bitmap): ByteArray? {
        for (quality in JPEG_QUALITIES) {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
            val raw = out.toByteArray()
            if (raw.size < 4 || raw[0] != 0xFF.toByte() || raw[1] != 0xD8.toByte()) continue
            val clean = stripJpegMetadata(raw) ?: continue
            if (clean.size < 4 || clean[0] != 0xFF.toByte() || clean[1] != 0xD8.toByte()) continue
            if (clean.size.toLong() <= MAX_SOURCE_BYTES) return clean
        }
        return null
    }

    private fun moveAtomically(tmp: File, target: File): Boolean {
        return try {
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (_: Throwable) {
            // never delete the old target before the new file is in place
            tmp.renameTo(target)
        }
    }

    /** Drops cached decoded pictures for [path] (after replacing or deleting the file). */
    fun evict(path: String) {
        synchronized(cacheLock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.path == path) {
                    cacheBytes -= entry.value.bytes
                    iterator.remove()
                }
            }
        }
    }

    private fun cachePut(key: CacheKey, bitmap: Bitmap) {
        val bytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
        if (bytes > MAX_CACHE_BYTES) return
        synchronized(cacheLock) {
            cache.remove(key)?.let { cacheBytes -= it.bytes }
            cache[key] = CacheEntry(bitmap, bytes)
            cacheBytes += bytes
            val iterator = cache.entries.iterator()
            while (iterator.hasNext() && (cache.size > MAX_CACHE_ENTRIES || cacheBytes > MAX_CACHE_BYTES)) {
                val oldest = iterator.next()
                cacheBytes -= oldest.value.bytes
                iterator.remove()
            }
        }
    }
}

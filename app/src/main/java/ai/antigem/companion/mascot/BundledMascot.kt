package ai.antigem.companion.mascot

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Loads the bundled Gemini Chan pack from APK assets (`assets/companions/<packId>/`) off the main
 * thread, copies only the manifest and the sheets it references into a bounded private cache
 * directory, validates them with [MascotPack], and decodes the sheets into [MascotSpriteSet].
 *
 * The bundled assets live on the art branch (`assets/companions/gemini-chan/manifest.json`,
 * `idle.png`, `drag.png`, `landing.png`); when they are not packaged in a build this returns
 * [BundledMascotResult.Unavailable] instead of throwing.
 *
 * Bounds:
 * - manifest at most [MascotManifest.MAX_MANIFEST_BYTES]
 * - each sheet at most [MAX_ASSET_BYTES_PER_FILE]
 * - manifest plus all sheets at most [MAX_ASSET_BYTES_TOTAL]
 * - decoded sheets at most [MAX_DECODED_BYTES] (RGBA, 4 bytes per pixel)
 */
object BundledMascot {
    const val ASSET_ROOT = "companions"
    const val DEFAULT_PACK_ID = "gemini-chan"
    const val CACHE_ROOT = "companion_mascot"

    const val MAX_ASSET_BYTES_PER_FILE = 8 * 1024 * 1024
    const val MAX_ASSET_BYTES_TOTAL = 16 * 1024 * 1024
    const val MAX_DECODED_BYTES = 24L * 1024 * 1024

    private const val MAX_PACK_ID_LENGTH = 64
    private val PACK_ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]*$")
    private val lock = Mutex()

    /** Private cache directory for [packId]; always a direct child of the app's cache directory. */
    fun cacheDirectory(context: Context, packId: String = DEFAULT_PACK_ID): File {
        require(isSafePackId(packId)) { "Unsafe mascot pack id: $packId" }
        return File(File(context.applicationContext.cacheDir, CACHE_ROOT), packId)
    }

    /**
     * Loads, validates and decodes the bundled pack [packId]. Never runs file/asset/bitmap work on
     * the calling thread and never throws for missing or invalid assets; check the result type.
     */
    suspend fun load(context: Context, packId: String = DEFAULT_PACK_ID): BundledMascotResult =
        withContext(Dispatchers.IO) {
            try {
                lock.withLock { loadLocked(context.applicationContext, packId) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                BundledMascotResult.Unavailable(
                    reason = BundledMascotError.LOAD_FAILED,
                    message = "Could not load bundled mascot pack \"$packId\": ${t.message ?: t.javaClass.simpleName}",
                )
            }
        }

    private fun loadLocked(context: Context, packId: String): BundledMascotResult {
        if (!isSafePackId(packId)) {
            return BundledMascotResult.Unavailable(
                reason = BundledMascotError.INVALID_PACK_ID,
                message = "Unsafe mascot pack id \"$packId\"",
            )
        }
        val assets = context.assets
        val assetRoot = "$ASSET_ROOT/$packId"
        val manifestAsset = "$assetRoot/${MascotManifest.MANIFEST_FILE}"

        val manifestBytes = when (val read = readAsset(assets, manifestAsset, MascotManifest.MAX_MANIFEST_BYTES)) {
            is AssetRead.Ok -> read.bytes
            AssetRead.Missing -> return BundledMascotResult.Unavailable(
                reason = BundledMascotError.ASSET_MISSING,
                message = "Bundled manifest $manifestAsset is missing",
            )
            AssetRead.TooLarge -> return BundledMascotResult.Unavailable(
                reason = BundledMascotError.ASSET_TOO_LARGE,
                message = "Bundled manifest $manifestAsset exceeds ${MascotManifest.MAX_MANIFEST_BYTES} bytes",
            )
            is AssetRead.Failed -> return BundledMascotResult.Unavailable(
                reason = BundledMascotError.ASSET_UNREADABLE,
                message = "Could not read $manifestAsset: ${read.message}",
            )
        }

        val manifest = when (val parsed = MascotManifest.parse(manifestBytes.toString(Charsets.UTF_8))) {
            is MascotManifestResult.Invalid -> return BundledMascotResult.Unavailable(
                reason = BundledMascotError.PACK_INVALID,
                message = "Bundled manifest $manifestAsset is invalid",
                manifestErrors = parsed.errors,
            )
            is MascotManifestResult.Valid -> parsed.manifest
        }

        val cacheDir = cacheDirectory(context, packId)
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            return BundledMascotResult.Unavailable(
                reason = BundledMascotError.CACHE_WRITE_FAILED,
                message = "Could not create mascot cache directory ${cacheDir.path}",
            )
        }
        if (!cacheDir.isDirectory) {
            return BundledMascotResult.Unavailable(
                reason = BundledMascotError.CACHE_WRITE_FAILED,
                message = "Mascot cache path ${cacheDir.path} is not a directory",
            )
        }

        // Only copy the manifest and the sheets it references, within the total byte budget.
        val sheetNames = manifest.states.values.map { it.sheet }.distinct()
        val expectedNames = linkedSetOf(MascotManifest.MANIFEST_FILE)
        var totalBytes = manifestBytes.size.toLong()
        for (sheetName in sheetNames) {
            val assetPath = "$assetRoot/$sheetName"
            val bytes = when (val read = readAsset(assets, assetPath, MAX_ASSET_BYTES_PER_FILE)) {
                is AssetRead.Ok -> read.bytes
                AssetRead.Missing -> return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.ASSET_MISSING,
                    message = "Bundled sheet $assetPath is missing",
                )
                AssetRead.TooLarge -> return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.ASSET_TOO_LARGE,
                    message = "Bundled sheet $assetPath exceeds $MAX_ASSET_BYTES_PER_FILE bytes",
                )
                is AssetRead.Failed -> return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.ASSET_UNREADABLE,
                    message = "Could not read $assetPath: ${read.message}",
                )
            }
            totalBytes += bytes.size
            if (totalBytes > MAX_ASSET_BYTES_TOTAL) {
                return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.ASSET_TOO_LARGE,
                    message = "Bundled pack $packId exceeds $MAX_ASSET_BYTES_TOTAL bytes",
                )
            }
            if (!writeAtomically(File(cacheDir, sheetName), bytes)) {
                return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.CACHE_WRITE_FAILED,
                    message = "Could not write cached sheet ${File(cacheDir, sheetName).path}",
                )
            }
            expectedNames += sheetName
        }
        // Write the manifest last so the cache only looks complete once every sheet is in place.
        if (!writeAtomically(File(cacheDir, MascotManifest.MANIFEST_FILE), manifestBytes)) {
            return BundledMascotResult.Unavailable(
                reason = BundledMascotError.CACHE_WRITE_FAILED,
                message = "Could not write cached manifest ${File(cacheDir, MascotManifest.MANIFEST_FILE).path}",
            )
        }
        // Keep the private cache bounded: drop stale files from earlier versions of the pack.
        cacheDir.listFiles()?.forEach { file ->
            if (file.name !in expectedNames) file.delete()
        }

        val pack = when (val result = MascotPack.load(cacheDir)) {
            is MascotPackLoadResult.Invalid -> return BundledMascotResult.Unavailable(
                reason = BundledMascotError.PACK_INVALID,
                message = "Bundled pack $packId failed validation",
                packErrors = result.errors,
            )
            is MascotPackLoadResult.Loaded -> result.pack
        }

        return decode(pack)
    }

    private fun decode(pack: MascotPack): BundledMascotResult {
        val decodedByFile = LinkedHashMap<String, Bitmap>()
        val sheets = LinkedHashMap<String, ImageBitmap>()
        var decodedBytes = 0L

        fun recycleDecoded() {
            decodedByFile.values.forEach { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }

        for ((stateName, sheet) in pack.sheets) {
            val cached = decodedByFile[sheet.file.absolutePath]
            if (cached != null) {
                sheets[stateName] = cached.asImageBitmap()
                continue
            }
            val bytes = sheet.width.toLong() * sheet.height.toLong() * MascotSpriteSet.BYTES_PER_PIXEL
            if (bytes > MAX_DECODED_BYTES || decodedBytes + bytes > MAX_DECODED_BYTES) {
                recycleDecoded()
                return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.DECODED_MEMORY_LIMIT,
                    message = "Decoded mascot sheets exceed $MAX_DECODED_BYTES bytes",
                )
            }
            val options = BitmapFactory.Options().apply {
                inScaled = false
                inDither = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = try {
                BitmapFactory.decodeFile(sheet.file.absolutePath, options)
            } catch (t: Throwable) {
                null
            }
            if (bitmap == null) {
                recycleDecoded()
                return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.DECODE_FAILED,
                    message = "Could not decode ${sheet.file.name}",
                )
            }
            if (bitmap.width != sheet.width || bitmap.height != sheet.height) {
                bitmap.recycle()
                recycleDecoded()
                return BundledMascotResult.Unavailable(
                    reason = BundledMascotError.DECODE_FAILED,
                    message = "${sheet.file.name} decoded as ${bitmap.width}x${bitmap.height}, expected ${sheet.width}x${sheet.height}",
                )
            }
            decodedBytes += bytes
            decodedByFile[sheet.file.absolutePath] = bitmap
            sheets[stateName] = bitmap.asImageBitmap()
        }

        return BundledMascotResult.Ready(MascotSpriteSet(pack.manifest, sheets))
    }

    private fun isSafePackId(packId: String): Boolean {
        if (packId.isEmpty() || packId.length > MAX_PACK_ID_LENGTH) return false
        if (packId.contains("..")) return false
        return PACK_ID_PATTERN.matches(packId)
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        val tmp = File(parent, "${target.name}.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (target.exists() && !target.delete()) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                false
            } else {
                true
            }
        } catch (e: IOException) {
            tmp.delete()
            false
        }
    }

    private sealed interface AssetRead {
        class Ok(val bytes: ByteArray) : AssetRead
        data object Missing : AssetRead
        data object TooLarge : AssetRead
        data class Failed(val message: String) : AssetRead
    }

    private fun readAsset(assets: AssetManager, path: String, maxBytes: Int): AssetRead {
        val bytes = try {
            assets.open(path).use { input -> readBounded(input, maxBytes) }
        } catch (e: FileNotFoundException) {
            return AssetRead.Missing
        } catch (e: IOException) {
            return AssetRead.Failed(e.message ?: e.javaClass.simpleName)
        }
        return if (bytes == null) AssetRead.TooLarge else AssetRead.Ok(bytes)
    }

    /** Reads the whole stream, or returns null as soon as it exceeds [maxBytes]. */
    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}

enum class BundledMascotError {
    INVALID_PACK_ID,
    ASSET_MISSING,
    ASSET_TOO_LARGE,
    ASSET_UNREADABLE,
    CACHE_WRITE_FAILED,
    PACK_INVALID,
    DECODE_FAILED,
    DECODED_MEMORY_LIMIT,
    LOAD_FAILED,
}

sealed interface BundledMascotResult {
    data class Ready(val mascot: MascotSpriteSet) : BundledMascotResult
    data class Unavailable(
        val reason: BundledMascotError,
        val message: String,
        val manifestErrors: List<MascotManifestError> = emptyList(),
        val packErrors: List<MascotPackError> = emptyList(),
    ) : BundledMascotResult
}

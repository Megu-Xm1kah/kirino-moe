package ai.antigem.companion.mascot

import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * A validated sprite sheet: a horizontal strip of [width] x [height] pixels on disk inside
 * the pack directory. Each state using it has `width == manifest.frameWidth * state.frames`
 * and `height == manifest.frameHeight`.
 */
data class MascotSheet(
    val state: String,
    val file: File,
    val width: Int,
    val height: Int,
)

/** The state that will actually play for a requested state name, with fallback already applied. */
data class ResolvedMascotState(
    val requested: String,
    val effectiveName: String,
    val state: MascotState,
    val sheet: MascotSheet,
)

/**
 * A validated mascot pack: a `manifest.json` plus every referenced PNG sheet.
 *
 * Loading validates the manifest, checks that each sheet is a regular file whose canonical
 * path stays inside the pack directory, and verifies the PNG dimensions against the frame
 * size and count. Missing states fall back to `idle` via [resolve].
 */
class MascotPack private constructor(
    val directory: File,
    val manifest: MascotManifest,
    val sheets: Map<String, MascotSheet>,
) {
    /** Returns the state to play for [requested] (falling back to `idle`) and its validated sheet. */
    fun resolve(requested: String): ResolvedMascotState {
        val effectiveName = manifest.effectiveStateName(requested)
        val state = manifest.states.getValue(effectiveName)
        val sheet = sheets.getValue(effectiveName)
        return ResolvedMascotState(
            requested = requested,
            effectiveName = effectiveName,
            state = state,
            sheet = sheet,
        )
    }

    companion object {
        const val MAX_SHEET_BYTES = 16 * 1024 * 1024

        private const val PNG_SIGNATURE_SIZE = 8
        private const val PNG_HEADER_SIZE = 24

        /**
         * Loads and validates the pack in [directory].
         *
         * Sample pack validation cases:
         * - missing `manifest.json` -> [MascotPackErrorCode.MANIFEST_MISSING]
         * - invalid manifest JSON or field -> [MascotPackErrorCode.INVALID_MANIFEST] (carries the manifest error code)
         * - a state references `idle.png` that does not exist -> [MascotPackErrorCode.SHEET_MISSING]
         * - a sheet whose PNG width is not `frameWidth * frames` or height is not `frameHeight`
         *   -> [MascotPackErrorCode.SHEET_DIMENSIONS_MISMATCH]
         * - a sheet that is not a PNG (bad signature / missing IHDR) -> [MascotPackErrorCode.SHEET_NOT_PNG]
         * - a sheet larger than [MAX_SHEET_BYTES] -> [MascotPackErrorCode.SHEET_TOO_LARGE]
         * - a manifest with only `idle`: loading succeeds and `resolve("drag")` returns the idle state
         */
        fun load(directory: File): MascotPackLoadResult {
            if (!directory.exists()) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.PACK_DIRECTORY_MISSING, directory.path, "Pack directory does not exist")),
                )
            }
            if (!directory.isDirectory) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.PACK_DIRECTORY_MISSING, directory.path, "Pack path is not a directory")),
                )
            }
            val manifestFile = File(directory, MascotManifest.MANIFEST_FILE)
            if (!manifestFile.exists()) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.MANIFEST_MISSING, manifestFile.path, "${MascotManifest.MANIFEST_FILE} is missing")),
                )
            }
            if (!manifestFile.isFile) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.MANIFEST_NOT_A_FILE, manifestFile.path, "${MascotManifest.MANIFEST_FILE} is not a regular file")),
                )
            }
            val raw = try {
                readBounded(manifestFile, MascotManifest.MAX_MANIFEST_BYTES)
            } catch (e: IOException) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.MANIFEST_UNREADABLE, manifestFile.path, "Could not read manifest: ${e.message ?: e.javaClass.simpleName}")),
                )
            }
            if (raw == null) {
                return MascotPackLoadResult.Invalid(
                    listOf(
                        MascotPackError(
                            MascotPackErrorCode.MANIFEST_TOO_LARGE,
                            manifestFile.path,
                            "Manifest exceeds ${MascotManifest.MAX_MANIFEST_BYTES} bytes",
                        ),
                    ),
                )
            }
            val manifest = when (val result = MascotManifest.parse(raw.toString(Charsets.UTF_8))) {
                is MascotManifestResult.Invalid -> {
                    return MascotPackLoadResult.Invalid(
                        result.errors.map { error ->
                            MascotPackError(
                                code = MascotPackErrorCode.INVALID_MANIFEST,
                                path = error.path,
                                message = "${error.code}: ${error.message}",
                                manifestCode = error.code,
                            )
                        },
                    )
                }
                is MascotManifestResult.Valid -> result.manifest
            }
            return validate(directory, manifest)
        }

        /** Validates the sheets of an already parsed [manifest] inside [directory]. */
        fun validate(directory: File, manifest: MascotManifest): MascotPackLoadResult {
            val canonicalDirectory = try {
                directory.canonicalFile
            } catch (e: IOException) {
                return MascotPackLoadResult.Invalid(
                    listOf(MascotPackError(MascotPackErrorCode.PACK_DIRECTORY_MISSING, directory.path, "Could not resolve pack directory: ${e.message ?: e.javaClass.simpleName}")),
                )
            }
            val errors = mutableListOf<MascotPackError>()
            val sheets = linkedMapOf<String, MascotSheet>()

            for ((name, state) in manifest.states) {
                val path = "$.states.$name"
                val expectedWidth = manifest.frameWidth.toLong() * state.frames.toLong()
                if (expectedWidth > MascotManifest.MAX_STRIP_WIDTH) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_DIMENSIONS_MISMATCH,
                        path,
                        "Expected strip width $expectedWidth exceeds ${MascotManifest.MAX_STRIP_WIDTH} pixels",
                    )
                    continue
                }
                if (!MascotManifest.isSafeSheetName(state.sheet)) {
                    errors += MascotPackError(
                        MascotPackErrorCode.UNSAFE_SHEET_PATH,
                        "$path.sheet",
                        "Unsafe sheet name \"${state.sheet}\"",
                    )
                    continue
                }
                val sheetFile = File(canonicalDirectory, state.sheet)
                val canonicalSheet = try {
                    sheetFile.canonicalFile
                } catch (e: IOException) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_UNREADABLE,
                        "$path.sheet",
                        "Could not resolve ${state.sheet}: ${e.message ?: e.javaClass.simpleName}",
                    )
                    continue
                }
                if (canonicalSheet.parentFile != canonicalDirectory) {
                    errors += MascotPackError(
                        MascotPackErrorCode.UNSAFE_SHEET_PATH,
                        "$path.sheet",
                        "${state.sheet} resolves outside the pack directory",
                    )
                    continue
                }
                if (!canonicalSheet.exists()) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_MISSING,
                        "$path.sheet",
                        "${state.sheet} does not exist",
                    )
                    continue
                }
                if (!canonicalSheet.isFile) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_NOT_A_FILE,
                        "$path.sheet",
                        "${state.sheet} is not a regular file",
                    )
                    continue
                }
                if (canonicalSheet.length() > MAX_SHEET_BYTES) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_TOO_LARGE,
                        "$path.sheet",
                        "${state.sheet} exceeds $MAX_SHEET_BYTES bytes",
                    )
                    continue
                }
                val dimensions = try {
                    readPngDimensions(canonicalSheet)
                } catch (e: IOException) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_UNREADABLE,
                        "$path.sheet",
                        "Could not read ${state.sheet}: ${e.message ?: e.javaClass.simpleName}",
                    )
                    continue
                }
                if (dimensions == null) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_NOT_PNG,
                        "$path.sheet",
                        "${state.sheet} is not a valid PNG with an IHDR chunk",
                    )
                    continue
                }
                if (dimensions.width.toLong() != expectedWidth || dimensions.height != manifest.frameHeight) {
                    errors += MascotPackError(
                        MascotPackErrorCode.SHEET_DIMENSIONS_MISMATCH,
                        "$path.sheet",
                        "${state.sheet} is ${dimensions.width}x${dimensions.height}, expected ${expectedWidth}x${manifest.frameHeight} " +
                            "(${state.frames} frames of ${manifest.frameWidth}x${manifest.frameHeight})",
                    )
                    continue
                }
                sheets[name] = MascotSheet(
                    state = name,
                    file = canonicalSheet,
                    width = dimensions.width,
                    height = dimensions.height,
                )
            }

            if (errors.isNotEmpty()) return MascotPackLoadResult.Invalid(errors)
            return MascotPackLoadResult.Loaded(MascotPack(canonicalDirectory, manifest, sheets))
        }

        private data class PngDimensions(val width: Int, val height: Int)

        private val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )

        /** Reads width and height from a PNG IHDR chunk, or returns null when the file is not a PNG. */
        private fun readPngDimensions(file: File): PngDimensions? {
            val header = ByteArray(PNG_HEADER_SIZE)
            val read = FileInputStream(file).use { input ->
                var total = 0
                while (total < header.size) {
                    val n = input.read(header, total, header.size - total)
                    if (n <= 0) break
                    total += n
                }
                total
            }
            if (read < PNG_HEADER_SIZE) return null
            for (i in 0 until PNG_SIGNATURE_SIZE) {
                if (header[i] != PNG_SIGNATURE[i]) return null
            }
            // Bytes 8..11: IHDR length (13), bytes 12..15: "IHDR".
            if (header[8] != 0.toByte() || header[9] != 0.toByte() || header[10] != 0.toByte() || header[11] != 13.toByte()) return null
            if (header[12] != 0x49.toByte() || header[13] != 0x48.toByte() || header[14] != 0x44.toByte() || header[15] != 0x52.toByte()) return null
            val width = readBigEndianInt(header, 16)
            val height = readBigEndianInt(header, 20)
            if (width <= 0 || height <= 0) return null
            return PngDimensions(width, height)
        }

        private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int {
            return ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
        }

        /** Reads at most [maxBytes] bytes; returns null when the file is larger than [maxBytes]. */
        private fun readBounded(file: File, maxBytes: Int): ByteArray? {
            FileInputStream(file).use { input ->
                val buffer = ByteArray(maxBytes + 1)
                var total = 0
                while (total < buffer.size) {
                    val n = input.read(buffer, total, buffer.size - total)
                    if (n <= 0) break
                    total += n
                }
                if (total > maxBytes) return null
                return buffer.copyOf(total)
            }
        }
    }
}

enum class MascotPackErrorCode {
    PACK_DIRECTORY_MISSING,
    MANIFEST_MISSING,
    MANIFEST_NOT_A_FILE,
    MANIFEST_TOO_LARGE,
    MANIFEST_UNREADABLE,
    INVALID_MANIFEST,
    UNSAFE_SHEET_PATH,
    SHEET_MISSING,
    SHEET_NOT_A_FILE,
    SHEET_TOO_LARGE,
    SHEET_UNREADABLE,
    SHEET_NOT_PNG,
    SHEET_DIMENSIONS_MISMATCH,
}

data class MascotPackError(
    val code: MascotPackErrorCode,
    val path: String,
    val message: String,
    val manifestCode: MascotManifestErrorCode? = null,
)

sealed interface MascotPackLoadResult {
    data class Loaded(val pack: MascotPack) : MascotPackLoadResult
    data class Invalid(val errors: List<MascotPackError>) : MascotPackLoadResult
}

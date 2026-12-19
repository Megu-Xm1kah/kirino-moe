package ai.antigem.data.nativecore

/**
 * The native RGBA8888 downscaler (`rust/kirino-core/src/image_shrink.rs`) behind JNI.
 *
 * Input and output are raw RGBA8888 buffers; [downscale] returns null when the library is missing, a dimension
 * is zero or above [MAX_SIDE], the destination is larger than the source, the buffer is too short or the call
 * fails. `ImageShrinker` keeps using Android's `Bitmap` path in that case.
 */
object NativeImageShrink {
    /** Mirrors `image_shrink::MAX_SIDE`. */
    const val MAX_SIDE = 16_384

    /** Box-average filter: exact area average, best for big reductions. Must match `image_shrink::FILTER_AREA`. */
    const val FILTER_AREA = 0

    /** Bilinear filter: smoother for small reductions. Must match `image_shrink::FILTER_BILINEAR`. */
    const val FILTER_BILINEAR = 1

    @JvmStatic
    private external fun nativeDownscale(
        input: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
        filter: Int,
    ): ByteArray?

    /** Downscales an RGBA8888 image; the result is `dstWidth * dstHeight * 4` bytes. */
    fun downscale(
        input: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
        filter: Int = FILTER_AREA,
    ): ByteArray? {
        if (!KirinoCoreLib.isAvailable) return null
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return null
        if (srcWidth > MAX_SIDE || srcHeight > MAX_SIDE || dstWidth > MAX_SIDE || dstHeight > MAX_SIDE) return null
        if (dstWidth > srcWidth || dstHeight > srcHeight) return null
        return runCatching { nativeDownscale(input, srcWidth, srcHeight, dstWidth, dstHeight, filter) }.getOrNull()
    }
}

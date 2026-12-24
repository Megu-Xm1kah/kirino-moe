package ai.antigem.companion.mascot

/** A 2D point in pixels (overlay position) or in 0..1 units (normalized position). */
data class MascotPoint(val x: Float, val y: Float) {
    companion object {
        val Zero = MascotPoint(0f, 0f)
        val Center = MascotPoint(0.5f, 0.5f)
    }
}

/** Usable rectangle (pixels) in which the mascot's top-left corner may be placed. */
data class MascotBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    /** Clamps a top-left position so a `itemWidth x itemHeight` item stays inside these bounds. */
    fun clamp(position: MascotPoint, itemWidth: Float, itemHeight: Float): MascotPoint {
        val maxX = (right - itemWidth).coerceAtLeast(left)
        val maxY = (bottom - itemHeight).coerceAtLeast(top)
        return MascotPoint(
            x = position.x.coerceIn(left, maxX),
            y = position.y.coerceIn(top, maxY),
        )
    }

    companion object {
        val Empty = MascotBounds(0f, 0f, 0f, 0f)
    }
}

/** Insets (pixels) subtracted from the overlay container before placing the mascot. */
data class MascotInsets(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    companion object {
        val None = MascotInsets()
    }
}

/**
 * Pure placement/geometry math for the mascot overlay. No Android or Compose imports so it can be
 * unit-tested on the JVM.
 *
 * Position model:
 * - A **normalized** position lives in `0..1` on both axes and is always relative to the stable
 *   layout bounds (container minus system bars / cutout), never to transient IME or composer
 *   insets. Clamping against those transient insets is display-only, so opening and closing the
 *   keyboard never permanently drifts the stored position.
 * - A **pixel** position is the top-left corner of the sprite in overlay coordinates, clamped so
 *   the whole sprite stays inside the given bounds (unless the sprite is bigger than the bounds,
 *   in which case it is pinned to the bounds' left/top edge).
 */
object MascotPosition {
    /** Exponential-decay time constant used to turn a fling velocity into a bounded target. */
    const val FLING_TIME_CONSTANT_SECONDS: Float = 0.18f

    /** Clamps each axis of a normalized position into `0..1`. */
    fun clampNormalized(position: MascotPoint): MascotPoint =
        MascotPoint(position.x.coerceIn(0f, 1f), position.y.coerceIn(0f, 1f))

    /**
     * Computes the pixel bounds inside a container after subtracting [insets]. Insets larger than
     * the container collapse the bounds instead of producing negative sizes.
     */
    fun safeBounds(containerWidth: Float, containerHeight: Float, insets: MascotInsets): MascotBounds {
        val width = containerWidth.coerceAtLeast(0f)
        val height = containerHeight.coerceAtLeast(0f)
        val left = insets.left.coerceAtLeast(0f).coerceAtMost(width)
        val top = insets.top.coerceAtLeast(0f).coerceAtMost(height)
        val right = (width - insets.right.coerceAtLeast(0f)).coerceAtLeast(left)
        val bottom = (height - insets.bottom.coerceAtLeast(0f)).coerceAtLeast(top)
        return MascotBounds(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Bottom obstruction to reserve: the larger of the system/navigation bar bottom and the IME
     * bottom (they overlap), plus the caller's extra composer inset above them.
     */
    fun bottomInset(systemBarsBottom: Float, imeBottom: Float, composerInset: Float): Float =
        maxOf(systemBarsBottom.coerceAtLeast(0f), imeBottom.coerceAtLeast(0f)) +
            composerInset.coerceAtLeast(0f)

    /**
     * Converts a pixel top-left position to a normalized `0..1` position inside [bounds].
     * The position is clamped first; when the sprite fills the bounds on an axis the normalized
     * coordinate for that axis is 0.
     */
    fun toNormalized(
        position: MascotPoint,
        bounds: MascotBounds,
        itemWidth: Float,
        itemHeight: Float,
    ): MascotPoint {
        val clamped = bounds.clamp(position, itemWidth, itemHeight)
        val travelX = (bounds.right - itemWidth) - bounds.left
        val travelY = (bounds.bottom - itemHeight) - bounds.top
        val nx = if (travelX <= 0f) 0f else ((clamped.x - bounds.left) / travelX).coerceIn(0f, 1f)
        val ny = if (travelY <= 0f) 0f else ((clamped.y - bounds.top) / travelY).coerceIn(0f, 1f)
        return MascotPoint(nx, ny)
    }

    /**
     * Converts a normalized `0..1` position (relative to [bounds]) to a clamped pixel top-left
     * position. [bounds] is the stable layout bounds for stored positions, or the current safe
     * bounds when only rendering.
     */
    fun fromNormalized(
        normalized: MascotPoint,
        bounds: MascotBounds,
        itemWidth: Float,
        itemHeight: Float,
    ): MascotPoint {
        val n = clampNormalized(normalized)
        val travelX = (bounds.right - itemWidth - bounds.left).coerceAtLeast(0f)
        val travelY = (bounds.bottom - itemHeight - bounds.top).coerceAtLeast(0f)
        val raw = MascotPoint(
            x = bounds.left + n.x * travelX,
            y = bounds.top + n.y * travelY,
        )
        return bounds.clamp(raw, itemWidth, itemHeight)
    }

    /**
     * Bounded fling target: integrates exponential velocity decay over
     * [timeConstantSeconds] (`displacement = velocity * timeConstant`) and clamps the result to
     * [bounds]. A zero or negative time constant disables the fling projection.
     */
    fun flingTarget(
        start: MascotPoint,
        velocityX: Float,
        velocityY: Float,
        bounds: MascotBounds,
        itemWidth: Float,
        itemHeight: Float,
        timeConstantSeconds: Float = FLING_TIME_CONSTANT_SECONDS,
    ): MascotPoint {
        val tau = timeConstantSeconds.coerceAtLeast(0f)
        val projected = MascotPoint(
            x = start.x + velocityX * tau,
            y = start.y + velocityY * tau,
        )
        return bounds.clamp(projected, itemWidth, itemHeight)
    }
}

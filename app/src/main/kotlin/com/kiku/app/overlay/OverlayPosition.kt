package com.kiku.app.overlay

/** A pixel size independent of Compose so the drag and persistence math stays a plain-JVM unit test. */
data class OverlaySize(val width: Int, val height: Int) {
    init {
        require(width >= 0 && height >= 0) { "an overlay size cannot be negative" }
    }
}

data class OverlayInsets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(left >= 0 && top >= 0 && right >= 0 && bottom >= 0) { "overlay insets cannot be negative" }
    }
}

data class OverlayPoint(val x: Int, val y: Int)

/**
 * A persisted, resolution-independent anchor. Fractions are normalised over the available travel, not over
 * the raw screen, so a position survives rotation and display-size changes and is re-clamped against the new
 * insets. [Default] is the right edge, a little above the vertical middle: thumb reach without covering the
 * meeting app's own controls.
 */
data class OverlayPosition(val xFraction: Float, val yFraction: Float) {
    init {
        require(xFraction.isFinite() && xFraction in 0f..1f) { "x fraction must be finite and within 0..1" }
        require(yFraction.isFinite() && yFraction in 0f..1f) { "y fraction must be finite and within 0..1" }
    }

    fun snappedToEdge(): OverlayPosition =
        copy(xFraction = if (xFraction < 0.5f) 0f else 1f)

    /** The top-left pixel placement for this anchor, clamped inside the system-bar and cutout insets. */
    fun placement(
        container: OverlaySize,
        panel: OverlaySize,
        insets: OverlayInsets,
        marginPx: Int
    ): OverlayPoint {
        val frame = availableFrame(container, insets, marginPx)
        val x = frame.left + (xFraction * (frame.width - panel.width).coerceAtLeast(0)).toInt()
        val y = frame.top + (yFraction * (frame.height - panel.height).coerceAtLeast(0)).toInt()
        return OverlayPoint(x, y)
    }

    companion object {
        val Default = OverlayPosition(xFraction = 1f, yFraction = 0.30f)

        /** Inverse of [placement]; used when a drag ends so the persisted anchor matches what the reader sees. */
        fun fromPlacement(
            placement: OverlayPoint,
            container: OverlaySize,
            panel: OverlaySize,
            insets: OverlayInsets,
            marginPx: Int
        ): OverlayPosition {
            val frame = availableFrame(container, insets, marginPx)
            val travelX = (frame.width - panel.width).coerceAtLeast(0)
            val travelY = (frame.height - panel.height).coerceAtLeast(0)
            val x = if (travelX == 0) 0f else (placement.x - frame.left).toFloat() / travelX
            val y = if (travelY == 0) 0f else (placement.y - frame.top).toFloat() / travelY
            return OverlayPosition(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        }

        private fun availableFrame(
            container: OverlaySize,
            insets: OverlayInsets,
            marginPx: Int
        ): Frame {
            val left = insets.left + marginPx
            val top = insets.top + marginPx
            val right = (container.width - insets.right - marginPx).coerceAtLeast(left)
            val bottom = (container.height - insets.bottom - marginPx).coerceAtLeast(top)
            return Frame(left, top, right - left, bottom - top)
        }
    }

    private data class Frame(val left: Int, val top: Int, val width: Int, val height: Int)
}

/** Storage seam: the production store uses private SharedPreferences; tests use an in-memory implementation. */
interface OverlayPositionStore {
    fun load(): OverlayPosition

    fun save(position: OverlayPosition)
}

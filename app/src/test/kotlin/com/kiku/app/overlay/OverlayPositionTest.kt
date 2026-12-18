package com.kiku.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPositionTest {
    private val container = OverlaySize(1080, 2400)
    private val bubble = OverlaySize(56, 56)
    private val insets = OverlayInsets(left = 0, top = 100, right = 0, bottom = 120)
    private val margin = 8

    @Test
    fun `the default anchor sits at the right edge inside the insets`() {
        val point = OverlayPosition.Default.placement(container, bubble, insets, margin)
        assertEquals(1080 - 8 - 56, point.x)
        assertEquals(100 + 8 + ((2400 - 100 - 120 - 16 - 56) * 0.30f).toInt(), point.y)
    }

    @Test
    fun `a panel larger than the frame is clamped to the frame origin`() {
        val point = OverlayPosition.Default.placement(
            container = OverlaySize(200, 200),
            panel = OverlaySize(400, 400),
            insets = insets,
            marginPx = margin
        )
        assertEquals(8, point.x)
        assertEquals(108, point.y)
    }

    @Test
    fun `placement round-trips through the normalised anchor`() {
        val wanted = OverlayPosition(0.25f, 0.75f)
        val point = wanted.placement(container, bubble, insets, margin)
        val restored = OverlayPosition.fromPlacement(point, container, bubble, insets, margin)
        assertTrue(kotlin.math.abs(restored.xFraction - wanted.xFraction) < 0.001f)
        assertTrue(kotlin.math.abs(restored.yFraction - wanted.yFraction) < 0.001f)
    }

    @Test
    fun `snapping moves the anchor to the nearest physical edge`() {
        assertEquals(0f, OverlayPosition(0.2f, 0.4f).snappedToEdge().xFraction, 0f)
        assertEquals(1f, OverlayPosition(0.8f, 0.4f).snappedToEdge().xFraction, 0f)
        assertEquals(0.4f, OverlayPosition(0.8f, 0.4f).snappedToEdge().yFraction, 0f)
    }

    @Test
    fun `the same anchor is re-clamped after a rotation to a shorter screen`() {
        val landscape = OverlaySize(2400, 1080)
        val point = OverlayPosition.Default.placement(landscape, bubble, insets, margin)
        assertEquals(2400 - 8 - 56, point.x)
        assertTrue(point.y >= insets.top + margin)
        assertTrue(point.y + bubble.height <= landscape.height - insets.bottom - margin)
    }

    @Test
    fun `a zero-travel axis reports the frame origin instead of dividing by zero`() {
        val restored = OverlayPosition.fromPlacement(
            OverlayPoint(0, 0),
            container = OverlaySize(56, 56),
            panel = bubble,
            insets = OverlayInsets(0, 0, 0, 0),
            marginPx = 0
        )
        assertEquals(0f, restored.xFraction, 0f)
        assertEquals(0f, restored.yFraction, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a non-finite anchor is rejected`() {
        OverlayPosition(Float.NaN, 0.5f)
    }
}

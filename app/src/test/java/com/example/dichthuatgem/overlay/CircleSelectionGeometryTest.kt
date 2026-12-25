package com.example.dichthuatgem.overlay

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CircleSelectionGeometryTest {

    @Test
    fun `tiny accidental tap returns null instead of triggering cropped translation`() {
        val points = listOf(
            100f to 200f,
            105f to 204f,
            108f to 206f
        )

        val rect = CircleSelectionGeometry.computeSelectionBounds(
            points = points,
            screenWidth = 1080,
            screenHeight = 2400
        )

        assertNull(rect)
    }

    @Test
    fun `freehand circle around dialogue computes padded screen clamped crop rect`() {
        val points = listOf(
            200f to 500f,
            460f to 480f,
            490f to 700f,
            190f to 720f,
            200f to 505f
        )

        val rect = CircleSelectionGeometry.computeSelectionBounds(
            points = points,
            screenWidth = 1080,
            screenHeight = 2400
        )

        assertNotNull(rect)
        assertTrue(rect!!.left < 190f)
        assertTrue(rect.right > 490f)
        assertTrue(rect.top < 480f)
        assertTrue(rect.bottom > 720f)
        assertTrue(rect.left >= 0f && rect.right <= 1080f)
    }
}

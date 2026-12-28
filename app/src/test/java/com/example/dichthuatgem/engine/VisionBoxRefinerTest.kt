package com.example.dichthuatgem.engine

import org.junit.Assert.assertTrue
import org.junit.Test

class VisionBoxRefinerTest {

    @Test
    fun `snaps drifted empty vision box onto nearby dark handwritten ink cluster on bright canvas`() {
        // 400x300 white canvas with a handwritten ink cluster around x=120..190, y=50..85 ("ケンカ中。")
        // Gemini drifted right onto empty white space x=220..300, y=45..85
        val driftedBox = ScreenRect(220f, 45f, 300f, 85f)

        val snapped = VisionBoxRefiner.snapEmptyBoxToInk(
            box = driftedBox,
            imageWidth = 400,
            imageHeight = 300,
            occupiedRects = emptyList(),
            isDarkInk = { x, y ->
                // Simulate sparse handwritten strokes inside (120..190, 50..85)
                x in 120..190 && y in 50..85 && ((x + y) % 3 == 0)
            },
            isBrightBackground = { x, y ->
                !(x in 120..190 && y in 50..85 && ((x + y) % 3 == 0))
            }
        )

        assertTrue(
            "Expected drifted box to snap left over handwritten ink (120..190), got $snapped",
            snapped.left <= 135f && snapped.right >= 175f
        )
    }

    @Test
    fun `keeps already-aligned vision box anchored when ink is already inside it`() {
        val alignedBox = ScreenRect(110f, 45f, 200f, 95f)

        val result = VisionBoxRefiner.snapEmptyBoxToInk(
            box = alignedBox,
            imageWidth = 400,
            imageHeight = 300,
            occupiedRects = emptyList(),
            isDarkInk = { x, y -> x in 120..190 && y in 55..85 && ((x + y) % 3 == 0) },
            isBrightBackground = { x, y -> !(x in 120..190 && y in 55..85 && ((x + y) % 3 == 0)) }
        )

        assertTrue("Expected aligned box to stay centered over 120..190, got $result",
            result.left <= 125f && result.right >= 185f)
    }

    @Test
    fun `does not snap onto ink already occupied by another translated region`() {
        val occupied = ScreenRect(110f, 45f, 200f, 95f)
        val driftedBox = ScreenRect(220f, 45f, 300f, 85f)

        val result = VisionBoxRefiner.snapEmptyBoxToInk(
            box = driftedBox,
            imageWidth = 400,
            imageHeight = 300,
            occupiedRects = listOf(occupied),
            isDarkInk = { x, y -> x in 120..190 && y in 55..85 && ((x + y) % 3 == 0) },
            isBrightBackground = { x, y -> !(x in 120..190 && y in 55..85 && ((x + y) % 3 == 0)) }
        )

        assertTrue(
            "Expected box not to steal already-occupied region (110..200), got $result",
            result.left >= 200f
        )
    }
}

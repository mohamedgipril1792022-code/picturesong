package com.gipril.picturesong

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramesTest {

    private val shapes = listOf(4000 to 3000, 3000 to 4000, 1920 to 1080, 1080 to 2400, 500 to 500, 5000 to 900)
    private val frames = listOf(1920 to 1080, 1080 to 1920, 1440 to 1920, 1080 to 1080)

    @Test
    fun wholePictureIsInsideTheFrame() {
        for ((iw, ih) in shapes) for ((w, h) in frames) {
            val r = Frames.rect(Frames.place(iw, ih, w, h, true, false, 1f, 0f, 0f), iw, ih)
            assertTrue(r[0] >= -0.1f && r[1] >= -0.1f && r[2] <= w + 0.1f && r[3] <= h + 0.1f)
        }
    }

    @Test
    fun filledPictureCoversTheFrame() {
        for ((iw, ih) in shapes) for ((w, h) in frames) {
            val r = Frames.rect(Frames.place(iw, ih, w, h, false, false, 1f, 0f, 0f), iw, ih)
            assertTrue(r[0] <= 0.1f && r[1] <= 0.1f && r[2] >= w - 0.1f && r[3] >= h - 0.1f)
        }
    }

    /** the same maths as Scene: the seen part of the still at the end of the zoom */
    @Test
    fun movingPictureStaysWholeToTheEndOfTheZoom() {
        for ((iw, ih) in shapes) for ((w, h) in frames) for (dir in listOf(1f, -1f)) for (step in 0..10) {
            val p = step / 10f
            val z = 1f + (Frames.KEN_BURNS_ZOOM - 1f) * p
            val r = Frames.rect(Frames.place(iw, ih, w, h, true, true, 1f, 0f, 0f), iw, ih)
            val px = dir * 0.015f * p
            val py = -0.010f * p
            assertTrue(r[0] / w >= 0.5f - 0.5f / z + px && r[2] / w <= 0.5f + 0.5f / z + px)
            assertTrue(r[1] / h >= 0.5f - 0.5f / z + py && r[3] / h <= 0.5f + 0.5f / z + py)
        }
    }

    @Test
    fun targetsAreEvenAndKeepThePicturesShape() {
        for ((iw, ih) in shapes) for (s in listOf("original", "light")) {
            val (w, h) = Frames.target(s, iw, ih)
            assertEquals(0, w % 2); assertEquals(0, h % 2)
            assertEquals(iw.toFloat() / ih, w.toFloat() / h, 0.03f)
            assertTrue(maxOf(w, h) <= 1920)
        }
        assertEquals(1080 to 1920, Frames.target("story", 4000, 3000))
    }

    @Test
    fun smallerSizesKeepTheShape() {
        for ((w, h) in listOf(1920 to 1440, 1440 to 1920, 1080 to 1920, 1920 to 1080)) for ((a, b) in Frames.smallerSizes(w, h)) {
            assertEquals(0, a % 16); assertEquals(0, b % 16)
            assertEquals(w.toFloat() / h, a.toFloat() / b, 0.03f)
        }
    }

    @Test
    fun turningBackFourTimesIsTheSamePoint() {
        assertEquals(0f to 0f, Frames.unturn(1f, 0f, 90))      // the top left corner goes to the top right
        assertEquals(1f to 1f, Frames.unturn(0f, 0f, 180))
        assertEquals(0f to 0f, Frames.unturn(0f, 1f, 270))
    }

    @Test
    fun blurKeepsAFlatColourAndSpreadsAnEdge() {
        val flat = IntArray(40 * 25) { 0xFF336699.toInt() }
        Frames.blur(flat, 40, 25, 6, 3)
        assertTrue(flat.all { it == 0xFF336699.toInt() })
        val edge = IntArray(40 * 25) { if (it % 40 < 20) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Frames.blur(edge, 40, 25, 6, 3)
        assertTrue((edge[12 * 40 + 20] and 255) in 90..170)
    }
}

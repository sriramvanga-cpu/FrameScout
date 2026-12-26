package com.framescout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class SeenTest {
    private val red = Picture(480, 640, IntArray(480 * 640) { 0xFFFF0000.toInt() })

    @Test fun shrinkingAveragesAndKeepsThePlace() {
        val p = Picture(4, 2, intArrayOf(0, 0x640000, 0, 0, 0, 0x640000, 0x0000C8, 0))
        assertArrayEquals(floatArrayOf(50f, 0f, 0f, 0f, 0f, 50f), p.resized(2, 1), 0.01f)
        val thirds = Picture(3, 1, intArrayOf(0x660000, 0x330000, 0)).resized(2, 1) // the middle pixel is shared
        assertArrayEquals(floatArrayOf(85f, 0f, 0f, 17f, 0f, 0f), thirds, 0.01f)
    }

    @Test fun eachModelGetsItsOwnColourOrderAndFiller() {
        val cells = GAZE_SIDE * GAZE_SIDE
        assertEquals((1 - 0.485f) / 0.229f, gazeInput(red)[0], 0.001f)
        assertEquals(-0.406f / 0.225f, gazeInput(red)[2 * cells], 0.001f)
        val things = thingsInput(red) // the picture takes 312 of the 416 columns
        assertArrayEquals(floatArrayOf(0f, 0f, 255f, 114f), floatArrayOf(things[0], things[1], things[2], things[3 * 312]), 0.001f)
        val faces = facesInput(red)
        val plane = FACES_SIDE * FACES_SIDE
        assertArrayEquals(floatArrayOf(0f, 255f, 0f), floatArrayOf(faces[0], faces[2 * plane], faces[2 * plane + 480]), 0.001f)
        assertEquals(0, faces.position()) // the models read from here
    }

    @Test fun aLetterboxKeepsEveryPixelInItsPlace() {
        val p = Picture(FACES_SIDE, 2, IntArray(2 * FACES_SIDE) { if (it == FACES_SIDE + 3) 0x0A141E else 0 })
        val faces = facesInput(p)
        val at = List(faces.limit()) { it }.filter { faces[it] != 0f }
        val plane = FACES_SIDE * FACES_SIDE
        assertEquals(List(3) { it * plane + FACES_SIDE + 3 }, at)
        assertEquals(listOf(30f, 20f, 10f), at.map { faces[it] })
    }

    @Test fun theModelsGetASecondChanceButNotAThird() {
        var told = 0
        val attempts = Attempts { told++ }
        fun fail() = attempts.next<Int> { throw OutOfMemoryError() }
        assertNull(fail())
        assertEquals(7, attempts.next { 7 })
        assertNull(fail())
        assertNull(fail())
        assertNull(attempts.next { 7 })
        assertEquals(3, told)
    }

    @Test fun aThingFoundFromTwoCellsIsReportedOnceInTheRightPlace() {
        val row = 5 + KINDS.size
        val out = FloatArray(3549 * row)
        // Middle at 156, 208 of 416, which is the middle of an upright picture; 78 wide, 104 high.
        fun find(cell: Int, sure: Float) {
            val at = (52 * 52 + cell) * row // in the grid with cells of 16
            floatArrayOf(156 / 16f - cell % 26, 208 / 16f - cell / 26, ln(78 / 16f), ln(104 / 16f), sure).copyInto(out, at)
            out[at + 5 + KINDS.indexOf("dog")] = 1f
        }
        find(13 * 26 + 9, 0.9f)
        find(13 * 26 + 10, 0.8f)
        find(3, 0.3f)
        val t = readThings(out, red).single()
        assertEquals("dog", t.kind)
        assertArrayEquals(floatArrayOf(0.375f, 0.375f, 0.625f, 0.625f), floatArrayOf(t.left, t.top, t.right, t.bottom), 0.001f)
    }

    @Test fun aFaceIsFoundInTheRightPlace() {
        val out = List(12) { i -> FloatArray((FACES_SIDE / (8 shl i % 3)).let { it * it } * listOf(1, 1, 4, 10)[i / 3]) }
        val cell = 10 * 20 + 7 // in the grid with cells of 32
        out[2][cell] = 0.9f
        out[5][cell] = 0.9f
        floatArrayOf(0.5f, 0f, ln(2f), ln(2f)).copyInto(out[8], 4 * cell)
        floatArrayOf(0f, 0f, 1f, 0f, 0.9f, 0.5f).copyInto(out[11], 10 * cell) // eyes at 0 and 1, nose at 0.9
        val f = readFaces(out, red).single()
        assertArrayEquals(floatArrayOf(208 / 480f, 0.45f, 272 / 480f, 0.55f), floatArrayOf(f.left, f.top, f.right, f.bottom), 0.001f)
        assertEquals(0.2f, f.turn, 0.001f)
    }

    @Test fun onlyASmallRoundBrightSpotInAnOrangeSkyIsTheSun() {
        fun sky(colour: Int, wide: Int) = Picture(320, 240, IntArray(320 * 240) {
            val x = it % 320 - 100
            val y = it / 320 - 60
            if (x * x * 100 / (wide * wide) + y * y <= 100) 0xFFFFE0 else colour
        })
        val sun = findSun(sky(0xD08040, 10))!!
        assertArrayEquals(floatArrayOf(90 / 320f, 50 / 240f, 111 / 320f, 71 / 240f), floatArrayOf(sun.left, sun.top, sun.right, sun.bottom), 0.026f)
        assertNull(findSun(sky(0x8080A0, 10))) // a lamp in a grey room
        assertNull(findSun(sky(0xD08040, 30))) // a bright cloud
    }

    @Test fun gazeIsOneAtItsStrongest() {
        val gaze = readGaze(FloatArray(GAZE_SIDE * GAZE_SIDE) { if (it == 5) -3f else -4f })
        assertEquals(1f, gaze[5, 0], 0.001f)
        assertTrue(gaze[6, 0] in 0.36f..0.38f)
    }
}

package com.framescout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin

class ScoutTest {
    private fun image(w: Int = 60, h: Int = 80, f: (Int, Int) -> Float) =
        Luma(w, h, FloatArray(w * h) { f(it % w, it / w) })

    /** Smooth, non-repeating pattern that can be viewed from a shifted position. */
    private fun hills(shiftX: Int, shiftY: Int, seed: Float = 0f) = image { x, y ->
        val u = x - shiftX + seed
        val v = y - shiftY + seed
        0.5f + 0.2f * sin(u * 0.21f + v * 0.05f) + 0.2f * sin(v * 0.17f - u * 0.08f + sin(u * 0.11f))
    }

    @Test fun lumaAveragesBlocksAndSkipsRowPadding() {
        val stride = 170
        val buffer = ByteBuffer.allocate(stride * 120)
        for (y in 0 until 120) for (x in 0 until stride)
            buffer.put(y * stride + x, (if (x >= 160) 0 else if (x < 80) 255 else 51).toByte())
        val l = toLuma(buffer, 160, 120, stride, 1)
        assertEquals(80 to 60, l.w to l.h)
        assertEquals(1f, l[0, 0], 0.001f)
        assertEquals(0.2f, l[79, 59], 0.001f)
    }

    @Test fun horizonPrefersAThirdOverTheMiddle() {
        val scene = Scene(image { _, y -> if (y < 40) 0.9f else 0.2f })
        val third = scene.features(Frame(0.5f, 0.5f + 0.6f / 6, 0.6f)).horizon
        val middle = scene.features(Frame(0.5f, 0.5f, 0.6f)).horizon
        assertTrue("$third vs $middle", third > middle + 0.2f)
    }

    @Test fun subjectPrefersAThirdsPointAndMustBeInside() {
        val scene = Scene(image { x, y -> if (x in 38..42 && y in 48..52) 1f else 0.3f })
        val third = scene.features(Frame(40.5f / 60 - 0.1f, 50.5f / 80 - 0.1f, 0.6f)).subject
        val outside = scene.features(Frame(0.2f, 0.2f, 0.4f)).subject
        assertTrue("$third", third > 0.85f)
        assertTrue("$outside", outside < 0.2f)
    }

    @Test fun convergingRoadPrefersItsVanishingPointInFrame() {
        val scene = Scene(image { x, y -> 0.2f + 0.7f * ((y - 30) * 0.6f - abs(x - 30)).coerceIn(0f, 1f) })
        val centred = scene.features(Frame(0.5f, 30f / 80, 0.5f)).lines
        val missed = scene.features(Frame(0.5f, 0.75f, 0.5f)).lines
        assertTrue("$centred vs $missed", centred > 0.65f && missed < 0.35f)
    }

    @Test fun mirroredSceneScoresHigherOnItsAxis() {
        val scene = Scene(image { x, _ -> abs(x - 29.5f) / 30 })
        assertTrue(scene.features(Frame(0.5f, 0.5f, 0.5f)).symmetry > 0.95f)
        assertTrue(scene.features(Frame(0.25f, 0.5f, 0.5f)).symmetry < 0.1f)
    }

    @Test fun brightSkyOverDarkGroundIsNotSymmetryByItself() {
        fun symmetryWithTowerAt(columns: IntRange) =
            Scene(image { x, y -> if (y >= 40) 0.2f else if (x in columns && y > 25) 0.25f else 0.85f })
                .features(Frame(0.5f, 0.5f, 0.5f)).symmetry
        assertTrue(symmetryWithTowerAt(18..23) < 0.1f)
        assertTrue(symmetryWithTowerAt(27..32) > 0.95f)
        assertTrue(symmetryWithTowerAt(28..33) > 0.95f) // one cell off the middle
    }

    @Test fun liningUpIsJustAsStrictInThePhotoWhenZoomedIn() {
        for (size in listOf(0.5f, 1 / 3f, 0.25f)) {
            val frame = Frame(0.5f, 0.5f, size)
            assertEquals(0.06f, frame.tolerance(linedUp = false) / size, 0.001f)
            // A subject on a third is 0.17 off centre, so that much slack would undo the composition.
            assertTrue(frame.tolerance(linedUp = true) / size < 0.15f)
        }
    }

    @Test fun suggestionsStayInsideTheView() {
        val f = Scene(hills(0, 0)).suggest(listOf(0.6f, 0.4f))!!
        assertTrue(f.cx - f.size / 2 >= -0.001f && f.cx + f.size / 2 <= 1.001f)
        assertTrue(f.cy - f.size / 2 >= -0.001f && f.cy + f.size / 2 <= 1.001f)
    }

    @Test fun plainWallGetsNoSuggestion() {
        val scout = Scout(listOf(0.6f))
        repeat(3) { assertNull(scout.next(image { _, _ -> 0.5f })) }
    }

    @Test fun frameFollowsTheSceneThroughASlowPanAndBrightnessChange() {
        val scout = Scout(listOf(0.6f))
        scout.next(hills(0, 0))
        val start = scout.next(hills(0, 0))!!
        var end = start
        for (i in 1..12) {
            val moved = hills(i, -i / 2)
            end = scout.next(Luma(moved.w, moved.h, FloatArray(moved.px.size) { moved.px[it] * 0.8f }))!!
        }
        assertEquals(start.cx + 12f / 60, end.cx, 0.001f)
        assertEquals(start.cy - 6f / 80, end.cy, 0.001f)
    }

    @Test fun newSceneAndRotationReplaceTheSuggestion() {
        val scout = Scout(listOf(0.6f))
        scout.next(hills(0, 0))
        assertNotNull(scout.next(hills(0, 0)))
        val checker = image { x, y -> if ((x / 9 + y / 13) % 2 == 0) 0.9f else 0.1f }
        val seen = (1..6).map { scout.next(checker) }
        assertNotNull(seen.last())
        assertEquals(Scene(checker).suggest(listOf(0.6f)), seen.last())
        assertNull(scout.next(image(80, 60) { x, _ -> x / 80f })) // rotated: must settle again first
    }
}

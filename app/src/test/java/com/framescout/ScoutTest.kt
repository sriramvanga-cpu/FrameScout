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

    @Test fun plainFigureInFrontOfABusyHedgeIsTheSubject() {
        val scene = Scene(image { x, y ->
            if (x in 36..43 && y in 40..59) 0.9f else if ((x * 7 + y * 13) % 5 < 2) 0.5f else 0.2f
        })
        val withFigure = scene.features(Frame(40f / 60 - 0.1f, 50f / 80 - 0.1f, 0.6f)).subject
        val without = scene.features(Frame(0.2f, 0.2f, 0.4f)).subject
        assertTrue("$withFigure vs $without", withFigure > without + 0.5f)
    }

    @Test fun loneTreeIsFramedWhenACrackBelowItPassesForTheHorizon() {
        val f = Scene(image { x, y ->
            if (x in 6..9 && y in 12..19) 0.1f else if (y == 74) 0.2f else if (y < 20) 0.75f else 0.6f
        }).suggest(Mode.SUBJECT, 0.6f)!!
        assertTrue("$f", f.cx - f.size / 2 < 6f / 60 && f.cy - f.size / 2 < 12f / 80)
    }

    @Test fun withNothingStandingOutSubjectModeStaysWhereThePhonePoints() {
        val f = Scene(image { _, y -> if (y < 40) 0.8f else 0.3f }).suggest(Mode.SUBJECT, 0.6f)!!
        assertTrue("$f", abs(f.cx - 0.5f) < 0.01f && abs(f.cy - 0.5f) < 0.2f)
    }

    @Test fun roundThingsAreNotVanishingPoints() {
        for (r in listOf(5, 10, 14)) {
            val scene = Scene(image { x, y ->
                if ((x - 20) * (x - 20) + (y - 40) * (y - 40) <= r * r) 0.15f else if (y < 48) 0.8f else 0.5f
            })
            assertEquals("radius $r", 0.5f, scene.features(Frame(0.35f, 0.35f, 0.7f)).lines, 0.001f)
        }
    }

    @Test fun shortRoadIsFoundWithThePhoneSideways() {
        val road = Luma(80, 60, FloatArray(80 * 60) {
            val x = it % 80
            val y = it / 80
            if (y < 40) 0.8f else 0.3f + 0.3f * ((y - 40) * 0.6f - abs(x - 40)).coerceIn(0f, 1f)
        })
        val lines = Scene(road).features(Frame(0.5f, 0.6f, 0.7f)).lines
        assertTrue("$lines", lines > 0.7f)
    }

    @Test fun wideSubjectIsNotLostToASpeck() {
        val f = Scene(image { x, y ->
            if (x in 3..26 && y in 40..63) 0.15f else if (x in 52..55 && y in 6..9) 0.85f else 0.7f
        }).suggest(Mode.SUBJECT, 0.6f)!!
        assertTrue("$f", f.cx - f.size / 2 <= 3f / 60 && f.cy + f.size / 2 >= 64f / 80)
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

    @Test fun liningUpNeverUndoesTheComposition() {
        assertTrue(slack(linedUp = false) < slack(linedUp = true))
        // A subject on a third is 0.17 off centre, so that much slack would lose it.
        assertTrue(slack(linedUp = true) < 0.15f)
    }

    @Test fun onlySubjectModeChasesAThingThatStandsOut() {
        // A post stands to the left of a road that leads to the right.
        val scene = Scene(image { x, y ->
            if (x in 5..8 && y in 20..30) 0.05f else 0.4f + 0.2f * ((y - 40) * 0.5f - abs(x - 44)).coerceIn(0f, 1f)
        })
        fun Frame.holds(x: Float, y: Float) = abs(cx - x) < size / 2 && abs(cy - y) < size / 2
        val post = 7f / 60 to 25.5f / 80
        val withPost = Frame(0.35f, 0.35f, 0.7f)
        val withoutPost = Frame(0.65f, 0.5f, 0.7f)
        assertTrue(scene.suggest(Mode.SUBJECT, 0.6f)!!.holds(post.first, post.second))
        fun lead(mode: Mode) =
            compositionScore(scene.features(withPost), mode) - compositionScore(scene.features(withoutPost), mode)
        assertTrue("${lead(Mode.SUBJECT)}, ${lead(Mode.LANDSCAPE)}", lead(Mode.SUBJECT) > 0.2f && lead(Mode.LANDSCAPE) < 0f)
    }

    @Test fun roadIsFoundAmongLeaves() {
        // Strong kerbs meet at column 30, row 30; the rest is weaker texture pointing every way.
        val lines = Scene(image { x, y ->
            val leaves = 0.03f * sin(x * 1.3f + y * 0.9f) + 0.03f * sin(x * 1.1f - y * 1.4f)
            0.4f + leaves + 0.35f * ((y - 30) * 0.6f - abs(x - 30)).coerceIn(0f, 1f)
        }).features(Frame(0.5f, 30f / 80, 0.5f)).lines
        assertTrue("$lines", lines > 0.85f)
    }

    @Test fun suggestionsStayInsideTheView() {
        val f = Scene(hills(0, 0)).suggest(Mode.LANDSCAPE, 0.6f)!!
        assertTrue(f.cx - f.size / 2 >= -0.001f && f.cx + f.size / 2 <= 1.001f)
        assertTrue(f.cy - f.size / 2 >= -0.001f && f.cy + f.size / 2 <= 1.001f)
    }

    @Test fun theCloserFrameStaysInsideTheOneOnScreen() {
        val scene = image { x, y -> if (x in 3..9 && y in 3..9) 0.05f else 0.5f + 0.1f * sin(x * 0.2f + y * 0.1f) }
        for (mode in Mode.entries) {
            val scout = Scout(mode, listOf(0.5f, 0.25f))
            scout.next(scene)
            assertEquals(scout.next(scene), scout.picked[0])
            val (one, two) = scout.picked
            assertEquals(0.5f to 0.25f, one.size to two.size)
            assertTrue("$mode $one $two", abs(one.cx - two.cx) <= 0.1251f && abs(one.cy - two.cy) <= 0.1251f)
        }
    }

    @Test fun plainWallGetsNoSuggestion() {
        val scout = Scout(Mode.LANDSCAPE, listOf(0.6f, 0.3f))
        repeat(3) { assertNull(scout.next(image { _, _ -> 0.5f })) }
    }

    @Test fun frameFollowsTheSceneThroughASlowPanAndBrightnessChange() {
        val scout = Scout(Mode.LANDSCAPE, listOf(0.6f, 0.3f))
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
        val scout = Scout(Mode.LANDSCAPE, listOf(0.6f, 0.3f))
        scout.next(hills(0, 0))
        assertNotNull(scout.next(hills(0, 0)))
        val checker = image { x, y -> if ((x / 9 + y / 13) % 2 == 0) 0.9f else 0.1f }
        val seen = (1..6).map { scout.next(checker) }
        assertNotNull(seen.last())
        assertEquals(Scene(checker).suggest(Mode.LANDSCAPE, 0.6f), seen.last())
        assertNull(scout.next(image(80, 60) { x, _ -> x / 80f })) // rotated: must settle again first
        assertTrue(scout.picked.isEmpty())
    }
}

package com.framescout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin

class AimTest {
    private val one = Reach(0.54f, 0.72f) // a usual main camera, upright
    private val wide = one.at(0.5f)

    private fun product(a: FloatArray, b: FloatArray) =
        FloatArray(9) { i -> (0..2).map { a[i / 3 * 3 + it] * b[it * 3 + i % 3] }.sum() }

    /** Room x is east, y is north, z is up, as Android has it. The phone starts upright, camera facing north. */
    private fun phone(right: Double, up: Double, turns: Int = 0, lean: Double = 0.0): FloatArray {
        val r = Math.toRadians(right)
        val u = Math.toRadians(up)
        val roll = Math.toRadians(lean - 90 * turns)
        val turnAround = floatArrayOf(cos(r).toFloat(), sin(r).toFloat(), 0f, -sin(r).toFloat(), cos(r).toFloat(), 0f, 0f, 0f, 1f)
        val lift = floatArrayOf(1f, 0f, 0f, 0f, cos(u).toFloat(), -sin(u).toFloat(), 0f, sin(u).toFloat(), cos(u).toFloat())
        val upright = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f) // screen up is room up, screen faces south
        // The phone body turned about the direction it looks in.
        val body = floatArrayOf(cos(roll).toFloat(), sin(roll).toFloat(), 0f, -sin(roll).toFloat(), cos(roll).toFloat(), 0f, 0f, 0f, 1f)
        return product(turnAround, product(lift, product(upright, body)))
    }

    private fun degrees(offset: Float, reach: Float) = Math.toDegrees(atan(2.0 * offset * reach))

    @Test fun turningByTheRightAngleBringsTheFrameToTheMiddleAtAnyZoom() {
        for (turns in 0..3) {
            val sideways = turns % 2 == 1
            val reach = if (sideways) Reach(one.y, one.x) else one
            val target = toRoom(0.75f, 0.5f, reach.at(0.5f), phone(0.0, 0.0, turns), turns)
            val turned = phone(degrees(0.25f, reach.x * 2), 0.0, turns)
            for (zoom in listOf(0.5f, 1f, 2f)) {
                val (x, y) = toPicture(target, reach.at(zoom), turned, turns)
                assertEquals("turns $turns", 0.5f, x, 0.001f)
                assertEquals("turns $turns", 0.5f, y, 0.001f)
            }
            val high = toRoom(0.5f, 0.3f, reach.at(0.5f), phone(0.0, 0.0, turns), turns)
            val (x, y) = toPicture(high, reach, phone(0.0, degrees(0.2f, reach.y * 2), turns), turns)
            assertEquals("turns $turns", 0.5f, x, 0.001f)
            assertEquals("turns $turns", 0.5f, y, 0.001f)
        }
    }

    @Test fun aFrameOfAnySizeFillsThePhotoOnceLinedUp() {
        val still = phone(0.0, 0.0)
        for (size in listOf(0.85f, 0.7f, 0.586f, 0.45f, 0.293f)) {
            val furthest = 1 - size / 2 // touching the right border
            val aim = middle(furthest, size, wide.x)
            val turned = phone(degrees(aim - 0.5f, wide.x), 0.0)
            val photo = Reach(wide.x * size, wide.y * size)
            val (left, right) = listOf(furthest - size / 2, 1f).map { toPicture(toRoom(it, 0.5f, wide, still, 0), photo, turned, 0).first }
            assertEquals("$size: $left to $right", 1f, left + right, 0.001f)
            assertTrue("$size: $left to $right", left in -0.001f..0.2f)
            // Turning to it is needed before it counts as lined up.
            val before = toPicture(toRoom(aim, 0.5f, wide, still, 0), photo, still, 0).first - 0.5f
            assertTrue("$size: $before", before > slack(false, size))
        }
        assertEquals(0.5f, middle(0.5f, 0.8f, wide.x), 0.0001f)
    }

    @Test fun zoomingInMovesTheFrameAwayFromTheMiddle() {
        val still = phone(20.0, -10.0, 0, 7.0)
        val (x, y) = toPicture(toRoom(0.6f, 0.3f, wide, still, 0), one, still, 0)
        assertEquals(0.7f, x, 0.001f)
        assertEquals(0.1f, y, 0.001f)
    }

    @Test fun theWayToTurnIsStillRightWhenTheFrameIsOutOfViewOrBehind() {
        val target = toRoom(0.5f, 0.5f, wide, phone(0.0, 0.0), 0)
        for (left in listOf(40.0, 85.0, 95.0, 170.0)) assertTrue("$left", toPicture(target, one, phone(-left, 0.0), 0).first > 1)
        for (right in listOf(40.0, 95.0, 170.0)) assertTrue("$right", toPicture(target, one, phone(right, 0.0), 0).first < 0)
        for (up in listOf(60.0, 100.0)) assertTrue("$up", toPicture(target, one, phone(0.0, up), 0).second > 1)
        val behind = toPicture(target, one, phone(180.0, 0.0), 0)
        assertTrue("$behind", behind.first !in 0f..1f || behind.second !in 0f..1f)
    }

    @Test fun numberButtonsStayInsideThePictureAndApart() {
        assertEquals(listOf(100f to 200f), apart(listOf(100f to 200f), 48f, 360f, 480f)) // left alone when it fits
        val spots = listOf(-90f, 0f, 30f, 60f, 200f, 320f, 400f)
        for (a in spots) for (b in spots) for (c in spots) for (y in listOf(-50f, 100f, 470f)) {
            val placed = apart(listOf(a to y, b to y + 20, c to y), 48f, 360f, 480f)
            for ((i, p) in placed.withIndex()) {
                assertTrue("$a $b $c: $placed", p.first in 0f..312f && p.second in 0f..432f)
                for (q in placed.take(i)) assertTrue("$a $b $c: $placed", abs(p.first - q.first) > 47 || abs(p.second - q.second) > 47)
            }
        }
    }

    @Test fun aSmallErrorInTheLensAngleStillLinesUp() {
        // The frame furthest to the side at 1x. The app believes the lens is 6% wider than it is.
        val still = phone(0.0, 0.0)
        val truth = toRoom(0.75f, 0.5f, wide, still, 0)
        val believed = Reach(one.x * 1.06f, one.y * 1.06f)
        val aimed = toRoom(0.75f, 0.5f, believed.at(0.5f), still, 0)
        val stop = phone(Math.toDegrees(atan((aimed[0] / aimed[1]).toDouble())), 0.0)
        assertEquals(0.5f, toPicture(aimed, believed, stop, 0).first, 0.001f)
        assertEquals(0.5f, toPicture(truth, one, stop, 0).first, 0.06f)
    }
}

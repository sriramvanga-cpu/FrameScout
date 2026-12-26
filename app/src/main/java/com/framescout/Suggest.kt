package com.framescout

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Up to three clearly different frames of [size] inside [within], best first; none when nothing is worth a picture.
 * shortcut: a stand-in that treats both modes alike, until one of the framing prototypes wins and is ported here.
 */
@Suppress("UNUSED_PARAMETER")
fun suggestFrames(seen: Seen, mode: Mode, size: Float, within: Frame = Frame(0.5f, 0.5f, 1f)): List<Frame> {
    val gaze = sums(seen.gaze)
    // A cut face looks worst, then a cut thing. Potted plants are found in every hedge.
    val whole = seen.things.filter { it.kind != "potted plant" }.map { it to 2f } + seen.faces.map { it to 3f }
    fun score(f: Frame): Float {
        val inner = gaze.inside(f.copy(size = f.size * 0.76f))
        // What draws the eye right at the border pulls it out of the photo.
        var score = 2 * inner - gaze.inside(f)
        for ((thing, weight) in whole) {
            val part = partInside(thing, f)
            score += weight * when {
                part > 0.98f -> 0.15f
                part < 0.02f -> 0f
                max(thing.right - thing.left, thing.bottom - thing.top) <= size -> -0.15f
                else -> 0.05f * part // too big to fit, so the more of it the better
            }
        }
        return score
    }
    val room = within.size - size
    val steps = max(1, ceil(room / 0.03f).toInt())
    val places = (0..steps).map { room * (it.toFloat() / steps - 0.5f) }
    val ranked = places.flatMap { x -> places.map { y -> Frame(within.cx + x, within.cy + y, size) } }
        .map { it to score(it) }.sortedByDescending { it.second }
    val kept = mutableListOf<Frame>()
    for ((frame, score) in ranked) {
        if (kept.size == 3 || score < 0.5f * ranked[0].second) break
        if (kept.all { overlap(it, frame) < 0.45f }) kept += frame
    }
    // Even with every score below zero, the least bad frame is better than none.
    return kept.ifEmpty { listOf(ranked[0].first) }
}

/** Which of these frames is centred nearest to a spot in the view; -1 without frames. */
fun List<Frame>.nearest(x: Float, y: Float) = indices.minByOrNull { hypot(this[it].cx - x, this[it].cy - y) } ?: -1

/** Shared area of two frames of the same size, as a share of what they cover together. */
fun overlap(a: Frame, b: Frame): Float {
    fun along(p: Float, q: Float) = max(0f, a.size - abs(p - q))
    val both = along(a.cx, b.cx) * along(a.cy, b.cy)
    return both / (2 * a.size * a.size - both)
}

private fun partInside(t: Thing, f: Frame): Float {
    val w = min(t.right, f.cx + f.size / 2) - max(t.left, f.cx - f.size / 2)
    val h = min(t.bottom, f.cy + f.size / 2) - max(t.top, f.cy - f.size / 2)
    return max(0f, w) * max(0f, h) / ((t.right - t.left) * (t.bottom - t.top))
}

/** Running totals, so the sum over any frame takes four look-ups. Scaled so the whole view adds up to 1. */
private class Sums(val w: Int, val h: Int, val px: DoubleArray) {
    fun inside(f: Frame): Float {
        fun cell(v: Float, cells: Int) = (v * cells + 0.5f).toInt().coerceIn(0, cells)
        val x0 = cell(f.cx - f.size / 2, w)
        val x1 = cell(f.cx + f.size / 2, w)
        val y0 = cell(f.cy - f.size / 2, h) * (w + 1)
        val y1 = cell(f.cy + f.size / 2, h) * (w + 1)
        return ((px[y1 + x1] - px[y0 + x1] - px[y1 + x0] + px[y0 + x0]) / px.last()).toFloat()
    }
}

private fun sums(map: Luma): Sums {
    val px = DoubleArray((map.w + 1) * (map.h + 1))
    for (y in 0 until map.h) {
        var row = 0.0
        for (x in 0 until map.w) {
            row += map[x, y]
            px[(y + 1) * (map.w + 1) + x + 1] = px[y * (map.w + 1) + x + 1] + row
        }
    }
    return Sums(map.w, map.h, px)
}

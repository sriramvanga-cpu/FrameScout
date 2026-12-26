package com.framescout

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Small brightness grid of the wide view, values 0..1. */
class Luma(val w: Int, val h: Int, val px: FloatArray) {
    operator fun get(x: Int, y: Int) = px[y * w + x]
}

/** A region of the wide view with the same proportions; all values are fractions of its width/height. */
data class Frame(val cx: Float, val cy: Float, val size: Float)

/**
 * How far off centre still counts as lined up, as a share of a photo that takes in [size] of the wide view.
 * Less than the room frames leave around things. A nearly full frame is never far off, so there it is half of the furthest it can be.
 * Looser once lined up, so it does not flicker.
 */
fun slack(linedUp: Boolean, size: Float) = min(0.05f, (1 / size - 1) / 4) * if (linedUp) 1.25f else 1f

/** Block-averages a camera Y plane so its longer side is about 80 cells. */
fun toLuma(y: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Luma {
    val step = max(1, max(width, height) / 80)
    val w = width / step
    val h = height / step
    return Luma(w, h, FloatArray(w * h) { i ->
        var sum = 0
        for (dy in 0 until step) for (dx in 0 until step) {
            val col = (i % w) * step + dx
            val row = (i / w) * step + dy
            sum += y.get(row * rowStride + col * pixelStride).toInt() and 0xFF
        }
        sum / (255f * step * step)
    })
}

/** How well a frame does on each composition rule, 0..1. 0.5 means the rule does not apply to this scene. */
data class Features(
    val subject: Float, // main point of interest sits at the centre or on a thirds point
    val horizon: Float, // horizon sits on the upper or lower third
    val lines: Float, // leading lines meet at the centre or on a thirds point
    val symmetry: Float, // left half mirrors the right half
    val cleanEdges: Float, // little detail is cut by the frame border
)

private class Point(val x: Float, val y: Float, val confidence: Float)

private val THIRDS_AND_CENTER =
    listOf(1 / 3f, 2 / 3f).flatMap { x -> listOf(1 / 3f, 2 / 3f).map { y -> x to y } } + (0.5f to 0.5f)

/** One analysed still of the wide view, able to score any frame inside it. */
class Scene(private val luma: Luma) {
    private val w = luma.w
    private val h = luma.h
    private val gx = FloatArray(w * h)
    private val gy = FloatArray(w * h)
    private val detail = FloatArray(w * h)

    init {
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            // Sobel: averaging three rows/columns keeps the angle of slanted edges accurate.
            gx[i] = (luma[x + 1, y - 1] + 2 * luma[x + 1, y] + luma[x + 1, y + 1] -
                luma[x - 1, y - 1] - 2 * luma[x - 1, y] - luma[x - 1, y + 1]) / 8
            gy[i] = (luma[x - 1, y + 1] + 2 * luma[x, y + 1] + luma[x + 1, y + 1] -
                luma[x - 1, y - 1] - 2 * luma[x, y - 1] - luma[x + 1, y - 1]) / 8
            detail[i] = hypot(gx[i], gy[i])
        }
    }

    private val subject = findSubject()
    private val horizon = findHorizon()
    private val vanishing = findVanishingPoint()

    /** Best frame of [size] inside [within] for [mode], or null when the scene is too plain to judge. */
    fun suggest(mode: Mode, size: Float, within: Frame = Frame(0.5f, 0.5f, 1f)): Frame? {
        if (detail.average() < 0.004) return null
        val steps = (0..8).map { (within.size - size) * (it / 8f - 0.5f) }
        return steps.flatMap { x -> steps.map { y -> Frame(within.cx + x, within.cy + y, size) } }.maxByOrNull {
            // A small cost for distance, so equal frames resolve to the one needing least movement.
            compositionScore(features(it), mode) - 0.05f * hypot(it.cx - 0.5f, it.cy - 0.5f)
        }
    }

    fun features(f: Frame): Features {
        val left = f.cx - f.size / 2
        val top = f.cy - f.size / 2
        fun placement(p: Point): Float {
            val u = (p.x - left) / f.size
            val v = (p.y - top) / f.size
            val score = if (u !in 0f..1f || v !in 0f..1f) 0f
            else 1 - THIRDS_AND_CENTER.minOf { (tx, ty) -> hypot(u - tx, v - ty) } / hypot(1 / 3f, 1 / 3f)
            return 0.5f + (score - 0.5f) * p.confidence
        }
        val v = (horizon.y - top) / f.size
        val onThird = if (v !in 0f..1f) 0.5f // leaving the horizon out is neither good nor bad
        else 1 - min(abs(v - 1 / 3f), abs(v - 2 / 3f)) * 3
        val x0 = (left * w).toInt().coerceAtLeast(0)
        val y0 = (top * h).toInt().coerceAtLeast(0)
        val x1 = min(w, x0 + (f.size * w).toInt())
        val y1 = min(h, y0 + (f.size * h).toInt())
        return Features(
            subject = placement(subject),
            horizon = 0.5f + (onThird - 0.5f) * horizon.confidence,
            lines = placement(vanishing),
            symmetry = symmetry(x0, x1, y0, y1),
            cleanEdges = cleanEdges(x0, x1, y0, y1),
        )
    }

    /** Compares left-right brightness changes, because bright sky over dark ground always matches its own mirror image. */
    private fun symmetry(x0: Int, x1: Int, y0: Int, y1: Int): Float =
        // Frames are tried up to 3 cells apart, so shifting the mirror lets the centre line sit a cell off the middle.
        (-2..2).maxOf { shift ->
            correlation(x0 + max(0, shift), x1 + min(0, shift), y0, y1, { x, y -> gx[y * w + x] }) { x, y ->
                -gx[y * w + x0 + x1 - 1 - x + shift]
            }
        }.coerceAtLeast(0f)

    private fun cleanEdges(x0: Int, x1: Int, y0: Int, y1: Int): Float {
        var border = 0f
        var borderCells = 0
        var inside = 0f
        var insideCells = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            if (x < x0 + 2 || x >= x1 - 2 || y < y0 + 2 || y >= y1 - 2) {
                border += detail[y * w + x]; borderCells++
            } else {
                inside += detail[y * w + x]; insideCells++
            }
        }
        val b = border / max(1, borderCells)
        val i = inside / max(1, insideCells)
        return if (b + i == 0f) 0.5f else i / (b + i)
    }

    /** The patch that differs most from what is on both sides of it. Texture, however busy, looks like its surroundings. */
    private fun findSubject(): Point {
        val standsOut = FloatArray(w * h)
        // A patch in between its two neighbours is part of a slope or an edge, not a thing of its own.
        fun differs(here: Float, a: Float, b: Float) =
            if ((here - a) * (here - b) > 0) min(abs(here - a), abs(here - b)) else 0f
        for (r in listOf(2, 4, 8)) { // patches of 5, 9 and 17 cells, for small to large subjects
            val side = 2 * r + 1
            val mean = FloatArray(w * h)
            for (y in r until h - r) for (x in r until w - r) {
                for (yy in y - r..y + r) for (xx in x - r..x + r) mean[y * w + x] += luma[xx, yy] / (side * side)
            }
            for (y in r until h - r) for (x in r until w - r) {
                val i = y * w + x
                val across = differs(mean[i], mean[y * w + max(r, x - side)], mean[y * w + min(w - 1 - r, x + side)])
                val down = differs(mean[i], mean[max(r, y - side) * w + x], mean[min(h - 1 - r, y + side) * w + x])
                // Tall things look like themselves above and below, so that only adds a bonus.
                standsOut[i] = max(standsOut[i], across + min(across, down))
            }
        }
        val best = standsOut.indices.maxBy { standsOut[it] }
        if (standsOut[best] < 0.05f) return Point(0.5f, 0.5f, 1f) // nothing there: trust where the phone points
        return Point((best % w + 0.5f) / w, (best / w + 0.5f) / h, 1f) // sure, because only Subject mode asks
    }

    /** The row with the strongest brightness step running across the full width. */
    private fun findHorizon(): Point {
        var best = 0f
        var row = h / 2
        for (y in 1 until h - 1) {
            var signed = 0f
            for (x in 0 until w) signed += gy[y * w + x]
            if (abs(signed) / w > best) { best = abs(signed) / w; row = y }
        }
        return Point(0.5f, (row + 0.5f) / h, (best / 0.08f).coerceAtMost(1f))
    }

    /** The spot that most left-leaning and right-leaning edges point at. */
    private fun findVanishingPoint(): Point {
        val leaning = Array(2) { mutableListOf<Int>() }
        for (i in detail.indices) {
            if (detail[i] < 0.04f) continue
            val nx = gx[i] / detail[i]
            val ny = gy[i] / detail[i]
            // Near-vertical and near-horizontal edges are not leading lines.
            if (abs(nx) > 0.3f && abs(ny) > 0.3f) leaning[if (nx * ny > 0) 0 else 1] += i
        }
        if (leaning.any { it.size < 12 }) return Point(0.5f, 0.5f, 0f)
        fun List<Int>.aimedAt(x: Int, y: Int) = filter { i ->
            val dx = x - i % w
            val dy = y - i / w
            val offLine = abs(dx * gx[i] + dy * gy[i]) / detail[i]
            offLine <= max(1.5f, 0.07f * hypot(dx.toFloat(), dy.toFloat())) // about 4 degrees
        }
        // Weighed by strength, so a road's kerbs are not outvoted by leaves.
        fun List<Int>.strength() = sumOf { detail[it].toDouble() }.toFloat()
        val total = leaning.map { it.strength() }
        var best = 0f
        var bx = 0
        var by = 0
        for (y in 0 until h step 3) for (x in 0 until w step 3) {
            // The weaker side decides: a single diagonal must not count as converging lines.
            val share = leaning.indices.minOf { leaning[it].aimedAt(x, y).strength() / total[it] }
            if (share > best) { best = share; bx = x; by = y }
        }
        // A kerb runs along its line; the rim of the sun or a round tree only touches it at one spot.
        val shortest = leaning.minOf { edges ->
            val away = edges.aimedAt(bx, by).map { hypot((bx - it % w).toFloat(), (by - it / w).toFloat()) }
            val mean = away.average()
            sqrt(away.map { (it - mean) * (it - mean) }.average())
        }
        if (!(shortest >= 4.5)) return Point(0.5f, 0.5f, 0f) // in cells; also when no edge agrees
        // Views without a road reach about a sixth; a real road among trees starts just above that.
        return Point((bx + 0.5f) / w, (by + 0.5f) / h, ((best - 0.17f) / 0.1f).coerceIn(0f, 1f))
    }
}

/** Normalised correlation of two images over a region, -1..1. Ignores overall brightness and contrast; 0 if flat. */
inline fun correlation(
    x0: Int, x1: Int, y0: Int, y1: Int,
    a: (Int, Int) -> Float,
    b: (Int, Int) -> Float,
): Float {
    var sa = 0f; var sb = 0f; var saa = 0f; var sbb = 0f; var sab = 0f
    for (y in y0 until y1) for (x in x0 until x1) {
        val p = a(x, y)
        val q = b(x, y)
        sa += p; sb += q; saa += p * p; sbb += q * q; sab += p * q
    }
    val n = (x1 - x0) * (y1 - y0)
    if (n <= 0) return 0f
    val va = saa - sa * sa / n
    val vb = sbb - sb * sb / n
    return if (va < 1e-3f || vb < 1e-3f) 0f else (sab - sa * sb / n) / sqrt(va * vb)
}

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
data class Frame(val cx: Float, val cy: Float, val size: Float) {
    /** How far off centre still counts as lined up: the same share of the photo at every zoom. */
    fun tolerance(linedUp: Boolean) = 0.06f * size + if (linedUp) 0.02f else 0f // looser once lined up, so it does not flicker
}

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
    val subject: Float, // main point of interest sits on a rule-of-thirds point
    val horizon: Float, // horizon sits on the upper or lower third
    val lines: Float, // leading lines meet at the centre or on a thirds point
    val symmetry: Float, // left half mirrors the right half
    val cleanEdges: Float, // little detail is cut by the frame border
)

private class Point(val x: Float, val y: Float, val confidence: Float)

private val THIRDS = listOf(1 / 3f, 2 / 3f).flatMap { x -> listOf(1 / 3f, 2 / 3f).map { y -> x to y } }
private val THIRDS_AND_CENTER = THIRDS + (0.5f to 0.5f)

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

    /** Best frame among [sizes], or null when the scene is too plain to judge. */
    fun suggest(sizes: List<Float>): Frame? {
        if (detail.average() < 0.004) return null
        return sizes.flatMap { size ->
            val steps = (0..8).map { size / 2 + (1 - size) * it / 8 }
            steps.flatMap { cx -> steps.map { cy -> Frame(cx, cy, size) } }
        }.maxByOrNull {
            // A small cost for distance, so equal frames resolve to the one needing least movement.
            compositionScore(features(it)) - 0.05f * hypot(it.cx - 0.5f, it.cy - 0.5f)
        }
    }

    fun features(f: Frame): Features {
        val left = f.cx - f.size / 2
        val top = f.cy - f.size / 2
        fun placement(p: Point, targets: List<Pair<Float, Float>>): Float {
            val u = (p.x - left) / f.size
            val v = (p.y - top) / f.size
            val score = if (u !in 0f..1f || v !in 0f..1f) 0f
            else 1 - targets.minOf { (tx, ty) -> hypot(u - tx, v - ty) } / hypot(1 / 3f, 1 / 3f)
            return 0.5f + (score - 0.5f) * p.confidence
        }
        val v = (horizon.y - top) / f.size
        val onThird = if (v !in 0f..1f) 0f else 1 - min(abs(v - 1 / 3f), abs(v - 2 / 3f)) * 3
        val x0 = (left * w).toInt().coerceAtLeast(0)
        val y0 = (top * h).toInt().coerceAtLeast(0)
        val x1 = min(w, x0 + (f.size * w).toInt())
        val y1 = min(h, y0 + (f.size * h).toInt())
        return Features(
            subject = placement(subject, THIRDS),
            horizon = 0.5f + (onThird - 0.5f) * horizon.confidence,
            lines = placement(vanishing, THIRDS_AND_CENTER),
            symmetry = symmetry(x0, x1, y0, y1),
            cleanEdges = cleanEdges(x0, x1, y0, y1),
        )
    }

    /** Compares left-right brightness changes, because bright sky over dark ground always matches its own mirror image. */
    private fun symmetry(x0: Int, x1: Int, y0: Int, y1: Int): Float =
        // Frames are tried 4 to 6 cells apart, so shifting the mirror lets the centre line sit a cell off the middle.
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

    /** The spot whose neighbourhood has the most detail compared with the scene as a whole. */
    private fun findSubject(): Point {
        val r = max(2, w / 16)
        var best = 0f
        var bx = w / 2
        var by = h / 2
        for (y in r until h - r) for (x in r until w - r) {
            var sum = 0f
            for (yy in y - r..y + r) for (xx in x - r..x + r) sum += detail[yy * w + xx]
            if (sum > best) { best = sum; bx = x; by = y }
        }
        val mean = detail.average().toFloat()
        val contrast = if (mean == 0f) 0f else best / ((2 * r + 1) * (2 * r + 1)) / mean
        // Twice the average detail is an ordinary texture; five times is a clear subject.
        return Point((bx + 0.5f) / w, (by + 0.5f) / h, ((contrast - 2) / 3).coerceIn(0f, 1f))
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
        var best = 0f
        var bx = 0
        var by = 0
        for (y in 0 until h step 3) for (x in 0 until w step 3) {
            // The weaker side decides: a single diagonal must not count as converging lines.
            val share = leaning.minOf { edges ->
                edges.count { i ->
                    val dx = x - i % w
                    val dy = y - i / w
                    val offLine = abs(dx * gx[i] + dy * gy[i]) / detail[i]
                    offLine <= max(1.5f, 0.07f * hypot(dx.toFloat(), dy.toFloat())) // about 4 degrees
                }.toFloat() / edges.size
            }
            if (share > best) { best = share; bx = x; by = y }
        }
        // Unrelated edges agree about a quarter of the time; two thirds is clear convergence.
        return Point((bx + 0.5f) / w, (by + 0.5f) / h, ((best - 0.25f) / 0.4f).coerceIn(0f, 1f))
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

package com.framescout

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** A suggested [frame], fitted to what it is of. [closer] is what each closer zoom button goes to; the nearest one goes to [frame] itself. */
data class Pick(val frame: Frame, val closer: List<Frame>)

/** The smallest and the largest frame to suggest, as shares of the view. Small people and animals may also get a 2x frame. */
const val SMALLEST = 0.45f
const val LARGEST = 0.85f

private const val MARGIN = 0.08f // room to leave around things, as a share of the frame
private const val TIGHT_MARGIN = 0.03f
private const val CELLS = 100 // the gaze map is this wide and high

/** What a frame is of, and how much that adds to its score. */
private enum class About(val weight: Float) { PERSON(0.12f), ANIMAL(0.12f), OBJECT(0.04f), GAZE(-0.1f), OVERALL(0.05f) }

private val ANIMALS = KINDS.subList(KINDS.indexOf("bird"), KINDS.indexOf("giraffe") + 1) + "teddy bear"

/** Up to three clearly different frames, best first. [closer] is what the closer zoom buttons take in, widest first. */
fun suggestFrames(seen: Seen, mode: Mode, closer: List<Float>): List<Pick> {
    val gaze = Gaze(seen.gaze)
    val groups = groups(seen)
    val ideas = ideas(gaze, groups).toMutableList()
    if (mode == Mode.LANDSCAPE && seen.sun != null) {
        val sun = Part("sun", seen.sun.box())
        groups += listOf(sun)
        for ((i, idea) in ideas.withIndex()) {
            val both = union(listOf(idea.box, sun.box))
            if (idea.about >= About.GAZE && both.longest <= 0.8f) ideas[i] = Idea(both, idea.parts + sun, idea.about, idea.peak)
        }
    }
    val layout = Layout(gaze, groups, closer)
    val best = ideas.mapNotNull(layout::fit).sortedByDescending { it.score }.take(5)
    val kept = mutableListOf<Fit>()
    for (fit in best) {
        if (kept.size == 3 || kept.isNotEmpty() && fit.score < 0.25f * kept[0].score) break
        if (kept.none { fit.repeats(it) }) kept += fit
    }
    return kept.map { layout.pick(it) }
}

/** Which of these frames a spot in the view belongs to: the one it is deepest inside for its size, or else the nearest; -1 without frames. */
fun List<Frame>.nearest(x: Float, y: Float) = indices.minByOrNull { max(abs(this[it].cx - x), abs(this[it].cy - y)) / this[it].size } ?: -1

/** Shared area of two frames, as a share of what they cover together. */
fun overlap(a: Frame, b: Frame): Float {
    val both = a.box().shared(b.box())
    return both / (a.size * a.size + b.size * b.size - both)
}

private class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val wide = right - left
    val high = bottom - top
    val longest = max(wide, high)
    val area = wide * high
    val cx = (left + right) / 2
    val cy = (top + bottom) / 2

    fun shared(o: Box) = shared(o.left, o.top, o.right, o.bottom)
    fun shared(l: Float, t: Float, r: Float, b: Float) =
        max(0f, min(right, r) - max(left, l)) * max(0f, min(bottom, b) - max(top, t))

    /** The share of this box that is inside [o]. */
    fun inside(o: Box) = shared(o) / max(area, 1e-9f)
    fun holds(x: Float, y: Float) = x in left..right && y in top..bottom
    fun clipped() = Box(max(0f, left), max(0f, top), min(1f, right), min(1f, bottom))
}

private fun Thing.box() = Box(left, top, right, bottom).clipped()
private fun Frame.box() = Box(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
private fun union(boxes: List<Box>) = Box(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })

/** One thing in the scene. A person also has a [face] when it shows. */
private class Part(val kind: String, val box: Box, var face: Box? = null, var turn: Float = 0f)

/** Something that could be the picture. [peak] is the spot that draws the eye, for an idea that came from there. */
private class Idea(val box: Box, val parts: List<Part>, val about: About, val peak: Pair<Float, Float>? = null) {
    private val leading = parts.filter { it.face != null }.maxByOrNull { it.face!!.area }
    val face = leading?.face
    val turn = leading?.turn ?: 0f
}

/** An idea in the frame that suits it. [need] is the box the frame was made to hold. */
private class Fit(val idea: Idea, val frame: Frame, val need: Box, val score: Float) {
    fun repeats(o: Fit) = 2 * idea.parts.count { it in o.idea.parts } > max(idea.parts.size, o.idea.parts.size) ||
        o.need.inside(frame.box()) > 0.7f || overlap(frame, o.frame) > 0.5f
}

/** Head and chest under a face. */
private fun bust(f: Box) = Box(f.left - f.wide, f.top - 0.6f * f.high, f.right + f.wide, f.top + 3 * f.high).clipped()

/**
 * Things that touch belong together.
 * shortcut: overlapping boxes count as touching, so a stranger standing behind joins the group; upgrade with depth or outlines.
 */
private fun groups(seen: Seen): MutableList<List<Part>> {
    // Potted plants are found in every hedge.
    val parts = seen.things.filter { it.kind != "potted plant" }.map { Part(it.kind, it.box()) }.toMutableList()
    for (thing in seen.faces) {
        val face = thing.box()
        val around = parts.filter { it.kind == "person" && face.inside(it.box) > 0.7f }
        val owner = around.filter { it.face == null }.minByOrNull { abs(it.box.cx - face.cx) + it.box.high }
        if (owner != null) { owner.face = face; owner.turn = thing.turn }
        else if (around.isEmpty()) parts += Part("person", bust(face), face, thing.turn)
    }
    return merge(parts) { a, b -> a.box.shared(b.box) > 0.15f * min(a.box.area, b.box.area) }
}

/** Puts everything in one list that is linked, directly or through others. */
private fun <T> merge(all: List<T>, linked: (T, T) -> Boolean): MutableList<List<T>> {
    val lists = mutableListOf<List<T>>()
    for (one in all) {
        val hit = lists.filter { list -> list.any { linked(one, it) } }
        lists.removeAll(hit)
        lists += hit.flatten() + one
    }
    return lists
}

/** Like things standing in a row, such as people in a line or moored boats. */
private fun rows(groups: List<List<Part>>): List<List<Part>> =
    merge(groups) { p, q ->
        val a = p.maxBy { it.box.area }
        val b = q.maxBy { it.box.area }
        val low = min(a.box.high, b.box.high)
        a.kind == b.kind && max(a.box.high, b.box.high) < 1.6f * low &&
            min(a.box.bottom, b.box.bottom) - max(a.box.top, b.box.top) > 0.6f * low &&
            max(a.box.left, b.box.left) - min(a.box.right, b.box.right) < 0.8f * max(a.box.wide, b.box.wide)
    }.filter { it.size > 1 }.map { it.flatten() }.filter { row -> union(row.map { it.box }).longest <= LARGEST * (1 - 2 * TIGHT_MARGIN) }

private fun ideas(gaze: Gaze, groups: List<List<Part>>): List<Idea> {
    val ideas = (groups + rows(groups)).map { parts ->
        val about = if (parts.any { it.kind == "person" }) About.PERSON else if (parts.any { it.kind in ANIMALS }) About.ANIMAL else About.OBJECT
        Idea(union(parts.map { it.box }), parts, about)
    }.toMutableList()
    // Up to three spots that draw the eye, for what the app has no name for.
    val smooth = gaze.map.blurred(FloatArray(25) { exp(-(it - 12f) * (it - 12) / 18) }.let { w -> val sum = w.sum(); FloatArray(25) { w[it] / sum } })
    val left = smooth.px.copyOf()
    repeat(3) {
        val top = left.indices.maxBy { left[it] }
        if (left[top] < 0.4f * smooth.px.max()) return@repeat
        val x = top % CELLS
        val y = top / CELLS
        val patch = smooth.patch(top, 0.5f * smooth.px[top])
        for (i in left.indices) if ((i % CELLS - x) * (i % CELLS - x) + (i / CELLS - y) * (i / CELLS - y) < 18 * 18) left[i] = 0f
        for (i in patch) left[i] = 0f
        if (ideas.any { it.box.holds((x + 0.5f) / CELLS, (y + 0.5f) / CELLS) }) return@repeat
        fun edge(cell: Int) = cell.toFloat() / CELLS
        val box = Box(edge(patch.minOf { it % CELLS }), edge(patch.minOf { it / CELLS }), edge(patch.maxOf { it % CELLS } + 1), edge(patch.maxOf { it / CELLS } + 1))
        ideas += Idea(box, emptyList(), About.GAZE, edge(x) to edge(y))
    }
    val overall = gaze.most()
    // Unless a thing says the same better.
    if (ideas.none { it.parts.isNotEmpty() && overall.inside(it.box) > 0.8f && it.box.longest < LARGEST * 0.94f }) ideas += Idea(overall, emptyList(), About.OVERALL)
    return ideas
}

/** How much each cell draws the eye; the whole view adds up to 1. */
private class Gaze(seen: Luma) {
    val map: Luma
    private val sums = DoubleArray((CELLS + 1) * (CELLS + 1)) // running totals, so the sum over any box takes four look-ups

    init {
        fun sample(x: Float, y: Float): Float {
            val u = x.coerceIn(0f, seen.w - 1f)
            val v = y.coerceIn(0f, seen.h - 1f)
            val x1 = min(u.toInt() + 1, seen.w - 1)
            val y1 = min(v.toInt() + 1, seen.h - 1)
            val a = u - u.toInt()
            val b = v - v.toInt()
            return (1 - b) * ((1 - a) * seen[u.toInt(), v.toInt()] + a * seen[x1, v.toInt()]) + b * ((1 - a) * seen[u.toInt(), y1] + a * seen[x1, y1])
        }
        val px = FloatArray(CELLS * CELLS) { sample((it % CELLS + 0.5f) * seen.w / CELLS - 0.5f, (it / CELLS + 0.5f) * seen.h / CELLS - 0.5f) }
        val total = px.sum()
        map = Luma(CELLS, CELLS, FloatArray(px.size) { px[it] / total })
        for (y in 0 until CELLS) {
            var row = 0.0
            for (x in 0 until CELLS) {
                row += map[x, y]
                sums[(y + 1) * (CELLS + 1) + x + 1] = sums[y * (CELLS + 1) + x + 1] + row
            }
        }
    }

    private fun sum(left: Float, top: Float, right: Float, bottom: Float): Float {
        fun cell(v: Float) = round(v * CELLS).toInt().coerceIn(0, CELLS)
        val x0 = cell(left)
        val x1 = cell(right)
        val y0 = cell(top) * (CELLS + 1)
        val y1 = cell(bottom) * (CELLS + 1)
        return (sums[y1 + x1] - sums[y0 + x1] - sums[y1 + x0] + sums[y0 + x0]).toFloat()
    }

    /** What a frame holds well inside, less what it has near its border, as that pulls the eye out of the photo. */
    fun held(x: Float, y: Float, size: Float): Float {
        val e = 0.12f * size
        return 2 * sum(x + e, y + e, x + size - e, y + size - e) - sum(x, y, x + size, y + size)
    }

    /** The same for the average frame of this size. */
    fun chance(size: Float): Float {
        val steps = (0..((1 - size + 0.001f) / 0.03f).toInt()).map { 0.03f * it }
        return steps.flatMap { y -> steps.map { x -> held(x, y, size) } }.average().toFloat()
    }

    fun cells(b: Box) = map.px.indices.filter { b.holds((it % CELLS).toFloat() / CELLS, (it / CELLS).toFloat() / CELLS) }

    /** The box between the outer tenths on each side. */
    fun most(): Box {
        fun ends(sum: (Int) -> Double) = listOf(0.1, 0.9).map { share -> (0 until CELLS).first { it == CELLS - 1 || sum(it) >= share }.toFloat() / CELLS }
        val (left, right) = ends { sums[CELLS * (CELLS + 1) + it + 1] }
        val (top, bottom) = ends { sums[(it + 1) * (CELLS + 1) + CELLS] }
        return Box(left, top, right, bottom)
    }
}

/** Finds the size and place of the frame for an idea, among everything else in the scene. */
private class Layout(val gaze: Gaze, val groups: List<List<Part>>, val closer: List<Float>) {
    private class Place(val x: Float, val y: Float, val cost: Float, val cuts: Float)

    // In steps of 0.05, but exactly 1x where that is near.
    private val sizes = generateSequence(SMALLEST) { it + 0.05f }.takeWhile { it < LARGEST + 0.01f }
        .map { if (abs(it - closer[0]) < 0.025f) closer[0] else it }.toList()

    fun fit(idea: Idea): Fit? {
        val share = gaze.cells(idea.box).sumOf { gaze.map.px[it].toDouble() }.toFloat()
        if (share < 0.03f) return null // nobody looks at it
        val alive = idea.about == About.PERSON || idea.about == About.ANIMAL
        val small = alive && (idea.face ?: idea.box).area < 0.05f * closer[0] * closer[0] && idea.box.longest < closer.last() * (1 - 2 * MARGIN)
        // A patch of gaze must not cut the things it mostly covers.
        val whole = union(listOf(idea.box) + groups.flatten().map { it.box }.filter { it.inside(idea.box) > 0.5f })
        for ((need, margin) in listOf(whole to MARGIN, whole to TIGHT_MARGIN, idea.box to MARGIN, idea.box to TIGHT_MARGIN)) {
            val fits = (if (small) listOf(closer.last()) + sizes else sizes).mapNotNull { size -> place(idea, size, need, margin)?.let { size to it } }
            // The smallest, unless a larger one saves a cut.
            val (size, place) = fits.minByOrNull { (size, place) -> place.cuts + size } ?: continue
            return scored(idea, size, place, need, share)
        }
        val need = heart(idea, closer[0])
        return scored(idea, closer[0], place(idea, closer[0], need, MARGIN)!!, need, share)
    }

    private fun scored(idea: Idea, size: Float, place: Place, need: Box, share: Float): Fit {
        // Against an average frame of the same size, so wide does not win by being wide.
        val chance = gaze.chance(size)
        val gain = (gaze.held(place.x, place.y, size) - chance) / (1 - chance)
        val weight = idea.about.weight * if (idea.about == About.PERSON && idea.face == null) 0.7f else 1f
        val score = gain + weight * min(1f, share / 0.1f) - 0.08f * min(place.cuts, 2f)
        return Fit(idea, Frame(place.x + size / 2, place.y + size / 2, size), need, score)
    }

    /** What a frame of [size] must hold when the whole idea is too big for it: head and chest, or what draws the eye most. */
    private fun heart(idea: Idea, size: Float): Box {
        val b = if (idea.face != null) bust(idea.face)
        else if (idea.about == About.PERSON) idea.parts.filter { it.kind == "person" }.maxBy { it.box.area }.box.run { Box(left, top, right, top + 0.4f * high) }
        else {
            val (x, y) = idea.peak ?: gaze.cells(idea.box).maxBy { gaze.map.px[it] }.let { (it % CELLS).toFloat() / CELLS to (it / CELLS).toFloat() / CELLS }
            Box(x - 0.1f, y - 0.1f, x + 0.1f, y + 0.1f).clipped()
        }
        val most = 0.41f * size
        return Box(max(b.left, b.cx - most), max(b.top, b.cy - most), min(b.right, b.cx + most), min(b.bottom, b.cy + most))
    }

    /** The best spot for a frame of [size] that holds [need], or null when it does not fit. */
    private fun place(idea: Idea, size: Float, need: Box, margin: Float): Place? {
        val m = margin * size
        fun spots(from: Float, to: Float): List<Float>? {
            val low = max(0f, from - m)
            val high = min(1f, to + m)
            if (high - low > size + 1e-6f) return null
            val first = max(0f, high - size)
            val last = min(1 - size, low)
            return List(25) { (first + (last - first) * it / 24).coerceIn(0f, 1 - size) }.distinct()
        }
        val xs = spots(need.left, need.right) ?: return null
        val ys = spots(need.top, need.bottom) ?: return null
        val others = groups.filter { group -> group.none { it in idea.parts } }.flatten()
            .flatMap { listOfNotNull(it.box, it.face) }.filter { it.area >= 0.002f }
        // Eyes on the upper third, and more room on the side a face looks to.
        val across = if (idea.turn > 0.12f) listOf(1 / 3f) else if (idea.turn < -0.12f) listOf(2 / 3f) else listOf(1 / 3f, 0.5f, 2 / 3f)
        val down = if (idea.face != null) listOf(1 / 3f) else listOf(1 / 3f, 0.5f, 2 / 3f)
        val cy = idea.face?.cy ?: need.cy
        var best: Place? = null
        for (y in ys) for (x in xs) {
            val cuts = others.sumOf {
                val part = it.shared(x, y, x + size, y + size) / it.area
                (min(part, 1 - part) / 0.15f - 0.2f).coerceIn(0f, 1f).toDouble() // a sliver in or out hardly counts
            }.toFloat()
            val offLine = across.minOf { abs((need.cx - x) / size - it) } + down.minOf { abs((cy - y) / size - it) }
            val cost = 0.5f * offLine - gaze.held(x, y, size) + cuts
            if (best == null || cost < best.cost) best = Place(x, y, cost, cuts)
        }
        return best
    }

    fun pick(fit: Fit): Pick {
        val own = closer.indices.minBy { max(closer[it] / fit.frame.size, fit.frame.size / closer[it]) }
        return Pick(fit.frame, closer.mapIndexed { i, size -> if (i == own) fit.frame else around(fit, size) })
    }

    /** A frame of another size for the same idea. It stays inside the fitted one, or around it, so zooming never leads somewhere else. */
    private fun around(fit: Fit, size: Float): Frame {
        val place = place(fit.idea, size, fit.idea.box, MARGIN) ?: place(fit.idea, size, heart(fit.idea, size), MARGIN)!!
        val away = abs(fit.frame.size - size) / 2
        fun near(middle: Float, own: Float) = middle.coerceIn(own - away, own + away).coerceIn(size / 2, 1 - size / 2)
        return Frame(near(place.x + size / 2, fit.frame.cx), near(place.y + size / 2, fit.frame.cy), size)
    }
}

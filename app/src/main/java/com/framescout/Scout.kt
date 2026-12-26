package com.framescout

import kotlin.math.max
import kotlin.math.min

/**
 * Picks frames once the wide view is steady, then keeps them pinned to the scene while the phone moves.
 * [sizes] are what each closer zoom button takes in, as fractions of the wide view, widest first.
 */
class Scout(private val mode: Mode, private val sizes: List<Float>) {
    /** The suggestions from left to right, where they were when picked. A new list means a new pick. */
    var picked = emptyList<Pick>()
        private set

    private var previous: Luma? = null
    private var tracker: Tracker? = null
    private var misses = 0

    /** The suggested frames, where they are now. [look] is slow and only called to pick; null falls back to brightness alone. */
    fun next(now: Luma, look: () -> Seen? = { null }): List<Frame> {
        val before = previous?.takeIf { it.w == now.w && it.h == now.h }
        previous = now
        if (before == null) tracker = null // first image, or the phone switched between portrait and landscape
        tracker?.let { t ->
            if (t.update(now)) {
                misses = 0
                return t.frames
            }
            if (++misses < 5) return t.frames // ride out brief motion blur
            tracker = null
        }
        misses = 0
        val steady = before != null && match(before, now, 0, 0) > 0.9f
        picked = emptyList()
        if (!steady || sizes.isEmpty()) return emptyList()
        val seen = look()
        picked = if (seen == null) {
            val scene = Scene(now)
            listOfNotNull(scene.suggest(mode, sizes[0])).map { frame ->
                // Closer frames stay inside the one on screen, so zooming in never leads somewhere else.
                Pick(frame, sizes.map { if (it == sizes[0]) frame else scene.suggest(mode, it, frame)!! })
            }
        } else suggestFrames(seen, mode, sizes).map { it.snapped(sizes[0]) }.sortedBy { it.frame.cx }
        // Also without frames, so the models do not run again until the scene changes.
        return Tracker(now, picked.map { it.frame }).also { tracker = it }.frames
    }
}

/**
 * A frame only just wider than [size], what 1x takes in, becomes that size, because the main camera usually takes better photos than the ultra-wide one.
 * Of the 0.08 of the frame left free around things, a tenth less size leaves at least 0.03.
 */
private fun Pick.snapped(size: Float): Pick {
    if (frame.size <= size || frame.size * 0.9f > size) return this
    val snapped = frame.copy(size = size)
    return Pick(snapped, closer.map { if (it == frame) snapped else it })
}

/** Compares each image with the one the suggestions were made on, so small errors never add up. */
private class Tracker(private val reference: Luma, private val start: List<Frame>) {
    private var dx = 0
    private var dy = 0
    var frames = start
        private set

    /** Returns false when the scene no longer matches or all frames have left the view. */
    fun update(now: Luma): Boolean {
        // A small head start for staying put, so frames do not tremble while the phone rests between two cells.
        var best = match(reference, now, dx, dy) + 0.001f
        var bestX = dx
        var bestY = dy
        for (y in dy - 5..dy + 5) for (x in dx - 5..dx + 5) {
            val m = match(reference, now, x, y)
            if (m > best) { best = m; bestX = x; bestY = y }
        }
        if (best < 0.6f) return false
        dx = bestX
        dy = bestY
        frames = start.map { it.copy(cx = it.cx + dx.toFloat() / now.w, cy = it.cy + dy.toFloat() / now.h) }
        return frames.isEmpty() || frames.any { it.cx in 0f..1f && it.cy in 0f..1f }
    }
}

/** How well [b] looks like [a] moved by ([dx], [dy]) cells. Needs at least half of each side to overlap. */
private fun match(a: Luma, b: Luma, dx: Int, dy: Int): Float {
    val x0 = max(0, -dx)
    val x1 = min(a.w, b.w - dx)
    val y0 = max(0, -dy)
    val y1 = min(a.h, b.h - dy)
    if (x1 - x0 < a.w / 2 || y1 - y0 < a.h / 2) return -1f
    return correlation(x0, x1, y0, y1, { x, y -> a[x, y] }) { x, y -> b[x + dx, y + dy] }
}

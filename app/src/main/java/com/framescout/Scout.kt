package com.framescout

import kotlin.math.max
import kotlin.math.min

/**
 * Picks a frame once the wide view is steady, then keeps it pinned to the scene while the phone moves.
 * [sizes] are what each closer zoom takes in, as fractions of the wide view, widest first.
 */
class Scout(private val mode: Mode, private val sizes: List<Float>) {
    /** The frame for each size, where they were when picked. A new list means a new pick. */
    var picked = emptyList<Frame>()
        private set

    private var previous: Luma? = null
    private var tracker: Tracker? = null
    private var misses = 0

    fun next(now: Luma): Frame? {
        val before = previous?.takeIf { it.w == now.w && it.h == now.h }
        previous = now
        if (before == null) tracker = null // first image, or the phone switched between portrait and landscape
        tracker?.let { t ->
            if (t.update(now)) {
                misses = 0
                return t.frame
            }
            if (++misses < 5) return t.frame // ride out brief motion blur
            tracker = null
        }
        misses = 0
        val steady = before != null && match(before, now, 0, 0) > 0.9f
        picked = emptyList()
        if (!steady || sizes.isEmpty()) return null
        val scene = Scene(now)
        val frame = scene.suggest(mode, sizes[0]) ?: return null
        // Closer frames stay inside the one on screen, so zooming in never leads somewhere else.
        picked = sizes.map { if (it == sizes[0]) frame else scene.suggest(mode, it, frame)!! }
        tracker = Tracker(now, frame)
        return frame
    }
}

/** Compares each image with the one the suggestion was made on, so small errors never add up. */
private class Tracker(private val reference: Luma, private val start: Frame) {
    private var dx = 0
    private var dy = 0
    var frame = start
        private set

    /** Returns false when the scene no longer matches or the frame has left the view. */
    fun update(now: Luma): Boolean {
        var best = -1f
        var bestX = dx
        var bestY = dy
        for (y in dy - 5..dy + 5) for (x in dx - 5..dx + 5) {
            val m = match(reference, now, x, y)
            if (m > best) { best = m; bestX = x; bestY = y }
        }
        if (best < 0.6f) return false
        dx = bestX
        dy = bestY
        frame = start.copy(cx = start.cx + dx.toFloat() / now.w, cy = start.cy + dy.toFloat() / now.h)
        return frame.cx in 0f..1f && frame.cy in 0f..1f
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

package com.framescout

/** What the photo is of. */
enum class Mode { SUBJECT, LANDSCAPE }

/** Overall appeal of a frame, 0..1; the highest-scoring frame is the one the app suggests. */
fun compositionScore(f: Features, mode: Mode): Float = when (mode) {
    Mode.SUBJECT -> 0.8f * f.subject + 0.2f * f.cleanEdges
    // Good photos do one thing very well, so the strongest idea leads instead of being averaged away.
    Mode.LANDSCAPE -> 0.5f * maxOf(f.lines, f.symmetry * 0.8f) + 0.3f * f.horizon + 0.2f * f.cleanEdges
}

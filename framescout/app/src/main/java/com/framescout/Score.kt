package com.framescout

/** Overall appeal of a frame, 0..1; the highest-scoring frame is the one the app suggests. */
fun compositionScore(f: Features): Float {
    // Good photos do one thing very well, so the strongest idea leads instead of being averaged away.
    // Symmetry counts for a little less, so a clear subject wins a near tie.
    val idea = maxOf(f.subject, f.lines, f.symmetry * 0.8f)
    return 0.5f * idea + 0.3f * f.horizon + 0.2f * f.cleanEdges
}

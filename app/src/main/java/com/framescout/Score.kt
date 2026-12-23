package com.framescout

/** What the photo is of; [sizes] are the frames to try, as fractions of the wide view. */
enum class Mode(val sizes: List<Float>) {
    // One size with room to spare: the app knows where the subject is, not how big it is.
    SUBJECT(listOf(0.6f)),
    LANDSCAPE(listOf(0.85f, 0.7f)), // closer frames cut out the road, the sun or the hills
}

/** Overall appeal of a frame, 0..1; the highest-scoring frame is the one the app suggests. */
fun compositionScore(f: Features, mode: Mode): Float = when (mode) {
    Mode.SUBJECT -> 0.8f * f.subject + 0.2f * f.cleanEdges
    // Good photos do one thing very well, so the strongest idea leads instead of being averaged away.
    Mode.LANDSCAPE -> 0.5f * maxOf(f.lines, f.symmetry * 0.8f) + 0.3f * f.horizon + 0.2f * f.cleanEdges
}

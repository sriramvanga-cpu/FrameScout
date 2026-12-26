package com.framescout

import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

/**
 * Half the width and half the height of what the camera sees one metre away.
 * Dividing by the zoom gives the same for a closer view.
 */
data class Reach(val x: Float, val y: Float) {
    fun at(zoom: Float) = Reach(x / zoom, y / zoom)
}

/**
 * Where to aim along one side of the picture for a frame of [size] around [at].
 * The flat picture stretches what is far out, so the frame's middle by angle is nearer the centre, and aiming there keeps both its edges in the photo.
 */
fun middle(at: Float, size: Float, reach: Float): Float {
    val from = atan((2 * at - 1 - size) * reach)
    val to = atan((2 * at - 1 + size) * reach)
    return 0.5f + tan((from + to) / 2) / reach / 2
}

// Android's rotation matrix turns device directions into room directions. The back camera looks along -z.
// [turns] is the display rotation in quarter turns, because the device axes do not turn with the picture.
private val COS = intArrayOf(1, 0, -1, 0)
private val SIN = intArrayOf(0, 1, 0, -1)

/** The direction in the room of the picture position ([x], [y]), where 0..1 spans the picture. */
fun toRoom(x: Float, y: Float, reach: Reach, rotation: FloatArray, turns: Int): FloatArray {
    val right = (2 * x - 1) * reach.x
    val up = (1 - 2 * y) * reach.y
    val dx = right * COS[turns] + up * SIN[turns]
    val dy = up * COS[turns] - right * SIN[turns]
    return FloatArray(3) { rotation[3 * it] * dx + rotation[3 * it + 1] * dy - rotation[3 * it + 2] }
}

/** Where the room direction [d] is in the picture now; outside 0..1 when it is out of view. */
fun toPicture(d: FloatArray, reach: Reach, rotation: FloatArray, turns: Int): Pair<Float, Float> {
    fun device(axis: Int) = rotation[axis] * d[0] + rotation[3 + axis] * d[1] + rotation[6 + axis] * d[2]
    val right = device(0) * COS[turns] - device(1) * SIN[turns]
    val up = device(0) * SIN[turns] + device(1) * COS[turns]
    val ahead = -device(2)
    val aside = hypot(right, up)
    // Beside or behind the camera there is no picture position, so only say which way to turn.
    if (ahead < 0.05f * aside || ahead <= 0) return if (aside == 0f) 9f to 0.5f else 0.5f + 9 * right / aside to 0.5f - 9 * up / aside
    return 0.5f + right / ahead / reach.x / 2 to 0.5f - up / ahead / reach.y / 2
}

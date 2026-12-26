package com.framescout

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A recognised thing in the wide view: what it is, how sure, and its edges as fractions of the view (can poke out of it).
 * [turn] is for faces: how far the nose is right of the middle of the eyes, in face widths, so above 0 it looks right.
 */
data class Thing(
    val kind: String, val sure: Float, val left: Float, val top: Float, val right: Float, val bottom: Float, val turn: Float = 0f,
)

/** What is in one wide view. [gaze] is how much each spot draws the eye, 1 at the strongest; it covers the whole view. */
class Seen(val gaze: Luma, val things: List<Thing>, val faces: List<Thing>, val sun: Thing? = null)

/** An upright colour picture, one 0xRRGGBB number per pixel. */
class Picture(val w: Int, val h: Int, val px: IntArray)

const val GAZE_SIDE = 256
const val THINGS_SIDE = 416
const val FACES_SIDE = 640

private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
private val SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)

/** UniSal takes the whole picture squashed to a square, plane by plane in red, green, blue. */
fun gazeInput(p: Picture): FloatBuffer {
    val rgb = p.resized(GAZE_SIDE, GAZE_SIDE)
    val cells = GAZE_SIDE * GAZE_SIDE
    return input(3 * cells) { (rgb[it % cells * 3 + it / cells] / 255 - MEAN[it / cells]) / SPREAD[it / cells] }
}

/** YOLOX takes the picture in the top left corner of a grey square, pixel by pixel in blue, green, red. */
fun thingsInput(p: Picture): FloatBuffer {
    val at = p.letterbox(THINGS_SIDE, 114f)
    return input(at.size) { at[it - it % 3 + 2 - it % 3] }
}

/** YuNet takes the picture in the top left corner of a black square, plane by plane in blue, green, red. */
fun facesInput(p: Picture): FloatBuffer {
    val at = p.letterbox(FACES_SIDE, 0f)
    val cells = FACES_SIDE * FACES_SIDE
    return input(at.size) { at[it % cells * 3 + 2 - it / cells] }
}

private inline fun input(size: Int, value: (Int) -> Float): FloatBuffer {
    val out = ByteBuffer.allocateDirect(4 * size).order(ByteOrder.nativeOrder()).asFloatBuffer()
    out.put(FloatArray(size) { value(it) }).rewind() // in one go, as a call per number is slow in a debug build
    return out
}

/** The size the picture has inside a letterbox of [side]. */
private fun Picture.inside(side: Int) = max(w, h).let { w * side / it to h * side / it }

/** The picture in the top left corner of a square of [filler]. Red, green, blue in turn, 0..255. */
private fun Picture.letterbox(side: Int, filler: Float): FloatArray {
    val (wide, high) = inside(side)
    val rgb = resized(wide, high)
    val out = FloatArray(3 * side * side) { filler }
    for (y in 0 until high) rgb.copyInto(out, 3 * y * side, 3 * y * wide, 3 * (y + 1) * wide)
    return out
}

/** Averages the pixels under each new one, so fine texture does not turn into noise. Red, green, blue in turn, 0..255. */
fun Picture.resized(toW: Int, toH: Int): FloatArray {
    val out = FloatArray(toW * toH * 3)
    val stepX = w.toFloat() / toW
    val stepY = h.toFloat() / toH
    for (y in 0 until toH) for (x in 0 until toW) {
        var r = 0f; var g = 0f; var b = 0f; var area = 0f
        for (row in (y * stepY).toInt() until min(h, ceil((y + 1) * stepY).toInt())) {
            val high = min(row + 1f, (y + 1) * stepY) - max(row.toFloat(), y * stepY)
            for (col in (x * stepX).toInt() until min(w, ceil((x + 1) * stepX).toInt())) {
                val part = high * (min(col + 1f, (x + 1) * stepX) - max(col.toFloat(), x * stepX))
                val c = px[row * w + col]
                r += part * (c shr 16 and 0xFF); g += part * (c shr 8 and 0xFF); b += part * (c and 0xFF)
                area += part
            }
        }
        val i = (y * toW + x) * 3
        out[i] = r / area; out[i + 1] = g / area; out[i + 2] = b / area
    }
    return out
}

/** UniSal answers with logarithms. */
fun readGaze(out: FloatArray): Luma {
    val top = out.max()
    return Luma(GAZE_SIDE, GAZE_SIDE, FloatArray(out.size) { exp(out[it] - top) })
}

/** YOLOX answers with one row per grid cell: box, sureness that there is a thing, then one number per [KINDS]. */
fun readThings(out: FloatArray, p: Picture, atLeast: Float = 0.5f): List<Thing> {
    val found = mutableListOf<Thing>()
    val row = 5 + KINDS.size
    var i = 0
    for (stride in listOf(8, 16, 32)) for (y in 0 until THINGS_SIDE / stride) for (x in 0 until THINGS_SIDE / stride) {
        val kind = KINDS.indices.maxBy { out[i + 5 + it] }
        val sure = out[i + 4] * out[i + 5 + kind]
        if (sure >= atLeast) found += p.thing(KINDS[kind], sure, THINGS_SIDE, stride, x, y, out, i)
        i += row
    }
    return found.withoutRepeats(0.5f)
}

/** YuNet answers with 12 lists: sureness of a kind, sureness of a thing, boxes and landmarks, each for three grid sizes. */
fun readFaces(out: List<FloatArray>, p: Picture, atLeast: Float = 0.8f): List<Thing> {
    val found = mutableListOf<Thing>()
    for ((level, stride) in listOf(8, 16, 32).withIndex()) for (i in out[level].indices) {
        val sure = sqrt(out[level][i] * out[3 + level][i])
        val across = FACES_SIDE / stride
        if (sure < atLeast) continue
        val face = p.thing("face", sure, FACES_SIDE, stride, i % across, i / across, out[6 + level], 4 * i)
        val (eye, otherEye, nose) = List(3) { out[9 + level][10 * i + 2 * it] } // how far right, in cells
        found += face.copy(turn = (nose - (eye + otherEye) / 2) / exp(out[6 + level][4 * i + 2]))
    }
    return found.withoutRepeats(0.3f)
}

/** A low sun: a small, round, very bright patch, clearly brighter than the strongly orange sky around it. */
fun findSun(p: Picture): Thing? {
    val w = (p.w * 320f / max(p.w, p.h)).roundToInt()
    val h = (p.h * 320f / max(p.w, p.h)).roundToInt()
    val rgb = p.resized(w, h)
    // Slightly blurred, so a single bright pixel is not taken for the brightest patch.
    val (red, green, blue) = List(3) { c -> Luma(w, h, FloatArray(w * h) { rgb[3 * it + c] }).blurred(floatArrayOf(0.25f, 0.5f, 0.25f)) }
    val light = Luma(w, h, FloatArray(w * h) { 0.3f * red.px[it] + 0.59f * green.px[it] + 0.11f * blue.px[it] })
    val bright = light.px.max() - 12
    val done = BooleanArray(w * h)
    var largest = 0
    var sun: Thing? = null
    for (start in light.px.indices) {
        if (done[start] || light.px[start] <= bright) continue
        val patch = light.patch(start, bright, done)
        val left = patch.minOf { it % w }
        val right = patch.maxOf { it % w } + 1
        val top = patch.minOf { it / w }
        val bottom = patch.maxOf { it / w } + 1
        val wide = right - left
        val high = bottom - top
        if (min(wide, high) < 6 || max(wide, high) > 29 || max(wide, high) >= 2 * min(wide, high)) continue
        if (patch.size <= largest || patch.size < 0.5f * wide * high) continue
        val away = (1.2f * max(wide, high)).toInt()
        val inPatch = patch.toSet()
        val around = (max(0, top - away) until min(h, bottom + away)).flatMap { y -> (max(0, left - away) until min(w, right + away)).map { y * w + it } }
            .filter { it !in inPatch }
        fun List<Int>.mean(of: Luma) = sumOf { of.px[it].toDouble() } / size
        if (patch.asList().mean(light) - around.mean(light) <= 20 || around.mean(red) - around.mean(blue) <= 60) continue
        largest = patch.size
        // A little more than the disc, for its glow.
        sun = Thing("sun", 1f, left.toFloat() / w - 0.02f, top.toFloat() / h - 0.02f, right.toFloat() / w + 0.02f, bottom.toFloat() / h + 0.02f)
    }
    return sun
}

/** Cells above [limit] that touch each other, from [start] on. Skips cells already [seen] and marks the ones it finds. */
fun Luma.patch(start: Int, limit: Float, seen: BooleanArray = BooleanArray(px.size)): IntArray {
    var found = IntArray(64)
    var size = 1
    found[0] = start
    seen[start] = true
    var next = 0
    while (next < size) {
        val i = found[next++]
        for (y in max(0, i / w - 1)..min(h - 1, i / w + 1)) for (x in max(0, i % w - 1)..min(w - 1, i % w + 1)) {
            val j = y * w + x
            if (!seen[j] && px[j] > limit) {
                seen[j] = true
                if (size == found.size) found = found.copyOf(2 * size)
                found[size++] = j
            }
        }
    }
    return found.copyOf(size)
}

/** Averages each cell with its neighbours, by [weights] with the cell itself in the middle. Mirrors the picture at its border. */
fun Luma.blurred(weights: FloatArray): Luma {
    val r = weights.size / 2
    fun mirrored(i: Int, size: Int) = abs(i).let { if (it < size) it else 2 * size - 2 - it }
    val columns = IntArray(w + weights.size) { x -> mirrored(x - r, w) }
    val rows = IntArray(h + weights.size) { y -> mirrored(y - r, h) }
    val across = FloatArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        var sum = 0.0
        for (k in weights.indices) sum += (weights[k] * px[y * w + columns[x + k]]).toDouble()
        across[y * w + x] = sum.toFloat()
    }
    val down = FloatArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        var sum = 0.0
        for (k in weights.indices) sum += (weights[k] * across[rows[y + k] * w + x]).toDouble()
        down[y * w + x] = sum.toFloat()
    }
    return Luma(w, h, down)
}

/** Both detectors give a box as its middle and the logarithm of its size, in grid cells. */
private fun Picture.thing(kind: String, sure: Float, side: Int, stride: Int, x: Int, y: Int, box: FloatArray, at: Int): Thing {
    val (wide, high) = inside(side)
    val cx = (box[at] + x) * stride / wide
    val cy = (box[at + 1] + y) * stride / high
    val halfW = exp(box[at + 2]) * stride / 2 / wide
    val halfH = exp(box[at + 3]) * stride / 2 / high
    return Thing(kind, sure, cx - halfW, cy - halfH, cx + halfW, cy + halfH)
}

/** Detectors find the same thing from several cells; keeps the surest of each. */
private fun List<Thing>.withoutRepeats(overlap: Float): List<Thing> {
    val kept = mutableListOf<Thing>()
    for (t in sortedByDescending { it.sure }) if (kept.none { it.kind == t.kind && shared(it, t) > overlap }) kept += t
    return kept
}

private fun shared(a: Thing, b: Thing): Float {
    val both = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    fun area(t: Thing) = (t.right - t.left) * (t.bottom - t.top)
    return both / (area(a) + area(b) - both)
}

/** The things YOLOX knows (the COCO list), in its order. */
val KINDS = ("person,bicycle,car,motorcycle,airplane,bus,train,truck,boat,traffic light,fire hydrant,stop sign,parking meter," +
    "bench,bird,cat,dog,horse,sheep,cow,elephant,bear,zebra,giraffe,backpack,umbrella,handbag,tie,suitcase,frisbee,skis," +
    "snowboard,sports ball,kite,baseball bat,baseball glove,skateboard,surfboard,tennis racket,bottle,wine glass,cup,fork," +
    "knife,spoon,bowl,banana,apple,sandwich,orange,broccoli,carrot,hot dog,pizza,donut,cake,chair,couch,potted plant,bed," +
    "dining table,toilet,tv,laptop,mouse,remote,keyboard,cell phone,microwave,oven,toaster,sink,refrigerator,book,clock," +
    "vase,scissors,teddy bear,hair drier,toothbrush").split(",")

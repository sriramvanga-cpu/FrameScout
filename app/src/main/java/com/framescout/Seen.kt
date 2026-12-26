package com.framescout

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A recognised thing in the wide view: what it is, how sure, and its edges as fractions of the view (can poke out of it). */
data class Thing(val kind: String, val sure: Float, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** What the models see in one wide view. [gaze] is how much each spot draws the eye, 1 at the strongest; it covers the whole view. */
class Seen(val gaze: Luma, val things: List<Thing>, val faces: List<Thing>)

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
    return input(3 * THINGS_SIDE * THINGS_SIDE) { at(it / 3, 2 - it % 3) }
}

/** YuNet takes the picture in the top left corner of a black square, plane by plane in blue, green, red. */
fun facesInput(p: Picture): FloatBuffer {
    val at = p.letterbox(FACES_SIDE, 0f)
    val cells = FACES_SIDE * FACES_SIDE
    return input(3 * cells) { at(it % cells, 2 - it / cells) }
}

private inline fun input(size: Int, value: (Int) -> Float): FloatBuffer {
    val out = ByteBuffer.allocateDirect(4 * size).order(ByteOrder.nativeOrder()).asFloatBuffer()
    for (i in 0 until size) out.put(i, value(i))
    return out
}

/** The size the picture has inside a letterbox of [side]. */
private fun Picture.inside(side: Int) = max(w, h).let { w * side / it to h * side / it }

private fun Picture.letterbox(side: Int, filler: Float): (Int, Int) -> Float {
    val (wide, high) = inside(side)
    val rgb = resized(wide, high)
    return { cell, colour ->
        val x = cell % side
        val y = cell / side
        if (x < wide && y < high) rgb[(y * wide + x) * 3 + colour] else filler
    }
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
        if (sure >= atLeast) found += p.thing("face", sure, FACES_SIDE, stride, i % across, i / across, out[6 + level], 4 * i)
    }
    return found.withoutRepeats(0.3f)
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

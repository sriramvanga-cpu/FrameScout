package com.framescout

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Where to put square buttons of [side] so that all are inside a picture of [wide] by [high] and none covers another.
 * Each goes as near to the place it [wanted] as it can, by the left and top of the button.
 */
fun apart(wanted: List<Pair<Float, Float>>, side: Float, wide: Float, high: Float): List<Pair<Float, Float>> {
    val placed = mutableListOf<Pair<Float, Float>>()
    for ((x, y) in wanted) {
        val left = max(0f, min(x, wide - side))
        val top = max(0f, min(y, high - side))
        val near = placed.filter { abs(it.second - top) < side }.map { it.first }
        val free = (listOf(left) + near.flatMap { listOf(it + side, it - side) })
            .filter { spot -> spot == left || spot in 0f..wide - side }
            .filter { spot -> near.none { abs(it - spot) < side - 0.5f } }
        placed += (free.minByOrNull { abs(it - left) } ?: left) to top
    }
    return placed
}

/** Draws the frames the app suggests, each in its own colour (green when lined up) and, once zoomed in, the way to the chosen one. */
class GuideView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var sceneAspect = 3 / 4f
    var aiming = false // zoomed in, so the picture itself is the photo and has to move onto the suggestion
    var frames = emptyList<Frame>()
    var chosen = -1
    var ready = false
    var roll = 0f

    /** Called with the number of the frame that is tapped. */
    var onChoose: (Int) -> Unit = {}

    private val dp = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val corners = Path()
    private val shade = Color.argb(110, 0, 0, 0)

    /** Where [f] is on screen. */
    fun rect(f: Frame): RectF {
        // Same centred fit as PreviewView's FIT_CENTER, so fractions line up with the picture.
        val w = min(width.toFloat(), height * sceneAspect)
        val h = w / sceneAspect
        val left = (width - w) / 2
        val top = (height - h) / 2
        return RectF(
            left + (f.cx - f.size / 2) * w, top + (f.cy - f.size / 2) * h,
            left + (f.cx + f.size / 2) * w, top + (f.cy + f.size / 2) * h,
        )
    }

    // The numbered buttons do the same for screen readers and keyboards.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val picture = rect(Frame(0.5f, 0.5f, 1f))
        if (aiming || frames.size < 2 || !picture.contains(event.x, event.y)) return false
        if (event.action == MotionEvent.ACTION_UP)
            onChoose(frames.nearest((event.x - picture.left) / picture.width(), (event.y - picture.top) / picture.height()))
        return true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        val shot = rect(Frame(0.5f, 0.5f, 1f))
        canvas.clipRect(shot)
        val lit = frames.getOrNull(chosen)?.let { listOf(it) } ?: frames
        if (lit.isNotEmpty()) {
            canvas.save()
            for (f in lit) canvas.clipOutRect(rect(f))
            canvas.drawColor(shade)
            canvas.restore()
        }
        for ((i, f) in frames.withIndex()) {
            val target = rect(f)
            stroke.color = if (ready) Color.rgb(76, 217, 100) else COLOURS[i]
            stroke.strokeWidth = (if (ready) 6 else 4) * dp
            if (aiming || i == chosen) canvas.drawRect(target, stroke) else {
                // Corners stay apart where whole borders would run over each other; the thin line ties them together.
                canvas.save()
                for (x in listOf(target.left, target.right)) for (y in listOf(target.top, target.bottom))
                    corners.addRect(x - ARM * dp, y - ARM * dp, x + ARM * dp, y + ARM * dp, Path.Direction.CW)
                canvas.clipPath(corners)
                corners.rewind()
                canvas.drawRect(target, stroke)
                canvas.restore()
                stroke.strokeWidth = dp
                canvas.drawRect(target, stroke)
            }
            if (aiming) {
                canvas.drawCircle(target.centerX(), target.centerY(), 18 * dp, stroke)
                if (!ready) canvas.drawLine(shot.centerX(), shot.centerY(), target.centerX(), target.centerY(), stroke)
            }
        }
        if (aiming) {
            stroke.color = Color.WHITE
            stroke.strokeWidth = 2 * dp
            canvas.drawCircle(shot.centerX(), shot.centerY(), 10 * dp, stroke)
            if (abs(roll) > 1) {
                canvas.rotate(roll, shot.centerX(), shot.centerY())
                canvas.drawLine(shot.left, shot.centerY(), shot.right, shot.centerY(), stroke)
            }
        }
        canvas.restore()
    }

    companion object {
        /** Equally strong, as no frame is better than another. Each also has a number, for people who are colour-blind. */
        val COLOURS = intArrayOf(Color.rgb(255, 179, 0), Color.rgb(80, 200, 255), Color.rgb(255, 130, 200))
        private const val ARM = 28 // length of a corner, in dp
    }
}

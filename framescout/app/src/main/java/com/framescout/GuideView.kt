package com.framescout

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/** Draws the photo you will get (white) and the frame the app suggests (amber, green when lined up). */
class GuideView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var sceneAspect = 3 / 4f
    var shotSize = 0f // white frame, as a fraction of the wide view; 0 hides the guide
    var suggestion: Frame? = null
    var ready = false
    var roll = 0f

    private val dp = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shade = Color.argb(110, 0, 0, 0)

    override fun onDraw(canvas: Canvas) {
        if (shotSize == 0f) return
        // Same centred fit as PreviewView's FIT_CENTER, so fractions line up with the picture.
        val w = min(width.toFloat(), height * sceneAspect)
        val h = w / sceneAspect
        val left = (width - w) / 2
        val top = (height - h) / 2
        fun rect(f: Frame) = RectF(
            left + (f.cx - f.size / 2) * w, top + (f.cy - f.size / 2) * h,
            left + (f.cx + f.size / 2) * w, top + (f.cy + f.size / 2) * h,
        )
        canvas.save()
        canvas.clipRect(left, top, left + w, top + h)
        val shot = rect(Frame(0.5f, 0.5f, shotSize))
        suggestion?.let {
            val target = rect(it)
            canvas.save()
            canvas.clipOutRect(target)
            canvas.drawColor(shade)
            canvas.restore()
            stroke.color = if (ready) Color.rgb(76, 217, 100) else Color.rgb(255, 179, 0)
            stroke.strokeWidth = (if (ready) 6 else 4) * dp
            canvas.drawRect(target, stroke)
            if (!ready) canvas.drawLine(shot.centerX(), shot.centerY(), target.centerX(), target.centerY(), stroke)
        }
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2 * dp
        canvas.drawRect(shot, stroke)
        if (abs(roll) > 1) {
            canvas.rotate(roll, shot.centerX(), shot.centerY())
            canvas.drawLine(shot.left, shot.centerY(), shot.right, shot.centerY(), stroke)
        }
        canvas.restore()
    }
}

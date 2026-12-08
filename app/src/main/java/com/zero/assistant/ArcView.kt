package com.zero.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

class ArcView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val box = RectF()
    private var angle = 0f

    var active = false
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) * 0.40f
        paint.color = if (active) Color.rgb(0, 229, 255) else Color.rgb(70, 90, 100)

        // outer, middle and inner rings
        for ((i, scale) in floatArrayOf(1f, 0.82f, 0.64f).withIndex()) {
            val rr = r * scale
            box.set(cx - rr, cy - rr, cx + rr, cy + rr)
            paint.strokeWidth = r * (0.07f - i * 0.018f)
            val start = if (i % 2 == 0) angle + i * 40 else -angle + i * 40
            canvas.drawArc(box, start, 110f, false, paint)
            canvas.drawArc(box, start + 180, 110f, false, paint)
        }
        textPaint.textSize = r * 0.24f
        canvas.drawText("ZERO", cx, cy + textPaint.textSize / 3, textPaint)

        if (active) {
            angle = (angle + 2f) % 360f
            postInvalidateOnAnimation()
        }
    }
}

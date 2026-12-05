package com.ebarlite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** A small horizontal battery: outline, a nub on the right, and a fill as long as the charge. */
class BatteryIcon(context: Context) : View(context) {
    private var percent = 0
    private val d = resources.displayMetrics.density
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    fun set(percent: Int, color: Int) {
        this.percent = percent.coerceIn(0, 100)
        outline.color = color
        solid.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val nub = 2.5f * d
        val h = height.toFloat()
        val w = width - nub
        val inset = outline.strokeWidth / 2
        r.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(r, 2.5f * d, 2.5f * d, outline)
        r.set(w, h * 0.3f, w + nub, h * 0.7f)
        canvas.drawRoundRect(r, d, d, solid)
        val pad = 2.8f * d
        val fillW = (w - 2 * pad) * percent / 100f
        if (fillW > 0) {
            r.set(pad, pad, pad + fillW, h - pad)
            canvas.drawRoundRect(r, d, d, solid)
        }
    }
}

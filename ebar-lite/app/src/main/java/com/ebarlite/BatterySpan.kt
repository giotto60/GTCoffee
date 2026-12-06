package com.ebarlite

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.style.ReplacementSpan

/**
 * An upright battery drawn inside the text, exactly as tall as the digits next to it and standing on the same baseline,
 * in the text's colour: outline, a nub on top, and a fill rising with the charge.
 */
class BatterySpan(private val percent: Int) : ReplacementSpan() {
    private val bounds = Rect()
    private val r = RectF()

    private fun digitHeight(paint: Paint): Float {
        paint.getTextBounds("0123456789", 0, 10, bounds)
        return -bounds.top.toFloat()
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val h = digitHeight(paint)
        return (h * 0.62f + h * 0.3f).toInt()   // the battery and a gap after it
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val h = digitHeight(paint)
        val w = h * 0.62f
        val stroke = h * 0.09f
        val nubH = h * 0.12f
        val oldStyle = paint.style
        val oldStroke = paint.strokeWidth
        val base = y.toFloat()

        // nub
        paint.style = Paint.Style.FILL
        r.set(x + w * 0.3f, base - h, x + w * 0.7f, base - h + nubH + stroke / 2)
        canvas.drawRoundRect(r, stroke / 2, stroke / 2, paint)
        // body
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        r.set(x + stroke / 2, base - h + nubH + stroke / 2, x + w - stroke / 2, base - stroke / 2)
        canvas.drawRoundRect(r, stroke * 1.2f, stroke * 1.2f, paint)
        // fill, rising from the bottom
        val pad = stroke * 1.6f
        val inner = (base - pad) - (base - h + nubH + pad)
        val fillH = inner * percent.coerceIn(0, 100) / 100f
        if (fillH > 0) {
            paint.style = Paint.Style.FILL
            r.set(x + pad, base - pad - fillH, x + w - pad, base - pad)
            canvas.drawRoundRect(r, stroke / 2, stroke / 2, paint)
        }
        paint.style = oldStyle
        paint.strokeWidth = oldStroke
    }
}

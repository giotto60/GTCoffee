package com.ebarlite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import kotlin.math.max

/** A small pressure curve for the history list: a 0 to 10 bar axis on the left, no time axis. Higher values are clipped. */
class Sparkline(context: Context, private val color: Int) : View(context) {

    private var xs = FloatArray(0)
    private var ys = FloatArray(0)
    private var sm = FloatArray(0)
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@Sparkline.color; style = Paint.Style.STROKE; strokeWidth = 2.2f * d
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val grid = Paint().apply { color = Color.argb(34, 255, 255, 255); strokeWidth = d }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.faint; textSize = 10f * d; typeface = Fonts.regular
    }
    private val path = Path()
    private val area = Path()

    fun setData(t: FloatArray, y: FloatArray) {
        xs = t
        ys = y
        sm = FloatArray(t.size)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val n = xs.size
        val w = width.toFloat()
        val h = height.toFloat()
        val left = 26f * d
        val top = 8f * d
        val bottom = h - 8f * d
        val yMax = 10f

        fun py(y: Float) = bottom - (bottom - top) * y.coerceIn(0f, yMax) / yMax
        for (tick in intArrayOf(0, 5, 10)) {
            canvas.drawLine(left, py(tick.toFloat()), w, py(tick.toFloat()), grid)
            val s = "$tick"
            canvas.drawText(s, left - 6f * d - axisText.measureText(s), py(tick.toFloat()) + 3.5f * d, axisText)
        }
        if (n < 2) return

        smoothSeries(xs, ys, n, 0.7f, sm)
        val xMax = max(10f, xs[n - 1])
        fun px(x: Float) = left + (w - left) * x / xMax

        path.rewind()
        var x0 = px(xs[0])
        var y0 = py(sm[0])
        path.moveTo(x0, y0)
        for (i in 1 until n) {
            val x1 = px(xs[i])
            val y1 = py(sm[i])
            path.quadTo(x0, y0, (x0 + x1) / 2, (y0 + y1) / 2)
            x0 = x1; y0 = y1
        }
        path.lineTo(x0, y0)
        area.rewind()
        area.addPath(path)
        area.lineTo(x0, bottom)
        area.lineTo(px(xs[0]), bottom)
        area.close()
        fill.shader = LinearGradient(
            0f, top, 0f, bottom,
            Color.argb(70, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(0, Color.red(color), Color.green(color), Color.blue(color)),
            Shader.TileMode.CLAMP,
        )
        canvas.save()
        canvas.clipRect(left, top - 2f * d, w, bottom + 2f * d)
        canvas.drawPath(area, fill)
        canvas.drawPath(path, line)
        canvas.restore()
    }
}

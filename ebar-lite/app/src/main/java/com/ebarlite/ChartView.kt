package com.ebarlite

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.ceil
import kotlin.math.max

/**
 * A line chart drawn straight onto the canvas in a rounded card. Every new point schedules a redraw on the
 * next display frame, so a live line keeps up with however fast samples arrive.
 *
 * Samples are kept raw and smoothed at draw time ([smoothSec], see [smoothSeries]); the line is drawn as curves
 * through the midpoints. The vertical axis runs 0 to [minYMax]; with [fixedMax] it never changes (values above are
 * clipped), otherwise it grows to fit anything higher. Target lines ([setTargets]) are drawn dotted on top.
 */
class ChartView(
    context: Context,
    private val title: String,
    private val unit: String,
    private val lineColor: Int,
    private val minYMax: Float,
    private val fixedMax: Boolean,
    private val decimals: Int,
    private val smoothSec: Float,
) : View(context) {

    var showTip = true

    private var xs = FloatArray(4096)
    private var ys = FloatArray(4096)
    private var sm = FloatArray(4096)
    private var n = 0
    private var current: Float? = null
    private var targets: List<FloatArray> = emptyList()
    private var minXEnd = 0f

    private val d = resources.displayMetrics.density
    private val cardRect = RectF()
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.card }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.border; style = Paint.Style.STROKE; strokeWidth = d
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor; style = Paint.Style.STROKE; strokeWidth = 2.6f * d
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotted = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 2.2f * d
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(0.1f, 7f * d), 0f)
    }
    private val grid = Paint().apply { color = Color.argb(26, 255, 255, 255); strokeWidth = d }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.faint; textSize = 11f * d; typeface = Fonts.regular
    }
    private val titleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.dim; textSize = 11f * d; typeface = Fonts.medium; letterSpacing = 0.12f
    }
    private val unitTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.faint; textSize = 12f * d; typeface = Fonts.regular
    }
    private val valueText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor; textSize = 34f * d; typeface = Fonts.light; textAlign = Paint.Align.RIGHT
    }
    private val unitText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.dim; textSize = 13f * d; typeface = Fonts.regular; textAlign = Paint.Align.RIGHT
    }
    private val tip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor))
    }
    private val path = Path()
    private val area = Path()
    private val targetPath = Path()

    /** Keeps the time axis at least this long, so it lines up with the chart below. */
    fun extendTime(t: Float) {
        if (t > minXEnd) { minXEnd = t; postInvalidateOnAnimation() }
    }

    fun clear() {
        minXEnd = 0f
        n = 0
        current = null
        postInvalidateOnAnimation()
    }

    fun setTargets(t: List<FloatArray>) {
        targets = t
        postInvalidateOnAnimation()
    }

    /** Show a reading in the header without adding it to the line. */
    fun setCurrent(v: Float?) {
        if (current != v) {
            current = v
            postInvalidateOnAnimation()
        }
    }

    fun add(tSec: Float, v: Float) {
        if (n == xs.size) {
            xs = xs.copyOf(n * 2)
            ys = ys.copyOf(n * 2)
            sm = FloatArray(n * 2)
        }
        xs[n] = tSec
        ys[n] = v
        n++
        current = v
        postInvalidateOnAnimation()
    }

    /** Replace the whole line (used to show a saved shot). */
    fun setData(t: FloatArray, y: FloatArray) {
        n = 0
        for (i in t.indices) add(t[i], y[i])
        if (n == 0) current = null
    }

    private fun niceStep(raw: Float): Float {
        val steps = floatArrayOf(0.2f, 0.5f, 1f, 2f, 5f, 10f, 20f, 25f, 50f, 100f)
        return steps.firstOrNull { it >= raw } ?: 200f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        cardRect.set(d / 2, d / 2, w - d / 2, h - d / 2)
        canvas.drawRoundRect(cardRect, 20f * d, 20f * d, cardPaint)
        canvas.drawRoundRect(cardRect, 20f * d, 20f * d, borderPaint)

        val padX = 20f * d
        val left = 44f * d
        val top = 62f * d
        val right = w - 44f * d   // same plot width as the weight/flow chart, which has an axis on the right
        val bottom = h - 30f * d

        // "PRESSURE (bar)": the name as a caption, the unit as written
        val name = title.uppercase()
        canvas.drawText(name, padX, 34f * d, titleText)
        canvas.drawText("  ($unit)", padX + titleText.measureText(name), 34f * d, unitTitle)
        current?.let {
            canvas.drawText(unit, w - padX, 38f * d, unitText)
            canvas.drawText("%.${decimals}f".format(it), w - padX - unitText.measureText(unit) - 6f * d, 40f * d, valueText)
        }

        if (n > 1) {
            smoothSeries(xs, ys, n, smoothSec, sm)
            // Smooth late, not on the fly: a point is drawn as reported and blends into the smoothed curve only as
            // newer points arrive, so the newest point has no smoothing lag at all.
            val newest = xs[n - 1]
            if (smoothSec > 0f) for (i in 0 until n) {
                val age = ((newest - xs[i]) / smoothSec).coerceIn(0f, 1f)
                sm[i] = ys[i] + (sm[i] - ys[i]) * age
            }
        }
        var top1 = minYMax
        if (!fixedMax) {
            // scale to the smoothed line, so a one-sample spike doesn't stretch the axis
            for (i in 0 until n) top1 = max(top1, sm[i] * 1.08f)
            for (t in targets) top1 = max(top1, t[2] * 1.08f)
        }
        val yStep = niceStep(top1 / 5)
        val yMax = if (fixedMax) minYMax else ceil(top1 / yStep) * yStep
        val xMax = max(30f, ceil(max(if (n > 0) xs[n - 1] else 0f, minXEnd) / 10f) * 10f)

        fun px(x: Float) = left + (right - left) * x / xMax
        fun py(y: Float) = bottom - (bottom - top) * y.coerceAtLeast(0f) / yMax

        var yv = 0f
        while (yv <= yMax + 1e-3f) {
            canvas.drawLine(left, py(yv), right, py(yv), grid)
            val s = if (yStep < 1) "%.1f".format(yv) else "%.0f".format(yv)
            canvas.drawText(s, left - 8f * d - axisText.measureText(s), py(yv) + 4f * d, axisText)
            yv += yStep
        }
        val xStep = if (xMax > 60) 20f else 10f
        var xv = 0f
        while (xv <= xMax + 1e-3f) {
            val s = "${xv.toInt()}s"
            canvas.drawText(s, px(xv) - axisText.measureText(s) / 2, h - 10f * d, axisText)
            xv += xStep
        }

        canvas.save()
        canvas.clipRect(left - 2f * d, top - 6f * d, right + 2f * d, bottom + 2f * d)

        if (targets.isNotEmpty()) {
            targetPath.rewind()
            var prevEnd = -1f
            for (t in targets) {
                val x0 = px(t[0])
                val y = py(t[2])
                if (t[0] == prevEnd) targetPath.lineTo(x0, y) else targetPath.moveTo(x0, y)
                targetPath.lineTo(px(t[1]), y)
                prevEnd = t[1]
            }
            canvas.drawPath(targetPath, dotted)
        }

        if (n > 1) {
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
                Color.argb(80, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor)),
                Color.argb(0, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor)),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(area, fill)
            canvas.drawPath(path, line)
            if (showTip) {
                canvas.drawCircle(x0, y0, 9f * d, halo)
                canvas.drawCircle(x0, y0, 4.2f * d, tip)
            }
        }
        canvas.restore()
    }
}

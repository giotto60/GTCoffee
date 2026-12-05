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
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * The bottom chart: weight in the cup (left axis, g) and flow (right axis, ml/s) against shot time.
 *
 * So the two lines don't read as one: weight is the "hero" (thick line, soft filled area, its axis labels on the left
 * in its colour), flow is a thinner line with no fill and its labels on the right in its colour; the grid follows the
 * weight axis only. The header shows both current values, each in its line's colour.
 *
 * The weight axis starts at 0–10 g and, once the weight passes it, grows to the next round number with a short eased
 * animation (the line rescales with it), so the axis never jumps.
 */
class WeightFlowChart(context: Context) : View(context) {

    var showTip = true

    /** Shown under the title in small type, e.g. why a shot stopped. */
    var note: String? = null
        set(v) { if (field != v) { field = v; postInvalidateOnAnimation() } }

    private val wt = Series(0.25f)
    private val fl = Series(0.5f)
    private var weightNow: Float? = null
    private var flowNow: Float? = null
    private var targetWeight: Float? = null
    private var flowTargets: List<FloatArray> = emptyList()
    private var minXEnd = 0f

    // animated top of the weight axis
    private var shownMax = MIN_WEIGHT_MAX
    private var lastFrame = 0L

    private class Series(val smoothSec: Float) {
        var xs = FloatArray(1024)
        var ys = FloatArray(1024)
        var sm = FloatArray(1024)
        var n = 0
        fun add(x: Float, y: Float) {
            if (n == xs.size) { xs = xs.copyOf(n * 2); ys = ys.copyOf(n * 2); sm = FloatArray(n * 2) }
            xs[n] = x; ys[n] = y; n++
        }
        fun smooth() {
            if (n < 2) return
            smoothSeries(xs, ys, n, smoothSec, sm)
            val newest = xs[n - 1]
            for (i in 0 until n) {   // the newest points are drawn as reported (no smoothing lag)
                val age = ((newest - xs[i]) / smoothSec).coerceIn(0f, 1f)
                sm[i] = ys[i] + (sm[i] - ys[i]) * age
            }
        }
        fun max(): Float { var m = 0f; for (i in 0 until n) m = max(m, sm[i]); return m }
    }

    private val d = resources.displayMetrics.density
    private val cardRect = RectF()
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.card }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.border; style = Paint.Style.STROKE; strokeWidth = d }
    private fun stroke(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; style = Paint.Style.STROKE; strokeWidth = w * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val weightLine = stroke(Theme.weight, 3f)
    private val flowLine = stroke(Theme.flow, 1.8f)
    private val flowGlow = stroke(Color.argb(40, Color.red(Theme.flow), Color.green(Theme.flow), Color.blue(Theme.flow)), 5f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dottedFlow = stroke(Color.argb(200, 255, 255, 255), 2.2f).apply { pathEffect = DashPathEffect(floatArrayOf(0.1f, 7f * d), 0f) }
    private val dottedWeight = stroke(Theme.weight, 1.6f).apply {
        alpha = 200; pathEffect = DashPathEffect(floatArrayOf(6f * d, 5f * d), 0f)
    }
    private val grid = Paint().apply { color = Color.argb(26, 255, 255, 255); strokeWidth = d }
    private fun text(c: Int, sp: Float, f: android.graphics.Typeface = Fonts.regular, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; textSize = sp * d; typeface = f; textAlign = align }
    private val leftAxis = text(dimmed(Theme.weight), 11f, align = Paint.Align.RIGHT)
    private val rightAxis = text(dimmed(Theme.flow), 11f)
    private val timeAxis = text(Theme.faint, 11f)
    private val titleText = text(Theme.dim, 11f, Fonts.medium).apply { letterSpacing = 0.12f }
    private val unitTitle = text(Theme.faint, 12f)
    private val noteText = text(Theme.dim, 12f)
    private val targetLabel = text(Theme.weight, 11f, Fonts.medium, Paint.Align.RIGHT)
    private val bigWeight = text(Theme.weight, 34f, Fonts.light, Paint.Align.RIGHT)
    private val bigFlow = text(Theme.flow, 26f, Fonts.light, Paint.Align.RIGHT)
    private val unitText = text(Theme.dim, 13f, align = Paint.Align.RIGHT)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val area = Path()
    private val targetPath = Path()

    private fun dimmed(c: Int) = Color.argb(170, Color.red(c), Color.green(c), Color.blue(c))

    fun clear() {
        wt.n = 0; fl.n = 0
        weightNow = null; flowNow = null
        minXEnd = 0f
        note = null
        postInvalidateOnAnimation()
    }

    fun addWeight(t: Float, g: Float) { wt.add(t, g); weightNow = g; postInvalidateOnAnimation() }
    fun addFlow(t: Float, v: Float) { fl.add(t, v); flowNow = v; postInvalidateOnAnimation() }

    /** Header readings while no shot is running (null hides one). */
    fun setCurrent(weight: Float?, flow: Float?) {
        if (weight != weightNow || flow != flowNow) { weightNow = weight; flowNow = flow; postInvalidateOnAnimation() }
    }

    fun setTargets(weight: Float?, flow: List<FloatArray>) {
        targetWeight = weight; flowTargets = flow; postInvalidateOnAnimation()
    }

    /** Keeps the time axis at least this long, so it lines up with the pressure chart above. */
    fun extendTime(t: Float) { if (t > minXEnd) { minXEnd = t; postInvalidateOnAnimation() } }

    /** Shows a saved shot; [weight] may be empty or contain NaN where the scale had no reading. */
    fun setData(t: FloatArray, flow: FloatArray, weight: FloatArray) {
        clear()
        for (i in t.indices) {
            fl.add(t[i], flow[i])
            if (i < weight.size && !weight[i].isNaN()) wt.add(t[i], weight[i])
        }
        shownMax = goalMax()
    }

    private fun goalMax(): Float {
        val top = wt.max().coerceAtLeast(if (wt.n > 0) wt.ys[wt.n - 1] else 0f)
        if (top <= MIN_WEIGHT_MAX * 0.92f) return MIN_WEIGHT_MAX
        val step = if (top < 50f) 10f else if (top < 150f) 20f else 50f
        return ceil(top * 1.08f / step) * step
    }

    private fun niceStep(raw: Float) = floatArrayOf(0.2f, 0.5f, 1f, 2f, 5f, 10f, 20f, 25f, 50f, 100f).firstOrNull { it >= raw } ?: 200f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        cardRect.set(d / 2, d / 2, w - d / 2, h - d / 2)
        canvas.drawRoundRect(cardRect, 20f * d, 20f * d, cardPaint)
        canvas.drawRoundRect(cardRect, 20f * d, 20f * d, borderPaint)

        val padX = 20f * d
        val left = 44f * d
        val right = w - 44f * d
        val top = 62f * d
        val bottom = h - 30f * d

        // title: "● WEIGHT (g)   ● FLOW (ml/s)" with colour dots as the legend
        var x = padX
        for ((name, unit, c) in listOf(Triple("WEIGHT", "g", Theme.weight), Triple("FLOW", "ml/s", Theme.flow))) {
            dot.color = c
            canvas.drawCircle(x + 4f * d, 30f * d, 4f * d, dot)
            x += 14f * d
            canvas.drawText(name, x, 34f * d, titleText)
            x += titleText.measureText(name)
            canvas.drawText("  ($unit)", x, 34f * d, unitTitle)
            x += unitTitle.measureText("  ($unit)") + 22f * d
        }
        note?.let { canvas.drawText(it, padX, 52f * d, noteText) }

        // header values, right-aligned: "2.1 ml/s   36.4 g"
        var rx = w - padX
        weightNow?.let {
            canvas.drawText("g", rx, 38f * d, unitText)
            rx -= unitText.measureText("g") + 6f * d
            canvas.drawText("%.1f".format(it), rx, 40f * d, bigWeight)
            rx -= bigWeight.measureText("%.1f".format(it)) + 22f * d
        }
        flowNow?.let {
            canvas.drawText("ml/s", rx, 38f * d, unitText)
            rx -= unitText.measureText("ml/s") + 6f * d
            canvas.drawText("%.1f".format(it), rx, 40f * d, bigFlow)
        }

        wt.smooth()
        fl.smooth()

        // weight axis: ease towards its goal
        val goal = goalMax()
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
        lastFrame = now
        if (abs(goal - shownMax) > 0.02f) {
            shownMax += (goal - shownMax) * (1f - kotlin.math.exp(-dt * 9f))
            postInvalidateOnAnimation()
        } else {
            shownMax = goal
            lastFrame = 0L
        }
        val wStep = niceStep(goal / 5)

        // flow axis: 0–3 ml/s, grows to fit
        var fTop = 3f
        fTop = max(fTop, fl.max() * 1.08f)
        for (t in flowTargets) fTop = max(fTop, t[2] * 1.08f)
        val fStep = niceStep(fTop / 5)
        val fMax = ceil(fTop / fStep) * fStep

        val lastT = max(if (wt.n > 0) wt.xs[wt.n - 1] else 0f, if (fl.n > 0) fl.xs[fl.n - 1] else 0f)
        val xMax = max(30f, ceil(max(lastT, minXEnd) / 10f) * 10f)

        fun px(t: Float) = left + (right - left) * t / xMax
        fun pyW(g: Float) = bottom - (bottom - top) * g.coerceAtLeast(0f) / shownMax
        fun pyF(v: Float) = bottom - (bottom - top) * v.coerceAtLeast(0f) / fMax

        // grid and labels of the weight axis (left)
        var g = 0f
        while (g <= shownMax + 1e-3f) {
            val y = pyW(g)
            canvas.drawLine(left, y, right, y, grid)
            val s = if (wStep < 1) "%.1f".format(g) else "%.0f".format(g)
            canvas.drawText(s, left - 8f * d, y + 4f * d, leftAxis)
            g += wStep
        }
        // labels of the flow axis (right), with a short tick instead of a grid line
        var f = 0f
        while (f <= fMax + 1e-3f) {
            val y = pyF(f)
            canvas.drawLine(right, y, right + 4f * d, y, rightAxis)
            canvas.drawText(if (fStep < 1) "%.1f".format(f) else "%.0f".format(f), right + 8f * d, y + 4f * d, rightAxis)
            f += fStep
        }
        val xStep = if (xMax > 60) 20f else 10f
        var xv = 0f
        while (xv <= xMax + 1e-3f) {
            val s = "${xv.toInt()}s"
            canvas.drawText(s, px(xv) - timeAxis.measureText(s) / 2, h - 10f * d, timeAxis)
            xv += xStep
        }

        canvas.save()
        canvas.clipRect(left - 2f * d, top - 6f * d, right + 2f * d, bottom + 2f * d)

        // flow targets (dotted, like the pressure chart)
        if (flowTargets.isNotEmpty()) {
            targetPath.rewind()
            var prevEnd = -1f
            for (t in flowTargets) {
                val y = pyF(t[2])
                if (t[0] == prevEnd) targetPath.lineTo(px(t[0]), y) else targetPath.moveTo(px(t[0]), y)
                targetPath.lineTo(px(t[1]), y)
                prevEnd = t[1]
            }
            canvas.drawPath(targetPath, dottedFlow)
        }
        // weight target: a dashed line across, labelled at the right end, once the axis reaches it
        targetWeight?.let { tw ->
            if (tw <= shownMax) {
                val y = pyW(tw)
                canvas.drawLine(left, y, right, y, dottedWeight)
                canvas.drawText("%.1f g".format(tw), right - 4f * d, y - 6f * d, targetLabel)
            }
        }

        // flow first (thin, underneath), then the weight line and its area on top
        if (fl.n > 1) {
            curve(fl, ::px, ::pyF)
            canvas.drawPath(path, flowGlow)
            canvas.drawPath(path, flowLine)
        }
        if (wt.n > 1) {
            val (x0, y0) = curve(wt, ::px, ::pyW)
            area.rewind()
            area.addPath(path)
            area.lineTo(x0, bottom)
            area.lineTo(px(wt.xs[0]), bottom)
            area.close()
            fill.shader = LinearGradient(
                0f, top, 0f, bottom,
                Color.argb(70, Color.red(Theme.weight), Color.green(Theme.weight), Color.blue(Theme.weight)),
                Color.argb(0, Color.red(Theme.weight), Color.green(Theme.weight), Color.blue(Theme.weight)),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(area, fill)
            canvas.drawPath(path, weightLine)
            if (showTip) {
                dot.color = Color.argb(70, Color.red(Theme.weight), Color.green(Theme.weight), Color.blue(Theme.weight))
                canvas.drawCircle(x0, y0, 9f * d, dot)
                dot.color = Theme.weight
                canvas.drawCircle(x0, y0, 4.2f * d, dot)
            }
        }
        if (showTip && fl.n > 1) {
            val fx = px(fl.xs[fl.n - 1]); val fy = pyF(fl.sm[fl.n - 1])
            dot.color = Theme.flow
            canvas.drawCircle(fx, fy, 3f * d, dot)
        }
        canvas.restore()
    }

    /** Builds [path] through the smoothed points of [s] as curves through midpoints; returns the last point. */
    private inline fun curve(s: Series, px: (Float) -> Float, py: (Float) -> Float): Pair<Float, Float> {
        path.rewind()
        var x0 = px(s.xs[0]); var y0 = py(s.sm[0])
        path.moveTo(x0, y0)
        for (i in 1 until s.n) {
            val x1 = px(s.xs[i]); val y1 = py(s.sm[i])
            path.quadTo(x0, y0, (x0 + x1) / 2, (y0 + y1) / 2)
            x0 = x1; y0 = y1
        }
        path.lineTo(x0, y0)
        return x0 to y0
    }

    private companion object {
        const val MIN_WEIGHT_MAX = 10f
    }
}

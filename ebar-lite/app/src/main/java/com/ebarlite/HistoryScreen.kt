package com.ebarlite

import android.app.AlertDialog
import android.content.Context
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saved shots, newest first, each with a small pressure graph (swipe a row far to the left to delete it).
 * Tapping a shot opens it in the same layout as the live screen.
 */
class HistoryScreen(
    private val ctx: Context,
    private val store: Store,
    private val close: () -> Unit,
) : Screen() {

    private val frame = FrameLayout(ctx).apply { setBackgroundColor(Theme.bg) }
    override val view: View = frame
    private val dateFormat = SimpleDateFormat("EEE d MMM · HH:mm", Locale.getDefault())
    private var inDetail = false

    init {
        showList()
    }

    override fun back(): Boolean {
        if (!inDetail) return false
        showList()
        return true
    }

    private fun page(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(28), ctx.dp(20), ctx.dp(28), ctx.dp(20))
    }

    private fun show(v: View) {
        frame.removeAllViews()
        frame.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    private fun seconds(s: Float): CharSequence {
        val text = "%.1f s".format(s)
        return SpannableString(text).apply { setSpan(RelativeSizeSpan(0.55f), text.length - 2, text.length, 0) }
    }

    // --- list -----------------------------------------------------------------------------------

    private fun showList() {
        inDetail = false
        val root = page()
        root.addView(ctx.screenHeader("Shot history", onClose = close))
        val shots = store.shots()
        if (shots.isEmpty()) {
            root.addView(ctx.label("No shots yet. Pull one and it will show up here.", 17f, Theme.dim))
        }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        for (s in shots) {
            val row = SwipeDeleteRow(ctx, rowContent(s), onClick = { showDetail(s.id) }, onDelete = {
                store.deleteShot(s.id)
                showList()
            })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(10) })
        }
        root.addView(ScrollView(ctx).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(root)
    }

    private fun rowContent(s: ShotRecord) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ctx.rounded(Theme.card, 20f, Theme.border)
        setPadding(ctx.dp(20), ctx.dp(14), ctx.dp(24), ctx.dp(14))

        addView(
            Sparkline(ctx, Theme.pressure).apply { setData(s.t, s.bar) },
            LinearLayout.LayoutParams(ctx.dp(if (ctx.isWide()) 480 else 220), ctx.dp(82)),
        )
        val text = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(ctx.label(dateFormat.format(Date(s.startedAt)), 17f), LinearLayout.LayoutParams(-2, -2))
            addView(ctx.label(details(s), 13f, Theme.dim), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(3) })
        }
        addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.dp(24) })
        // "Normal · 22" in the same large type as the shot time next to it
        listOfNotNull(s.button, s.grind?.toString()).joinToString("  ·  ").takeIf { it.isNotEmpty() }?.let {
            addView(ctx.label(it, 30f, font = Fonts.light), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ctx.dp(36) })
        }
        addView(ctx.label("", 30f, font = Fonts.light).apply { this.text = seconds(s.durationS) }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun details(s: ShotRecord) = listOfNotNull(
        s.profile,
        s.finalGrams?.let { "%.1f g in the cup".format(it) },
        s.targetGrams?.let { "target %.1f g".format(it) },
        "peak %.1f bar".format(s.peakBar),
        "brew %.1f °C".format(s.brewTemp),
    ).joinToString("  ·  ")

    // --- one shot, laid out like the live screen -----------------------------------------------

    private fun showDetail(id: Long) {
        val s = store.shot(id) ?: return showList()
        inDetail = true
        val profile = s.segments?.let { Profile(0, s.profile, Profile.decode(it)) }

        val pressure = ChartView(ctx, "Pressure", "bar", Theme.pressure, 10f, true, 1, 0.7f).apply {
            showTip = false
            setData(s.t, s.bar)
            setCurrent(null)
            profile?.let { setTargets(it.targets(Mode.PRESSURE)) }
        }
        // Shots saved before the pump counter was recorded only have the in-cup counter, which is the pump counter / 3.
        // (that counter moves in 3 ml steps, so those shots get a longer averaging window)
        val flowCalc = if (s.pump.isNotEmpty()) FlowRate() else FlowRate(minWindowSec = 2.5f, maxWindowSec = 7f, minSteps = 6f)
        val counter = if (s.pump.isNotEmpty()) s.pump else FloatArray(s.cup.size) { s.cup[it] * 3f }
        val flow = WeightFlowChart(ctx).apply {
            showTip = false
            setData(s.t, FloatArray(s.t.size) { flowCalc.add(s.t[it], counter[it]) }, s.weight)
            setCurrent(s.finalGrams, null)
            setTargets(s.targetGrams, profile?.targets(Mode.FLOW) ?: emptyList())
            note = s.finalGrams?.let { f ->
                "Final %.1f g".format(f) + (s.targetGrams?.let { t -> "  ·  target %.1f g (%s%.1f)".format(t, if (f >= t) "+" else "−", kotlin.math.abs(f - t)) } ?: "")
            }
        }

        val (durationBlock, duration) = ctx.bigStat("Shot", Theme.text, sizeSp = 52f)
        duration.text = unitSpan("%.1f".format(s.durationS), "s")
        val (peakBlock, peak) = ctx.bigStat("Peak", Theme.pressure, sizeSp = 36f)
        peak.text = unitSpan("%.1f".format(s.peakBar), "bar")
        val (brewBlock, brew) = ctx.bigStat("Brew", Theme.brew, sizeSp = 36f)
        brew.text = unitSpan("%.1f".format(s.brewTemp), "°C")
        val date = ctx.label(dateFormat.format(Date(s.startedAt)), 13f, Theme.faint)

        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ctx.rounded(Theme.card, 24f, Theme.border)
            setPadding(ctx.dp(28), ctx.dp(10), ctx.dp(28), ctx.dp(10))
            addView(
                ctx.label(s.profile + (s.grind?.let { "  ·  $it" } ?: ""), 24f, font = Fonts.medium),
                LinearLayout.LayoutParams(-2, -2),
            )
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            profile?.let {
                addView(ctx.label(it.summary(), 13f, Theme.dim).apply { gravity = Gravity.END; maxLines = 2 }, LinearLayout.LayoutParams(-2, -2))
            }
        }

        show(
            ctx.shotLayout(
                nav = listOf(ctx.flatButton("Back") { showList() }, ctx.flatButton("Delete") { confirmDelete(s) }.apply { tag = "danger" }),
                info = listOf(durationBlock, peakBlock, brewBlock, date),
                pressure = pressure,
                flow = flow,
                bottom = bar,
            )
        )
    }

    private fun confirmDelete(s: ShotRecord) {
        AlertDialog.Builder(ctx)
            .setTitle("Delete this shot?")
            .setMessage("It will be removed from the history for good.")
            .setPositiveButton("Delete") { _, _ ->
                store.deleteShot(s.id)
                showList()
            }
            .setNegativeButton("Cancel", null)
            .create()
            .showImmersive()
    }
}

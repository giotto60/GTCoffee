package com.ebarlite

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Boiler target temperatures (read from the machine on open, written back only for what was changed) with the
 * actual temperatures shown live beside them, and the Home Assistant connection used for the grind values.
 */
class SettingsScreen(
    private val ctx: Context,
    private val machine: Machine,
    connected: Boolean,
    lastSample: Machine.Sample?,
    private val ha: HaGrind,
    private val scale: Scale,
    private val weightStop: WeightStop,
    private val scanPermission: ((String?) -> Unit) -> Unit,
    private val kioskOn: () -> Boolean,
    private val setKiosk: (Boolean) -> Unit,
    close: () -> Unit,
) : Screen() {

    private val brew = Stepper(ctx, "Brew boiler", 70, 100, 1) { "$it °C" }
    private val steam = Stepper(ctx, "Steam boiler", 100, 140, 1) { "$it °C" }
    private val info = ctx.label("", 14f, Theme.dim)
    private val apply = ctx.flatButton("Apply to machine", Theme.green, 16f) { apply() }
    private var brewTouched = false
    private var steamTouched = false

    private val haUrl = field(ha.url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
    private val haToken = field("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
        hint = if (ha.hasToken) "Token saved. Paste a new one to replace it" else "Paste the long-lived access token"
        setHintTextColor(Theme.faint)
    }
    private val haStatus = ctx.label(ha.status, 14f, Theme.dim)
    private val kioskInfo = ctx.label("", 14f, Theme.dim)
    private val kioskButton = ctx.flatButton("", onClick = { toggleKiosk() })

    private val scaleStatus = ctx.label("", 16f)
    private val scaleWeight = ctx.label("", 14f, Theme.dim)
    private val scaleInfo = ctx.label("", 14f, Theme.dim)
    private val found = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val findButton = ctx.flatButton("Find scale", Theme.green, 15f) { findScale() }
    private val tareButton = ctx.flatButton("Tare", onClick = { scale.tare() })
    private val forgetButton = ctx.flatButton("Forget scale", onClick = { scale.forget(); found.removeAllViews() })
    private val leadInfo = ctx.label("", 14f, Theme.dim)
    private var searching = false

    override val view: View = ScrollView(ctx).apply {
        setBackgroundColor(Theme.bg)
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(28), ctx.dp(20), ctx.dp(28), ctx.dp(24))
            addView(ctx.screenHeader("Settings", onClose = close))
            addView(card("Boiler temperatures", brew, steam, info, apply))
            addView(
                card(
                    "Grind values from Home Assistant", haUrl, haToken, haStatus,
                    row(
                        ctx.flatButton("Save & connect", Theme.green, 15f) { saveHa() },
                        ctx.flatButton("Forget token", onClick = { forgetHa() }),
                    ),
                ),
                LinearLayout.LayoutParams(ctx.contentWidth(600), -2).apply { topMargin = ctx.dp(16); gravity = Gravity.CENTER_HORIZONTAL },
            )
            addView(
                card(
                    "Scale", scaleStatus, scaleWeight, row(findButton, tareButton, forgetButton), scaleInfo, found, leadInfo,
                    row(ctx.flatButton("Reset learned stop timing", onClick = { weightStop.resetLearning(); showLead() })),
                ),
                LinearLayout.LayoutParams(ctx.contentWidth(600), -2).apply { topMargin = ctx.dp(16); gravity = Gravity.CENTER_HORIZONTAL },
            )
            addView(
                card("Kiosk mode", kioskInfo, kioskButton),
                LinearLayout.LayoutParams(ctx.contentWidth(600), -2).apply { topMargin = ctx.dp(16); gravity = Gravity.CENTER_HORIZONTAL },
            )
        })
    }

    init {
        brew.onChange = { brewTouched = true }
        steam.onChange = { steamTouched = true }
        if (lastSample != null) onSample(lastSample) else showActual(null, null)
        if (connected) {
            busy(true)
            info.text = "Reading the targets from the machine…"
            machine.readTargets { b, s -> loaded(b, s) }
        } else {
            info.text = "Not connected to the machine. Connect first, then reopen this screen."
            busy(true)
        }
        ha.statusListener = { haStatus.text = it }
        showKiosk()
        onScaleState()
        showLead()
        scaleInfo.text = "Bookoo scales (Themis Mini, Themis Ultra). Wake the scale, then tap Find scale."
    }

    override fun back(): Boolean {
        if (searching) scale.stopScan()
        return false
    }

    override fun onScaleState() {
        val name = scale.name
        scaleStatus.text = when {
            name == null -> "No scale set up"
            scale.state == Scale.State.CONNECTED -> "$name  ·  Connected" + (scale.battery?.let { "  ·  battery $it%" } ?: "")
            scale.statusText == "Off" -> "$name  ·  Off (asleep or out of range). It reconnects by itself when woken."
            else -> "$name  ·  ${scale.statusText}"
        }
        val on = scale.state == Scale.State.CONNECTED
        if (on && scaleInfo.text.startsWith("Connecting to")) scaleInfo.text = "Connected. From now on it reconnects by itself whenever the scale is on."
        tareButton.enable(on)
        forgetButton.enable(name != null)
        if (!on) scaleWeight.text = ""
    }

    override fun onWeight(grams: Float) {
        scaleWeight.text = "Reading %.2f g".format(grams)
    }

    private fun showLead() {
        val w = weightStop
        val early = (if (w.dripGrams >= 0.05f) "%.1f g + ".format(w.dripGrams) else "") + "%.1f s × flow".format(w.leadSeconds)
        leadInfo.text = "Stop by weight sends the stop $early before the target (at 1 g/s: %.1f g early, at 3 g/s: %.1f g). "
            .format(w.earlyBy(1f), w.earlyBy(3f)) +
            if (w.learnedFrom == 0) "Not learned yet: it adjusts itself after every shot stopped by weight."
            else "Learned from your last ${w.learnedFrom} shot${if (w.learnedFrom == 1) "" else "s"} stopped by weight."
    }

    private fun findScale() {
        if (searching) return
        scanPermission { problem ->
            if (problem != null) {
                scaleInfo.text = problem
                return@scanPermission
            }
            searching = true
            findButton.enable(false)
            found.removeAllViews()
            scaleInfo.text = "Searching for 10 s… (make sure the scale is on)"
            scale.scan(10, onFound = { f ->
                found.addView(
                    ctx.flatButton("Use ${f.name}  (${f.address})", Theme.neutral, 15f) {
                        scale.use(f)
                        scale.stopScan()
                        found.removeAllViews()
                        searching = false
                        findButton.enable(true)
                        scaleInfo.text = "Connecting to ${f.name}…"
                    },
                    LinearLayout.LayoutParams(-1, ctx.dp(48)).apply { topMargin = ctx.dp(6) },
                )
            }, onDone = { err ->
                searching = false
                findButton.enable(true)
                scaleInfo.text = err ?: if (found.childCount == 0) "No Bookoo scale found. Is it on and close by? (It connects to one app at a time.)" else "Tap the scale to use it."
            })
        }
    }

    private fun showKiosk() {
        val on = kioskOn()
        kioskInfo.text = if (on) "On: the app is pinned. The Android buttons are disabled until you turn this off."
        else "Pins the app so the Android buttons stop leaving it. Android asks you to confirm once."
        kioskButton.text = if (on) "Turn off kiosk mode" else "Turn on kiosk mode"
    }

    private fun toggleKiosk() {
        setKiosk(!kioskOn())
        showKiosk()
    }

    override fun onSample(s: Machine.Sample) = showActual(s.brewTemp, s.steamTemp)

    private fun showActual(brewNow: Float?, steamNow: Float?) {
        brew.subtitle.text = "Now " + (brewNow?.let { "%.1f °C".format(it) } ?: "–")
        steam.subtitle.text = "Now " + (steamNow?.let { "%.1f °C".format(it) } ?: "–")
    }

    private fun loaded(b: Int?, s: Int?) {
        if (b == null || s == null) {
            info.text = "The machine didn't answer. Close and reopen this screen to try again."
            return
        }
        brew.value = b
        steam.value = s
        info.text = "Targets read from the machine."
        busy(false)
    }

    private fun field(text: String, type: Int) = EditText(ctx).apply {
        setText(text)
        setTextColor(Theme.text)
        typeface = Fonts.regular
        textSize = 16f
        setSingleLine()
        inputType = type
    }

    private fun card(title: String, vararg children: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = ctx.rounded(Theme.card, 20f, Theme.border)
        setPadding(ctx.dp(24), ctx.dp(20), ctx.dp(24), ctx.dp(20))
        addView(ctx.caption(title))
        for (c in children) addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) })
        layoutParams = LinearLayout.LayoutParams(ctx.contentWidth(600), -2).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private fun row(vararg buttons: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        for (b in buttons) addView(b, LinearLayout.LayoutParams(0, ctx.dp(48), 1f).apply { marginEnd = ctx.dp(8) })
    }

    private fun saveHa() {
        ha.save(haUrl.text.toString(), haToken.text.toString())
        haToken.setText("")
        haToken.hint = "Token saved. Paste a new one to replace it"
    }

    private fun forgetHa() {
        ha.forgetToken()
        haToken.hint = "Paste the long-lived access token"
    }

    private fun busy(on: Boolean) {
        brew.isEnabled = !on
        steam.isEnabled = !on
        apply.enable(!on)
    }

    private fun apply() {
        val b = if (brewTouched) brew.value else null
        val s = if (steamTouched) steam.value else null
        if (b == null && s == null) {
            info.text = "Nothing changed."
            return
        }
        busy(true)
        info.text = "Sending…"
        machine.setTargets(b, s)
        machine.readTargets { rb, rs ->
            if (rb == null || rs == null) {
                info.text = "Sent, but the machine didn't answer when asked to confirm."
                busy(false)
                return@readTargets
            }
            val ok = (b == null || rb == b) && (s == null || rs == s)
            info.text = if (ok) "Applied. The machine now reports brew $rb °C, steam $rs °C."
            else "The machine reports brew $rb °C, steam $rs °C, so it did not take the change."
            brew.value = rb
            steam.value = rs
            brewTouched = false
            steamTouched = false
            busy(false)
        }
    }
}

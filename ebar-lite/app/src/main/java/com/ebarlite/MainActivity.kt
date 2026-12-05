package com.ebarlite

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

class MainActivity : Activity(), Machine.Listener, Scale.Listener {

    /** Samples of the shot in progress, saved to the history when it ends. */
    private class Recording(
        val startedAt: Long,
        val button: ShotButton?,
        val profile: Profile?,
        val grind: Int?,
        val brewTemp: Float,
    ) {
        val t = ArrayList<Float>()
        val bar = ArrayList<Float>()
        val cup = ArrayList<Float>()
        val pump = ArrayList<Float>()
        val weight = ArrayList<Float>()
        var peak = 0f
        var savedId = 0L
    }

    private val prefs by lazy { getSharedPreferences("ebarlite", MODE_PRIVATE) }
    private lateinit var machine: Machine
    private lateinit var scale: Scale
    private val weightStop by lazy { WeightStop(prefs) }
    private lateinit var store: Store
    private lateinit var ha: HaGrind
    private val grind: GrindProvider get() = ha

    private lateinit var content: FrameLayout
    private lateinit var liveView: View
    private var screen: Screen? = null

    private lateinit var brewTemp: TextView
    private lateinit var steamTemp: TextView
    private lateinit var machineStatus: TextView
    private lateinit var scaleStatus: TextView
    private lateinit var timerText: TextView
    private lateinit var clockText: TextView
    private lateinit var batteryText: TextView
    private lateinit var boltText: TextView
    private lateinit var batteryIcon: BatteryIcon
    private lateinit var resetButton: Button
    private lateinit var pressureChart: ChartView
    private lateinit var flowChart: WeightFlowChart
    private val shotButtons = LinkedHashMap<ShotButton, Button>()

    private var connected = false
    private var brewing = false
    private var cleared = false
    private var activeButton: ShotButton? = null
    private var activeProfile: Profile? = null
    private var activeGrind: Int? = null
    private var pendingSince = 0L          // set when start/stop was tapped, until the machine confirms
    private var shotStartMs = 0L
    private var endOfProfileAt = Float.MAX_VALUE   // shot time at which the app stops a shot that the machine has not ended itself
    private var endStopSent = false
    private var lastSample: Machine.Sample? = null
    private val flow = FlowRate()
    private var rec: Recording? = null

    // scale
    private var scaleState = Scale.State.NOT_SET_UP
    private var scaleText = "Not set up"
    private var rawWeight: Float? = null          // the scale's own reading, null while it has none
    private var weightInShot = false              // the scale had a reading when the shot began, so its weight is plotted
    private var stopReason: String? = null        // what ended the shot, for the note after it settles
    private var settleUntil = 0L                  // after a shot: keep following the drips until this time (0 = not settling)
    private var settleFrom = 0L
    private val settleWindow = ArrayDeque<Pair<Long, Float>>()
    private var lastShotT = 0f
    private companion object {
        const val KEY_KIOSK = "kiosk"
        const val END_MARGIN_S = 0.6f
        const val HEADER_SP = 19f
        const val REQ_CONNECT = 1
        const val REQ_SCAN = 2
        const val SETTLE_MIN_MS = 2500L
        const val SETTLE_MAX_MS = 8000L
    }

    // what the live view shows, kept so it can be redrawn after the layout is rebuilt
    private var statusMessage = "Starting…"
    private var statusColor = Theme.amber
    private var timerValue = 0f
    private var timerBright = false
    private var batteryPercent = -1
    private var batteryCharging = false

    private val ui = Handler(Looper.getMainLooper())
    private val clockFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
    private val clockTick = object : Runnable {
        override fun run() {
            clockText.text = clockFormat.format(java.util.Date())
            ui.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 50)   // just after each minute turns
        }
    }
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else -1
            batteryCharging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            showBattery()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Stay on while open. (Showing over the lock screen is requested too, but the Fire OS lock screen ignores it; see kiosk mode.)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        store = Store(this)
        ha = HaGrind(applicationContext) { updateButtons() }

        liveView = buildLive()
        content = FrameLayout(this).apply {
            setBackgroundColor(Theme.bg)
            addView(liveView)
        }
        setContentView(content)
        hideSystemBars(window)
        renderState()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ha.start()

        machine = Machine(applicationContext, this)
        scale = Scale(applicationContext, this)
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_CONNECT)
        } else {
            machine.connect()
            scale.start()
        }
    }

    private var onScanPermission: ((String?) -> Unit)? = null

    /**
     * Gets what searching for a scale needs, then calls [done] with null, or with what is missing. Android 12+ has its
     * own "nearby devices" permission; older versions (the Fire tablet) need the location permission and Location on.
     */
    private fun scanPermission(done: (String?) -> Unit) {
        val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return done(locationProblem())
        onScanPermission = done
        requestPermissions(arrayOf(perm), REQ_SCAN)
    }

    private fun locationProblem(): String? {
        if (Build.VERSION.SDK_INT >= 31) return null
        val lm = getSystemService(android.location.LocationManager::class.java)
        return if (lm != null && !lm.isLocationEnabled)
            "Android needs Location turned on to search for Bluetooth devices (only while searching). Turn it on in the quick settings, then search again."
        else null
    }

    override fun onResume() {
        super.onResume()
        ui.removeCallbacks(clockTick)
        clockTick.run()
        hideSystemBars(window)
        // No PIN is set, so this just clears the swipe-to-unlock screen.
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        if (prefs.getBoolean(KEY_KIOSK, false) && !pinned()) startLockTask()
    }

    private fun pinned() =
        getSystemService(android.app.ActivityManager::class.java).lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE

    /** Kiosk mode = screen pinning: Android asks to confirm once, then the system buttons stop leaving the app. */
    private fun setKiosk(on: Boolean) {
        prefs.edit().putBoolean(KEY_KIOSK, on).apply()
        if (on) startLockTask() else if (pinned()) stopLockTask()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars(window)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (requestCode == REQ_SCAN) {
            val cb = onScanPermission
            onScanPermission = null
            cb?.invoke(if (ok) locationProblem() else "Permission refused, so the app can't search for the scale.")
            return
        }
        if (ok) {
            machine.connect()
            scale.start()
        } else {
            statusMessage = "Bluetooth permission is needed to talk to the machine"
            showStatus()
        }
    }

    override fun onPause() {
        ui.removeCallbacks(clockTick)
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(batteryReceiver)
        ha.stop()
        machine.close()
        scale.close()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        liveView = buildLive()
        renderState()
        if (screen == null) {
            content.removeAllViews()
            content.addView(liveView)
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        val s = screen
        if (s == null) super.onBackPressed() else if (!s.back()) closeScreen()
    }

    private fun open(s: Screen) {
        screen = s
        content.removeAllViews()
        content.addView(s.view)
    }

    private fun closeScreen() {
        screen = null
        ha.statusListener = null
        content.removeAllViews()
        content.addView(liveView)
        updateButtons()
    }

    // --- layout ---------------------------------------------------------------------------------

    private fun tempSpan(celsius: Float?): CharSequence =
        if (celsius == null) "–" else unitSpan("%.1f".format(celsius), "°C")

    private fun buildLive(): View {
        shotButtons.clear()

        val (timerBlock, timerValueText) = bigStat("Shot", Theme.dim, sizeSp = 52f)
        val (brewBlock, brewValue) = bigStat("Brew", Theme.brew, sizeSp = 36f)
        val (steamBlock, steamValue) = bigStat("Steam", Theme.steam, sizeSp = 36f)
        timerText = timerValueText
        brewTemp = brewValue
        steamTemp = steamValue
        machineStatus = label("", 13f, Theme.dim)
        scaleStatus = label("", 13f, Theme.dim)
        val status = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(machineStatus, LinearLayout.LayoutParams(-2, -2))
            addView(scaleStatus, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        }
        // clock and battery: same font, size and colour, so they read as one line
        clockText = label(clockFormat.format(java.util.Date()), HEADER_SP, Theme.text, font = Fonts.medium)
        boltText = label("⚡", HEADER_SP - 2f, Theme.text, font = Fonts.medium)
        batteryIcon = BatteryIcon(this)
        batteryText = label("", HEADER_SP, Theme.text, font = Fonts.medium)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(clockText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(boltText, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(3) })
            addView(batteryIcon, LinearLayout.LayoutParams(dp(22), dp(12)).apply { marginEnd = dp(6) })
            addView(batteryText, LinearLayout.LayoutParams(-2, -2))
        }

        resetButton = flatButton("Reset") { resetCharts() }
        val nav = listOf(
            resetButton,
            flatButton("Profiles") { open(ProfilesScreen(this, store, ::closeScreen)) },
            flatButton("History") { open(HistoryScreen(this, store, ::closeScreen)) },
            flatButton("Settings") {
                open(
                    SettingsScreen(
                        this, machine, connected, lastSample, ha, scale, weightStop, ::scanPermission,
                        kioskOn = { prefs.getBoolean(KEY_KIOSK, false) }, setKiosk = ::setKiosk, close = ::closeScreen,
                    )
                )
            },
        )

        // The charts hold the shot in progress, so they survive a rebuild of the layout (e.g. rotating the tablet).
        if (!::pressureChart.isInitialized) {
            pressureChart = ChartView(this, "Pressure", "bar", Theme.pressure, minYMax = 10f, fixedMax = true, decimals = 1, smoothSec = 0.7f)
            flowChart = WeightFlowChart(this)
        } else {
            (pressureChart.parent as? ViewGroup)?.removeView(pressureChart)
            (flowChart.parent as? ViewGroup)?.removeView(flowChart)
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, b) in ShotButton.values().withIndex()) {
            val button = Button(this).apply {
                textSize = 30f
                typeface = Fonts.medium
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                setOnClickListener { onShotButton(b) }
            }
            shotButtons[b] = button
            // flush with the chart cards above: gaps only between the buttons
            row.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = dp(12) })
        }

        return shotLayout(nav, listOf(timerBlock, brewBlock, steamBlock, status), pressureChart, flowChart, row, header)
    }

    /** Redraws everything the live view shows from the current state. */
    private fun renderState() {
        val s = lastSample
        brewTemp.text = tempSpan(s?.brewTemp)
        steamTemp.text = tempSpan(s?.steamTemp)
        showStatus()
        showBattery()
        clockText.text = clockFormat.format(java.util.Date())
        setTimer(timerValue, timerBright)
        updateButtons()
    }

    private fun showBattery() {
        val known = batteryPercent >= 0
        val low = batteryPercent in 0..15 && !batteryCharging
        batteryText.text = if (known) "$batteryPercent%" else ""
        batteryText.setTextColor(if (low) Theme.red else Theme.text)
        batteryIcon.visibility = if (known) View.VISIBLE else View.GONE
        batteryIcon.set(batteryPercent, if (low) Theme.red else Theme.text)
        boltText.visibility = if (known && batteryCharging) View.VISIBLE else View.GONE
    }

    /** "● Machine · Connected" and "● Scale · Connected · 82%": the dot carries the state's colour. */
    private fun statusLine(name: String, text: String, dotColor: Int): CharSequence {
        val s = "●  $name  ·  $text"
        return SpannableString(s).apply {
            setSpan(ForegroundColorSpan(dotColor), 0, 1, 0)
            setSpan(ForegroundColorSpan(Theme.text), 3, 3 + name.length, 0)
        }
    }

    private fun showStatus() {
        machineStatus.text = statusLine("Machine", statusMessage, statusColor)
        val dot = when (scaleState) {
            Scale.State.CONNECTED -> Theme.green
            Scale.State.NOT_SET_UP -> Theme.faint
            else -> Theme.amber
        }
        val battery = if (::scale.isInitialized) scale.battery else null
        val text = if (scaleState == Scale.State.CONNECTED && battery != null) "$scaleText · $battery%" else scaleText
        scaleStatus.text = statusLine("Scale", text, dot)
    }

    private fun setTimer(seconds: Float, bright: Boolean) {
        timerValue = seconds
        timerBright = bright
        timerText.text = unitSpan("%.1f".format(seconds), "s")
        timerText.setTextColor(if (bright) Theme.text else Theme.dim)
    }

    /** "Normal · 25": the button's name, then the grind value (dimmed while Home Assistant is unreachable). */
    private fun buttonLabel(b: ShotButton, base: Int): CharSequence {
        if (!b.hasGrind) return b.label
        val g = grind.grindFor(b)?.toString() ?: "–"
        val s = "${b.label}  ·  $g"
        val alpha = if (grind.live) 255 else 120
        return SpannableString(s).apply {
            setSpan(ForegroundColorSpan(Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))), b.label.length, s.length, 0)
        }
    }

    private fun updateButtons() {
        for ((b, button) in shotButtons) {
            val mine = activeButton == null || activeButton == b
            var color = Theme.neutral
            var on = false
            var plain: String? = null
            when {
                !connected -> Unit
                pendingSince != 0L && mine -> plain = if (brewing) "Stopping…" else "Starting…"
                pendingSince != 0L -> Unit
                brewing && mine -> { color = Theme.red; on = true; plain = "STOP" }
                brewing -> Unit
                else -> { color = b.color; on = true }
            }
            val base = if (color == Theme.neutral) Theme.dim else Color.WHITE
            button.text = plain ?: buttonLabel(b, base)
            if (color == Theme.neutral) {
                button.background = rounded(Theme.neutral, 24f, Theme.border)
                button.setTextColor(Theme.dim)
            } else {
                button.background = sheen(color, 24f)
                button.setTextColor(Color.WHITE)
            }
            button.isEnabled = on
            button.alpha = if (on) 1f else 0.55f
        }
        resetButton.enable(!brewing)
    }

    // --- actions --------------------------------------------------------------------------------

    private fun onShotButton(b: ShotButton) {
        if (!connected || pendingSince != 0L) return
        pendingSince = SystemClock.elapsedRealtime()
        if (brewing) {
            stopReason = "Stopped by hand"
            machine.stopShot()
        } else {
            val profile = store.profileFor(b)
            activeButton = b
            activeProfile = profile
            activeGrind = grind.grindFor(b)
            // Zero the scale now, while the machine is still being sent the profile, so the shot starts from 0 g.
            if (scaleState == Scale.State.CONNECTED) scale.tare()
            machine.startShot(profile)
        }
        updateButtons()
    }

    private fun resetCharts() {
        cleared = true
        settleUntil = 0L
        pressureChart.clear()
        flowChart.clear()
        pressureChart.setTargets(emptyList())
        flowChart.setTargets(null, emptyList())
        flowChart.setCurrent(rawWeight, null)
        setTimer(0f, false)
    }

    // --- machine events -------------------------------------------------------------------------

    override fun onConnection(connected: Boolean, text: String) {
        this.connected = connected
        if (!connected) {
            saveRecording(lastSample)
            brewing = false
            pendingSince = 0L
            activeButton = null
        }
        statusMessage = text
        statusColor = if (connected) Theme.green else Theme.amber
        showStatus()
        updateButtons()
    }

    override fun onSample(s: Machine.Sample) {
        lastSample = s
        brewTemp.text = tempSpan(s.brewTemp)
        steamTemp.text = tempSpan(s.steamTemp)
        screen?.onSample(s)

        if (s.brewing && !brewing) beginShot(s)
        else if (!s.brewing && brewing) endShot(s)
        else if (pendingSince != 0L && s.timeMs - pendingSince > 4000) {
            pendingSince = 0L  // machine never confirmed; let the user try again
            if (!brewing) activeButton = null
            updateButtons()
        }

        if (brewing) {
            val t = (s.timeMs - shotStartMs) / 1000f
            lastShotT = t
            pressureChart.add(t, s.pressureBar)
            flowChart.addFlow(t, flow.add(t, s.waterMl))
            flowChart.extendTime(t)
            rec?.let {
                it.t.add(t); it.bar.add(s.pressureBar); it.cup.add(s.cupMl); it.pump.add(s.waterMl)
                it.weight.add(if (weightInShot) weightStop.grams ?: Float.NaN else Float.NaN)
                it.peak = max(it.peak, s.pressureBar)
            }
            setTimer(t, true)
            if (!endStopSent && t >= endOfProfileAt) {
                endStopSent = true
                machine.stopShotIfBrewing()
            }
        } else if (!cleared) {
            setTimer(s.shotSeconds, false)
            pressureChart.setCurrent(s.pressureBar)
        }
    }

    private fun beginShot(s: Machine.Sample) {
        brewing = true
        pendingSince = 0L
        cleared = false
        // The machine's own timer says how long ago the shot really began (ignored if it still shows the last shot).
        val ago = if (s.shotSeconds < 3f) s.shotSeconds else 0f
        shotStartMs = s.timeMs - (ago * 1000).toLong()
        flow.reset()
        pressureChart.clear()
        flowChart.clear()
        settleUntil = 0L
        val profile = activeProfile
        // The machine does not reliably end a shot after the last segment (a profile whose final block is empty ran on), so
        // the app ends it a little after the profile's total time.
        endOfProfileAt = if (profile != null) profile.totalSeconds + END_MARGIN_S else Float.MAX_VALUE
        endStopSent = false
        pressureChart.setTargets(profile?.targets(Mode.PRESSURE) ?: emptyList())
        beginWeight(profile)
        rec = Recording(
            startedAt = System.currentTimeMillis() - (ago * 1000).toLong(),
            button = activeButton,
            profile = profile,
            grind = activeGrind,
            brewTemp = s.brewTemp,
        )
        updateButtons()
    }

    private fun endShot(s: Machine.Sample) {
        if (stopReason == null) {
            stopReason = if (activeProfile?.targetGrams != null && weightInShot) "Profile ended before the target" else "Profile finished"
        }
        saveRecording(s)
        brewing = false
        startSettling()
        pendingSince = 0L
        activeButton = null
        activeProfile = null
        activeGrind = null
        updateButtons()
    }

    /** Saves the shot in progress (if any); rinses are not kept. */
    private fun saveRecording(s: Machine.Sample?) {
        lastSavedId = 0L
        val r = rec ?: return
        rec = null
        if (s == null || r.t.size < 5 || r.button == ShotButton.RINSE) return
        val duration = if (s.shotSeconds > r.t.last()) s.shotSeconds else r.t.last()
        r.savedId = store.addShot(
            ShotRecord(
                id = 0, startedAt = r.startedAt, button = r.button?.label, profile = r.profile?.name ?: "Started on machine",
                grind = r.grind, durationS = duration, peakBar = r.peak, brewTemp = r.brewTemp, segments = r.profile?.encode(),
                t = r.t.toFloatArray(), bar = r.bar.toFloatArray(), cup = r.cup.toFloatArray(), pump = r.pump.toFloatArray(),
                weight = r.weight.toFloatArray(), targetGrams = r.profile?.targetGrams,
                // updated once the drips settle (see finishSettling)
                finalGrams = if (weightInShot) weightStop.grams else null,
            )
        )
        lastSavedId = r.savedId
    }

    private var lastSavedId = 0L

    // --- scale ----------------------------------------------------------------------------------

    /** At the start of a shot: the scale's reading becomes this shot's zero, and the weight target is armed if it can be. */
    private fun beginWeight(profile: Profile?) {
        val target = profile?.targetGrams
        weightInShot = scaleState == Scale.State.CONNECTED && rawWeight != null
        weightStop.begin(if (weightInShot) target else null, if (weightInShot) rawWeight else null)
        stopReason = null
        flowChart.setTargets(if (weightInShot) target else null, profile?.targets(Mode.FLOW) ?: emptyList())
        flowChart.note = when {
            target == null -> null
            weightInShot -> "Stops at %.1f g  ·  sends the stop %s".format(target, earlyText())
            scaleState == Scale.State.NOT_SET_UP -> "No scale set up: this shot runs for the profile's time"
            else -> "Scale not connected: this shot runs for the profile's time"
        }
        if (weightInShot) flowChart.addWeight(0f, 0f)
    }

    override fun onScaleState(state: Scale.State, text: String) {
        val was = scaleState
        scaleState = state
        scaleText = text
        if (state != Scale.State.CONNECTED) {
            rawWeight = null
            if (was == Scale.State.CONNECTED && brewing && weightInShot && weightStop.target != null && weightStop.stoppedAtGrams == null) {
                flowChart.note = "Scale lost during the shot: finishing on the profile's time"
            }
            if (settleUntil != 0L) finishSettling(lost = true)
            if (!brewing) flowChart.setCurrent(null, null)
        }
        showStatus()
        screen?.onScaleState()
    }

    override fun onWeight(r: Scale.Reading) {
        rawWeight = r.grams
        screen?.onWeight(r.grams)
        val t = (r.timeMs - shotStartMs) / 1000f
        when {
            brewing && weightInShot -> {
                val stop = weightStop.add(t, r.grams, mayStop = !endStopSent)
                flowChart.addWeight(t, weightStop.grams ?: 0f)
                if (stop) {
                    endStopSent = true
                    machine.stopShotIfBrewing()
                    stopReason = "Stopped by weight at %.1f g".format(weightStop.stoppedAtGrams ?: 0f)
                    flowChart.note = "$stopReason  ·  waiting for the drips…"
                }
            }
            settleUntil != 0L -> {
                weightStop.add(t, r.grams, mayStop = false)
                val g = weightStop.grams ?: return
                flowChart.addWeight(t, g)
                flowChart.extendTime(t)
                pressureChart.extendTime(t)
                settleWindow.addLast(r.timeMs to g)
                while (settleWindow.isNotEmpty() && r.timeMs - settleWindow.first().first > 1500) settleWindow.removeFirst()
                val range = settleWindow.maxOf { it.second } - settleWindow.minOf { it.second }
                val steady = r.timeMs - settleFrom >= SETTLE_MIN_MS && settleWindow.size >= 5 && range < 0.2f
                if (steady || r.timeMs >= settleUntil) finishSettling(lost = false)
            }
            !brewing && pendingSince == 0L -> flowChart.setCurrent(r.grams, null)
        }
    }

    /** "0.4 g + 1.1 s of flow early" */
    private fun earlyText() =
        (if (weightStop.dripGrams >= 0.05f) "%.1f g + ".format(weightStop.dripGrams) else "") + "%.1f s of flow early".format(weightStop.leadSeconds)

    /** After a shot: keep following the weight until the drips stop, to know (and learn from) the final weight. */
    private fun startSettling() {
        if (!weightInShot || scaleState != Scale.State.CONNECTED) {
            weightInShot = false
            return
        }
        settleFrom = SystemClock.elapsedRealtime()
        settleUntil = settleFrom + SETTLE_MAX_MS
        settleWindow.clear()
        if (flowChart.note == null || !flowChart.note!!.startsWith("Stopped by weight")) flowChart.note = "$stopReason  ·  waiting for the drips…"
    }

    private fun finishSettling(lost: Boolean) {
        settleUntil = 0L
        weightInShot = false
        val final = weightStop.grams
        if (lost || final == null) {
            flowChart.note = "${stopReason ?: "Stopped"}  ·  scale lost before the drips settled"
            return
        }
        if (lastSavedId != 0L) store.setFinalWeight(lastSavedId, final)
        val target = weightStop.target
        val parts = ArrayList<String>()
        parts.add("Final %.1f g".format(final))
        if (target != null) {
            val diff = final - target
            parts.add("target %.1f g (%s%.1f)".format(target, if (diff >= 0) "+" else "−", kotlin.math.abs(diff)))
            if (weightStop.stoppedAtGrams == null) parts.add(stopReason ?: "Stopped")
        }
        if (weightStop.learn(final)) parts.add("now stops %s".format(earlyText()))
        flowChart.note = parts.joinToString("  ·  ")
    }
}

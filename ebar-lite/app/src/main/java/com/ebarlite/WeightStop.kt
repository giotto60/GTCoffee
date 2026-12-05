package com.ebarlite

import android.content.SharedPreferences
import kotlin.math.abs

/**
 * Weight in the cup during one shot, and when to stop the shot to land on the profile's target weight.
 *
 * Coffee keeps arriving after the decision to stop: the scale's Bluetooth delay, the stop command reaching the
 * machine and the pump winding down (all of which scale with the flow), plus the puck dripping out once the pump has
 * stopped (roughly the same few tenths of a gram whatever the flow). So the expected overshoot is modelled as
 *
 *     overshoot = [dripGrams] + [leadSeconds] × flow
 *
 * and the stop is sent when `weight + overshoot` reaches the target: at 3 g/s it goes out three times as many grams
 * of "flow part" early as at 1 g/s.
 *
 * Both numbers are learned. Every shot stopped by weight adds (flow at the stop, overshoot that really happened) to the
 * last [HISTORY] shots, and a straight line is fitted through them. While those shots were all pulled at about the same
 * flow, the two parts can't be told apart, so only the flow part is fitted (through zero) and the drip stays 0.
 *
 * Robustness:
 * - The shot's zero is the scale's reading when the shot starts, so a cup that wasn't tared (or a tare the scale
 *   hasn't applied yet) doesn't count as coffee.
 * - A jump of more than [JUMP_G] between two readings (~0.1 s apart) is not coffee (espresso flows at a few g/s):
 *   it is a cup put down or lifted, a hand on the scale, or a late tare, so the zero moves with it.
 * - The stop needs two readings in a row that call for it (one noisy reading can't end the shot), and nothing
 *   is stopped in the first [MIN_STOP_T] seconds.
 */
class WeightStop(private val prefs: SharedPreferences) {

    var target: Float? = null
        private set
    /** Grams in the cup for this shot, or null before the first reading. */
    var grams: Float? = null
        private set
    /** g/s over the last second. */
    var flow = 0f
        private set
    /** Shot weight and flow when the stop was sent; null if this shot was not stopped by weight. */
    var stoppedAtGrams: Float? = null
        private set
    var flowAtStop = 0f
        private set

    private var base = 0f
    private var lastRaw: Float? = null
    private var hits = 0
    private val ts = ArrayDeque<Float>()
    private val gs = ArrayDeque<Float>()

    /** Seconds of flow that still land after the stop (the flow-proportional part of the overshoot). */
    var leadSeconds: Float
        get() = prefs.getFloat(KEY_LEAD, DEFAULT_LEAD)
        private set(v) = prefs.edit().putFloat(KEY_LEAD, v).apply()

    /** Grams that land after the stop whatever the flow (the puck dripping). */
    var dripGrams: Float
        get() = prefs.getFloat(KEY_DRIP, 0f)
        private set(v) = prefs.edit().putFloat(KEY_DRIP, v).apply()

    /** How many shots the current numbers were learned from. */
    val learnedFrom: Int get() = history().size

    /** Grams early the stop is sent at [flow] g/s. */
    fun earlyBy(flow: Float) = dripGrams + leadSeconds * flow

    /** Starts a shot. [raw] is the scale's current reading (null if it has none); it becomes the zero. */
    fun begin(target: Float?, raw: Float?) {
        this.target = target
        base = raw ?: 0f
        lastRaw = raw
        grams = if (raw != null) 0f else null
        flow = 0f
        hits = 0
        stoppedAtGrams = null
        flowAtStop = 0f
        ts.clear(); gs.clear()
    }

    /** Adds a scale reading at shot time [t]. Returns true (once) when the shot should be stopped now. */
    fun add(t: Float, raw: Float, mayStop: Boolean): Boolean {
        val prev = lastRaw
        lastRaw = raw
        if (prev == null) base = raw
        else if (abs(raw - prev) > JUMP_G) base += raw - prev
        val g = raw - base
        grams = g
        flow = slope(t, g)

        val tg = target ?: return false
        if (!mayStop || stoppedAtGrams != null || t < MIN_STOP_T) return false
        val predicted = g + earlyBy(flow)
        hits = if (predicted >= tg) hits + 1 else 0
        if (hits >= 2) {
            stoppedAtGrams = g
            flowAtStop = flow
            return true
        }
        return false
    }

    /** Least-squares slope of the last [FLOW_WINDOW] seconds of weight. */
    private fun slope(t: Float, g: Float): Float {
        ts.addLast(t); gs.addLast(g)
        while (ts.size > 2 && t - ts.first() > FLOW_WINDOW) { ts.removeFirst(); gs.removeFirst() }
        val n = ts.size
        if (n < 4 || t - ts.first() < FLOW_WINDOW * 0.5f) return 0f
        val mt = ts.sum() / n
        val mg = gs.sum() / n
        var num = 0f; var den = 0f
        for (i in 0 until n) { val dt = ts[i] - mt; num += dt * (gs[i] - mg); den += dt * dt }
        return if (den > 0f) (num / den).coerceAtLeast(0f) else 0f
    }

    /**
     * Called with the settled weight after a shot that was stopped by weight: records what really happened and refits.
     * Returns false when this shot can't teach anything (flow too low to measure, or an implausible result such as the
     * cup being lifted while the drips settled).
     */
    fun learn(finalGrams: Float): Boolean {
        val at = stoppedAtGrams ?: return false
        if (flowAtStop < 0.5f) return false
        val overshoot = finalGrams - at
        if (overshoot < -0.5f || overshoot > 3f + flowAtStop * 3f) return false
        val h = (history() + (flowAtStop to overshoot)).takeLast(HISTORY)
        prefs.edit().putString(KEY_HISTORY, h.joinToString(";") { "%.3f:%.3f".format(java.util.Locale.ROOT, it.first, it.second) }).apply()
        fit(h)
        return true
    }

    private fun fit(h: List<Pair<Float, Float>>) {
        val n = h.size
        val mf = h.sumOf { it.first.toDouble() } / n
        val mo = h.sumOf { it.second.toDouble() } / n
        val sff = h.sumOf { (it.first - mf) * (it.first - mf) }
        val spread = kotlin.math.sqrt(sff / n)
        var drip = 0.0
        var lead: Double
        if (n >= 3 && spread >= MIN_FLOW_SPREAD) {
            // overshoot = drip + lead × flow, least squares
            lead = h.sumOf { (it.first - mf) * (it.second - mo) } / sff
            drip = mo - lead * mf
            if (drip < 0.0 || drip > MAX_DRIP) {   // not physical: fall back to the flow part only
                drip = drip.coerceIn(0.0, MAX_DRIP.toDouble())
                lead = h.sumOf { it.first * (it.second - drip) } / h.sumOf { (it.first * it.first).toDouble() }
            }
        } else {
            // all at about the same flow: the flow part only, through zero
            lead = h.sumOf { (it.first * it.second).toDouble() } / h.sumOf { (it.first * it.first).toDouble() }
        }
        leadSeconds = lead.toFloat().coerceIn(MIN_LEAD, MAX_LEAD)
        dripGrams = drip.toFloat()
    }

    private fun history(): List<Pair<Float, Float>> =
        prefs.getString(KEY_HISTORY, "")!!.split(";").mapNotNull {
            val p = it.split(":")
            if (p.size == 2) (p[0].toFloatOrNull() ?: return@mapNotNull null) to (p[1].toFloatOrNull() ?: return@mapNotNull null) else null
        }

    fun resetLearning() {
        prefs.edit().remove(KEY_LEAD).remove(KEY_DRIP).remove(KEY_HISTORY).apply()
    }

    companion object {
        const val KEY_LEAD = "weight_stop_lead_s"
        const val KEY_DRIP = "weight_stop_drip_g"
        const val KEY_HISTORY = "weight_stop_history"
        const val HISTORY = 10
        const val MIN_FLOW_SPREAD = 0.3   // g/s between the shots before the two parts are told apart
        const val MAX_DRIP = 3f
        const val DEFAULT_LEAD = 1.0f
        const val MIN_LEAD = 0.0f
        const val MAX_LEAD = 3.0f
        const val JUMP_G = 4f
        const val MIN_STOP_T = 2f
        const val FLOW_WINDOW = 1.0f
    }
}

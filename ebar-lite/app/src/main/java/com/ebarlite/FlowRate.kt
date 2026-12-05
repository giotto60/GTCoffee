package com.ebarlite

/**
 * Flow rate from a cumulative counter (grams in the cup) that only moves in whole units.
 *
 * Returns the least-squares slope over a window that is at least [minWindowSec] long and is
 * stretched (up to [maxWindowSec]) until it spans [minSteps] units of change. At high flow that
 * keeps the response quick; at low flow (one gram every second or two) it avoids the line
 * bouncing between 0 and a spike every time the counter ticks.
 */
class FlowRate(
    private val minWindowSec: Float = 1.0f,
    private val maxWindowSec: Float = 4.0f,
    private val minSteps: Float = 3f,
) {
    private val ts = ArrayDeque<Float>()
    private val vs = ArrayDeque<Float>()

    fun reset() {
        ts.clear()
        vs.clear()
    }

    /** Adds a reading and returns the current flow in units per second. */
    fun add(t: Float, v: Float): Float {
        if (vs.isNotEmpty() && v < vs.last()) reset()   // the machine's counter restarted for a new shot
        ts.addLast(t)
        vs.addLast(v)
        while (t - ts.first() > maxWindowSec) {
            ts.removeFirst()
            vs.removeFirst()
        }

        // Walk back from the newest sample until the window is long enough and has seen enough change.
        var start = ts.size - 1
        while (start > 0 && (t - ts[start] < minWindowSec || v - vs[start] < minSteps)) start--

        val n = ts.size - start
        // right after a shot starts a few samples span a fraction of a second: report nothing rather than a spike
        if (n < 3 || t - ts[start] < minWindowSec * 0.5f) return 0f
        var mt = 0f
        var mv = 0f
        for (i in start until ts.size) { mt += ts[i]; mv += vs[i] }
        mt /= n
        mv /= n
        var num = 0f
        var den = 0f
        for (i in start until ts.size) {
            val dt = ts[i] - mt
            num += dt * (vs[i] - mv)
            den += dt * dt
        }
        return if (den > 0f) maxOf(0f, num / den) else 0f
    }
}

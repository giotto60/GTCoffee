package com.ebarlite

import android.content.Context
import android.graphics.Color

enum class Mode(val code: Char, val unit: String) {
    PRESSURE('P', "bar"),
    FLOW('F', "ml/s"),
}

/**
 * One timed step of a shot: hold a target pressure (bar) or pump flow (ml/s) for [seconds].
 * [tenths] is the target times ten, which is how the machine stores it.
 */
data class Segment(val seconds: Int, val mode: Mode, val tenths: Int) {
    /** The six registers written for this segment (layout inferred from captures, see docs/protocol.md). */
    fun registers(): IntArray = when (mode) {
        Mode.PRESSURE -> intArrayOf(seconds, tenths, 0, 0, 0, 0)
        Mode.FLOW -> intArrayOf(seconds, 0, tenths, 0, 1, 1)
    }

    fun describe() = "%d s @ %.1f %s".format(seconds, tenths / 10f, mode.unit)
}

/**
 * A shot profile: segments run in order and the shot ends after the last one, or earlier when the scale reaches
 * [targetTenths] (grams × 10; 0 = no weight target).
 */
data class Profile(val id: Long, val name: String, val segments: List<Segment>, val targetTenths: Int = 0) {

    /** The weight to stop at in grams, or null when the profile only runs on time. */
    val targetGrams: Float? get() = if (targetTenths > 0) targetTenths / 10f else null

    val totalSeconds get() = segments.sumOf { it.seconds }

    /** Header plus [blocks] segment blocks (9 registers apart); blocks past the last segment are zeroed, and the machine skips 0 s blocks. */
    fun registerBlocks(blocks: Int): List<Pair<Int, IntArray>> = buildList {
        add(0x0800 to intArrayOf(1, 1, 1, 1, 80, 0, 0))
        for (i in 0 until blocks) add((0x0808 + 9 * i) to (segments.getOrNull(i)?.registers() ?: IntArray(6)))
    }

    /** Target line pieces for one mode as [startSec, endSec, value] (bar or ml/s), used for the dotted overlay. */
    fun targets(mode: Mode): List<FloatArray> {
        var t = 0f
        val out = ArrayList<FloatArray>()
        for (s in segments) {
            if (s.mode == mode && s.seconds > 0) out.add(floatArrayOf(t, t + s.seconds, s.tenths / 10f))
            t += s.seconds
        }
        return out
    }

    fun summary() = segments.joinToString("  ›  ") { it.describe() } + (targetGrams?.let { "  ·  stop at %.1f g".format(it) } ?: "")

    fun encode() = encode(segments)

    companion object {
        const val MAX_SEGMENTS = 12
        const val MAX_SEGMENT_SECONDS = 120
        const val MAX_TENTHS = 100
        const val MAX_TARGET_TENTHS = 1500   // 150 g

        /** The profile of the first capture: 4 s pre-infusion, a short ramp, 3 s at 9 bar, then 40 s at 1.3 ml/s. */
        fun captured(name: String, id: Long = 0) = Profile(
            id, name,
            listOf(
                Segment(4, Mode.PRESSURE, 10),
                Segment(1, Mode.PRESSURE, 40),
                Segment(3, Mode.PRESSURE, 90),
                Segment(40, Mode.FLOW, 13),
            ),
        )

        fun encode(segments: List<Segment>) = segments.joinToString(";") { "${it.mode.code}${it.seconds}:${it.tenths}" }

        fun decode(s: String): List<Segment> = s.split(";").filter { it.isNotBlank() }.map {
            val mode = if (it[0] == 'F') Mode.FLOW else Mode.PRESSURE
            val (sec, tenths) = it.substring(1).split(":")
            Segment(sec.toInt(), mode, tenths.toInt())
        }
    }
}

/**
 * The three shot buttons on the main screen; each is bound to a profile chosen in the profile screen.
 * Rinse is fixed: always called "Rinse", never saved to history, no grind value. The other two can be renamed
 * and given their own Home Assistant helper for the grind value (see [ButtonSettings]).
 */
enum class ShotButton(val defaultLabel: String, val color: Int, val defaultGrindEntity: String?) {
    RINSE("Rinse", Color.rgb(64, 118, 184), null),
    NORMAL("Normal", Color.rgb(47, 179, 109), "input_number.coffee_grind"),
    DECAF("Decaf", Color.rgb(196, 124, 62), "input_number.decaf_grind");

    val editable: Boolean get() = this != RINSE
    val keepsHistory: Boolean get() = this != RINSE
}

/** The editable names and grind helpers of the shot buttons, kept in the app's preferences. */
class ButtonSettings(context: Context) {
    private val prefs = context.getSharedPreferences("ebarlite", Context.MODE_PRIVATE)

    fun label(b: ShotButton): String =
        if (!b.editable) b.defaultLabel else prefs.getString("button_label_${b.name}", null)?.takeIf { it.isNotBlank() } ?: b.defaultLabel

    /** The Home Assistant entity the button's grind value comes from; null when it has none. */
    fun grindEntity(b: ShotButton): String? =
        if (!b.editable) null else prefs.getString("button_grind_${b.name}", b.defaultGrindEntity)?.takeIf { it.isNotBlank() }

    /** Saves a new name and helper ("" = no grind value). Rinse can't be changed. */
    fun save(b: ShotButton, label: String, grindEntity: String) {
        if (!b.editable) return
        prefs.edit()
            .putString("button_label_${b.name}", label.trim().take(MAX_LABEL))
            .putString("button_grind_${b.name}", grindEntity.trim())
            .apply()
    }

    companion object {
        const val MAX_LABEL = 14

        /** "input_number.coffee_grind": a domain, a dot, an object id (lower case, digits, underscores). */
        val ENTITY = Regex("""^[a-z_]+\.[a-z0-9_]+$""")
    }
}

/** Where the grind-size hint under each button comes from (see [HaGrind]). */
interface GrindProvider {
    /** Null when there is no value (yet) or the button has none. */
    fun grindFor(button: ShotButton): Int?

    /** True while the values are being kept current; false means they may be stale. */
    val live: Boolean
}

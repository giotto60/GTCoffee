package com.ebarlite

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.pow
import kotlin.math.roundToInt

object Theme {
    val bg = Color.rgb(11, 12, 15)
    val card = Color.rgb(20, 22, 26)
    val border = Color.rgb(34, 37, 44)
    val text = Color.rgb(236, 238, 242)
    val dim = Color.rgb(138, 144, 160)
    val faint = Color.rgb(86, 92, 106)

    val pressure = Color.rgb(255, 122, 89)
    val flow = Color.rgb(79, 195, 247)
    val brew = Color.rgb(255, 176, 80)
    val steam = Color.rgb(150, 170, 255)
    val weight = Color.rgb(236, 204, 150)   // latte cream: far from the cyan flow line

    val green = Color.rgb(47, 179, 109)
    val red = Color.rgb(229, 72, 77)
    val amber = Color.rgb(230, 170, 60)
    val neutral = Color.rgb(30, 33, 39)
}

object Fonts {
    val light: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

/** Full screen with the status and navigation bars hidden; a swipe from the edge shows them briefly. */
@Suppress("DEPRECATION")
fun hideSystemBars(window: Window) {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }
}

/** Shows a dialog without bringing the system bars back. */
fun AlertDialog.showImmersive() {
    show()
    window?.let { hideSystemBars(it) }
}

/** True on a tablet-sized screen, where the live screen uses its three-column layout. */
fun Context.isWide() = resources.configuration.screenWidthDp >= 900

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float) = v * resources.displayMetrics.density

/** [maxDp] wide, but never wider than the screen minus the side padding of the secondary screens. */
fun Context.contentWidth(maxDp: Int) = minOf(dp(maxDp), resources.displayMetrics.widthPixels - dp(56))

fun lighten(color: Int, f: Float) = Color.rgb(
    (Color.red(color) + (255 - Color.red(color)) * f).toInt(),
    (Color.green(color) + (255 - Color.green(color)) * f).toInt(),
    (Color.blue(color) + (255 - Color.blue(color)) * f).toInt(),
)

/** A flat rounded rectangle, optionally with a hairline border. */
fun Context.rounded(color: Int, radiusDp: Float = 16f, stroke: Int? = null) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dpf(radiusDp)
    if (stroke != null) setStroke(dp(1), stroke)
}

/** A rounded rectangle with a soft top-to-bottom sheen, used for the primary filled buttons. */
fun Context.sheen(color: Int, radiusDp: Float = 16f) = GradientDrawable(
    GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(lighten(color, 0.14f), color)
).apply { cornerRadius = dpf(radiusDp) }

/** A button: filled with [color], or (for the default neutral colour) a quiet tonal button with a hairline border. */
fun Context.flatButton(text: String, color: Int = Theme.neutral, textSp: Float = 15f, onClick: () -> Unit) =
    Button(this).apply {
        this.text = text
        textSize = textSp
        isAllCaps = false
        typeface = Fonts.medium
        stateListAnimator = null
        elevation = 0f
        setPadding(dp(14), 0, dp(14), 0)
        styleButton(this, color)
        setOnClickListener { onClick() }
    }

fun Context.styleButton(b: Button, color: Int) {
    if (color == Theme.neutral) {
        b.background = rounded(Theme.neutral, 14f, Theme.border)
        b.setTextColor(Theme.text)
    } else {
        b.background = sheen(color, 14f)
        b.setTextColor(Color.WHITE)
    }
}

fun Context.label(text: String, sp: Float = 16f, color: Int = Theme.text, bold: Boolean = false, font: Typeface? = null) =
    TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(color)
        typeface = font ?: if (bold) Fonts.medium else Fonts.regular
    }

/** A small uppercase caption such as "BREW". */
fun Context.caption(text: String, color: Int = Theme.dim) =
    label(text.uppercase(), 11f, color, font = Fonts.medium).apply { letterSpacing = 0.12f }

/** A caption over a big light number, such as BREW 94.6°; returns the block and the number's TextView. */
fun Context.bigStat(title: String, color: Int, sizeSp: Float = 36f): Pair<LinearLayout, TextView> {
    val value = label("", sizeSp, color, font = Fonts.light).apply { includeFontPadding = false }
    val block = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(caption(title), LinearLayout.LayoutParams(-2, -2))
        addView(value, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
    }
    return block to value
}
/** "94.6" in full size followed by a small unit, e.g. "bar" or "s". */
fun unitSpan(number: String, unit: String): CharSequence {
    val s = "$number $unit"
    return SpannableString(s).apply { setSpan(RelativeSizeSpan(0.42f), number.length, s.length, 0) }
}

fun Context.screenHeader(title: String, closeText: String = "Close", onClose: () -> Unit) =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, dp(16))
        addView(label(title, 26f, font = Fonts.light), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(flatButton(closeText, onClick = onClose), LinearLayout.LayoutParams(dp(110), dp(46)))
    }

fun View.enable(on: Boolean) {
    isEnabled = on
    alpha = if (on) 1f else 0.38f
}

/** [views] in a grid of [columns], every cell the same size, [gap] between them. */
private fun Context.grid(views: List<View>, columns: Int, gap: Int) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    views.chunked(columns).forEachIndexed { r, cells ->
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            cells.forEachIndexed { c, v -> addView(v, LinearLayout.LayoutParams(0, -1, 1f).apply { if (c > 0) marginStart = gap }) }
            repeat(columns - cells.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = gap }) }
        }
        addView(row, LinearLayout.LayoutParams(-1, 0, 1f).apply { if (r > 0) topMargin = gap })
    }
}

/**
 * The navigation as a list card: full-width rows with left-aligned text, a chevron and hairlines between them, so it
 * reads as a menu and not as more shot buttons. A button tagged "danger" gets red text.
 */
private fun Context.menuCard(items: List<View>) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(Theme.card, 20f, Theme.border)
    clipToOutline = true   // pressed rows follow the rounded corners
    items.forEachIndexed { i, v ->
        if (i > 0) addView(View(context).apply { setBackgroundColor(Theme.border) }, LinearLayout.LayoutParams(-1, dp(1)))
        (v as? Button)?.let { b ->
            b.background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(Theme.neutral))
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            }
            b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            b.setPadding(dp(18), 0, dp(40), 0)
            b.textSize = 17f
            b.typeface = Fonts.regular
            b.setTextColor(if (b.tag == "danger") Theme.red else Theme.text)
        }
        val cell = FrameLayout(context).apply {
            addView(v, FrameLayout.LayoutParams(-1, -1))
            addView(
                label("›", 22f, Theme.faint).apply { setPadding(0, 0, dp(16), dp(3)) },
                FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL),
            )
        }
        addView(cell, LinearLayout.LayoutParams(-1, dp(73)))
    }
}

/**
 * The stats card: the first of [info] large at the top, the middle ones one per row centred in the free space between
 * two hairlines, and the last one (the status line) at the bottom.
 */
private fun Context.statsCard(info: List<View>, header: View?) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(Theme.card, 20f, Theme.border)
    setPadding(dp(18), dp(22), dp(18), dp(20))
    header?.let { addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }) }
    fun hairline() = View(context).apply { setBackgroundColor(Theme.border) }
    fun spacer() = View(context)
    info.firstOrNull()?.let { addView(it, LinearLayout.LayoutParams(-2, -2)) }
    val middle = info.drop(1).dropLast(1)
    if (middle.isNotEmpty()) {
        addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f))
        addView(hairline(), LinearLayout.LayoutParams(-1, dp(1)))
        middle.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(24) }) }
        addView(hairline(), LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(24) })
    }
    if (info.size > 1) {
        addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f))
        addView(info.last(), LinearLayout.LayoutParams(-2, -2))
    }
}
/**
 * The layout shared by the live screen and a saved shot. On a wide screen: a narrow column on the left with the stats
 * card ([info]) on top and the [nav] menu card under it, and next to it the pressure and flow charts one above the other
 * with [bottom] exactly under them.
 * On a narrow screen everything stacks: stats, nav row, charts, bottom.
 */
fun Context.shotLayout(nav: List<View>, info: List<View>, pressure: View, flow: View, bottom: View, header: View? = null): View {
    val gap = dp(12)
    val rowHeight = dp(86)   // the three shot buttons
    val charts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(pressure, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = gap / 2 })
        addView(flow, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = gap / 2 })
    }
    val root = LinearLayout(this).apply {
        setBackgroundColor(Theme.bg)
        setPadding(dp(20), dp(16), dp(20), dp(16))
    }

    if (isWide()) {
        root.orientation = LinearLayout.HORIZONTAL
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(statsCard(info, header), LinearLayout.LayoutParams(-1, 0, 1f))
            addView(menuCard(nav), LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap + dp(2) })
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(charts, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(-1, rowHeight).apply { topMargin = gap + dp(2) })
        }
        root.addView(left, LinearLayout.LayoutParams(dp(200), -1))
        root.addView(right, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(18) })
    } else {
        root.orientation = LinearLayout.VERTICAL
        root.addView(statsCard(info, header), LinearLayout.LayoutParams(-1, -2))
        root.addView(grid(nav, nav.size.coerceAtLeast(1), dp(8)), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = gap })
        root.addView(charts, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = gap })
        root.addView(bottom, LinearLayout.LayoutParams(-1, rowHeight).apply { topMargin = gap })
    }
    return root
}
/**
 * A "− value +" control for whole-number settings. Holding a button repeats, and speeds up the longer it is held;
 * tapping the number lets you type one. With [decimals] = 1 the value is kept in tenths and shown/typed with a decimal.
 * Shows "–" until a value has been set, so a screen never shows a made-up number while it waits for the machine.
 */
class Stepper(
    context: Context,
    private val title: String,
    private val min: Int,
    private val max: Int,
    private val step: Int,
    private val valueWidthDp: Int = 110,
    private val decimals: Int = 0,
    private val format: (Int) -> String,
) : LinearLayout(context) {

    private val valueText = context.label("–", 22f, font = Fonts.light).apply {
        gravity = Gravity.CENTER
        minWidth = context.dp(valueWidthDp)
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        background = context.rounded(Theme.neutral, 12f, Theme.border)
        setOnClickListener { promptValue() }
    }
    private val titleText = context.label(title, 17f)
    val subtitle = context.label("", 13f, Theme.dim)
    private val repeat = Handler(Looper.getMainLooper())
    var onChange: ((Int) -> Unit)? = null

    var value: Int = min
        set(v) {
            field = v.coerceIn(min, max)
            valueText.text = format(field)
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(6), 0, context.dp(6))
        if (title.isNotEmpty()) {
            val names = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(titleText, LayoutParams(-2, -2))
                addView(subtitle, LayoutParams(-2, -2))
            }
            addView(names, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(roundButton("−", -step), LayoutParams(context.dp(44), context.dp(44)))
        addView(valueText, LayoutParams(-2, -2).apply { marginStart = context.dp(8); marginEnd = context.dp(8) })
        addView(roundButton("+", step), LayoutParams(context.dp(44), context.dp(44)))
    }

    private fun plain(v: Int) = if (decimals > 0) "%.${decimals}f".format(v / 10f.pow(decimals)) else "$v"

    private fun promptValue() {
        if (!isEnabled) return
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimals > 0) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            setText(plain(value))
            setSingleLine()
            selectAll()
        }
        AlertDialog.Builder(context)
            .setTitle(title.ifEmpty { "Enter a value" })
            .setMessage("Between ${plain(min)} and ${plain(max)}")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                input.text.toString().replace(',', '.').toFloatOrNull()?.let {
                    value = (it * 10f.pow(decimals)).roundToInt()
                    onChange?.invoke(value)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
            .apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                showImmersive()
            }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun roundButton(sign: String, delta: Int) = Button(context).apply {
        text = sign
        textSize = 20f
        typeface = Fonts.regular
        setTextColor(Theme.text)
        isAllCaps = false
        stateListAnimator = null
        setPadding(0, 0, 0, 0)
        background = context.rounded(Theme.neutral, 22f, Theme.border)
        var ticks = 0
        val tick = object : Runnable {
            override fun run() {
                ticks++
                change(delta * (if (ticks > 30) 6 else if (ticks > 12) 3 else 1))
                repeat.postDelayed(this, 90)
            }
        }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!isEnabled) return@setOnTouchListener true
                    v.isPressed = true
                    ticks = 0
                    change(delta)
                    repeat.postDelayed(tick, 450)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    repeat.removeCallbacks(tick)
                }
            }
            true
        }
    }

    private fun change(delta: Int) {
        value += delta
        onChange?.invoke(value)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c is LinearLayout) continue   // the title block stays readable
            c.isEnabled = enabled
            c.alpha = if (enabled) 1f else 0.4f
        }
    }
}

/** A screen that can be shown full-size; [back] returns true when it handled "back" itself. */
abstract class Screen {
    abstract val view: View
    open fun back(): Boolean = false

    /** Called on the main thread for every status sample while this screen is open. */
    open fun onSample(s: Machine.Sample) {}

    /** Called on the main thread when the scale connects, disconnects or reports its battery. */
    open fun onScaleState() {}

    /** Called on the main thread for every scale reading (grams as the scale shows them). */
    open fun onWeight(grams: Float) {}
}

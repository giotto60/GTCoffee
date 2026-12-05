package com.ebarlite

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The shot buttons (which profile each runs; the names and grind helpers of Normal and Decaf), plus creating,
 * editing and deleting profiles.
 */
class ProfilesScreen(
    private val ctx: Context,
    private val store: Store,
    private val close: () -> Unit,
    private val onButtonsChanged: () -> Unit,
) : Screen() {

    private val frame = FrameLayout(ctx).apply { setBackgroundColor(Theme.bg) }
    override val view: View = frame
    private var editing = false

    init {
        showList()
    }

    override fun back(): Boolean {
        if (!editing) return false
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

    private fun showList() {
        editing = false
        val profiles = store.profiles()
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        body.addView(ctx.caption("Shot buttons"))
        for (b in ShotButton.values()) {
            val assigned = profiles.firstOrNull { it.id == store.assignedId(b) } ?: profiles.first()
            val entity = store.buttons.grindEntity(b)
            val note = when {
                !b.editable -> "Always runs as Rinse. Not saved to history."
                entity != null -> "Grind from $entity. Saved to history."
                else -> "No grind value. Saved to history."
            }
            val names = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(ctx.label(store.buttons.label(b), 19f, font = Fonts.medium))
                addView(ctx.label(note, 13f, Theme.dim), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(2) })
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(names, LinearLayout.LayoutParams(0, -2, 1f))
                if (b.editable) {
                    addView(
                        ctx.flatButton("Edit", onClick = { editButton(b) }),
                        LinearLayout.LayoutParams(ctx.dp(96), ctx.dp(48)).apply { marginEnd = ctx.dp(10) },
                    )
                }
                addView(
                    ctx.flatButton("${assigned.name}  ▾", b.color) { pickProfile(b, profiles) },
                    LinearLayout.LayoutParams(ctx.dp(280), ctx.dp(48)),
                )
            }
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) })
        }

        body.addView(ctx.caption("Profiles"), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(28) })
        for (p in profiles) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = ctx.rounded(Theme.card, 18f, Theme.border)
                setPadding(ctx.dp(20), ctx.dp(14), ctx.dp(20), ctx.dp(14))
                addView(ctx.label(p.name, 18f, font = Fonts.medium))
                addView(ctx.label(p.summary(), 13f, Theme.dim), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(3) })
                setOnClickListener { showEditor(p) }
            }
            body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(10) })
        }
        body.addView(
            ctx.flatButton("+ New profile", Theme.green, 16f) { showEditor(Profile.captured("New profile")) },
            LinearLayout.LayoutParams(ctx.dp(220), ctx.dp(50)).apply { topMargin = ctx.dp(18) },
        )

        val root = page()
        root.addView(ctx.screenHeader("Profiles", onClose = close))
        root.addView(ScrollView(ctx).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(root)
    }

    private fun pickProfile(b: ShotButton, profiles: List<Profile>) {
        AlertDialog.Builder(ctx)
            .setTitle("${store.buttons.label(b)} button runs…")
            .setItems(profiles.map { it.name }.toTypedArray()) { _, i ->
                store.assign(b, profiles[i].id)
                showList()
            }
            .create()
            .showImmersive()
    }

    /** Name and Home Assistant grind helper of Normal or Decaf. */
    private fun editButton(b: ShotButton) {
        fun field(text: String, hintText: String, type: Int) = EditText(ctx).apply {
            setText(text)
            hint = hintText
            setSingleLine()
            inputType = type
        }
        val name = field(store.buttons.label(b), b.defaultLabel, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS).apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(ButtonSettings.MAX_LABEL))
        }
        val entity = field(
            store.buttons.grindEntity(b) ?: "", "e.g. ${b.defaultGrindEntity}",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(24), ctx.dp(8), ctx.dp(24), 0)
            addView(ctx.label("Name on the button", 13f, Theme.dim))
            addView(name)
            addView(ctx.label("Home Assistant helper for the grind value (empty: none)", 13f, Theme.dim),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(14) })
            addView(entity)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle("${store.buttons.label(b)} button")
            .setView(box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Defaults", null)
            .create()
        dialog.showImmersive()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            name.setText(b.defaultLabel)
            entity.setText(b.defaultGrindEntity ?: "")
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            val e = entity.text.toString().trim().lowercase()
            when {
                n.isEmpty() -> name.error = "Give the button a name"
                e.isNotEmpty() && !ButtonSettings.ENTITY.matches(e) -> entity.error = "Looks like input_number.coffee_grind"
                else -> {
                    store.buttons.save(b, n, e)
                    dialog.dismiss()
                    onButtonsChanged()
                    showList()
                }
            }
        }
    }

    private fun showEditor(initial: Profile) {
        editing = true
        val name = EditText(ctx).apply {
            setText(initial.name)
            setTextColor(Theme.text)
            typeface = Fonts.light
            textSize = 24f
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val total = ctx.label("", 14f, Theme.dim)
        lateinit var segments: SegmentEditor
        segments = SegmentEditor(ctx, initial.segments) {
            val list = segments.segments()
            total.text = "${list.size} segment${if (list.size == 1) "" else "s"} · ${list.sumOf { it.seconds }} s in total"
        }

        val target = Stepper(ctx, "Stop at weight", 0, Profile.MAX_TARGET_TENTHS, 5, valueWidthDp = 110, decimals = 1) {
            if (it == 0) "Off" else "%.1f g".format(it / 10f)
        }.apply {
            value = initial.targetTenths
            subtitle.text = "Ends the shot early when the scale reaches this weight. Off: runs for the profile's time."
            subtitle.maxLines = 3
        }

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ctx.rounded(Theme.card, 20f, Theme.border)
            setPadding(ctx.dp(24), ctx.dp(18), ctx.dp(24), ctx.dp(20))
            addView(name)
            addView(ctx.caption("Segments"), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(16); bottomMargin = ctx.dp(8) })
            addView(segments.view)
            addView(total, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(12) })
            addView(ctx.caption("Weight"), LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dp(22) })
            addView(target, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(4) })
            addView(
                ctx.label(
                    "Segments run in order and the shot ends after the last one. Flow segments and more than four segments are " +
                        "inferred from captures, so watch the dotted target line against the live line to check the machine follows it.",
                    12f, Theme.faint,
                ),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(6) },
            )
        }
        segments.notifyChanged()

        val canDelete = initial.id != 0L && ShotButton.values().none { store.assignedId(it) == initial.id }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ctx.flatButton("Save", Theme.green, 16f) {
                store.saveProfile(Profile(initial.id, name.text.toString().trim().ifEmpty { "Untitled" }, segments.segments(), target.value))
                showList()
            }, LinearLayout.LayoutParams(ctx.dp(160), ctx.dp(50)))
            if (initial.id != 0L) {
                addView(
                    ctx.flatButton("Delete", Theme.red, 16f) { confirmDelete(initial) }.also { it.enable(canDelete) },
                    LinearLayout.LayoutParams(ctx.dp(160), ctx.dp(50)).apply { marginStart = ctx.dp(12) },
                )
                if (!canDelete) {
                    addView(
                        ctx.label("In use by a shot button, so it can't be deleted.", 12f, Theme.faint),
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = ctx.dp(16) },
                    )
                }
            }
        }

        val root = page()
        root.addView(ctx.screenHeader(if (initial.id == 0L) "New profile" else "Edit profile", "Cancel") { showList() })
        root.addView(ScrollView(ctx).apply { addView(box, FrameLayout.LayoutParams(-1, -2)) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(14) })
        show(root)
    }
    private fun confirmDelete(p: Profile) {
        AlertDialog.Builder(ctx)
            .setTitle("Delete \"${p.name}\"?")
            .setPositiveButton("Delete") { _, _ ->
                store.deleteProfile(p.id)
                showList()
            }
            .setNegativeButton("Cancel", null)
            .create()
            .showImmersive()
    }
}

/** The list of timed segments in a profile: each a pressure or flow target held for some seconds, as many as wanted. */
private class SegmentEditor(
    private val ctx: Context,
    initial: List<Segment>,
    private val onChange: () -> Unit,
) {
    private val segs = initial.toMutableList()
    private val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val add = ctx.flatButton("+ Add segment") { addSegment() }

    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(rows)
        addView(add, LinearLayout.LayoutParams(ctx.dp(190), ctx.dp(44)).apply { topMargin = ctx.dp(4) })
    }

    private var ready = false   // no change callbacks while the editor is still being built

    init {
        rebuild()
        ready = true
    }

    fun segments(): List<Segment> = segs.toList()

    fun notifyChanged() = onChange()

    private fun addSegment() {
        if (segs.size >= Profile.MAX_SEGMENTS) return
        val last = segs.lastOrNull()
        segs.add(Segment(5, last?.mode ?: Mode.PRESSURE, last?.tenths ?: 90))
        rebuild()
    }

    private fun rebuild() {
        rows.removeAllViews()
        for (i in segs.indices) rows.addView(row(i), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(8) })
        add.enable(segs.size < Profile.MAX_SEGMENTS)
        if (ready) onChange()
    }

    private fun format(mode: Mode): (Int) -> String = { "%.1f %s".format(it / 10f, mode.unit) }

    private fun row(i: Int): View {
        val s = segs[i]
        val color = if (s.mode == Mode.PRESSURE) Theme.pressure else Theme.flow

        fun modeButton(mode: Mode, text: String, tint: Int) =
            ctx.flatButton(text, if (s.mode == mode) tint else Theme.neutral, 14f) {
                if (s.mode != mode) {
                    segs[i] = Segment(s.seconds, mode, if (mode == Mode.PRESSURE) 60 else 20)
                    rebuild()
                }
            }

        val time = Stepper(ctx, "", 1, Profile.MAX_SEGMENT_SECONDS, 1, valueWidthDp = 62) { "$it s" }.apply {
            value = s.seconds
            onChange = { segs[i] = segs[i].copy(seconds = it); this@SegmentEditor.onChange() }
        }
        val target = Stepper(ctx, "", 0, Profile.MAX_TENTHS, 1, valueWidthDp = 92, decimals = 1, format = format(s.mode)).apply {
            value = s.tenths
            onChange = { segs[i] = segs[i].copy(tenths = it); this@SegmentEditor.onChange() }
        }

        val index = ctx.label("${i + 1}", 16f, color, font = Fonts.medium).apply { gravity = Gravity.CENTER }
        val pressureButton = modeButton(Mode.PRESSURE, "Pressure", Theme.pressure)
        val flowButton = modeButton(Mode.FLOW, "Flow", Theme.flow)
        val remove = ctx.flatButton("✕", onClick = { remove(i) }).also { it.enable(segs.size > 1) }
        val spacer = { View(ctx) }

        fun card(vararg lines: View) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ctx.rounded(Theme.bg, 16f, Theme.border)
            setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(10), ctx.dp(8))
            for (l in lines) addView(l, LinearLayout.LayoutParams(-1, -2))
        }

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(index, LinearLayout.LayoutParams(ctx.dp(26), -2))
            addView(pressureButton, LinearLayout.LayoutParams(ctx.dp(96), ctx.dp(40)).apply { marginStart = ctx.dp(10) })
            addView(flowButton, LinearLayout.LayoutParams(ctx.dp(74), ctx.dp(40)).apply { marginStart = ctx.dp(6) })
        }
        fun centred(v: View) = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            addView(v)
        }

        if (ctx.isWide()) {
            // one line: [1] [Pressure|Flow]   time   target   [x], with time and target sharing the free width
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ctx.rounded(Theme.bg, 16f, Theme.border)
                setPadding(ctx.dp(18), ctx.dp(10), ctx.dp(14), ctx.dp(10))
                addView(head)
                addView(centred(time), LinearLayout.LayoutParams(0, -2, 1f))
                addView(centred(target), LinearLayout.LayoutParams(0, -2, 1f))
                addView(remove, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(40)))
            }
        }
        val values = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(time)
            addView(spacer(), LinearLayout.LayoutParams(ctx.dp(18), 1))
            addView(target)
        }
        // narrow: the mode buttons and remove on top, time and target underneath
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(head)
            addView(spacer(), LinearLayout.LayoutParams(0, 1, 1f))
            addView(remove, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(40)))
        }
        return card(top, values)
    }
    private fun remove(i: Int) {
        if (segs.size <= 1) return
        segs.removeAt(i)
        rebuild()
    }
}

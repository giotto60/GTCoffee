package com.ebarlite

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A list row that deletes on a long swipe to the left. It is deliberately hard to do by accident:
 * - the row follows the finger 1:1 only until the hint is fully visible, then pulls back against it (rubber band);
 * - the hint reads "Swipe left to delete" until the finger has travelled most of the row's width, then "Delete";
 * - the row is deleted only if the finger is lifted while it reads "Delete"; letting go earlier springs it back.
 * A plain tap calls [onClick].
 */
class SwipeDeleteRow(
    context: Context,
    private val content: View,
    private val onClick: () -> Unit,
    private val onDelete: () -> Unit,
) : FrameLayout(context) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val idleColor = Color.rgb(96, 34, 38)
    private val armedBackground = context.rounded(idleColor, 20f)
    private val hint = context.label("Swipe left to delete", 15f, Color.WHITE, font = Fonts.medium)
    private val underlay = FrameLayout(context)

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var armed = false

    init {
        underlay.background = armedBackground
        underlay.alpha = 0f
        underlay.addView(hint, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = context.dp(28) })
        addView(underlay, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -2))
    }

    private fun swipeStarted(e: MotionEvent): Boolean {
        val dx = downX - e.x
        return dx > slop && dx > abs(e.y - downY) * 1.5f
    }

    private fun beginDrag() {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && swipeStarted(e)) {
                beginDrag()
                return true
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && swipeStarted(e)) beginDrag()
                if (dragging) drag(downX - e.x)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) release()
                else if (abs(e.x - downX) < slop && abs(e.y - downY) < slop) onClick()
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) snapBack()
                dragging = false
            }
        }
        return true
    }

    private fun drag(distance: Float) {
        val d = max(0f, distance)
        val reveal = context.dp(190).toFloat()
        val travel = if (d <= reveal) d else reveal + (d - reveal) * 0.3f
        content.translationX = -travel

        val threshold = max(width * 0.6f, context.dp(420).toFloat())
        val nowArmed = d >= threshold
        if (nowArmed != armed) {
            armed = nowArmed
            hint.text = if (armed) "Delete" else "Swipe left to delete"
            armedBackground.setColor(if (armed) Theme.red else idleColor)
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        underlay.alpha = min(1f, d / context.dp(48))
    }

    private fun release() {
        if (armed) {
            content.animate().translationX(-width.toFloat()).setDuration(160).withEndAction { onDelete() }.start()
        } else {
            snapBack()
        }
    }

    private fun snapBack() {
        armed = false
        hint.text = "Swipe left to delete"
        armedBackground.setColor(idleColor)
        content.animate().translationX(0f).setDuration(180).withEndAction { underlay.alpha = 0f }.start()
    }
}

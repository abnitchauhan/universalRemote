package com.irremote.tv

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/** A surface to drag on. It reports finger movement in dp, so it feels the same on every screen. */
@SuppressLint("ViewConstructor")
class TouchPad(context: Context, private val listener: Listener) : View(context) {
    interface Listener {
        fun onTap(fingers: Int)
        fun onDrag(dx: Float, dy: Float)
        fun onScroll(dy: Float) = Unit
        fun onRelease() = Unit
    }

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var fingers = 0
    private var dragging = false

    init {
        isClickable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true) // the page must not scroll along
                fingers = 1
                dragging = false
                track(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                fingers = maxOf(fingers, event.pointerCount)
                track(event)
            }
            MotionEvent.ACTION_POINTER_UP -> track(event, without = event.actionIndex)
            MotionEvent.ACTION_MOVE -> move(event)
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    if (fingers == 1) performClick() else listener.onTap(fingers)
                }
                listener.onRelease()
            }
            MotionEvent.ACTION_CANCEL -> listener.onRelease()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        listener.onTap(1)
        return true
    }

    private fun move(event: MotionEvent) {
        val (x, y) = centre(event)
        if (!dragging) {
            if (hypot(x - startX, y - startY) < slop) return
            dragging = true
        }
        val dx = (x - lastX) / density
        val dy = (y - lastY) / density
        lastX = x
        lastY = y
        // After a two-finger scroll, the finger that is lifted last must not move the pointer.
        if (fingers == 1) listener.onDrag(dx, dy) else if (event.pointerCount > 1) listener.onScroll(dy)
    }

    private fun track(event: MotionEvent, without: Int = -1) {
        val (x, y) = centre(event, without)
        startX = x; startY = y; lastX = x; lastY = y
    }

    private fun centre(event: MotionEvent, without: Int = -1): Pair<Float, Float> {
        val pointers = (0 until event.pointerCount).filter { it != without }
        return Pair(pointers.map { event.getX(it) }.average().toFloat(), pointers.map { event.getY(it) }.average().toFloat())
    }
}

/** Turns a drag into arrow presses: one for every [STEP_DP] in the main direction. */
class DragToArrows(private val press: (String) -> Unit) : TouchPad.Listener {
    private var x = 0f
    private var y = 0f

    override fun onTap(fingers: Int) = press(if (fingers == 1) "ok" else "back")

    override fun onDrag(dx: Float, dy: Float) {
        x += dx
        y += dy
        while (maxOf(abs(x), abs(y)) >= STEP_DP) {
            if (abs(x) > abs(y)) {
                press(if (x > 0) "right" else "left")
                x -= if (x > 0) STEP_DP else -STEP_DP
                y = 0f // a slightly slanted drag must not drift sideways
            } else {
                press(if (y > 0) "down" else "up")
                y -= if (y > 0) STEP_DP else -STEP_DP
                x = 0f
            }
        }
    }

    override fun onRelease() {
        x = 0f
        y = 0f
    }

    private companion object {
        const val STEP_DP = 44f
    }
}

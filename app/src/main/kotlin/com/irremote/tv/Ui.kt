package com.irremote.tv

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

fun Context.dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

@Suppress("DEPRECATION")
fun Context.color(id: Int) = resources.getColor(id)

fun Context.keyBackground(fill: Int, radiusDp: Int = 28): RippleDrawable {
    fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }
    // The mask keeps the touch ripple visible on buttons whose fill is transparent.
    return RippleDrawable(ColorStateList.valueOf(color(R.color.ripple)), shape(fill), shape(Color.WHITE))
}

fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

fun Context.label(text: CharSequence, sizeSp: Float = 16f, dim: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = sizeSp
    setTextColor(color(if (dim) R.color.text_dim else R.color.text))
}

/** A highlighted message; tapping it can do something. */
fun Context.notice(text: CharSequence, onClick: (() -> Unit)? = null) = label(text).apply {
    setPadding(dp(16), dp(14), dp(16), dp(14))
    background = keyBackground(color(R.color.warning), 16)
    if (onClick != null) {
        asButton()
        setOnClickListener { onClick() }
    }
}

fun Context.textButton(text: String, fill: Int = color(R.color.key), onClick: () -> Unit) = TextView(this).apply {
    this.text = text
    textSize = 15f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    gravity = Gravity.CENTER
    minHeight = dp(52)
    setPadding(dp(8), dp(6), dp(8), dp(6))
    setTextColor(color(R.color.text))
    background = keyBackground(fill)
    asButton()
    setOnClickListener { onClick() }
}

fun Context.iconButton(icon: Int, description: String, fill: Int = color(R.color.key), onClick: () -> Unit) =
    ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = description
        background = keyBackground(fill)
        minimumHeight = dp(52)
        setOnClickListener { onClick() }
    }

/** Makes TalkBack announce a plain view as a button. */
fun View.asButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}

/** Tap sends once; if [repeats], a long press keeps sending until the finger lifts. */
fun View.sends(code: String, sender: Sender, repeats: Boolean) {
    setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        sender.send(code)
    }
    if (!repeats) return
    setOnLongClickListener { sender.hold(code); true }
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) sender.release()
        false
    }
}

fun LinearLayout.addWeighted(view: View, weight: Float = 1f, marginDp: Int = 5) {
    addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
        setMargins(context.dp(marginDp), context.dp(marginDp), context.dp(marginDp), context.dp(marginDp))
    })
}

fun LinearLayout.addFull(view: View, topDp: Int = 0) {
    addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(topDp)
    })
}

/** Android 15+ draws apps behind the system bars; keep content (and the keyboard) clear of them. */
@Suppress("DEPRECATION")
fun Activity.setInsetContent(view: View) {
    view.setBackgroundColor(color(R.color.background))
    view.setOnApplyWindowInsetsListener { v, insets ->
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
        } else {
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        insets
    }
    setContentView(view)
}

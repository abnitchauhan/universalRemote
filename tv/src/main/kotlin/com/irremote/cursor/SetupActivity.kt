package com.irremote.cursor

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** The TV's screen for switching the pointer on and for pairing a phone, which is only possible while it is open. */
class SetupActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var text: TextView
    private lateinit var settings: Button

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        fun line(size: Float) = TextView(this).apply { textSize = size; gravity = Gravity.CENTER; setTextColor(0xFFF2F4F8.toInt()) }
        title = line(34f)
        text = line(20f)
        settings = Button(this).apply {
            setText(R.string.open_settings)
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@SetupActivity, R.string.no_settings, Toast.LENGTH_LONG).show()
                }
            }
        }
        val density = resources.displayMetrics.density
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF14161B.toInt())
            val side = (64 * density).toInt()
            setPadding(side, 0, side, 0)
            for (view in listOf(title, text, settings)) {
                addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (20 * density).toInt()
                })
            }
        })
    }

    override fun onStart() {
        super.onStart()
        CursorService.pairingScreenOpen = true
        CursorService.onChange = ::render
        render()
    }

    override fun onStop() {
        CursorService.pairingScreenOpen = false
        CursorService.onChange = null
        super.onStop()
    }

    private fun render() {
        val code = CursorService.code
        val on = CursorService.running != null
        title.text = when {
            code != null -> code.chunked(1).joinToString(" ")
            on -> getString(R.string.ready)
            else -> getString(R.string.app_name)
        }
        title.contentDescription = code
        text.setText(if (code != null) R.string.type_code else if (on) R.string.choose_on_phone else R.string.switch_on)
        settings.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE
    }
}

package com.irremote.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/**
 * Finds the button that switches the TV between arrows, dragging and a mouse pointer. Hardly any published remote
 * lists it, but it is one of the few hundred codes that the TV listens to, so try those nobody has named.
 */
class MouseKeyActivity : Activity() {
    private lateinit var sender: IrSender
    private lateinit var remote: Remote
    private lateinit var codes: List<String>
    private lateinit var content: LinearLayout
    private val timer = Handler(Looper.getMainLooper())
    private var index = 0
    private var tried = false
    private var auto = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        sender = IrSender(this) { Toast.makeText(this, R.string.send_failed, Toast.LENGTH_SHORT).show() }
        remote = SavedRemotes(this).current ?: return finish()
        codes = Codes.unnamed(remote, Codes.load(this))
        index = getPreferences(MODE_PRIVATE).getInt(place(), 0).coerceIn(0, maxOf(0, codes.lastIndex)) // the search may take several sittings
        content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        setInsetContent(ScrollView(this).apply { addView(content) })
        render()
    }

    private fun place() = codes.firstOrNull()?.substringBeforeLast(',') ?: "none"

    override fun onPause() {
        sender.release()
        getPreferences(MODE_PRIVATE).edit().putInt(place(), index).apply()
        if (auto) { stopAuto(); render() }
        super.onPause()
    }

    override fun onDestroy() {
        sender.close()
        super.onDestroy()
    }

    private fun render() {
        content.removeAllViews()
        content.addFull(row().apply {
            addView(iconButton(R.drawable.ic_back, getString(R.string.key_back), 0) { finish() }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addWeighted(label(getString(R.string.mouse_key_find), 20f))
        })
        if (!sender.available) content.addFull(notice(getString(R.string.no_ir)), 8)
        if (codes.isEmpty()) return content.addFull(label(getString(R.string.mouse_key_impossible), 16f), 16)
        content.addFull(label(getString(R.string.mouse_key_hint), 15f, dim = true), 12)
        content.addFull(label(getString(R.string.code_of, index + 1, codes.size), 24f).apply { gravity = Gravity.CENTER }, 16)
        content.addFull(row().apply {
            addWeighted(textButton(getString(R.string.previous)) { step(-1) }.enabledIf(index > 0))
            addWeighted(textButton(getString(if (tried) R.string.mouse_key_again else R.string.mouse_key_try)) { stopAuto(); send(); render() })
            addWeighted(textButton(getString(R.string.next)) { step(1) }.enabledIf(tried && index < codes.lastIndex))
        }, 12)
        if (auto) content.addFull(textButton(getString(R.string.auto_stop), color(R.color.accent)) { stopAuto(); render() }, 12)
        else {
            content.addFull(textButton(getString(R.string.auto_start)) { startAuto() }, 12)
            content.addFull(textButton(getString(R.string.mouse_key_found), color(R.color.accent)) { save() }.enabledIf(tried), 12)
        }
        // For leaving whatever a code has opened, and for trying the pointer.
        content.addFull(label(getString(R.string.mouse_key_undo), 14f, dim = true), 24)
        for (ids in listOf(listOf("back", "home", "exit"), listOf("up", "down", "ok"), listOf("left", "right", "power"))) {
            val known = ids.filter { it in remote.keys }
            if (known.isNotEmpty()) content.addFull(row().apply {
                known.forEach { id ->
                    addWeighted(Keys.view(this@MouseKeyActivity, id, color(Keys.fill(id))).apply {
                        setOnClickListener { stopAuto(); sender.send(remote.keys.getValue(id)); render() }
                    })
                }
            })
        }
    }

    private fun View.enabledIf(on: Boolean) = apply { isEnabled = on; alpha = if (on) 1f else .3f }

    private fun send() {
        tried = true
        sender.send(codes[index])
    }

    private fun step(by: Int) {
        stopAuto()
        index += by
        send()
        render()
    }

    private fun startAuto() {
        auto = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        send()
        timer.postDelayed(::autoNext, AUTO_MS)
        render()
    }

    private fun autoNext() {
        if (index == codes.lastIndex) stopAuto() else {
            index++
            send()
            timer.postDelayed(::autoNext, AUTO_MS)
        }
        render()
    }

    private fun stopAuto() {
        auto = false
        timer.removeCallbacksAndMessages(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun save() {
        SavedRemotes(this).setKey("mouse", codes[index])
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        /** Long enough for the TV to show what a code does, and for the user to stop. */
        private const val AUTO_MS = 2500L

        fun start(activity: Activity) = activity.startActivity(Intent(activity, MouseKeyActivity::class.java))
    }
}

package com.irremote.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/**
 * Finds the right codes by trial. Step 1 tries each distinct power signal, by hand or automatically.
 * Several remotes can share that signal, so step 2 lets the user compare their other buttons.
 */
class FinderActivity : Activity() {
    private lateinit var sender: IrSender
    private lateinit var candidates: List<Candidate>
    private lateinit var content: LinearLayout
    private val timer = Handler(Looper.getMainLooper())
    private var brand: String? = null
    private var index = 0

    /** Position within the matching candidate's remotes, or -1 during step 1. */
    private var variant = -1
    private var auto = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        sender = IrSender(this) { Toast.makeText(this, R.string.send_failed, Toast.LENGTH_SHORT).show() }
        brand = intent.getStringExtra(BRAND)
        val brands = Codes.load(this).filter { brand == null || it.name == brand }
        candidates = Codes.candidates(brands, includeWithoutPower = brand != null)
        index = state?.getInt("index") ?: 0
        variant = state?.getInt("variant") ?: -1
        content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        setInsetContent(ScrollView(this).apply { addView(content) })
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("index", index)
        out.putInt("variant", variant)
    }

    override fun onPause() {
        sender.release()
        if (auto) { stopAuto(); render() }
        super.onPause()
    }

    override fun onDestroy() {
        sender.close()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private fun back() {
        if (variant >= 0) { variant = -1; render() } else finish()
    }

    private fun render() {
        content.removeAllViews()
        val header = row()
        header.addView(iconButton(R.drawable.ic_back, getString(R.string.key_back), 0) { back() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        header.addWeighted(label(brand ?: getString(R.string.auto_find), 20f))
        content.addFull(header)
        if (!sender.available) content.addFull(notice(getString(R.string.no_ir)), 8)
        if (variant < 0) renderSearch() else renderCompare()
    }

    private fun renderSearch() {
        val candidate = candidates[index]
        val key = Keys.label(this, candidate.key)
        content.addFull(label(getString(R.string.code_of, index + 1, candidates.size), 24f).apply { gravity = Gravity.CENTER }, 16)
        content.addFull(label(if (auto) getString(R.string.auto_hint) else getString(R.string.test_hint, key), 16f, dim = true)
            .apply { gravity = Gravity.CENTER }, 8)
        val test = Keys.view(this, candidate.key, color(Keys.fill(candidate.key)))
        test.setOnClickListener { stopAuto(); sender.send(candidate.code); render() }
        content.addView(test, LinearLayout.LayoutParams(dp(112), dp(112)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(24)
            bottomMargin = dp(24)
        })
        content.addFull(row().apply {
            addWeighted(textButton(getString(R.string.previous)) { step(-1) }.enabledIf(index > 0))
            addWeighted(textButton(getString(R.string.next)) { step(1) }.enabledIf(index < candidates.lastIndex))
        })
        if (auto) {
            content.addFull(textButton(getString(R.string.auto_stop), color(R.color.accent)) { stopAuto(); render() }, 12)
        } else {
            content.addFull(textButton(getString(R.string.it_works), color(R.color.accent)) { matched(candidate) }, 12)
            content.addFull(textButton(getString(R.string.auto_start)) { startAuto() }, 12)
        }
        if (index == candidates.lastIndex) content.addFull(label(getString(R.string.nothing_works), 14f, dim = true), 24)
    }

    private fun step(by: Int) {
        stopAuto()
        index += by
        sender.send(candidates[index].code)
        render()
    }

    private fun startAuto() {
        auto = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sender.send(candidates[index].code)
        timer.postDelayed(::autoNext, AUTO_MS)
        render()
    }

    private fun autoNext() {
        if (index == candidates.lastIndex) {
            stopAuto()
        } else {
            index++
            sender.send(candidates[index].code)
            timer.postDelayed(::autoNext, AUTO_MS)
        }
        render()
    }

    private fun stopAuto() {
        auto = false
        timer.removeCallbacksAndMessages(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun matched(candidate: Candidate) {
        if (candidate.remotes.size == 1) save(candidate.remotes[0]) else { variant = 0; render() }
    }

    private fun renderCompare() {
        val remotes = candidates[index].remotes
        val remote = remotes[variant]
        content.addFull(label(getString(R.string.layout_of, variant + 1, remotes.size), 24f).apply { gravity = Gravity.CENTER }, 16)
        content.addFull(label(remote.name, 16f).apply { gravity = Gravity.CENTER }, 4)
        content.addFull(label(getString(R.string.compare_hint), 16f, dim = true).apply { gravity = Gravity.CENTER }, 8)
        COMPARE_KEYS.filter { it in remote.keys }.chunked(3).forEach { ids ->
            content.addFull(row().apply {
                ids.forEach { id ->
                    addWeighted(Keys.view(this@FinderActivity, id, color(R.color.key)).apply {
                        sends(remote.keys.getValue(id), sender, repeats = false)
                    })
                }
            }, if (ids[0] == COMPARE_KEYS[0]) 16 else 0)
        }
        content.addFull(row().apply {
            addWeighted(textButton(getString(R.string.previous)) { variant--; render() }.enabledIf(variant > 0))
            addWeighted(textButton(getString(R.string.next)) { variant++; render() }.enabledIf(variant < remotes.lastIndex))
        }, 24)
        content.addFull(textButton(getString(R.string.save_this), color(R.color.accent)) { save(remote) }, 12)
    }

    private fun save(remote: Remote) {
        SavedRemotes(this).add(remote)
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        RemoteActivity.returnTo(this)
    }

    private fun <T : android.view.View> T.enabledIf(on: Boolean) = apply { isEnabled = on; alpha = if (on) 1f else .3f }

    companion object {
        private const val BRAND = "brand"
        private const val AUTO_MS = 1500L
        private val COMPARE_KEYS = listOf("vol_down", "mute", "vol_up", "home", "back", "menu", "up", "down", "ok", "input", "settings", "netflix")

        /** [brand] null tries every known TV. */
        fun start(activity: Activity, brand: String?) =
            activity.startActivity(Intent(activity, FinderActivity::class.java).putExtra(BRAND, brand))
    }
}

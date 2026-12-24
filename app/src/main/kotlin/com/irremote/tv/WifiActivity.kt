package com.irremote.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.Executors

/** Finds Android TVs on the Wi-Fi network and pairs with one. */
class WifiActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var discovery: TvDiscovery
    private val network = Executors.newSingleThreadExecutor()
    private val found = LinkedHashMap<String, WifiTv>()
    private var step: Step = Step.Choose()

    /** Only touched on the [network] thread. */
    private var pairing: AndroidTvPairing? = null

    private sealed class Step {
        class Choose(val error: Int = 0) : Step()
        class Busy(val tv: WifiTv) : Step()
        class Code(val tv: WifiTv, val wrong: Boolean = false) : Step()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        setInsetContent(ScrollView(this).apply { addView(content) })
        discovery = TvDiscovery(this) {
            found[it.service] = it
            if (step is Step.Choose) render()
        }
        val host = intent.getStringExtra(HOST)
        if (host != null) begin(WifiTv(intent.getStringExtra(SERVICE).orEmpty(), host)) else render()
    }

    override fun onStart() {
        super.onStart()
        discovery.start()
    }

    override fun onStop() {
        discovery.stop()
        super.onStop()
    }

    override fun onDestroy() {
        network.execute(::hangUp)
        network.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    private fun back() {
        if (step is Step.Choose) return finish()
        network.execute(::hangUp)
        show(Step.Choose())
    }

    private fun hangUp() {
        try { pairing?.close() } catch (_: IOException) {}
        pairing = null
    }

    private fun show(next: Step) {
        step = next
        render()
    }

    private fun render() {
        content.removeAllViews()
        content.addFull(row().apply {
            addView(iconButton(R.drawable.ic_back, getString(R.string.key_back), 0) { back() }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addWeighted(label(getString(R.string.wifi_title), 20f))
        })
        when (val s = step) {
            is Step.Choose -> renderChoose(s)
            is Step.Busy -> content.addFull(label(getString(R.string.contacting, name(s.tv)), 16f, dim = true), 24)
            is Step.Code -> renderCode(s)
        }
    }

    private fun renderChoose(step: Step.Choose) {
        if (step.error != 0) content.addFull(notice(getString(step.error)), 8)
        content.addFull(label(getString(R.string.wifi_hint), 16f, dim = true), 12)
        found.values.forEach { tv -> content.addFull(textButton(tv.service) { begin(tv) }, 12) }
        content.addFull(label(getString(if (found.isEmpty()) R.string.searching else R.string.searching_more), 14f, dim = true)
            .apply { gravity = Gravity.CENTER }, 24)
        content.addFull(textButton(getString(R.string.enter_ip)) { askAddress() }, 24)
    }

    private fun renderCode(step: Step.Code) {
        content.addFull(label(getString(R.string.enter_code), 18f), 16)
        if (step.wrong) content.addFull(notice(getString(R.string.wrong_code)), 12)
        val field = EditText(this).apply {
            contentDescription = getString(R.string.enter_code)
            textSize = 32f
            gravity = Gravity.CENTER
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(6))
        }
        val submit = { finishPairing(step.tv, field.text.toString()) }
        field.setOnEditorActionListener { _, _, _ -> submit(); true }
        content.addFull(field, 16)
        content.addFull(textButton(getString(R.string.pair), color(R.color.accent)) { submit() }, 16)
        field.requestFocus()
    }

    private fun askAddress() {
        val field = EditText(this).apply {
            hint = "192.168.1.20"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        AlertDialog.Builder(this).setTitle(R.string.enter_ip).setMessage(R.string.ip_hint).setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                field.text.toString().trim().takeIf { it.isNotEmpty() }?.let { begin(WifiTv("", it)) }
            }.show()
    }

    private fun begin(tv: WifiTv) {
        val busy = Step.Busy(tv)
        show(busy)
        work(busy) {
            hangUp()
            val session = AndroidTvPairing(ClientIdentity.loadOrCreate(WifiSender.identityFile(this)), tv.host)
            pairing = session
            session.start(Build.MODEL ?: getString(R.string.app_name));
            { show(Step.Code(tv)) }
        }
    }

    private fun finishPairing(tv: WifiTv, code: String) {
        val busy = Step.Busy(tv)
        show(busy)
        work(busy) {
            val paired = (pairing ?: throw IOException("Pairing was cancelled")).finish(code)
            if (paired) hangUp();
            { if (paired) save(tv) else show(Step.Code(tv, wrong = true)) }
        }
    }

    /** Runs [task] on the network thread and its result on the main one, unless the user has moved on from [from]. */
    private fun work(from: Step, task: () -> (() -> Unit)) = network.execute {
        val next = try {
            task()
        } catch (e: IOException) {
            Log.w("WifiActivity", "Pairing failed", e)
            hangUp();
            { show(Step.Choose(R.string.pair_failed)) }
        }
        runOnUiThread { if (step === from && !isDestroyed) next() }
    }

    private fun save(tv: WifiTv) {
        SavedRemotes(this).addWifi(tv, name(tv))
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        RemoteActivity.returnTo(this)
    }

    private fun name(tv: WifiTv) = tv.service.ifEmpty { tv.host }

    companion object {
        private const val HOST = "host"
        private const val SERVICE = "service"

        /** Pass [again] to renew the pairing with a saved TV. */
        fun start(activity: Activity, again: WifiTv? = null) = activity.startActivity(
            Intent(activity, WifiActivity::class.java).putExtra(HOST, again?.host).putExtra(SERVICE, again?.service)
        )
    }
}

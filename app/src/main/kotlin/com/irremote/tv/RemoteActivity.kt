package com.irremote.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Toast
import kotlin.math.hypot

/** The remote control itself. */
class RemoteActivity : Activity() {
    private lateinit var ir: IrSender
    private lateinit var discovery: TvDiscovery
    private lateinit var status: FrameLayout
    private var wifi: WifiSender? = null
    private lateinit var saved: SavedRemotes
    private lateinit var content: LinearLayout
    private var showNumbers = false
    private var mode = Mode.BUTTONS

    /** Mouse and keyboard over Bluetooth, connected only while one of them is on screen. */
    private var hid: HidLink? = null
    private var hidState = HidState.CONNECTING
    private var cursor: CursorLink? = null
    private lateinit var cursorDiscovery: TvDiscovery
    private val pointer: Pointer? get() = cursor ?: hid
    private lateinit var hidStatus: FrameLayout
    private lateinit var airMouse: AirMouse

    private var showKeyboard = false
    private var capitals = false
    private var symbols = false

    /** The TV's on-screen keyboard and the key highlighted there, for typing by infrared; null if not known. */
    private lateinit var grid: KeyGrid
    private var highlighted: KeyGrid.Place? = null

    private enum class Mode(val label: Int) { BUTTONS(R.string.mode_buttons), DRAG(R.string.mode_drag), MOUSE(R.string.mode_mouse) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        status = FrameLayout(this)
        hidStatus = FrameLayout(this)
        airMouse = AirMouse(this) { x, y -> pointer?.move(x, y) }
        mode = Mode.values().getOrElse(getPreferences(MODE_PRIVATE).getInt("mode", 0)) { Mode.BUTTONS }
        grid = KeyGrid.parse(getPreferences(MODE_PRIVATE).getString("grid", null) ?: KeyGrid.PRESETS[0].second)!!
        showKeyboard = state?.getBoolean("keyboard") ?: false
        discovery = TvDiscovery(this, onFound = ::tvSeen)
        cursorDiscovery = TvDiscovery(this, CursorProtocol.SERVICE_TYPE, ::cursorSeen)
        ir = IrSender(this) { Toast.makeText(this, R.string.send_failed, Toast.LENGTH_SHORT).show() }
        showNumbers = state?.getBoolean("numbers") ?: false
        content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        val centred = FrameLayout(this).apply {
            val width = minOf(resources.displayMetrics.widthPixels, dp(480)) // keep it hand-sized on tablets
            addView(content, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        setInsetContent(ScrollView(this).apply { isFillViewport = true; addView(centred) })
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("numbers", showNumbers)
        out.putBoolean("keyboard", showKeyboard)
    }

    override fun onResume() {
        super.onResume()
        saved = SavedRemotes(this) // another screen may have added one
        open()
    }

    override fun onPause() {
        ir.release()
        ir.discardWaiting()
        highlighted = null
        disconnect()
        super.onPause()
    }

    override fun onDestroy() {
        ir.close()
        super.onDestroy()
    }

    /** Shows the selected remote and, for a Wi-Fi one, connects to its TV. */
    private fun open() {
        disconnect()
        status.removeAllViews()
        saved.current?.wifi?.let { tv -> wifi = WifiSender(this, tv.host) { showState(tv, it) } }
        render()
    }

    private fun disconnect() {
        wifi?.close()
        wifi = null
        discovery.stop()
        disconnectPointer()
    }

    private fun disconnectPointer() {
        airMouse.on = false
        hid?.close()
        hid = null
        closeCursor()
    }

    private fun closeCursor() {
        cursor?.close()
        cursor = null
        cursorDiscovery.stop()
    }

    /** Connects to the app on the TV that draws a pointer; needs no Bluetooth. */
    private fun openCursor(tv: WifiTv) {
        hid?.close()
        hid = null
        if (cursor != null) return
        cursor = CursorLink(this, tv.host, { Toast.makeText(this, R.string.cursor_outdated, Toast.LENGTH_LONG).show() }) { state ->
            hidStatus.removeAllViews()
            when (state) {
                WifiState.READY -> Unit
                WifiState.CONNECTING -> hidStatus.addView(label(getString(R.string.cursor_connecting), 14f, dim = true).apply { gravity = Gravity.CENTER })
                WifiState.NOT_PAIRED -> hidStatus.addView(notice(getString(R.string.cursor_not_paired)) { WifiActivity.startCursor(this, tv) })
                WifiState.OFFLINE -> {
                    hidStatus.addView(notice(getString(R.string.cursor_offline)) { disconnectPointer(); render() })
                    if (tv.service.isNotEmpty()) cursorDiscovery.start() // the router may have given it a new address
                }
            }
        }
    }

    private fun cursorSeen(tv: WifiTv) {
        val current = saved.current?.cursor ?: return
        if (tv.service != current.service || tv.host == current.host) return
        saved.linkCursor(tv)
        disconnectPointer()
        render()
    }

    /** Connects or disconnects the pointer and the Bluetooth keyboard, depending on what is on screen. */
    private fun updatePointer(remote: Remote) {
        val types = showKeyboard && remote.wifi == null
        if (remote.cursor != null && (mode == Mode.MOUSE || types || remote.keys == CursorLink.KEYS)) return openCursor(remote.cursor)
        closeCursor()
        val address = remote.bluetooth
        val wanted = mode == Mode.MOUSE || types
        if (!wanted || address == null || !HidLink.ready(this)) return disconnectPointer()
        if (hid == null) hid = HidLink(this, address) { state, _ -> showHidState(state) }
    }

    private fun showHidState(state: HidState) {
        hidState = state
        hidStatus.removeAllViews()
        when (state) {
            HidState.READY, HidState.WAITING -> Unit
            HidState.CONNECTING -> hidStatus.addView(label(getString(R.string.bt_connecting), 14f, dim = true).apply { gravity = Gravity.CENTER })
            HidState.UNSUPPORTED -> hidStatus.addView(notice(getString(R.string.bt_unsupported)))
            HidState.OFFLINE -> hidStatus.addView(notice(getString(R.string.bt_offline)) { disconnectPointer(); render() })
        }
    }

    private fun showState(tv: WifiTv, state: WifiState) {
        status.removeAllViews()
        when (state) {
            WifiState.READY -> discovery.stop()
            WifiState.CONNECTING -> status.addView(label(getString(R.string.connecting), 14f, dim = true).apply { gravity = Gravity.CENTER })
            WifiState.NOT_PAIRED -> status.addView(notice(getString(R.string.not_paired)) { WifiActivity.start(this, tv) })
            WifiState.OFFLINE -> {
                status.addView(notice(getString(R.string.offline)) { open() })
                if (tv.service.isNotEmpty()) discovery.start() // the router may have given it a new address
            }
        }
    }

    private fun tvSeen(tv: WifiTv) {
        val current = saved.current?.wifi ?: return
        if (tv.service != current.service || tv.host == current.host) return
        saved.moveWifi(tv)
        open()
    }

    private fun render() {
        content.removeAllViews()
        val remote = saved.current
        if (remote != null) updatePointer(remote)
        if (mode == Mode.MOUSE && pointer != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (remote == null) renderWelcome() else renderRemote(remote)
    }

    private fun renderWelcome() {
        content.addFull(label(getString(R.string.app_name), 28f), 40)
        content.addFull(label(getString(R.string.welcome), 16f, dim = true), 12)
        if (!ir.available) content.addFull(notice(getString(R.string.no_ir)), 16)
        content.addFull(label(getString(R.string.with_wifi), 14f, dim = true), 32)
        content.addFull(textButton(getString(R.string.wifi_title), color(R.color.accent)) { WifiActivity.start(this) }, 8)
        content.addFull(label(getString(R.string.with_ir), 14f, dim = true), 28)
        content.addFull(textButton(getString(R.string.choose_brand), color(if (ir.available) R.color.accent else R.color.key)) { addInfrared() }, 8)
        content.addFull(textButton(getString(R.string.auto_find)) { FinderActivity.start(this, null) }, 12)
    }

    private fun renderRemote(remote: Remote) {
        val header = row()
        header.addWeighted(label(remote.name, 20f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        if (saved.list.size > 1) header.addView(textButton(getString(R.string.switch_remote)) { chooseRemote() }.apply { setPadding(dp(16), 0, dp(16), 0) })
        val more = iconButton(R.drawable.ic_more, getString(R.string.more), 0) {}
        more.setOnClickListener { menu(it) }
        header.addView(more, LinearLayout.LayoutParams(dp(52), dp(52)))
        content.addFull(header)
        for (kept in listOf(status, hidStatus)) (kept.parent as? ViewGroup)?.removeView(kept)
        if (remote.wifi != null) content.addFull(status, 4) else if (!ir.available && remote.keys != CursorLink.KEYS) content.addFull(notice(getString(R.string.no_ir)), 8)

        if (cursor != null) content.addFull(hidStatus, 4)
        keys(remote, "power", "input", "mute")
        modes()
        if (showKeyboard) keyboard(remote)
        when (mode) {
            Mode.BUTTONS -> dpad(remote)
            Mode.DRAG -> dragPad(remote)
            Mode.MOUSE -> mouse(remote)
        }
        keys(remote, "back", "home", "menu")
        channelsAndVolume(remote)
        keys(remote, "settings", "info", "guide", "exit")
        keys(remote, "netflix", "youtube", "prime", "disney")
        keys(remote, "rewind", *playKeys(remote), "stop", "forward")
        keys(remote, "red", "green", "yellow", "blue")
        keys(remote, "subtitle", "prev_ch", "sleep")
        if (remote.keys.keys.any { it.startsWith("num_") }) {
            content.addFull(textButton(getString(if (showNumbers) R.string.hide_numbers else R.string.show_numbers)) {
                showNumbers = !showNumbers
                render()
            }, 12)
            if (showNumbers) {
                keys(remote, "num_1", "num_2", "num_3")
                keys(remote, "num_4", "num_5", "num_6")
                keys(remote, "num_7", "num_8", "num_9")
                keys(remote, "num_0")
            }
        }
    }

    private fun modes() {
        val line = row()
        fun tab(text: Int, on: Boolean, onClick: () -> Unit) = line.addWeighted(
            textButton(getString(text), color(if (on) R.color.accent else R.color.key), onClick).apply {
                textSize = 13f
                maxLines = 1
                minHeight = dp(44)
                setPadding(dp(2), 0, dp(2), 0)
                isSelected = on
            }, marginDp = 3
        )
        for (m in Mode.values()) tab(m.label, m == mode) {
            mode = m
            getPreferences(MODE_PRIVATE).edit().putInt("mode", m.ordinal).apply()
            render()
        }
        tab(R.string.keyboard, showKeyboard) {
            showKeyboard = !showKeyboard
            render()
        }
        content.addFull(line, 6)
    }

    private fun pad(description: Int, hint: Int, listener: TouchPad.Listener) {
        val pad = FrameLayout(this)
        pad.addView(TouchPad(this, listener).apply {
            background = keyBackground(color(R.color.key))
            contentDescription = getString(description)
        })
        pad.addView(label(getString(hint), 14f, dim = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        content.addView(pad, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(260)).apply { topMargin = dp(10) })
    }

    private fun dragPad(remote: Remote) = pad(R.string.mode_drag, R.string.drag_hint, DragToArrows { id ->
        if (highlighted != null) { loseHighlight(); content.post(::render) }
        remote.keys[id]?.let {
            content.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            senderOf(it).send(it)
        }
    })

    private fun mouse(remote: Remote) {
        if (cursor == null && !bluetoothPart(remote)) return
        pad(R.string.mode_mouse, if (cursor != null) R.string.cursor_pad_hint else R.string.mouse_hint, object : TouchPad.Listener {
            override fun onTap(fingers: Int) { pointer?.click(if (fingers == 1) HidReports.LEFT else HidReports.RIGHT) }
            override fun onScroll(dy: Float) { pointer?.scroll(dy / 24) }
            override fun onDrag(dx: Float, dy: Float) {
                val gain = 1.2f + minOf(hypot(dx, dy) / 8, 1.8f) // slow is precise, fast crosses the screen
                pointer?.move(dx * gain, dy * gain)
            }
        })
        content.addFull(row().apply {
            addWeighted(mouseButton(R.string.left_click, HidReports.LEFT))
            if (airMouse.available) addWeighted(textButton(getString(R.string.air_mouse), color(if (airMouse.on) R.color.accent else R.color.key)) {
                airMouse.on = !airMouse.on
                render()
            })
            if (cursor == null) addWeighted(mouseButton(R.string.right_click, HidReports.RIGHT))
        }, 4)
    }

    /** Stays pressed as long as the finger does, so things can be dragged on the TV. */
    @SuppressLint("ClickableViewAccessibility")
    private fun mouseButton(name: Int, button: Int) = textButton(getString(name)) { pointer?.click(button) }.apply {
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; pointer?.press(button) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; pointer?.letGo(button) }
            }
            true // clicks only come from accessibility services
        }
    }

    /** Shows the state of the Bluetooth connection; false if it has to be set up first. */
    private fun bluetoothPart(remote: Remote): Boolean {
        if (remote.bluetooth != null && HidLink.ready(this)) {
            if (hidStatus.parent == null) content.addFull(hidStatus, 8)
            return true
        }
        content.addFull(label(getString(R.string.mouse_setup), 15f, dim = true), 12)
        content.addFull(textButton(getString(R.string.cursor_title), color(R.color.accent)) { WifiActivity.startCursor(this, remote.wifi) }, 12)
        content.addFull(textButton(getString(R.string.bt_title)) { BluetoothActivity.start(this) }, 8)
        return false
    }

    /** Letters, numbers and symbols; every tap types straight away on the TV. */
    private fun keyboard(remote: Remote) {
        if (remote.wifi == null && cursor == null && (remote.bluetooth == null || !HidLink.ready(this))) {
            if (ir.available && ARROWS.all { it in remote.keys }) return infraredKeyboard(remote)
            content.addFull(label(getString(R.string.keyboard_needs_wifi), 15f, dim = true), 12)
            content.addFull(textButton(getString(R.string.wifi_title), color(R.color.accent)) { WifiActivity.start(this) }, 12)
            content.addFull(textButton(getString(R.string.cursor_title)) { WifiActivity.startCursor(this, null) }, 8)
            content.addFull(textButton(getString(R.string.bt_title)) { BluetoothActivity.start(this) }, 8)
            return
        }
        if (remote.wifi == null && cursor == null) content.addFull(hidStatus, 8)
        val rows = if (symbols) SYMBOL_ROWS else LETTER_ROWS
        rows.forEachIndexed { i, characters ->
            val line = row()
            val last = i == rows.lastIndex
            if (last && !symbols) line.addKey(typingKey("⇧", R.string.shift, if (capitals) R.color.accent else R.color.key) {
                capitals = !capitals
                render()
            }, 1.5f)
            for (c in characters) line.addKey(characterKey(if (capitals && !symbols) c.uppercaseChar() else c))
            if (last) line.addKey(typingKey("⌫", R.string.erase).apply { types("key,67", "tv,erase") { it.key(HidReports.BACKSPACE) } }, 1.5f)
            content.addFull(line, if (i == 0) 8 else 0)
        }
        content.addFull(row().apply {
            addKey(typingKey(if (symbols) "ABC" else "#+=", if (symbols) R.string.letters else R.string.symbols) {
                symbols = !symbols
                render()
            }, 1.5f)
            addKey(characterKey(','))
            addKey(typingKey(getString(R.string.space), R.string.space).apply { types("key,62", "text, ") { it.type(" ") } }, 4f)
            addKey(characterKey('.'))
            addKey(typingKey(getString(R.string.enter), R.string.enter, R.color.accent).apply { types("key,66", "tv,enter") { it.key(HidReports.ENTER) } }, 2f)
        })
    }

    /**
     * Infrared has no codes for letters, but the TV's own on-screen keyboard can be worked with the arrows. The
     * keys here are laid out like those on the TV.
     */
    private fun infraredKeyboard(remote: Remote) {
        content.addFull(label(getString(if (highlighted == null) R.string.ir_keyboard_start else R.string.ir_keyboard_typing), 14f, dim = highlighted != null), 8)
        val widest = grid.rows.maxOf { it.length }
        grid.rows.forEachIndexed { r, characters ->
            val line = row()
            characters.forEachIndexed { c, character ->
                val place = KeyGrid.Place(r, c)
                val (text, description) = when (character) {
                    KeyGrid.SPACE -> "␣" to R.string.space
                    KeyGrid.ERASE -> "⌫" to R.string.erase
                    KeyGrid.ENTER -> "⏎" to R.string.enter
                    KeyGrid.OTHER -> "·" to R.string.other_key
                    else -> character.toString() to 0
                }
                line.addKey(typingKey(text, description, if (place == highlighted) R.color.accent else R.color.key) {
                    content.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    highlighted?.let { from -> ir.sendAll(grid.path(from, place).map(remote.keys::getValue), pauseMs()) }
                    highlighted = place
                    render()
                }.apply { textSize = 18f })
            }
            // Keep the columns below each other.
            if (characters.length < widest) line.addKey(View(this), (widest - characters.length).toFloat())
            content.addFull(line, if (r == 0) 8 else 0)
        }
        content.addFull(row().apply {
            addWeighted(smallButton(R.string.ir_keyboard_again) { loseHighlight(); render() })
            addWeighted(smallButton(R.string.grid_title) { chooseGrid() })
            addWeighted(smallButton(SPEEDS[speed()].first) {
                getPreferences(MODE_PRIVATE).edit().putInt("speed", (speed() + 1) % SPEEDS.size).apply()
                render()
            })
        })
    }

    private fun smallButton(text: Int, onClick: () -> Unit) = textButton(getString(text), onClick = onClick).apply {
        textSize = 13f
        minHeight = dp(44)
        setPadding(dp(4), 0, dp(4), 0)
    }

    private fun speed() = getPreferences(MODE_PRIVATE).getInt("speed", 1).coerceIn(SPEEDS.indices)
    private fun pauseMs() = SPEEDS[speed()].second

    private fun loseHighlight() {
        ir.discardWaiting()
        highlighted = null
    }

    private fun chooseGrid() {
        val names = KeyGrid.PRESETS.map { getString(it.first) } + getString(R.string.grid_own)
        AlertDialog.Builder(this).setTitle(R.string.grid_title).setItems(names.toTypedArray()) { _, which ->
            KeyGrid.PRESETS.getOrNull(which)?.let { useGrid(it.second) } ?: editGrid()
        }.show()
    }

    private fun editGrid() {
        val field = EditText(this).apply {
            setText(grid.toString())
            typeface = android.graphics.Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        AlertDialog.Builder(this).setTitle(R.string.grid_own).setMessage(R.string.grid_help).setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> useGrid(field.text.toString()) }
            .show()
    }

    private fun useGrid(text: String) {
        grid = KeyGrid.parse(text) ?: return
        getPreferences(MODE_PRIVATE).edit().putString("grid", grid.toString()).apply()
        loseHighlight()
        render()
    }

    private fun LinearLayout.addKey(key: View, weight: Float = 1f) = addWeighted(key, weight, marginDp = 2)

    private fun typingKey(text: String, description: Int, fill: Int = R.color.key, onClick: () -> Unit = {}) =
        textButton(text, color(fill), onClick).apply {
            if (description != 0) contentDescription = getString(description)
            maxLines = 1
            minHeight = dp(46)
            setPadding(0, 0, 0, 0)
            background = keyBackground(color(fill), 10)
        }

    private fun characterKey(c: Char) = typingKey(c.toString(), 0).apply {
        textSize = 18f
        // A plain key press works everywhere; what needs shift can only be sent as text.
        val plain = if (c.isUpperCase()) null else AndroidTvSession.keyCodes(c.toString()).singleOrNull()
        types(if (plain != null) "key,$plain" else "text,$c", "text,$c") { it.type(c.toString()) }
    }

    /** Types on the TV: over Wi-Fi with [wifiCode], through TV Cursor with [cursorCode], or else over Bluetooth. */
    private fun View.types(wifiCode: String, cursorCode: String, overBluetooth: (HidLink) -> Unit) {
        val sender = wifi ?: cursor
        val code = if (wifi != null) wifiCode else cursorCode
        if (sender != null && wifiCode == "key,67") return sends(code, sender, repeats = true)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (sender != null) sender.send(code) else hid?.let(overBluetooth)
            if (capitals) { // shift lasts for one key
                capitals = false
                render()
            }
        }
    }

    private fun senderOf(code: String): Sender = if (code.startsWith("tv,")) cursor!! else wifi ?: ir

    private fun playKeys(remote: Remote) =
        if ("play_pause" in remote.keys && "play" !in remote.keys) arrayOf("play_pause") else arrayOf("play", "pause")

    /** A row of buttons; left out when the TV's remote has none of them. */
    private fun keys(remote: Remote, vararg ids: String) {
        if (ids.none { it in remote.keys }) return
        content.addFull(row().apply { ids.forEach { addWeighted(key(remote, it)) } }, 4)
    }

    private fun dpad(remote: Remote) {
        if (listOf("up", "down", "left", "right", "ok").none { it in remote.keys }) return
        val size = dp(248)
        val cell = size / 3
        val pad = FrameLayout(this).apply { background = keyBackground(color(R.color.key), 124) }
        fun place(id: String, gravity: Int) =
            pad.addView(key(remote, id, if (id == "ok") color(R.color.accent) else 0), FrameLayout.LayoutParams(cell, cell, gravity))
        place("up", Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        place("down", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        place("left", Gravity.START or Gravity.CENTER_VERTICAL)
        place("right", Gravity.END or Gravity.CENTER_VERTICAL)
        place("ok", Gravity.CENTER)
        pad.layoutDirection = View.LAYOUT_DIRECTION_LTR // left is left in every language
        content.addView(pad, LinearLayout.LayoutParams(size, size).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(14)
            bottomMargin = dp(10)
        })
    }

    private fun channelsAndVolume(remote: Remote) {
        fun rocker(title: Int, up: String, down: String) = column().apply {
            background = keyBackground(color(R.color.key))
            addFull(key(remote, up, 0))
            addFull(label(getString(title), 14f, dim = true).apply { gravity = Gravity.CENTER })
            addFull(key(remote, down, 0))
        }
        val line = row()
        if ("vol_up" in remote.keys || "vol_down" in remote.keys) line.addWeighted(rocker(R.string.volume, "vol_up", "vol_down"))
        if ("ch_up" in remote.keys || "ch_down" in remote.keys) line.addWeighted(rocker(R.string.channel, "ch_up", "ch_down"))
        if (line.childCount > 0) content.addFull(line, 4)
    }

    private fun key(remote: Remote, id: String, fill: Int = color(Keys.fill(id))): View {
        val view = Keys.view(this, id, fill)
        val code = remote.keys[id]
        if (code == null) {
            view.isEnabled = false
            view.isClickable = false
            view.alpha = .3f
        } else {
            view.sends(code, senderOf(code), repeats = id in Keys.REPEATING)
            // Moving by hand changes what is highlighted on the TV, so ask again.
            if (highlighted != null && id in MOVING) view.setOnClickListener {
                loseHighlight()
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                senderOf(code).send(code)
                render()
            }
        }
        return view
    }

    private fun addInfrared() = startActivity(Intent(this, BrandsActivity::class.java))

    private fun menu(anchor: View) = PopupMenu(this, anchor).apply {
        menu.add(R.string.add_wifi).setOnMenuItemClickListener { WifiActivity.start(this@RemoteActivity); true }
        menu.add(R.string.add_infrared).setOnMenuItemClickListener { addInfrared(); true }
        menu.add(R.string.cursor_title).setOnMenuItemClickListener { WifiActivity.startCursor(this@RemoteActivity, saved.current?.wifi); true }
        menu.add(R.string.bt_title).setOnMenuItemClickListener { BluetoothActivity.start(this@RemoteActivity); true }
        menu.add(R.string.rename).setOnMenuItemClickListener { rename(); true }
        menu.add(R.string.delete).setOnMenuItemClickListener { delete(); true }
        show()
    }

    private fun chooseRemote() {
        AlertDialog.Builder(this).setTitle(R.string.switch_remote)
            .setSingleChoiceItems(saved.list.map { it.name }.toTypedArray(), saved.selected) { dialog, which ->
                saved.selected = which
                loseHighlight()
                dialog.dismiss()
                open()
            }.show()
    }

    private fun rename() {
        val field = EditText(this).apply { setText(saved.current?.name); selectAll(); isSingleLine = true }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                field.text.toString().trim().takeIf { it.isNotEmpty() }?.let { saved.rename(it); render() }
            }.show()
    }

    private fun delete() {
        AlertDialog.Builder(this).setMessage(getString(R.string.delete_confirm, saved.current?.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> saved.delete(); open() }
            .show()
    }

    companion object {
        private val LETTER_ROWS = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
        private val ARROWS = listOf("up", "down", "left", "right", "ok")
        private val MOVING = ARROWS + listOf("back", "home", "menu", "power", "input", "exit", "settings")
        private val SPEEDS = listOf(R.string.speed_slow to 400L, R.string.speed_normal to 250L, R.string.speed_fast to 150L)
        private val SYMBOL_ROWS = listOf("1234567890", "@#\$%&*-+=_", "!?\"':;()/\\", "[]{}<>~^")

        /** Leaves the setup screens after a remote was saved. */
        fun returnTo(activity: Activity) {
            activity.startActivity(
                Intent(activity, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            activity.finish()
        }
    }
}

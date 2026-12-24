package com.irremote.tv

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** WAITING means announced as a mouse, but no TV was given to connect to. */
enum class HidState { CONNECTING, WAITING, READY, OFFLINE, UNSUPPORTED }

/** Something that moves a pointer on the TV. */
interface Pointer {
    fun move(x: Float, y: Float)
    fun scroll(steps: Float)
    fun press(button: Int)
    fun letGo(button: Int)
    fun click(button: Int)
}

/**
 * Makes the phone a Bluetooth mouse and keyboard, and connects it to the paired TV with [address]
 * (or, if null, waits for one to connect). Use from the main thread, with [ready] checked first.
 */
@TargetApi(28)
@SuppressLint("MissingPermission")
class HidLink(
    private val context: Context,
    private val address: String?,
    private val onState: (HidState, BluetoothDevice?) -> Unit,
) : Pointer {
    private val adapter = adapter(context)
    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("hid").apply { start() }
    private val worker = Handler(thread.looper)
    private var hid: BluetoothHidDevice? = null
    private var attempts = 0
    private var closed = false

    @Volatile private var tv: BluetoothDevice? = null

    // Movement waits here while a report is on its way, so the pointer never lags behind the finger.
    private val lock = Any()
    private var dx = 0f
    private var dy = 0f
    private var wheel = 0f
    private var buttons = 0
    private var flushing = false

    private val profile = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(id: Int, proxy: BluetoothProfile) {
            hid = proxy as BluetoothHidDevice
            if (closed) release() else register()
        }

        override fun onServiceDisconnected(id: Int) {
            hid = null
            lost()
        }
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            ui.post { if (!closed) { if (registered) connect() else lost() } }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            ui.post {
                if (closed || address != null && device.address != address) return@post
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> { tv = device; onState(HidState.READY, device) }
                    BluetoothProfile.STATE_DISCONNECTED -> lost()
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val size = when (id.toInt()) {
                HidReports.MOUSE_ID -> 4
                HidReports.KEYBOARD_ID -> 8
                else -> return Unit.also { hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID) }
            }
            hid?.replyReport(device, type, id, ByteArray(size))
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }
    }

    init {
        onState(HidState.CONNECTING, null)
        if (adapter?.getProfileProxy(context.applicationContext, profile, BluetoothProfile.HID_DEVICE) != true) {
            onState(HidState.UNSUPPORTED, null)
        }
    }

    private fun register() {
        if (closed) return
        val description = BluetoothHidDeviceAppSdpSettings(
            context.getString(R.string.app_name), "Mouse and keyboard", "TV Remote", BluetoothHidDevice.SUBCLASS1_COMBO, HidReports.DESCRIPTOR
        )
        if (hid?.registerApp(description, null, null, { it.run() }, callback) == true) return
        // The registration of a screen that has just closed may still be going away.
        if (++attempts < 5) ui.postDelayed(::register, 600) else onState(HidState.UNSUPPORTED, null)
    }

    private fun connect() {
        if (address == null) return onState(HidState.WAITING, null)
        val device = adapter?.bondedDevices?.firstOrNull { it.address == address }
        if (device == null || hid?.connect(device) != true) lost()
    }

    /** Connects to a TV chosen after the phone was announced as a mouse. */
    fun connect(device: BluetoothDevice) {
        if (hid?.connect(device) != true) lost()
    }

    private fun lost() {
        tv = null
        if (!closed) onState(HidState.OFFLINE, null)
    }

    override fun move(x: Float, y: Float) = change { dx += x; dy += y }

    override fun scroll(steps: Float) = change { wheel += steps }

    override fun press(button: Int) = change(now = true) { buttons = buttons or button }

    override fun letGo(button: Int) = change(now = true) { buttons = buttons and button.inv() }

    override fun click(button: Int) {
        press(button)
        worker.post { SystemClock.sleep(30) }
        letGo(button)
    }

    fun type(text: String) = sendKeys(HidReports.type(text))

    fun key(usage: Int) = sendKeys(HidReports.key(usage))

    private fun sendKeys(reports: List<ByteArray>) {
        worker.post {
            for (report in reports) {
                send(HidReports.KEYBOARD_ID, report)
                SystemClock.sleep(8) // TVs drop keys that arrive faster than they poll
            }
        }
    }

    /** Button changes must each be sent ([now]); movement may be combined with what is already waiting. */
    private fun change(now: Boolean = false, update: () -> Unit) {
        synchronized(lock) {
            update()
            val pressed = buttons
            if (now) worker.post { flush(pressed) } else if (!flushing) {
                flushing = true
                worker.post { flush(null) }
            }
        }
    }

    private fun flush(pressed: Int?) {
        val reports = synchronized(lock) {
            if (pressed == null) flushing = false
            val x = dx.toInt()
            val y = dy.toInt()
            val w = wheel.toInt()
            dx -= x; dy -= y; wheel -= w // fractions wait for the next move
            if (pressed == null && x == 0 && y == 0 && w == 0) return
            HidReports.mouse(pressed ?: sentButtons, x, y, w)
        }
        if (pressed != null) sentButtons = pressed
        reports.forEach { send(HidReports.MOUSE_ID, it) }
    }

    /** Only touched on the worker thread. */
    private var sentButtons = 0

    private fun send(id: Int, report: ByteArray) {
        try {
            tv?.let { hid?.sendReport(it, id, report) }
        } catch (e: SecurityException) { // The user has just withdrawn the permission.
            Log.w("HidLink", "Cannot send", e)
        }
    }

    fun close() {
        closed = true
        thread.quitSafely()
        release()
    }

    private fun release() {
        val proxy = hid ?: return
        hid = null
        try {
            tv?.let { proxy.disconnect(it) }
            proxy.unregisterApp()
        } catch (e: SecurityException) {
            Log.w("HidLink", "Cannot sign off", e)
        }
        adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
    }

    companion object {
        fun adapter(context: Context): BluetoothAdapter? =
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

        fun supported(context: Context) = Build.VERSION.SDK_INT >= 28 && adapter(context) != null

        /** Before Android 12, finding Bluetooth devices counted as finding the phone's location. */
        val PERMISSIONS: Array<String> =
            if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun allowed(context: Context) = Build.VERSION.SDK_INT >= 28 &&
            PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        /** Whether using a TV that is already paired can work right now. */
        fun ready(context: Context): Boolean = supported(context) &&
            (Build.VERSION.SDK_INT < 31 || allowed(context)) && adapter(context)?.isEnabled == true
    }
}

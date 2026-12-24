package com.irremote.tv

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/** Pairs the phone with the TV as a Bluetooth mouse and keyboard, for the selected remote. */
@TargetApi(28)
@SuppressLint("MissingPermission") // HidLink.allowed() is checked before anything starts
class BluetoothActivity : Activity() {
    private lateinit var content: LinearLayout
    private val devices = LinkedHashMap<String, BluetoothDevice>()
    private var link: HidLink? = null
    private var listening = false
    private var asked = false
    private var announced = false
    private var unsupported = false
    private var chosen: BluetoothDevice? = null
    private var failed = false

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> return begin()
                BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_NAME_CHANGED ->
                    intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)?.let { if (it.name != null) devices[it.address] = it }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (device == null || device.address != chosen?.address) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0)) {
                        BluetoothDevice.BOND_BONDED -> link?.connect(device)
                        BluetoothDevice.BOND_NONE -> { chosen = null; failed = true }
                    }
                }
            }
            render()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        asked = state?.getBoolean("asked") ?: false
        content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        setInsetContent(ScrollView(this).apply { addView(content) })
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("asked", asked)
    }

    override fun onStart() {
        super.onStart()
        begin()
    }

    override fun onStop() {
        end()
        super.onStop()
    }

    /** Does the next thing that is possible: ask for permission, wait for Bluetooth, or start looking. */
    private fun begin() {
        if (HidLink.supported(this)) {
            if (!HidLink.allowed(this)) {
                if (!asked) {
                    asked = true
                    requestPermissions(HidLink.PERMISSIONS, 1)
                }
            } else {
                listen()
                val adapter = HidLink.adapter(this)
                if (adapter?.isEnabled != true) { // switched off meanwhile: start over when it returns
                    link?.close()
                    link = null
                    announced = false
                    chosen = null
                } else if (link == null) {
                    link = HidLink(this, null, ::showState)
                    adapter.bondedDevices.filter { it.name != null }.forEach { devices[it.address] = it }
                    adapter.startDiscovery()
                }
            }
        }
        render()
    }

    private fun listen() {
        if (listening) return
        listening = true
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_EXPORTED) else registerReceiver(receiver, filter)
    }

    private fun end() {
        if (listening) unregisterReceiver(receiver)
        listening = false
        if (link != null && HidLink.allowed(this)) HidLink.adapter(this)?.cancelDiscovery()
        link?.close()
        link = null
        announced = false
        chosen = null
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) = begin()

    private fun showState(state: HidState, device: BluetoothDevice?) {
        when (state) {
            HidState.CONNECTING -> return
            HidState.WAITING -> announced = true
            HidState.UNSUPPORTED -> unsupported = true
            HidState.OFFLINE -> if (chosen != null) { chosen = null; failed = true }
            HidState.READY -> return save(device ?: return)
        }
        render()
    }

    private fun choose(device: BluetoothDevice) {
        failed = false
        chosen = device
        HidLink.adapter(this)?.cancelDiscovery() // searching slows connecting down
        if (device.bondState == BluetoothDevice.BOND_BONDED) link?.connect(device)
        else if (!device.createBond()) { chosen = null; failed = true }
        render()
    }

    private fun save(device: BluetoothDevice) {
        SavedRemotes(this).linkBluetooth(device.address)
        Toast.makeText(this, R.string.bt_done, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun render() {
        content.removeAllViews()
        content.addFull(row().apply {
            addView(iconButton(R.drawable.ic_back, getString(R.string.key_back), 0) { finish() }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addWeighted(label(getString(R.string.bt_title), 20f))
        })
        content.addFull(label(getString(R.string.bt_hint), 16f, dim = true), 12)
        val busy = chosen
        when {
            unsupported || !HidLink.supported(this) -> content.addFull(notice(getString(R.string.bt_unsupported)), 16)
            !HidLink.allowed(this) -> content.addFull(notice(getString(R.string.bt_permission)) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }, 16)
            HidLink.adapter(this)?.isEnabled != true -> content.addFull(textButton(getString(R.string.bt_enable), color(R.color.accent)) {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }, 24)
            !announced -> content.addFull(label(getString(R.string.connecting), 16f, dim = true), 24)
            busy != null -> content.addFull(label(getString(R.string.contacting, busy.name ?: busy.address), 16f, dim = true), 24)
            else -> renderDevices()
        }
    }

    private fun renderDevices() {
        if (failed) content.addFull(notice(getString(R.string.bt_failed)), 12)
        devices.values.sortedByDescending { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO }
            .forEach { device -> content.addFull(textButton(device.name ?: device.address) { choose(device) }, 12) }
        content.addFull(label(getString(R.string.bt_searching), 14f, dim = true).apply { gravity = Gravity.CENTER }, 20)
        if (Build.VERSION.SDK_INT < 31) content.addFull(label(getString(R.string.bt_location), 14f, dim = true), 12)
        content.addFull(textButton(getString(R.string.bt_again)) { failed = false; HidLink.adapter(this)?.startDiscovery(); render() }, 16)
        content.addFull(textButton(getString(R.string.bt_visible)) {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))
        }, 12)
    }

    companion object {
        fun start(activity: Activity) = activity.startActivity(Intent(activity, BluetoothActivity::class.java))
    }
}

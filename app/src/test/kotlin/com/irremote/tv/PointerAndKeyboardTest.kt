package com.irremote.tv

import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.ConsumerIrManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Stands in for the phone's Bluetooth: accepts the registration and records the reports for the TV. */
@Implements(BluetoothHidDevice::class)
class FakeHid {
    @Implementation fun registerApp(
        sdp: BluetoothHidDeviceAppSdpSettings, i: BluetoothHidDeviceAppQosSettings?, o: BluetoothHidDeviceAppQosSettings?,
        executor: Executor, callback: BluetoothHidDevice.Callback,
    ): Boolean {
        listener = callback
        executor.execute { callback.onAppStatusChanged(null, true) }
        return true
    }
    @Implementation fun unregisterApp(): Boolean { registered = false; return true }
    @Implementation fun connect(device: BluetoothDevice): Boolean {
        listener!!.onConnectionStateChanged(device, if (accepts) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED)
        return true
    }
    @Implementation fun disconnect(device: BluetoothDevice) = true
    @Implementation fun sendReport(device: BluetoothDevice, id: Int, data: ByteArray): Boolean {
        reports += "$id:" + data.joinToString(" ")
        return true
    }

    companion object {
        var accepts = true
        var registered = true
        var listener: BluetoothHidDevice.Callback? = null
        val reports = LinkedBlockingQueue<String>()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [FakeIr::class, FakeHid::class], qualifiers = "w400dp-h860dp-xhdpi")
class PointerAndKeyboardTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val adapter: BluetoothAdapter get() = HidLink.adapter(app)!!
    private val address = "00:11:22:33:AA:BB"

    @Before fun reset() {
        FakeHid.accepts = true
        FakeHid.reports.clear()
        FakeIr.present = true
        FakeIr.sent.clear()
        shadowOf(app).setSystemService(Context.CONSUMER_IR_SERVICE, Shadow.newInstanceOf(ConsumerIrManager::class.java))
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setProfileProxy(BluetoothProfile.HID_DEVICE, Shadow.newInstanceOf(BluetoothHidDevice::class.java))
    }

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun Activity.all() = views(window.decorView)
    private fun Activity.has(text: String) = all().any { (it as? TextView)?.text?.toString() == text }
    private fun Activity.tap(text: String) = assertTrue("No $text", all().first { (it as? TextView)?.text?.toString() == text }.performClick())
    private fun Activity.pad() = all().filterIsInstance<TouchPad>().single()

    private fun Activity.shot(name: String) {
        ShadowLooper.idleMainLooper()
        val b = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        window.decorView.draw(Canvas(b))
        File("build/screens/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tv(bonded: Boolean): BluetoothDevice = adapter.getRemoteDevice(address).also {
        val shadow = Shadow.extract<ShadowBluetoothDevice>(it)
        shadow.setName("Living room TV")
        shadow.setBondState(if (bonded) BluetoothDevice.BOND_BONDED else BluetoothDevice.BOND_NONE)
        shadow.setCreatedBond(true)
        if (bonded) shadowOf(adapter).setBondedDevices(setOf(it))
    }

    private fun allow() = shadowOf(app).grantPermissions(*HidLink.PERMISSIONS)
    private fun report() = FakeHid.reports.poll(5, TimeUnit.SECONDS)
    private fun sony() = SavedRemotes(app).add(Codes.load(app).first { it.name == "Sony" }.remotes[0])
    private fun remote(): Activity = Robolectric.buildActivity(RemoteActivity::class.java).setup().get().also { ShadowLooper.idleMainLooper() }

    /** Points are in dp relative to the first finger's start. */
    private fun drag(pad: TouchPad, vararg points: Pair<Int, Int>, fingers: Int = 1) {
        val d = pad.resources.displayMetrics.density
        fun send(action: Int, count: Int, at: Pair<Int, Int>) {
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply { x = (100 + at.first + 40 * i) * d; y = (100 + at.second) * d } }
            pad.dispatchTouchEvent(MotionEvent.obtain(0, 0, action, count, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0))
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 1, 0 to 0)
        if (fingers == 2) send(MotionEvent.ACTION_POINTER_DOWN or second, 2, 0 to 0)
        points.forEach { send(MotionEvent.ACTION_MOVE, fingers, it) }
        val end = points.lastOrNull() ?: (0 to 0)
        if (fingers == 2) send(MotionEvent.ACTION_POINTER_UP or second, 2, end)
        send(MotionEvent.ACTION_UP, 1, end)
    }

    @Test fun dragGesturesBecomeArrows() {
        val pressed = ArrayList<String>()
        val pad = TouchPad(app, DragToArrows { pressed += it })
        drag(pad, 50 to 4, 100 to 8, 140 to 12)
        drag(pad, 0 to -50)
        drag(pad, 3 to 2)
        drag(pad, fingers = 2)
        assertEquals(listOf("right", "right", "right", "up", "ok", "back"), pressed)
    }

    @Test fun dragModeSendsInfrared() {
        sony()
        val a = remote()
        a.tap("Drag")
        a.shot("drag")
        drag(a.pad(), 0 to 50)
        shadowOf((Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>().last { it.name == "ir" && it.looper != null }).looper).idle()
        val down = Codes.load(app).first { it.name == "Sony" }.remotes[0].keys.getValue("down")
        assertEquals(listOf(IrEncoder.encode(down, false).pattern.toList()), FakeIr.sent.map { it.second.toList() })
        assertTrue("mode is remembered", remote().all().any { it is TouchPad })
    }

    @Test fun mouseReports() {
        assertEquals(listOf("1 5 -5 1"), HidReports.mouse(1, 5, -5, 1).map { it.joinToString(" ") })
        val long = HidReports.mouse(0, 300, -128)
        assertEquals(3, long.size)
        assertEquals(300 to -128, long.sumOf { it[1].toInt() } to long.sumOf { it[2].toInt() })
    }

    @Test fun keyboardReportsCoverEveryPrintableCharacter() {
        val seen = (' '..'~').map { c ->
            val r = HidReports.type(c.toString())
            assertEquals("$c", 2, r.size)
            assertTrue("$c released", r[1].all { it.toInt() == 0 })
            r[0][0] to r[0][2]
        }
        assertEquals("every character has its own key", seen.size, seen.toSet().size)
        assertEquals(listOf(2, 4), HidReports.type("A")[0].let { listOf(it[0].toInt(), it[2].toInt()) })
        assertEquals(0x38, HidReports.type("?")[0][2].toInt())
        assertTrue(HidReports.type("é").isEmpty())
    }

    @Test fun mouseModeAsksForSetupThenControlsTheTv() {
        sony()
        allow()
        val before = remote()
        before.tap("Mouse")
        before.shot("mouse_setup")
        before.tap("Bluetooth mouse and keyboard")
        assertEquals(BluetoothActivity::class.java.name, shadowOf(before).nextStartedActivity.component!!.className)

        val device = tv(bonded = false)
        val setup = Robolectric.buildActivity(BluetoothActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
        app.sendBroadcast(Intent(BluetoothDevice.ACTION_FOUND).putExtra(BluetoothDevice.EXTRA_DEVICE, device))
        ShadowLooper.idleMainLooper()
        setup.shot("bluetooth")
        setup.tap("Living room TV")
        tv(bonded = true)
        app.sendBroadcast(
            Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED).putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
        )
        ShadowLooper.idleMainLooper()
        assertTrue(setup.isFinishing)
        assertEquals(address, SavedRemotes(app).current!!.bluetooth)

        val a = remote()
        drag(a.pad())
        assertEquals("1:1 0 0 0", report())
        assertEquals("1:0 0 0 0", report())
        drag(a.pad(), fingers = 2)
        assertEquals("1:2 0 0 0", report())
        assertEquals("1:0 0 0 0", report())
        drag(a.pad(), 20 to 0)
        val move = report().substring(2).split(" ").map { it.toInt() }
        assertTrue("$move", move[0] == 0 && move[1] > 20 && move[2] == 0)
        drag(a.pad(), 0 to 48, fingers = 2)
        assertEquals("1:0 0 0 2", report())

        a.tap("Keyboard")
        a.shot("mouse")
        a.tap("⇧")
        a.tap("H")
        a.tap("i")
        assertEquals(listOf("2:2 0 11 0 0 0 0 0", "2:0 0 0 0 0 0 0 0", "2:0 0 12 0 0 0 0 0", "2:0 0 0 0 0 0 0 0"), List(4) { report() })
        a.tap("⌫")
        assertEquals("2:0 0 42 0 0 0 0 0", report())
    }

    @Test fun infraredRemoteIsPointedToWifiForLetters() {
        sony()
        val a = remote()
        a.tap("Keyboard")
        assertTrue(a.has(app.getString(R.string.keyboard_needs_wifi)))
        a.tap("Connect over Wi-Fi")
        assertEquals(WifiActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun rejectedByTheTv() {
        sony()
        allow()
        tv(bonded = true)
        FakeHid.accepts = false
        val setup = Robolectric.buildActivity(BluetoothActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
        setup.tap("Living room TV")
        ShadowLooper.idleMainLooper()
        assertTrue(setup.has(app.getString(R.string.bt_failed)))
        assertFalse(setup.isFinishing)

        SavedRemotes(app).linkBluetooth(address)
        val a = remote()
        a.tap("Mouse")
        ShadowLooper.idleMainLooper()
        assertTrue(a.has(app.getString(R.string.bt_offline)))
    }

    @Test fun setupWithoutPermissionExplains() {
        val a = Robolectric.buildActivity(BluetoothActivity::class.java).setup().get()
        assertTrue(a.has(app.getString(R.string.bt_permission)))
    }

    @Config(sdk = [26])
    @Test fun oldAndroidIsToldAndDoesNotCrash() {
        sony()
        val a = Robolectric.buildActivity(BluetoothActivity::class.java).setup().get()
        assertTrue(a.has(app.getString(R.string.bt_unsupported)))
        remote().tap("Mouse")
    }

    @Test fun airMouseFollowsTheHand() {
        var x = 0f
        var y = 0f
        val air = AirMouse(app) { dx, dy -> x += dx; y += dy }
        for (i in 0L..50) air.turned(pitch = .5f, yaw = -1f, timeNs = 1 + i * 20_000_000) // one second: right and up
        assertEquals(1100f, x, 5f)
        assertEquals(-550f, y, 5f)
        for (i in 51L..100) air.turned(.01f, .01f, 1 + i * 20_000_000)
        assertEquals("a steady hand does not drift", 1100f, x, 5f)
    }

    private fun typeOverWifi(field: Boolean, vararg expected: String) = FakeTv().use { tv ->
        tv.textField = field
        val identity = ClientIdentity.loadOrCreate(WifiSender.identityFile(app))
        tv.paired += identity.certificate
        SavedRemotes(app).addWifi(WifiTv("Den", "127.0.0.1"), "Den")
        val c = Robolectric.buildActivity(RemoteActivity::class.java).setup()
        repeat(500) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }
        c.get().tap("Keyboard")
        c.get().shot("keyboard_wifi")
        c.get().tap("⇧")
        c.get().shot("keyboard_capitals")
        c.get().tap("T")
        c.get().tap("v") // shift was for one letter only
        c.get().tap("Space")
        c.get().tap("2")
        c.get().tap("#+=")
        c.get().shot("keyboard_symbols")
        c.get().tap("!")
        c.get().tap("ABC")
        c.get().tap("⌫")
        c.get().tap("Enter")
        assertEquals(expected.toList(), List(expected.size) { tv.received.poll(10, TimeUnit.SECONDS) })
        c.pause().destroy()
        Unit
    }

    @Test(timeout = 30000) fun wifiTypingIntoATextField() = typeOverWifi(true, "text 7 9 T", "key 50", "key 62", "key 9", "text 7 9 !", "key 67", "key 66")

    @Test(timeout = 30000) fun wifiTypingFallsBackToKeys() = typeOverWifi(false, "key 48", "key 50", "key 62", "key 9", "key 67", "key 66")
}

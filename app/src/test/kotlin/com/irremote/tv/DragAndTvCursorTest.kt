package com.irremote.tv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.ConsumerIrManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [FakeIr::class], qualifiers = "w400dp-h860dp-xhdpi")
class DragAndTvCursorTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        FakeIr.present = true
        FakeIr.sent.clear()
        shadowOf(app).setSystemService(Context.CONSUMER_IR_SERVICE, Shadow.newInstanceOf(ConsumerIrManager::class.java))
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

    private fun sonyRemote() = Codes.load(app).first { it.name == "Sony" }.remotes[0]
    private fun sony() = SavedRemotes(app).add(sonyRemote())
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
        Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>().filter { it.name == "ir" }
            .forEach { t -> t.looper?.let { shadowOf(it).idle() } }
        val down = Codes.load(app).first { it.name == "Sony" }.remotes[0].keys.getValue("down")
        assertEquals(listOf(IrEncoder.encode(down, false).pattern.toList()), FakeIr.sent.map { it.second.toList() })
        assertTrue("mode is remembered", remote().all().any { it is TouchPad })
    }

    private class Tv(dir: File) : CursorServer.Listener {
        val seen = LinkedBlockingQueue<String>()
        val codes = LinkedBlockingQueue<String>()
        @Volatile var open = true
        val server = CursorServer(ClientIdentity.create(), File(dir, "paired-phones"), this).apply { start() }
        override fun mayPair() = open
        override fun showCode(code: String?) { code?.let(codes::add) }
        override fun connected(on: Boolean) { seen += "connected $on" }
        override fun move(dx: Int, dy: Int) { seen += "move $dx $dy" }
        override fun scroll(steps: Int) { seen += "scroll $steps" }
        override fun click() { seen += "click" }
        override fun back() { seen += "back" }
        override fun key(id: String) { seen += "key $id" }
        override fun text(text: String) { seen += "text $text" }
        fun next(): String? = seen.poll(5, TimeUnit.SECONDS)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out: $what", System.currentTimeMillis() < end)
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }

    @Test fun cursorServerObeysOnlyPairedPhones() {
        val tv = Tv(app.filesDir)
        try {
            val phone = ClientIdentity.create()
            fun refused() = try { CursorSession(phone, "127.0.0.1").close(); false } catch (_: NotPairedException) { true }
            assertTrue(refused())

            tv.open = false
            assertTrue("closed screen", runCatching { AndroidTvPairing(phone, "127.0.0.1", CursorProtocol.PAIRING_PORT).use { it.start("p") } }.isFailure)
            assertTrue(tv.codes.isEmpty())

            tv.open = true
            // A code that fits the phone's own check but was not the one shown.
            AndroidTvPairing(phone, "127.0.0.1", CursorProtocol.PAIRING_PORT).use { p ->
                p.start("p")
                val shown = tv.codes.poll(5, TimeUnit.SECONDS)!!
                val other = (0..0xFFFF).asSequence().map { "%02X".format(it shr 8) + "%02X".format(it and 255) }
                    .flatMap { n -> sequenceOf(shown.take(2) + n) }.filter { it != shown }
                assertTrue(other.take(3000).any { runCatching { p.finish(it) }.getOrElse { true } })
            }
            assertTrue("wrong code", refused())

            AndroidTvPairing(phone, "127.0.0.1", CursorProtocol.PAIRING_PORT).use { p ->
                p.start("p")
                assertTrue(p.finish(tv.codes.poll(5, TimeUnit.SECONDS)!!))
            }
            tv.open = false // only matters for pairing
            CursorSession(phone, "127.0.0.1").use {
                it.move(-300, 12); it.scroll(-2); it.click(); it.back(); it.key("home"); it.text("é"); it.ping()
            }
            assertEquals(listOf("connected true", "move -300 12", "scroll -2", "click", "back", "key home", "text é", "connected false"), List(8) { tv.next() })
        } finally {
            tv.server.close()
        }
    }

    @Test fun plainAndroidTvIsControlledThroughTvCursorAlone() {
        FakeIr.present = false
        val wifi = Robolectric.buildActivity(WifiActivity::class.java).setup().get()
        wifi.shot("no_google")
        wifi.tap("Android TV without Google")
        val intent = shadowOf(wifi).nextStartedActivity.putExtra("host", "127.0.0.1").putExtra("service", "Box (TV Cursor)")
        val tv = Tv(app.filesDir)
        try {
            val setup = Robolectric.buildActivity(WifiActivity::class.java, intent).setup().get()
            await("code") { setup.has("Pair") }
            setup.all().filterIsInstance<android.widget.EditText>().single().setText(tv.codes.poll(5, TimeUnit.SECONDS))
            setup.tap("Pair")
            await("paired") { setup.isFinishing }
            assertEquals("Box", SavedRemotes(app).current!!.name)

            val a = remote()
            await("connected") { !a.has(app.getString(R.string.cursor_connecting)) }
            assertEquals("connected true", tv.next())
            a.tap("OK")
            a.shot("plain_android")
            assertTrue(listOf("Keyboard", "Mouse").none { a.has(it) })
            a.tap("Drag")
            drag(a.pad(), 0 to -50)
            assertEquals(
                listOf("key ok", "key up"), List(2) { tv.next() }
            )
        } finally {
            tv.server.close()
        }
    }

    private fun typeOverWifi(field: Boolean, vararg expected: String) = FakeTv().use { tv ->
        tv.textField = field
        val identity = ClientIdentity.loadOrCreate(WifiSender.identityFile(app))
        tv.paired += identity.certificate
        SavedRemotes(app).addWifi(WifiTv("Den", "127.0.0.1"), "Den")
        val ready = java.util.concurrent.atomic.AtomicBoolean()
        val sender = WifiSender(app, "127.0.0.1") { if (it == WifiState.READY) ready.set(true) }
        await("ready") { ready.get() }
        repeat(200) { ShadowLooper.idleMainLooper(); Thread.sleep(2) } // the TV announces its text field a little later
        for (code in listOf("text,T", "key,50", "key,62", "key,9", "text,!", "key,67", "key,66")) sender.send(code)
        Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>().filter { it.name == "wifi" }
            .forEach { w -> w.looper?.let { shadowOf(it).idle() } }
        assertEquals(expected.toList(), List(expected.size) { tv.received.poll(10, TimeUnit.SECONDS) })
        sender.close()
        Unit
    }

    @Test(timeout = 30000) fun wifiTypingIntoATextField() = typeOverWifi(true, "text 7 9 T", "key 50", "key 62", "key 9", "text 7 9 !", "key 67", "key 66")

    @Test(timeout = 30000) fun wifiTypingFallsBackToKeys() = typeOverWifi(false, "key 48", "key 50", "key 62", "key 9", "key 67", "key 66")
}

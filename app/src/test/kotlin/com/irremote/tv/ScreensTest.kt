package com.irremote.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.ConsumerIrManager
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration
import java.util.Collections
import kotlin.math.abs

@Implements(ConsumerIrManager::class)
class FakeIr {
    @Implementation fun hasIrEmitter() = present
    @Implementation fun transmit(carrier: Int, pattern: IntArray) { sent += carrier to pattern }

    companion object {
        var present = true
        val sent: MutableList<Pair<Int, IntArray>> = Collections.synchronizedList(ArrayList())
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [FakeIr::class], qualifiers = "w400dp-h860dp-xhdpi")
class ScreensTest {
    private val context get() = RuntimeEnvironment.getApplication() as Context

    @Before fun reset() {
        FakeIr.present = true
        FakeIr.sent.clear()
        shadowOf(RuntimeEnvironment.getApplication())
            .setSystemService(Context.CONSUMER_IR_SERVICE, Shadow.newInstanceOf(ConsumerIrManager::class.java))
    }

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun Activity.find(text: String): View =
        views(window.decorView).firstOrNull { (it as? TextView)?.text?.toString() == text || it.contentDescription == text }
            ?: throw AssertionError("No \"$text\" in ${views(window.decorView).mapNotNull { (it as? TextView)?.text ?: it.contentDescription }}")

    private fun Activity.has(text: String) = runCatching { find(text) }.isSuccess

    private fun idle() = Thread.getAllStackTraces().keys.filterIsInstance<android.os.HandlerThread>()
        .filter { it.name == "ir" || it.name == "wifi" }.forEach { t -> t.looper?.let { shadowOf(it).idle() } }

    private fun Activity.shot(name: String) {
        val v = window.decorView
        ShadowLooper.idleMainLooper()
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val f = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun save(brand: String) =
        SavedRemotes(context).add(Codes.load(context).first { it.name == brand }.remotes[0])

    @Test fun firstRunOffersSetup() {
        val a = Robolectric.buildActivity(RemoteActivity::class.java).setup().get()
        a.shot("welcome")
        a.find("Choose TV brand").performClick()
        assertEquals(BrandsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun phoneWithoutIrIsTold() {
        FakeIr.present = false
        assertTrue(Robolectric.buildActivity(RemoteActivity::class.java).setup().get().has(context.getString(R.string.no_ir)))
    }

    @Test fun remoteSendsTheRightCode() {
        save("Sony")
        val a = Robolectric.buildActivity(RemoteActivity::class.java).setup().get()
        a.shot("remote_sony")
        a.find("Power").performClick()
        idle()
        assertEquals(1, FakeIr.sent.size)
        assertEquals(40000, FakeIr.sent[0].first)
        assertArrayEquals(IrEncoder.encode("SIRC,1,15", false).pattern, FakeIr.sent[0].second)
    }

    @Test fun everyRemoteInTheDatabaseRenders() {
        val saved = SavedRemotes(context)
        val c = Robolectric.buildActivity(RemoteActivity::class.java).setup()
        for (r in Codes.load(context).flatMap { it.remotes }.distinctBy { it.keys.keys }) {
            saved.add(r)
            c.pause().resume()
            r.keys.keys.filter { !it.startsWith("num_") && it != "play_pause" }.forEach { id ->
                assertTrue("${r.name} is missing $id", c.get().has(Keys.label(context, id)))
            }
        }
    }

    @Test fun savedRemotesSurviveRestartRenameAndDelete() {
        save("Sony"); save("TCL")
        SavedRemotes(context).rename("Bedroom")
        val again = SavedRemotes(context)
        assertEquals("Bedroom", again.current!!.name)
        assertEquals(2, again.list.size)
        again.delete()
        assertTrue(SavedRemotes(context).current!!.name.startsWith("Sony"))
        SavedRemotes(context).delete()
        assertEquals(null, SavedRemotes(context).current)
    }

    @Test fun brandSearch() {
        val a = Robolectric.buildActivity(BrandsActivity::class.java).setup().get()
        val list = views(a.window.decorView).filterIsInstance<ListView>().single()
        assertTrue(list.adapter.count > 100)
        a.shot("brands")
        shadowOf(list).performItemClick(0)
        assertNotNull(shadowOf(a).nextStartedActivity.getStringExtra("brand"))
    }

    private fun finder(brand: String?) =
        Robolectric.buildActivity(FinderActivity::class.java, Intent(context, FinderActivity::class.java).putExtra("brand", brand)).setup().get()

    @Test fun autoFindWalksDistinctCodesThenSaves() {
        val a = finder(null)
        a.shot("finder")
        a.find("Try codes automatically").performClick()
        a.shot("finder_auto")
        repeat(3) { ShadowLooper.idleMainLooper(1500, java.util.concurrent.TimeUnit.MILLISECONDS) }
        idle()
        assertEquals(4, FakeIr.sent.size)
        assertEquals(4, FakeIr.sent.map { it.second.toList() }.toSet().size)
        a.find("Stop, the TV reacted").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        idle()
        assertEquals(4, FakeIr.sent.size)
        a.find("It works").performClick()
        if (a.has("Save this remote")) { a.shot("compare"); a.find("Save this remote").performClick() }
        assertNotNull(SavedRemotes(context).current)
        assertTrue(a.isFinishing)
    }

    @Test fun everyBrandOpensInFinder() = Codes.load(context).forEach { b -> assertTrue(finder(b.name).has("It works")) }

    @Test fun allPatternsAreWithinAndroidLimits() {
        for (code in Codes.load(context).flatMap { it.remotes }.flatMap { it.keys.values }) {
            val s = IrEncoder.encode(code, true)
            assertTrue(code, s.pattern.size % 2 == 0 && s.pattern.all { it > 0 })
            assertTrue(code, s.pattern.sumOf { it.toLong() } < 2_000_000)
            assertTrue(code, abs(s.carrierHz - 38000) <= 20000)
        }
    }

    @Test(timeout = 20000) fun longPressRepeatsUntilReleased() {
        save("Philips") // RC6: the toggle bit must not change while holding
        val a = Robolectric.buildActivity(RemoteActivity::class.java).setup().get()
        val volume = a.find("Volume up")
        volume.performLongClick()
        while (FakeIr.sent.size < 3) Thread.sleep(5)
        volume.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_UP, 1f, 1f, 0))
        idle()
        val count = FakeIr.sent.size
        assertEquals(1, FakeIr.sent.map { it.second.toList() }.toSet().size)
        Thread.sleep(300)
        assertEquals(count, FakeIr.sent.size)
    }

    private fun Activity.until(text: String) {
        repeat(1000) {
            ShadowLooper.idleMainLooper()
            if (has(text)) return
            Thread.sleep(10)
        }
        find(text)
    }

    /** The whole Wi-Fi journey, over real sockets. */
    @Test(timeout = 60000) fun wifiPairThenControlThenLosePairing() = FakeTv().use { tv ->
        val setup = Robolectric.buildActivity(
            WifiActivity::class.java, Intent(context, WifiActivity::class.java).putExtra("host", "127.0.0.1").putExtra("service", "Living room")
        ).setup().get()
        setup.until("Pair")
        val field = { views(setup.window.decorView).filterIsInstance<android.widget.EditText>().single() }
        field().setText("nope")
        setup.find("Pair").performClick()
        setup.until(context.getString(R.string.wrong_code))
        field().setText(tv.code.lowercase())
        setup.shot("wifi_code")
        setup.find("Pair").performClick()
        repeat(500) { ShadowLooper.idleMainLooper(); if (!setup.isFinishing) Thread.sleep(10) }
        assertEquals(WifiTv("Living room", "127.0.0.1"), SavedRemotes(context).current!!.wifi)

        val c = Robolectric.buildActivity(RemoteActivity::class.java).setup()
        for (key in listOf("Power", "Netflix", "Volume up")) c.get().find(key).performClick()
        assertEquals(listOf("key 26", "link netflix://", "key 24"), List(3) { tv.received.poll(10, java.util.concurrent.TimeUnit.SECONDS) })
        assertTrue(FakeIr.sent.isEmpty())
        ShadowLooper.idleMainLooper()
        c.get().shot("remote_wifi")
        c.pause()

        tv.paired.clear()
        c.resume()
        c.get().until(context.getString(R.string.not_paired))
        c.pause().destroy()
        Unit
    }

    @Test(timeout = 30000) fun unreachableTvIsReported() {
        SavedRemotes(context).addWifi(WifiTv("", "127.0.0.1"), "Gone")
        val c = Robolectric.buildActivity(RemoteActivity::class.java).setup()
        c.get().until(context.getString(R.string.offline))
        c.pause().destroy()
    }

    @Test fun mouseButtonIsFoundAndSaved() {
        val brands = Codes.load(context)
        for (r in brands.flatMap { it.remotes }) {
            val codes = Codes.unnamed(r, brands)
            assertEquals(r.name, codes.size, codes.toSet().size)
            assertTrue(r.name, codes.none { it in r.keys.filterKeys { k -> k != "mouse" }.values })
            codes.forEach { IrEncoder.encode(it, false) }
            if (r.keys.values.none { it.startsWith("raw") } && r.keys.size > 8) assertTrue("${r.name} ${codes.size}", codes.size > 15)
        }
        val box = brands.flatMap { it.remotes }.first { it.keys["power"] == "NECext,F902,F50A" }
        SavedRemotes(context).add(box.copy(keys = box.keys - "mouse"))
        val expected = Codes.unnamed(SavedRemotes(context).current!!, brands)
        assertTrue("same address, second byte inverse", expected.all { it.startsWith("NECext,F902,") && it.substringAfterLast(',').toInt(16).let { v -> (v shr 8) + (v and 255) == 255 } })

        val main = Robolectric.buildActivity(RemoteActivity::class.java).setup()
        main.get().find(context.getString(R.string.mouse_key_find)).performClick()
        main.get().shot("mouse_key_missing")
        assertEquals(MouseKeyActivity::class.java.name, shadowOf(main.get()).nextStartedActivity.component!!.className)
        main.pause()
        val a = Robolectric.buildActivity(MouseKeyActivity::class.java).setup().get()
        a.find("Try").performClick()
        a.find(context.getString(R.string.next)).performClick()
        a.shot("mouse_key_search")
        a.find(context.getString(R.string.auto_start)).performClick()
        ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS) // two steps on
        a.find(context.getString(R.string.auto_stop)).performClick()
        ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
        idle()
        assertEquals(
            listOf(0, 1, 1, 2, 3).map { IrEncoder.encode(expected[it], false).pattern.toList() }, FakeIr.sent.map { it.second.toList() }
        )
        a.find(context.getString(R.string.mouse_key_found)).performClick()
        assertTrue(a.isFinishing)
        assertEquals(expected[3], SavedRemotes(context).current!!.keys["mouse"])
        FakeIr.sent.clear()
        main.resume()
        main.get().find(context.getString(R.string.key_mouse)).performClick()
        idle()
        assertArrayEquals(IrEncoder.encode(expected[3], false).pattern, FakeIr.sent.single().second)
        main.get().shot("mouse_key")
    }

    @Test fun samsungHasTtxMixEvenIfSavedEarlier() {
        context.getSharedPreferences("remotes", Context.MODE_PRIVATE).edit()
            .putString("list", """[{"name":"Samsung","keys":{"power":"Samsung32,7,2","mute":"Samsung32,7,F","up":"Samsung32,7,60"}}]""").commit()
        val a = Robolectric.buildActivity(RemoteActivity::class.java).setup().get()
        a.find("TTX/MIX").performClick()
        idle()
        // Samsung frame: address 07 07, command 2C and its inverse, least significant bit first.
        val bits = FakeIr.sent.single().second.toList().drop(2).chunked(2).take(32).map { if (it[1] > 1000) 1 else 0 }
        assertEquals(listOf(0x07, 0x07, 0x2C, 0xD3), bits.chunked(8).map { b -> b.foldRightIndexed(0) { i, bit, sum -> sum or (bit shl i) } })
        a.shot("samsung_ttx")
        val sony = Codes.load(context).first { it.name == "Sony" }.remotes[0]
        assertTrue("only Samsung", "ttx" !in sony.keys)
    }

    /** What the setup screen says when connecting to [host] fails. */
    private fun failure(host: String): String {
        val c = Robolectric.buildActivity(WifiActivity::class.java, Intent().putExtra("host", host).putExtra("service", "")).setup()
        val end = System.currentTimeMillis() + 15000
        while (true) {
            ShadowLooper.idleMainLooper()
            views(c.get().window.decorView).mapNotNull { (it as? TextView)?.text?.toString() }.firstOrNull { "Details:" in it }?.let {
                c.get().shot("wifi_failed")
                c.pause().stop().destroy()
                return it
            }
            assertTrue("no explanation", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    @Test(timeout = 60000) fun failedPairingIsExplained() {
        fun says(id: Int, vararg args: Any) = context.getString(id, *args)
        assertTrue(failure("no.such.tv.invalid").startsWith(says(R.string.bad_address, "no.such.tv.invalid")))
        java.net.ServerSocket(8001).use { assertTrue(failure("127.0.0.1").startsWith(says(R.string.other_tv, "127.0.0.1", "Samsung"))) }
        failure("127.0.0.1").let { assertTrue(it, it.startsWith(says(R.string.not_android_tv, "127.0.0.1")) && "refused" in it) }
        // Something that takes the connection but does not speak the protocol.
        java.net.ServerSocket(6467).use { server ->
            Thread { try { server.accept().close() } catch (_: java.io.IOException) {} }.start()
            assertTrue(failure("127.0.0.1").startsWith(says(R.string.pair_failed)))
        }
    }

    @Test fun wifiSetupListsAndRepairingDoesNotDuplicate() {
        Robolectric.buildActivity(WifiActivity::class.java).setup().get().shot("wifi")
        val saved = SavedRemotes(context)
        saved.addWifi(WifiTv("Den", "10.0.0.5"), "Den")
        saved.rename("My den")
        saved.addWifi(WifiTv("Den", "10.0.0.9"), "Den")
        assertEquals(listOf(Remote("My den", WifiSender.KEYS, WifiTv("Den", "10.0.0.9"))), SavedRemotes(context).list)
    }
}

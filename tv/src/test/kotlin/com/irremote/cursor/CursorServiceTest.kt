package com.irremote.cursor

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.irremote.tv.AndroidTvPairing
import com.irremote.tv.ClientIdentity
import com.irremote.tv.CursorProtocol
import com.irremote.tv.CursorSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The whole TV app, driven by the phone's real code over a real connection. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class CursorServiceTest {
    private val phoneThread = Executors.newSingleThreadExecutor()

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun Activity.texts() = views(window.decorView).filter { it.isShown }.mapNotNull { (it as? TextView)?.text?.toString() }

    private fun Activity.shot(name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val b = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        window.decorView.draw(Canvas(b))
        File("build/screens/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out: $what", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun <T> phone(task: () -> T): Future<T> = phoneThread.submit(Callable(task))
    private fun <T> Future<T>.result(): T { await("phone") { isDone }; return get() }

    @Test fun pairThenPointClickScrollAndGoBack() {
        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup()
        val screen = controller.get()
        screen.shot("tv_switch_on")
        views(screen.window.decorView).first { (it as? TextView)?.text == "Open accessibility settings" }.performClick()
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(screen).nextStartedActivity.action)

        val service = Robolectric.setupService(CursorService::class.java)
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        val field = CursorService::class.java.getDeclaredField("server").apply { isAccessible = true }
        await("server") { field.get(service) != null }
        assertTrue("Ready" in screen.texts())
        screen.shot("tv_ready")

        val identity = phone { ClientIdentity.create() }.result()
        val pairing = phone { AndroidTvPairing(identity, "127.0.0.1", CursorProtocol.PAIRING_PORT).apply { start("phone") } }.result()
        await("code") { CursorService.code != null }
        val code = CursorService.code!!
        assertTrue(code.chunked(1).joinToString(" ") in screen.texts())
        screen.shot("tv_code")
        assertTrue(phone { pairing.finish(code) }.result())
        await("code gone") { CursorService.code == null }

        val shadow = shadowOf(service as AccessibilityService)
        fun position(): Pair<Float, Float> = listOf("x", "y").map { CursorService::class.java.getDeclaredField(it).apply { isAccessible = true }.getFloat(service) }.let { it[0] to it[1] }
        fun shown() = CursorService::class.java.getDeclaredField("shown").apply { isAccessible = true }.getBoolean(service)

        controller.pause().stop() // the setup screen is not needed for steering
        val session = phone { CursorSession(identity, "127.0.0.1") }.result()
        phone { session.move(0, 0); session.ping() }.result()
        await("pointer") { shown() }
        assertEquals("starts in the middle", 960f to 540f, position())
        phone { session.move(100, -50); session.ping() }.result()
        await("moved") { position() == 1110f to 465f } // 1280 steps are the full 1920 pixels
        phone { session.click(); session.ping() }.result()
        await("touch") { shadow.gesturesDispatched.size == 1 }
        // With a button under the pointer, the button itself is clicked, and only that one.
        fun node(left: Int, right: Int, button: Boolean) = AccessibilityNodeInfo.obtain().apply {
            setBoundsInScreen(Rect(left, 0, right, 1080)); isVisibleToUser = true; isEnabled = true; isClickable = button
        }
        val other = node(0, 900, true)
        val button = node(900, 1920, true)
        shadow.setRootInActiveWindow(node(0, 1920, false).also { shadowOf(it).addChild(other); shadowOf(it).addChild(button) })
        phone { session.click(); session.ping() }.result()
        await("button") { shadowOf(service.rootInActiveWindow.getChild(1)).performedActions == listOf(AccessibilityNodeInfo.ACTION_CLICK) }
        assertTrue(shadowOf(service.rootInActiveWindow.getChild(0)).performedActions.isEmpty())
        assertEquals("no touch as well", 1, shadow.gesturesDispatched.size)
        shadow.setRootInActiveWindow(null)
        // Typing goes into the focused field, at its cursor; a password is remembered, as only dots can be read.
        fun field(text: String, cursor: Int, password: Boolean) = AccessibilityNodeInfo.obtain().apply {
            isEditable = true; isFocused = true; this.text = text; setTextSelection(cursor, cursor); isPassword = password
        }
        fun lastText() = shadowOf(service.rootInActiveWindow).performedActionsWithArgs.last { it.first == AccessibilityNodeInfo.ACTION_SET_TEXT }
            .second.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
        fun typed(on: AccessibilityNodeInfo, send: CursorSession.() -> Unit): String {
            shadow.setRootInActiveWindow(on)
            phone { session.send(); session.ping() }.result()
            await("typed") { shadowOf(service.rootInActiveWindow).performedActions.contains(AccessibilityNodeInfo.ACTION_SET_SELECTION) }
            return lastText()
        }
        assertEquals("caté", typed(field("cat", 3, false)) { text("é") })
        assertEquals("cXat", typed(field("cat", 1, false)) { text("X") })
        assertEquals("ct", typed(field("cat", 2, false)) { key("erase") })
        assertEquals("starts again", "p", typed(field("••", 2, true)) { text("p") })

        shadow.setRootInActiveWindow(null)
        val audio = service.getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 5, 0)
        val before = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        phone { session.key("vol_down"); session.key("home"); session.key("down"); session.key("settings"); session.ping() }.result()
        await("settings") { shadowOf(service as android.app.Service).peekNextStartedActivity()?.action == Settings.ACTION_SETTINGS }
        assertEquals(before - 1, audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_HOME, AccessibilityService.GLOBAL_ACTION_DPAD_DOWN), shadow.globalActionsPerformed)
        assertTrue("no pointer while using buttons", !shown())
        phone { session.scroll(-1); session.back(); session.move(-9999, 9999); session.ping() }.result()
        await("corner") { position() == 0f to 1079f }
        assertEquals("scrolled", 2, shadow.gesturesDispatched.size)
        assertEquals(AccessibilityService.GLOBAL_ACTION_BACK, shadow.globalActionsPerformed.last())
        phone { session.close() }.result()
        await("pointer hidden") { !shown() }
        service.onDestroy()
        controller.destroy()
        assertEquals(null, CursorService.running)
    }

    /** Before Android 13 there are no arrow keys to press, so the focus is moved and clicked instead. */
    @Test @Config(sdk = [28]) fun buttonsOnAnOlderTv() {
        val service = Robolectric.setupService(CursorService::class.java)
        val shadow = shadowOf(service as AccessibilityService)
        val buttons = TvButtons(service)
        fun node(setup: AccessibilityNodeInfo.() -> Unit) = AccessibilityNodeInfo.obtain().apply {
            isVisibleToUser = true
            setup()
            AccessibilityNodeInfo::class.java.getMethod("setSealed", Boolean::class.java).invoke(this, true) // as real ones are
        }
        fun actions(on: AccessibilityNodeInfo, vararg ids: String): List<Int> {
            shadow.setRootInActiveWindow(on)
            ids.forEach(buttons::press)
            return shadowOf(service.rootInActiveWindow).performedActions
        }
        assertEquals("nothing has the focus yet", listOf(AccessibilityNodeInfo.ACTION_FOCUS), actions(node { isFocusable = true }, "down"))
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), actions(node { isFocused = true; isClickable = true }, "ok"))
        assertEquals(
            "at the edge of a list", listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD),
            actions(node { isFocused = true; isScrollable = true }, "down", "up")
        )
        buttons.press("power")
        buttons.press("back")
        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, AccessibilityService.GLOBAL_ACTION_BACK), shadow.globalActionsPerformed)
        buttons.press("netflix") // not installed: says so
        buttons.press("unknown")
    }
}

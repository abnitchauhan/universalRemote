package com.irremote.cursor

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ImageView
import com.irremote.tv.ClientIdentity
import com.irremote.tv.CursorProtocol
import com.irremote.tv.CursorServer
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * Draws a pointer over whatever is on the TV and clicks where it points. Only an accessibility service
 * may do either on top of other apps. It reads the screen's layout for that, and nothing leaves the TV.
 */
class CursorService : AccessibilityService(), CursorServer.Listener {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var manager: WindowManager
    private lateinit var pointer: ImageView
    private val place = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }
    private val screen = DisplayMetrics()
    private var x = 0f
    private var y = 0f
    private var shown = false
    private var server: CursorServer? = null
    private val buttons by lazy { TvButtons(this) }
    private val advertised = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w(TAG, "Cannot advertise: $error") }
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
    }

    override fun onServiceConnected() {
        manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        pointer = ImageView(this).apply { setImageResource(R.drawable.pointer) }
        running = this
        Thread {
            while (running === this) {
                try {
                    val identity = ClientIdentity.loadOrCreate(File(noBackupFilesDir, "identity"))
                    val started = CursorServer(identity, File(noBackupFilesDir, "paired"), this).apply { start() }
                    ui.post { if (running === this) { server = started; advertise() } else started.close() }
                    return@Thread
                } catch (e: IOException) { // After a quick restart the ports may still be taken.
                    Log.w(TAG, "Cannot listen yet", e)
                    Thread.sleep(1000)
                }
            }
        }.start()
        onChange?.invoke()
    }

    @Suppress("DEPRECATION")
    private fun advertise() {
        val info = NsdServiceInfo().apply {
            serviceName = "${Build.MODEL} (TV Cursor)"
            serviceType = CursorProtocol.SERVICE_TYPE
            port = CursorProtocol.CONTROL_PORT
        }
        (getSystemService(Context.NSD_SERVICE) as? NsdManager)?.registerService(info, NsdManager.PROTOCOL_DNS_SD, advertised)
        onChange?.invoke()
    }

    override fun onDestroy() {
        if (running === this) running = null
        if (server != null) {
            try { (getSystemService(Context.NSD_SERVICE) as? NsdManager)?.unregisterService(advertised) } catch (_: IllegalArgumentException) {}
            server?.close()
        }
        show(false)
        onChange?.invoke()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun mayPair() = pairingScreenOpen
    override fun showCode(code: String?) { ui.post { Companion.code = code; onChange?.invoke() } }
    override fun connected(on: Boolean) { ui.post { if (!on) show(false) } }
    override fun back() { ui.post { performGlobalAction(GLOBAL_ACTION_BACK) } }
    override fun key(id: String) { ui.post { show(false); buttons.press(id) } }
    override fun text(text: String) { ui.post { buttons.type(text) } }
    override fun move(dx: Int, dy: Int) { ui.post { moveBy(dx, dy) } }
    override fun click() { ui.post { clickHere() } }
    override fun scroll(steps: Int) { ui.post { scrollHere(steps) } }

    @Suppress("DEPRECATION")
    private fun show(on: Boolean) {
        if (on == shown) return
        shown = on
        if (!on) return manager.removeView(pointer)
        manager.defaultDisplay.getRealMetrics(screen)
        if (x == 0f && y == 0f) { x = screen.widthPixels / 2f; y = screen.heightPixels / 2f }
        place.x = x.toInt()
        place.y = y.toInt()
        manager.addView(pointer, place)
    }

    private fun moveBy(dx: Int, dy: Int) {
        show(true)
        val scale = screen.widthPixels / 1280f
        x = (x + dx * scale).coerceIn(0f, screen.widthPixels - 1f)
        y = (y + dy * scale).coerceIn(0f, screen.heightPixels - 1f)
        place.x = x.toInt()
        place.y = y.toInt()
        manager.updateViewLayout(pointer, place)
    }

    /**
     * TV apps are made for arrow keys, and often take a first touch merely as moving the focus. So click the
     * button itself if there is one here, and only touch the screen if not.
     */
    private fun clickHere() {
        if (!shown) return show(true) // do not click where nobody could see it
        val button = nodeHere { it.isClickable && it.isEnabled }
        if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        gesture(Path().apply { moveTo(x, y) }, 60)
    }

    private fun scrollHere(steps: Int) {
        if (steps == 0) return
        show(true)
        val action = if (steps > 0) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        if (nodeHere { it.isScrollable }?.performAction(action) == true) return
        val far = screen.heightPixels * .15f * minOf(abs(steps), 3) * (if (steps > 0) 1 else -1)
        gesture(Path().apply { moveTo(x, y); lineTo(x, (y + far).coerceIn(0f, screen.heightPixels - 1f)) }, 200)
    }

    private fun gesture(path: Path, durationMs: Long) {
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build(), null, null)
    }

    /** The innermost thing under the pointer that is [wanted]. */
    private fun nodeHere(wanted: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val bounds = Rect()
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            node.getBoundsInScreen(bounds)
            if (!bounds.contains(x.toInt(), y.toInt()) || !node.isVisibleToUser) return null
            for (i in node.childCount - 1 downTo 0) { // what is drawn last is on top
                node.getChild(i)?.let(::find)?.let { return it }
            }
            return node.takeIf(wanted)
        }
        // The topmost window here counts, such as the on-screen keyboard; not what lies hidden under it.
        for (window in windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.sortedByDescending { it.layer }) {
            window.getBoundsInScreen(bounds)
            if (bounds.contains(x.toInt(), y.toInt())) return window.root?.let(::find)
        }
        return rootInActiveWindow?.let(::find)
    }

    companion object {
        private const val TAG = "CursorService"

        /** All of these are set on the main thread; the volatile ones are also read elsewhere. */
        @Volatile var running: CursorService? = null
            private set
        var code: String? = null
            private set
        var onChange: (() -> Unit)? = null

        @Volatile var pairingScreenOpen = false
    }
}

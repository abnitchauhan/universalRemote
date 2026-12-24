package com.irremote.tv

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import java.io.IOException

/** Steers the pointer of the companion app on the TV at [host]. Use from the main thread. */
class CursorLink(context: Context, private val host: String, private val onState: (WifiState) -> Unit) : Pointer {
    private val identityFile = WifiSender.identityFile(context)
    private val thread = HandlerThread("pointer").apply { start() }
    private val worker = Handler(thread.looper)
    private val ui = Handler(Looper.getMainLooper())

    /** Only touched on the worker thread. */
    private var session: CursorSession? = null

    @Volatile private var closed = false

    // Movement waits here while a message is on its way, so the pointer never lags behind the finger.
    private val lock = Any()
    private var dx = 0f
    private var dy = 0f
    private var wheel = 0f
    private var flushing = false

    init {
        onState(WifiState.CONNECTING)
        worker.post {
            try {
                session = CursorSession(ClientIdentity.loadOrCreate(identityFile), host)
                report(WifiState.READY)
                worker.postDelayed(::ping, PING_MS)
            } catch (e: IOException) {
                fail(e)
            }
        }
    }

    override fun move(x: Float, y: Float) = collect { dx += x; dy += y }

    override fun scroll(steps: Float) = collect { wheel += steps }

    /** The TV app only knows whole clicks, so they happen when the button is let go. */
    override fun press(button: Int) = Unit

    override fun letGo(button: Int) = click(button)

    override fun click(button: Int) {
        worker.post {
            flush()
            use { if (button == HidReports.LEFT) it.click() else it.back() }
        }
    }

    private fun collect(update: () -> Unit) = synchronized(lock) {
        update()
        if (!flushing) {
            flushing = true
            worker.post(::flush)
        }
    }

    private fun flush() {
        val (x, y, w) = synchronized(lock) {
            flushing = false
            Triple(dx.toInt(), dy.toInt(), wheel.toInt()).also { dx -= it.first; dy -= it.second; wheel -= it.third }
        }
        if (x != 0 || y != 0) use { it.move(x, y) }
        if (w != 0) use { it.scroll(w) }
    }

    private fun ping() {
        use { it.ping() }
        if (session != null) worker.postDelayed(::ping, PING_MS)
    }

    private fun use(action: (CursorSession) -> Unit) {
        try {
            session?.let(action)
        } catch (e: IOException) {
            fail(e)
        }
    }

    private fun fail(e: IOException) {
        Log.w("CursorLink", "TV Cursor", e)
        session?.close()
        session = null
        report(if (e is NotPairedException) WifiState.NOT_PAIRED else WifiState.OFFLINE)
    }

    private fun report(state: WifiState) {
        ui.post { if (!closed) onState(state) }
    }

    fun close() {
        closed = true
        worker.post { session?.close(); session = null }
        thread.quitSafely()
    }

    private companion object {
        const val PING_MS = 5000L
    }
}

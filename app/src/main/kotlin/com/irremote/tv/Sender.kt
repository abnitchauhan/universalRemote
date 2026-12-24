package com.irremote.tv

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock

/** Delivers button presses to a TV on a background thread, since every way of sending blocks. */
abstract class Sender(threadName: String) {
    private val thread = HandlerThread(threadName).apply { start() }
    protected val worker = Handler(thread.looper)
    protected val ui = Handler(Looper.getMainLooper())

    @Volatile private var held: Any? = null

    /**
     * Gets one press of [code] ready, or returns null if that is impossible. The result sends it, and
     * returns how many milliseconds to leave until it may be repeated, or null on failure.
     */
    protected abstract fun prepare(code: String): (() -> Long?)?

    fun send(code: String) {
        post { prepare(code)?.invoke() }
    }

    /** Repeats [code] until [release]. */
    fun hold(code: String) {
        val token = Any()
        held = token
        post {
            val press = prepare(code) ?: return@post
            while (held === token) {
                val start = SystemClock.uptimeMillis()
                val period = press() ?: break
                SystemClock.sleep(maxOf(0, start + period - SystemClock.uptimeMillis()))
            }
        }
    }

    private fun post(press: Runnable) {
        worker.postAtTime(press, PRESS, SystemClock.uptimeMillis())
    }

    /** Forgets presses that are still waiting to be sent. */
    protected fun discardWaiting() = worker.removeCallbacksAndMessages(PRESS)

    fun release() {
        held = null
    }

    open fun close() {
        release()
        thread.quitSafely()
    }

    protected companion object {
        const val REPEAT_MS = 120L
        private val PRESS = Any()
    }
}

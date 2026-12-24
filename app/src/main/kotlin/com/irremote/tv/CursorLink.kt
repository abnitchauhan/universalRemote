package com.irremote.tv

import android.content.Context
import android.util.Log
import java.io.IOException

/**
 * Controls the TV at [host] through the companion app there. Codes are "tv,<button id>".
 * [onOutdated] is called if the app on the TV is too old for them. Use from the main thread.
 */
class CursorLink(
    context: Context, private val host: String, private val onOutdated: () -> Unit,
    private val onState: (WifiState) -> Unit,
) : Sender("cursor") {
    private val app = context.applicationContext

    /** Only touched on the worker thread. */
    private var session: CursorSession? = null

    @Volatile private var closed = false

    init {
        onState(WifiState.CONNECTING)
        worker.post {
            try {
                session = CursorSession(WifiSender.identity(app), host)
                report(WifiState.READY)
                worker.postDelayed(::ping, PING_MS)
            } catch (e: IOException) {
                fail(e)
            }
        }
    }

    override fun prepare(code: String): (() -> Long?)? {
        if ((session ?: return null).version < 2) {
            ui.post { if (!closed) onOutdated() }
            return null
        }
        return {
            use { it.key(code.removePrefix("tv,")) }
            if (session == null) null else REPEAT_MS
        }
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

    override fun close() {
        closed = true
        worker.post { session?.close(); session = null }
        super.close()
    }

    companion object {
        private const val PING_MS = 5000L

        /** Buttons that the app on the TV can act out. */
        val KEYS: Map<String, String> = listOf(
            "power", "mute", "vol_up", "vol_down", "up", "down", "left", "right", "ok", "back", "home", "settings",
            "rewind", "play_pause", "stop", "forward", "netflix", "youtube", "prime", "disney",
        ).associateWith { "tv,$it" }
    }
}

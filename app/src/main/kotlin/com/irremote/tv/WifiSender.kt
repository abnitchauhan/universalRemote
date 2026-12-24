package com.irremote.tv

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

enum class WifiState { CONNECTING, READY, OFFLINE, NOT_PAIRED }

/** Sends key presses to an Android TV on the local network, reconnecting when needed. */
class WifiSender(context: Context, private val host: String, private val onState: (WifiState) -> Unit) : Sender("wifi") {
    private val app = context.applicationContext
    private var session: AndroidTvSession? = null

    @Volatile private var closed = false

    init {
        worker.post { connect() }
    }

    override fun prepare(code: String): (() -> Long?)? {
        if (connect() == null) return null
        return {
            try {
                session?.send(code)
                REPEAT_MS
            } catch (e: IOException) {
                Log.w("WifiSender", "Send failed", e)
                drop()
                null
            }
        }
    }

    private fun connect(): AndroidTvSession? {
        session?.let { return it }
        if (closed) return null
        report(WifiState.CONNECTING)
        try {
            lateinit var opened: AndroidTvSession
            opened = AndroidTvSession(identity(app), host) {
                worker.post { if (session === opened) drop() }
            }
            session = opened
            report(WifiState.READY)
        } catch (e: IOException) {
            Log.w("WifiSender", "Cannot connect", e)
            discardWaiting() // presses made meanwhile are stale
            report(if (e is NotPairedException) WifiState.NOT_PAIRED else WifiState.OFFLINE)
        }
        return session
    }

    /** Forgets a dead connection and tries a new one shortly after. */
    private fun drop() {
        session?.close()
        session = null
        if (closed) return
        report(WifiState.CONNECTING)
        worker.postDelayed({ connect() }, 1000)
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
        /** Not backed up: a pairing belongs to this phone. */
        fun identityFile(context: Context) = File(context.noBackupFilesDir, "wifi_identity")

        /** This phone as the TVs know it. Call off the main thread. */
        fun identity(context: Context) = ClientIdentity.loadOrCreate(identityFile(context)).apply { newSocket = { LocalNetwork.socket(context) } }

        /** Buttons every Android TV understands. */
        val KEYS: Map<String, String> = mapOf(
            "power" to 26, "input" to 178, "mute" to 164, "vol_up" to 24, "vol_down" to 25, "ch_up" to 166, "ch_down" to 167,
            "up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "back" to 4, "home" to 3, "menu" to 82,
            "settings" to 176, "info" to 165, "guide" to 172, "rewind" to 89, "play_pause" to 85, "stop" to 86, "forward" to 90,
            "red" to 183, "green" to 184, "yellow" to 185, "blue" to 186, "subtitle" to 175, "prev_ch" to 229,
        ).mapValues { "key,${it.value}" } + (0..9).associate { "num_$it" to "key,${7 + it}" } + mapOf(
            "netflix" to "link,netflix://", "youtube" to "link,https://www.youtube.com",
            "prime" to "link,https://app.primevideo.com", "disney" to "link,https://www.disneyplus.com",
        )
    }
}

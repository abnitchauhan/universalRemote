package com.irremote.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address

/** An Android TV on the network: [service] is the name it advertises (empty if typed in by hand). */
data class WifiTv(val service: String, val host: String)

/** Looks for TVs on the local network. Create, start, stop and be called back on the main thread. */
class TvDiscovery(context: Context, private val type: String = ANDROID_TV, private val onFound: (WifiTv) -> Unit) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val ui = Handler(Looper.getMainLooper())
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    /** Without this, many phones ignore what TVs send to everyone. */
    private val multicast = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
        ?.createMulticastLock("tv-search")?.apply { setReferenceCounted(false) }
    private var running = false

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) { ui.post { waiting += info; resolveNext() } }
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) { ui.post { if (running) multicast?.release(); running = false } }
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
    }

    fun start() {
        if (running || nsd == null) return
        running = true
        multicast?.acquire()
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stop() {
        if (!running) return
        running = false
        waiting.clear()
        multicast?.release()
        try { nsd?.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) {} // it never got going
    }

    /** Android resolves only one service at a time. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (!running || resolving) return
        val next = waiting.removeFirstOrNull() ?: return
        resolving = true
        nsd?.resolveService(next, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) = done(address(info)?.let { WifiTv(info.serviceName, it) })
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = done(null)
        })
    }

    /** Plain IPv4 if there is one: other addresses often do not work across a router. */
    @Suppress("DEPRECATION")
    private fun address(info: NsdServiceInfo): String? {
        val all = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else emptyList()
        return (all.firstOrNull { it is Inet4Address } ?: info.host)?.hostAddress
    }

    private fun done(tv: WifiTv?) {
        ui.post {
            resolving = false
            if (running && tv != null) onFound(tv)
            resolveNext()
        }
    }

    companion object {
        const val ANDROID_TV = "_androidtvremote2._tcp"
    }
}

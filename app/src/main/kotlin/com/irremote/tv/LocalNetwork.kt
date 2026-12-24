package com.irremote.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Reaching devices on the Wi-Fi network, and saying why it did not work. */
object LocalNetwork {
    private val HOME_INTERFACES = listOf("wlan", "swlan", "ap", "softap", "eth") // also the phone's own hotspot

    /** Ports by which other makes of smart TV can be told. */
    private val OTHER_TVS = mapOf(8001 to "Samsung", 8002 to "Samsung", 3000 to "LG", 3001 to "LG", 8060 to "Roku", 7345 to "Vizio")

    /**
     * A socket that uses the Wi-Fi. Android would otherwise prefer mobile data when the Wi-Fi has no internet
     * access, or a VPN when there is one, and neither leads to the TV.
     */
    @Suppress("DEPRECATION") // the replacement only reports networks later on
    fun socket(context: Context): Socket {
        val socket = Socket()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return socket
        val wifi = manager.allNetworks.firstOrNull { network ->
            val c = manager.getNetworkCapabilities(network)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        try { wifi?.bindSocket(socket) } catch (_: IOException) {} // a strict VPN forbids it; the usual way may still work
        return socket
    }

    /** The phone's own addresses on local networks. */
    private fun ownAddresses(): List<Inet4Address> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { n -> HOME_INTERFACES.any { n.name.startsWith(it) } && n.isUp }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
    } catch (_: IOException) {
        emptyList()
    }

    /** Tries every address near the phone's own, for networks that swallow the usual search. Blocks for a few seconds. */
    fun scan(context: Context, port: Int): List<String> = ownAddresses().flatMap { own ->
        val prefix = own.hostAddress!!.substringBeforeLast('.')
        val hosts = (1..254).map { "$prefix.$it" }.filter { it != own.hostAddress }
        val open = parallel(hosts) { opens(context, it, port, 1000) }
        hosts.filterIndexed { i, _ -> open[i] }
    }

    /** What to tell the user after [error] with the TV at [host]. Blocks for a second. */
    fun explain(context: Context, host: String, error: IOException, cursor: Boolean): String {
        val details = context.getString(R.string.details, "${(error.cause ?: error).javaClass.simpleName}: ${(error.cause ?: error).message}")
        val text = when {
            error is UnreachableException && error.cause is UnknownHostException -> context.getString(R.string.bad_address, host)
            error !is UnreachableException -> context.getString(R.string.pair_failed)
            else -> {
                val ports = OTHER_TVS.keys.toList()
                val make = parallel(ports) { opens(context, host, it, 1000) }.indexOf(true).let { if (it < 0) null else OTHER_TVS[ports[it]] }
                when {
                    make != null -> context.getString(R.string.other_tv, host, make)
                    cursor && error.refused -> context.getString(R.string.cursor_failed)
                    error.refused -> context.getString(R.string.not_android_tv, host)
                    ownAddresses().isEmpty() -> context.getString(R.string.no_wifi)
                    else -> context.getString(R.string.no_answer, host)
                }
            }
        }
        return "$text\n\n$details"
    }

    private fun opens(context: Context, host: String, port: Int, timeoutMs: Int) = try {
        socket(context).use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    } catch (_: IOException) {
        false
    }

    private fun <T, R> parallel(items: List<T>, task: (T) -> R): List<R> {
        val pool = Executors.newFixedThreadPool(minOf(items.size, 64))
        try {
            return pool.invokeAll(items.map { Callable { task(it) } }).map { it.get() }
        } finally {
            pool.shutdown()
        }
    }
}

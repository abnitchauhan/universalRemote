package com.irremote.tv

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** How the phone controls a TV through the companion app there: a pointer, keys and text. */
object CursorProtocol {
    const val SERVICE_TYPE = "_tvremotecursor._tcp"
    const val PAIRING_PORT = 6477
    const val CONTROL_PORT = 6478

    internal const val MOVE = 1
    internal const val CLICK = 2
    internal const val BACK = 3
    internal const val SCROLL = 4
    internal const val PING = 5
    internal const val WELCOME = 6
    internal const val UNKNOWN_PHONE = 7
    internal const val KEY = 8
    internal const val TEXT = 9

    /** Since version 2 the TV app also takes keys and text. */
    const val VERSION = 2
}

/** The phone's side. Every call may block; use from one thread. */
class CursorSession(identity: ClientIdentity, host: String, port: Int = CursorProtocol.CONTROL_PORT) : Closeable {
    private val socket = identity.connect(host, port, readTimeoutMs = 6000)

    /** The [CursorProtocol.VERSION] of the app on the TV. */
    val version: Int

    init {
        try {
            val welcome = ProtoMessage.readFrame(socket.inputStream)
            version = welcome.message(CursorProtocol.WELCOME).int(1)
            if (CursorProtocol.WELCOME !in welcome) throw NotPairedException(IOException("Unknown to the TV"))
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** In steps of 1/1280 of the screen's width. */
    fun move(dx: Int, dy: Int) = write { message(CursorProtocol.MOVE) { int(1, dx); int(2, dy) } }

    /** Positive [steps] show what is further up. */
    fun scroll(steps: Int) = write { message(CursorProtocol.SCROLL) { int(1, steps) } }

    fun click() = write { message(CursorProtocol.CLICK) }

    fun back() = write { message(CursorProtocol.BACK) }

    /** Presses the button with this [id], such as "vol_up". */
    fun key(id: String) = write { message(CursorProtocol.KEY) { string(1, id) } }

    /** Types into the text field that has the focus. */
    fun text(text: String) = write { message(CursorProtocol.TEXT) { string(1, text) } }

    /** Throws if the TV has gone. To be called every few seconds, or the TV hides the pointer. */
    fun ping() {
        write { message(CursorProtocol.PING) }
        ProtoMessage.readFrame(socket.inputStream)
    }

    override fun close() = try { socket.close() } catch (_: IOException) {}

    private fun write(build: ProtoWriter.() -> Unit) {
        socket.outputStream.write(ProtoWriter().apply(build).toFrame())
        socket.outputStream.flush()
    }
}

/** The TV's side: pairs phones with a code on the screen, and obeys only those. */
class CursorServer(private val identity: ClientIdentity, private val pairedFile: File, private val listener: Listener) : Closeable {
    /** Called on background threads. */
    interface Listener {
        /** Whether the pairing screen is open; at other times nobody can pair. */
        fun mayPair(): Boolean
        fun showCode(code: String?)
        fun connected(on: Boolean)
        fun move(dx: Int, dy: Int)
        fun scroll(steps: Int)
        fun click()
        fun back()
        fun key(id: String)
        fun text(text: String)
    }

    private val threads = Executors.newCachedThreadPool { Thread(it, "cursor").apply { isDaemon = true } }
    private val servers = ArrayList<ServerSocket>()
    private val paired = HashSet<String>()

    @Volatile private var closed = false
    private var active: SSLSocket? = null

    fun start() {
        if (pairedFile.exists()) paired += pairedFile.readLines()
        try {
            serve(CursorProtocol.PAIRING_PORT, ::pair)
            serve(CursorProtocol.CONTROL_PORT, ::control)
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun serve(port: Int, talk: (SSLSocket) -> Unit) {
        val server = identity.serverSocketFactory().createServerSocket() as SSLServerSocket
        servers += server
        server.needClientAuth = true
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
        threads.execute {
            while (!closed) {
                val socket = try { server.accept() as SSLSocket } catch (_: IOException) { continue }
                threads.execute {
                    try {
                        socket.use { it.soTimeout = 15000; it.startHandshake(); talk(it) }
                    } catch (_: IOException) { // The phone went away or talks nonsense.
                    }
                }
            }
        }
    }

    private fun pair(socket: SSLSocket) {
        if (!listener.mayPair()) return
        val phone = socket.session.peerCertificates[0]
        fun expect(field: Int) = ProtoMessage.readFrame(socket.inputStream).also { if (field !in it) throw IOException("Expected $field") }
        fun reply(field: Int) = socket.send { int(1, 2); int(2, 200); message(field) }
        expect(10); reply(11)
        expect(20); reply(20)
        expect(30)
        val nonce = ByteArray(2).also { SecureRandom().nextBytes(it) }
        val secret = AndroidTvPairing.hash(nonce, phone, identity.certificate)
        listener.showCode(byteArrayOf(secret[0], nonce[0], nonce[1]).joinToString("") { "%02X".format(it) })
        try {
            reply(31)
            socket.soTimeout = 120_000 // time to type it in
            val answer = expect(40).message(40).bytes(1)
            // One attempt per code: a wrong answer ends the connection, and the next one gets a new code.
            if (!MessageDigest.isEqual(answer, secret) || !listener.mayPair()) return socket.send { int(1, 2); int(2, 402) }
            remember(phone)
            reply(41)
        } finally {
            listener.showCode(null)
        }
    }

    @Synchronized private fun remember(phone: Certificate) {
        paired += fingerprint(phone)
        pairedFile.writeText(paired.joinToString("\n"))
    }

    @Synchronized private fun knows(phone: Certificate) = fingerprint(phone) in paired

    private fun fingerprint(c: Certificate) =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02x".format(it) }

    private fun control(socket: SSLSocket) {
        if (!knows(socket.session.peerCertificates[0])) return socket.send { message(CursorProtocol.UNKNOWN_PHONE) }
        // The phone that came last has the pointer.
        synchronized(this) { active.also { active = socket } }?.let { try { it.close() } catch (_: IOException) {} }
        listener.connected(true)
        try {
            socket.send { message(CursorProtocol.WELCOME) { int(1, CursorProtocol.VERSION) } }
            while (true) {
                val m = ProtoMessage.readFrame(socket.inputStream)
                when {
                    CursorProtocol.MOVE in m -> m.message(CursorProtocol.MOVE).let { listener.move(it.int(1), it.int(2)) }
                    CursorProtocol.SCROLL in m -> listener.scroll(m.message(CursorProtocol.SCROLL).int(1))
                    CursorProtocol.CLICK in m -> listener.click()
                    CursorProtocol.BACK in m -> listener.back()
                    CursorProtocol.KEY in m -> listener.key(String(m.message(CursorProtocol.KEY).bytes(1)))
                    CursorProtocol.TEXT in m -> listener.text(String(m.message(CursorProtocol.TEXT).bytes(1)))
                    CursorProtocol.PING in m -> socket.send { message(CursorProtocol.PING) }
                }
            }
        } finally {
            val last = synchronized(this) { (active === socket).also { if (it) active = null } }
            if (last) listener.connected(false)
        }
    }

    private fun SSLSocket.send(build: ProtoWriter.() -> Unit) {
        outputStream.write(ProtoWriter().apply(build).toFrame())
        outputStream.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        servers.forEach { try { it.close() } catch (_: IOException) {} }
        val socket = synchronized(this) { active }
        threads.execute { try { socket?.close() } catch (_: IOException) {} }
        threads.shutdown()
    }
}

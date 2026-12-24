package com.irremote.tv

import java.io.Closeable
import java.io.IOException
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** An Android TV on localhost that pairs, then records what it is told in [received]. */
class FakeTv : Closeable {
    val received = LinkedBlockingQueue<String>()
    val paired: MutableSet<Certificate> = Collections.synchronizedSet(HashSet())

    @Volatile var code = ""

    /** Whether a text field has the focus when the phone connects. */
    @Volatile var textField = false

    private val identity = ClientIdentity.create()
    private val servers = listOf(serve(6467, false, ::pair), serve(6466, true, ::control))

    private fun serve(port: Int, onlyPaired: Boolean, talk: (SSLSocket) -> Unit): SSLServerSocket {
        val store = java.security.KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("tv", identity.key, CharArray(0), arrayOf(identity.certificate))
        }
        val keys = KeyManagerFactory.getInstance("SunX509").apply { init(store, CharArray(0)) }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String?) {
                if (onlyPaired && chain[0] !in paired) throw java.security.cert.CertificateException("Unknown phone")
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String?) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trust), null) }
        val server = context.serverSocketFactory.createServerSocket(port) as SSLServerSocket
        server.needClientAuth = true
        Thread {
            while (!server.isClosed) try {
                (server.accept() as SSLSocket).use(talk)
            } catch (_: IOException) {
            }
        }.apply { isDaemon = true }.start()
        return server
    }

    private fun SSLSocket.send(build: ProtoWriter.() -> Unit) = outputStream.write(ProtoWriter().apply(build).toFrame())

    private fun pair(s: SSLSocket) {
        val phone = s.session.peerCertificates[0]
        for (reply in listOf(11, 20, 31)) {
            ProtoMessage.readFrame(s.inputStream)
            // Any code whose first byte fits the hash is valid: search for one ending in 1234.
            if (reply == 31) code = (0..255).map { "%02X1234".format(it) }.first { AndroidTvPairing.secret(it, phone, identity.certificate) != null }
            s.send { int(1, 2); int(2, 200); message(reply) }
        }
        ProtoMessage.readFrame(s.inputStream)
        paired += phone
        s.send { int(1, 2); int(2, 200); message(41) }
    }

    private fun control(s: SSLSocket) {
        s.send { message(1) { int(1, 639) } }
        ProtoMessage.readFrame(s.inputStream)
        s.send { message(40) { int(1, 1) } }
        if (textField) s.send { message(20) { message(1) { int(1, 7) }; message(2) { int(1, 9) } } }
        while (true) {
            val m = ProtoMessage.readFrame(s.inputStream)
            if (10 in m) received += "key ${m.message(10).int(1)}"
            if (21 in m) m.message(21).let {
                received += "text ${it.int(1)} ${it.int(2)} " + String(it.message(3).message(2).bytes(3))
            }
            if (90 in m) received += "link " + String(m.message(90).bytes(1))
        }
    }

    override fun close() = servers.forEach { it.close() }
}

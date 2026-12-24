package com.irremote.tv

import android.annotation.SuppressLint
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** No connection at all: nobody there, or nobody listening, in which case it was [refused]. */
class UnreachableException(cause: IOException) : IOException(cause) {
    val refused = cause.message.orEmpty().let { "ECONNREFUSED" in it || "refused" in it }
}

/** The key and self-signed certificate by which a paired TV recognises this phone, and the other way round. */
class ClientIdentity(val key: PrivateKey, val certificate: X509Certificate) {
    /** Makes the unconnected sockets, for choosing the network they use. */
    var newSocket: () -> Socket = ::Socket

    fun connect(host: String, port: Int, readTimeoutMs: Int): SSLSocket {
        val context = context()
        val plain = newSocket()
        try {
            try {
                val address = InetSocketAddress(host, port)
                if (address.isUnresolved) throw UnknownHostException(host)
                plain.connect(address, CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                throw UnreachableException(e)
            }
            plain.soTimeout = readTimeoutMs
            plain.tcpNoDelay = true
            val socket = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            socket.startHandshake()
            return socket
        } catch (e: IOException) {
            plain.close()
            throw e
        }
    }

    /** For the TV's side, which must itself check who has connected. */
    fun serverSocketFactory(): SSLServerSocketFactory = context().serverSocketFactory

    private fun context() = SSLContext.getInstance("TLS").apply { init(arrayOf(AlwaysThisKey()), arrayOf(AnyCertificate), null) }

    /** The default key manager may withhold a self-signed certificate that no listed authority issued. */
    private inner class AlwaysThisKey : X509ExtendedKeyManager() {
        override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
        override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?) = ALIAS
        override fun getServerAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
    }

    /** TVs use self-signed certificates, so there is no authority to check; the code on screen confirms the TV. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val ALIAS = "remote"
        private const val CONNECT_TIMEOUT_MS = 4000

        /** Creating a key can take a second or two: call off the main thread. */
        @Synchronized
        fun loadOrCreate(file: File): ClientIdentity {
            try {
                if (file.exists()) return DataInputStream(file.inputStream().buffered()).use {
                    ClientIdentity(
                        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(it.block())), certificate(it.block())
                    )
                }
            } catch (_: Exception) { // Unreadable: start afresh; the TV will ask to pair again.
            }
            return create().also { id ->
                val temp = File(file.path + ".tmp")
                DataOutputStream(temp.outputStream().buffered()).use { out ->
                    for (part in listOf(id.key.encoded, id.certificate.encoded)) { out.writeInt(part.size); out.write(part) }
                }
                if (!temp.renameTo(file)) throw IOException("Cannot store the pairing key")
            }
        }

        private fun DataInputStream.block() = ByteArray(readInt()).also { readFully(it) }

        private fun certificate(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        /** Android has no public API to create a certificate from an ordinary key, so write the X.509 structure directly. */
        fun create(): ClientIdentity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val sha256WithRsa = seq(oid(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B), der(0x05))
            val host = "ir-tv-remote".toByteArray()
            val name = seq(der(0x31, seq(oid(0x55, 0x04, 0x03), der(0x0C, host))))
            val extensions = seq(
                seq(oid(0x55, 0x1D, 0x13), der(0x04, seq(der(0x01, byteArrayOf(-1)), integer(0)))), // CA, path length 0
                seq(oid(0x55, 0x1D, 0x11), der(0x04, seq(der(0x82, host)))), // alternative name
            )
            val body = seq(
                der(0xA0, integer(2)), // version 3
                integer(System.currentTimeMillis()),
                sha256WithRsa,
                name,
                seq(der(0x17, "200101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray())),
                name,
                pair.public.encoded,
                der(0xA3, extensions),
            )
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(body); sign() }
            return ClientIdentity(pair.private, certificate(seq(body, sha256WithRsa, der(0x03, byteArrayOf(0) + signature))))
        }

        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val content = parts.fold(ByteArray(0)) { a, b -> a + b }
            val n = content.size
            val length = when {
                n < 0x80 -> byteArrayOf(n.toByte())
                n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
                else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
            }
            return byteArrayOf(tag.toByte()) + length + content
        }

        private fun seq(vararg parts: ByteArray) = der(0x30, *parts)
        private fun oid(vararg bytes: Int) = der(0x06, ByteArray(bytes.size) { bytes[it].toByte() })
        private fun integer(value: Long) = der(0x02, BigInteger.valueOf(value).toByteArray())
    }
}

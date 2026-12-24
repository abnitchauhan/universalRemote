package com.irremote.tv

import java.io.Closeable
import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** The TV does not know this phone (any more). */
class NotPairedException(cause: Throwable) : IOException(cause)

/** First contact: the TV shows a six-character code that the user types in. All calls block. */
class AndroidTvPairing(private val identity: ClientIdentity, host: String, port: Int = 6467) : Closeable {
    private val socket: SSLSocket = identity.connect(host, port, readTimeoutMs = 15000)

    /** Returns once the TV is showing its code. */
    fun start(phoneName: String) {
        send { message(PAIRING_REQUEST) { string(1, "atvremote"); string(2, phoneName) } }
        expect(PAIRING_REQUEST_ACK)
        send { message(OPTIONS) { message(1) { hexCode() }; int(3, ROLE_INPUT) } }
        expect(OPTIONS)
        send { message(CONFIGURATION) { message(1) { hexCode() }; int(2, ROLE_INPUT) } }
        expect(CONFIGURATION_ACK)
    }

    /** False if [code] is mistyped, which can be told locally, so the user may simply try again. */
    fun finish(code: String): Boolean {
        val secret = secret(code, identity.certificate, socket.session.peerCertificates[0]) ?: return false
        send { message(SECRET) { bytes(1, secret) } }
        expect(SECRET_ACK)
        return true
    }

    override fun close() = socket.close()

    private fun send(build: ProtoWriter.() -> Unit) {
        socket.outputStream.write(ProtoWriter().int(1, 2).int(2, STATUS_OK).apply(build).toFrame())
        socket.outputStream.flush()
    }

    private fun expect(field: Int) {
        val reply = ProtoMessage.readFrame(socket.inputStream)
        if (reply.int(2) != STATUS_OK || field !in reply) throw IOException("TV refused pairing: status ${reply.int(2)}")
    }

    private fun ProtoWriter.hexCode() { int(1, 3); int(2, 6) }

    companion object {
        private const val STATUS_OK = 200
        private const val ROLE_INPUT = 1
        private const val PAIRING_REQUEST = 10
        private const val PAIRING_REQUEST_ACK = 11
        private const val OPTIONS = 20
        private const val CONFIGURATION = 30
        private const val CONFIGURATION_ACK = 31
        private const val SECRET = 40
        private const val SECRET_ACK = 41

        /**
         * Hash over both public keys and the last four characters of [code]; its first byte must equal the
         * first two characters. Null if it does not. An impostor between phone and TV would change the keys.
         */
        fun secret(code: String, client: Certificate, server: Certificate): ByteArray? {
            if (!code.matches(Regex("[0-9A-Fa-f]{6}"))) return null
            val bytes = code.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return hash(bytes.copyOfRange(1, 3), client, server).takeIf { it[0] == bytes[0] }
        }

        internal fun hash(nonce: ByteArray, client: Certificate, server: Certificate): ByteArray {
            val hash = MessageDigest.getInstance("SHA-256")
            for (certificate in listOf(client, server)) {
                val key = certificate.publicKey as? RSAPublicKey ?: throw IOException("Unexpected TV key type")
                hash.update(key.modulus.unsigned())
                hash.update(key.publicExponent.unsigned())
            }
            hash.update(nonce)
            return hash.digest()
        }

        private fun BigInteger.unsigned() = toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
    }
}

/** A session with a paired TV. The constructor blocks until the TV accepts key presses. */
class AndroidTvSession(identity: ClientIdentity, host: String, port: Int = 6466, private val onLost: () -> Unit) : Closeable {
    // The TV pings every five seconds, so a long silence means it is gone.
    private val socket: SSLSocket = asPairing { identity.connect(host, port, readTimeoutMs = 16000) }
    private val ready = CountDownLatch(1)

    @Volatile private var started = false
    @Volatile private var closed = false
    @Volatile private var failure: IOException? = null

    // The TV numbers its text fields; typed text must quote the numbers it last announced.
    @Volatile private var imeCounter = 0
    @Volatile private var fieldCounter = 0
    @Volatile private var fieldKnown = false

    init {
        Thread(::read, "tv-reader").apply { isDaemon = true }.start()
        val inTime = ready.await(10, TimeUnit.SECONDS)
        if (!started) {
            close()
            asPairing { throw failure ?: IOException(if (inTime) "Connection closed" else "TV did not answer") }
        }
    }

    /** [code] is "key,<Android key code>", "link,<address that opens an app>" or "text,<text to type>". */
    fun send(code: String) {
        val (kind, value) = code.split(',', limit = 2)
        when (kind) {
            "key" -> write { message(KEY_INJECT) { int(1, value.toInt()); int(2, SHORT_PRESS) } }
            "link" -> write { message(APP_LINK) { string(1, value) } }
            "text" -> if (fieldKnown) insert(value) else keyCodes(value).forEach { send("key,$it") }
            else -> throw IllegalArgumentException("Not a Wi-Fi code: $code")
        }
    }

    /** Puts [text] at the cursor of the text field that has the focus on the TV. */
    private fun insert(text: String) = write {
        message(IME_BATCH_EDIT) {
            int(1, imeCounter)
            int(2, fieldCounter)
            message(3) {
                int(1, 1)
                message(2) { int(1, text.length); int(2, text.length); string(3, text) }
            }
        }
    }

    override fun close() {
        closed = true
        try { socket.close() } catch (_: IOException) {}
    }

    @Synchronized
    private fun write(build: ProtoWriter.() -> Unit) {
        socket.outputStream.write(ProtoWriter().apply(build).toFrame())
        socket.outputStream.flush()
    }

    private fun read() {
        var features = FEATURES
        try {
            while (true) {
                val message = ProtoMessage.readFrame(socket.inputStream)
                when {
                    CONFIGURE in message -> {
                        features = features and message.message(CONFIGURE).int(1)
                        write {
                            message(CONFIGURE) {
                                int(1, features)
                                message(2) { int(3, 1); string(4, "1"); string(5, "atvremote"); string(6, "1.0.0") }
                            }
                        }
                    }
                    SET_ACTIVE in message -> write { message(SET_ACTIVE) { int(1, features) } }
                    PING_REQUEST in message -> write { message(PING_RESPONSE) { int(1, message.message(PING_REQUEST).int(1)) } }
                    IME_KEY_INJECT in message -> {
                        val m = message.message(IME_KEY_INJECT)
                        imeCounter = m.message(1).int(1)
                        fieldCounter = m.message(2).int(1)
                        if (2 in m) fieldKnown = true
                    }
                    IME_SHOW_REQUEST in message -> {
                        val m = message.message(IME_SHOW_REQUEST)
                        if (2 in m) { fieldCounter = m.message(2).int(1); fieldKnown = true }
                    }
                    IME_BATCH_EDIT in message -> {
                        val m = message.message(IME_BATCH_EDIT)
                        if (imeCounter == 0) imeCounter = m.int(1)
                        if (fieldCounter == 0) fieldCounter = m.int(2)
                        fieldKnown = true
                    }
                    START in message -> { started = true; ready.countDown() }
                }
            }
        } catch (e: IOException) {
            failure = e
        }
        try { socket.close() } catch (_: IOException) {}
        ready.countDown()
        if (started && !closed) onLost()
    }

    companion object {
        /** Android key codes for what can be typed without shift; capitals become small letters. */
        fun keyCodes(text: String): List<Int> = text.lowercase().mapNotNull { c ->
            when (c) {
                in 'a'..'z' -> 29 + (c - 'a')
                in '0'..'9' -> 7 + (c - '0')
                else -> SYMBOLS[c]
            }
        }

        private val SYMBOLS = mapOf(
            ' ' to 62, ',' to 55, '.' to 56, '-' to 69, '=' to 70, '[' to 71, ']' to 72, '\\' to 73, ';' to 74,
            '\'' to 75, '/' to 76, '@' to 77, '+' to 81, '*' to 17, '#' to 18, '`' to 68, '\n' to 66,
        )

        private const val CONFIGURE = 1
        private const val SET_ACTIVE = 2
        private const val PING_REQUEST = 8
        private const val PING_RESPONSE = 9
        private const val KEY_INJECT = 10
        private const val IME_KEY_INJECT = 20
        private const val IME_BATCH_EDIT = 21
        private const val IME_SHOW_REQUEST = 22
        private const val START = 40
        private const val APP_LINK = 90
        private const val SHORT_PRESS = 3
        private const val FEATURES = 1 or 2 or 4 or 32 or 64 or 512 // ping, keys, text input, power, volume, app links

        /** With TLS 1.3 an unknown phone is only turned away at the first read, not during the handshake. */
        private fun <T> asPairing(block: () -> T): T = try {
            block()
        } catch (e: SSLException) {
            throw NotPairedException(e)
        }
    }
}

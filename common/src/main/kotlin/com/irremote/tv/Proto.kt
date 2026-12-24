package com.irremote.tv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Just enough of the protobuf wire format for the handful of messages an Android TV exchanges. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun int(field: Int, value: Int) = apply { varint(field shl 3); varint(value) }

    fun bytes(field: Int, value: ByteArray) = apply { varint(field shl 3 or 2); varint(value.size); out.write(value) }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray())

    fun message(field: Int, build: ProtoWriter.() -> Unit = {}) = bytes(field, ProtoWriter().apply(build).toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()

    /** The message preceded by its length, as it goes over the socket. */
    fun toFrame(): ByteArray {
        val body = toByteArray()
        return ProtoWriter().apply { varint(body.size); out.write(body) }.toByteArray()
    }

    private fun varint(value: Int) {
        var v = value
        while (v and 0x7F.inv() != 0) {
            out.write(v and 0x7F or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }
}

class ProtoMessage private constructor(private val fields: Map<Int, Any>) {
    operator fun contains(field: Int) = field in fields

    fun int(field: Int): Int = (fields[field] as? Long ?: 0L).toInt()

    fun bytes(field: Int): ByteArray = fields[field] as? ByteArray ?: ByteArray(0)

    fun message(field: Int): ProtoMessage = parse(bytes(field))

    companion object {
        private const val MAX_FRAME = 1 shl 20

        fun readFrame(input: InputStream): ProtoMessage {
            val size = varint(input)
            if (size !in 0..MAX_FRAME) throw IOException("Bad message length $size")
            return parse(readFully(input, size.toInt()))
        }

        fun parse(data: ByteArray): ProtoMessage {
            val input = data.inputStream()
            val fields = HashMap<Int, Any>()
            while (input.available() > 0) {
                val tag = varint(input).toInt()
                when (tag and 7) {
                    0 -> fields[tag ushr 3] = varint(input)
                    1 -> readFully(input, 8)
                    2 -> {
                        val size = varint(input)
                        if (size !in 0..input.available()) throw IOException("Truncated message")
                        fields[tag ushr 3] = readFully(input, size.toInt())
                    }
                    5 -> readFully(input, 4)
                    else -> throw IOException("Unknown wire type in tag $tag")
                }
            }
            return ProtoMessage(fields)
        }

        private fun varint(input: InputStream): Long {
            var result = 0L
            for (shift in 0 until 64 step 7) {
                val b = input.read()
                if (b < 0) throw EOFException()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
            }
            throw IOException("Bad varint")
        }

        private fun readFully(input: InputStream, size: Int): ByteArray {
            val data = ByteArray(size)
            var done = 0
            while (done < size) {
                val n = input.read(data, done, size - done)
                if (n < 0) throw EOFException()
                done += n
            }
            return data
        }
    }
}

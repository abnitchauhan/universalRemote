package com.irremote.tv

/** One transmission: carrier in Hz and alternating mark/space durations in microseconds. */
class IrSignal(val carrierHz: Int, val pattern: IntArray)

/**
 * Turns a code string from codes.json into an [IrSignal].
 *
 * Format: "PROTOCOL,addressHex,commandHex" or "raw,carrierHz,us us us ...".
 */
object IrEncoder {
    /** [toggle] must flip between separate key presses; RC5/RC6 TVs use it to tell a press from a hold. */
    fun encode(code: String, toggle: Boolean): IrSignal {
        val (protocol, second, third) = code.split(',', limit = 3)
        if (protocol == "raw") {
            return signal(second.toInt(), third.split(' ').map { it.toInt() })
        }
        val address = second.toLong(16)
        val command = third.toLong(16)
        return when (protocol) {
            "NEC" -> nec(byteAndInverse(address) or (byteAndInverse(command) shl 16), 32)
            "NECext" -> nec((address and 0xFFFF) or ((command and 0xFFFF) shl 16), 32)
            "NEC42" -> nec(
                (address and 0x1FFF) or ((address.inv() and 0x1FFF) shl 13) or (byteAndInverse(command) shl 26), 42
            )
            "Samsung32" -> {
                val a = address and 0xFF
                signal(38000, pulseDistance(4500, 4500, 550, 550, 1650, a or (a shl 8) or (byteAndInverse(command) shl 16), 32))
            }
            "Pioneer" -> {
                val frame = pulseDistance(8500, 4225, 500, 500, 1500, byteAndInverse(address) or (byteAndInverse(command) shl 16), 32)
                signal(40000, frame + 26000 + frame)
            }
            "RCA" -> {
                val data = (address and 0xF) or ((command and 0xFF) shl 4) or
                    ((address.inv() and 0xF) shl 12) or ((command.inv() and 0xFF) shl 16)
                signal(38000, pulseDistance(4000, 4000, 500, 1000, 2000, data, 24))
            }
            "Kaseikyo" -> signal(38000, pulseDistance(3456, 1728, 432, 432, 1296, kaseikyo(address, command), 48))
            "SIRC" -> sirc(address and 0x1F, command, 12)
            "SIRC15" -> sirc(address and 0xFF, command, 15)
            "SIRC20" -> sirc(address and 0x1FFF, command, 20)
            "RC5" -> rc5(address, command, secondStartBit = 1, toggle)
            "RC5X" -> rc5(address, command, secondStartBit = 0, toggle)
            "RC6" -> rc6(address, command, toggle)
            else -> throw IllegalArgumentException("Unknown protocol $protocol")
        }
    }

    private fun byteAndInverse(v: Long) = (v and 0xFF) or ((v.inv() and 0xFF) shl 8)

    private fun nec(data: Long, bits: Int) = signal(38000, pulseDistance(9000, 4500, 560, 560, 1690, data, bits))

    /** Bits are sent least significant first; the length of the space carries the value. */
    private fun pulseDistance(
        leadMark: Int, leadSpace: Int, mark: Int, space0: Int, space1: Int, data: Long, bits: Int,
    ): List<Int> = buildList {
        add(leadMark); add(leadSpace)
        for (i in 0 until bits) {
            add(mark); add(if (data shr i and 1L == 1L) space1 else space0)
        }
        add(mark)
    }

    private fun kaseikyo(address: Long, command: Long): Long {
        val vendor = address shr 8 and 0xFFFF
        val parity = (vendor and 0xFF) xor (vendor shr 8)
        val b2 = ((parity xor (parity shr 4)) and 0xF) or ((address shr 4 and 0xF) shl 4)
        val b3 = (address and 0xF) or ((command and 0xF) shl 4)
        val b4 = ((address shr 24 and 3) shl 6) or (command shr 4 and 0x3F)
        return vendor or (b2 shl 16) or (b3 shl 24) or (b4 shl 32) or ((b2 xor b3 xor b4) shl 40)
    }

    /** Sony: the length of the mark carries the value; TVs expect three frames, one every 45 ms. */
    private fun sirc(address: Long, command: Long, bits: Int): IrSignal {
        val data = (command and 0x7F) or (address shl 7)
        val frame = buildList {
            add(2400)
            for (i in 0 until bits) {
                add(600); add(if (data shr i and 1L == 1L) 1200 else 600)
            }
        }
        val gap = 45000 - frame.sum()
        return signal(40000, frame + gap + frame + gap + frame)
    }

    private fun rc5(address: Long, command: Long, secondStartBit: Int, toggle: Boolean): IrSignal {
        val bits = listOf(1, secondStartBit, if (toggle) 1 else 0) + msbFirst(address, 5) + msbFirst(command, 6)
        // 1 = space then mark, 0 = mark then space.
        return signal(36000, manchester(bits.flatMap { listOf((it == 0) to 888, (it == 1) to 888) }))
    }

    private fun rc6(address: Long, command: Long, toggle: Boolean): IrSignal {
        val bits = listOf(1, 0, 0, 0, if (toggle) 1 else 0) + msbFirst(address, 8) + msbFirst(command, 8)
        // 1 = mark then space, 0 = space then mark; the toggle bit is twice as long.
        val halves = bits.flatMapIndexed { i, bit ->
            val length = if (i == 4) 888 else 444
            listOf((bit == 1) to length, (bit == 0) to length)
        }
        return signal(36000, manchester(listOf(true to 2666, false to 889) + halves))
    }

    private fun msbFirst(value: Long, bits: Int) = (bits - 1 downTo 0).map { (value shr it and 1L).toInt() }

    /** Joins neighbouring half-bits of equal level, dropping silence at both ends. */
    private fun manchester(halves: List<Pair<Boolean, Int>>): List<Int> {
        val out = ArrayList<Int>()
        var level = false
        for ((mark, length) in halves) {
            if (out.isEmpty() && !mark) continue
            if (out.isNotEmpty() && mark == level) out[out.lastIndex] += length else out += length
            level = mark
        }
        if (!level) out.removeAt(out.lastIndex)
        return out
    }

    /** Some IR drivers only accept complete mark/space pairs, so always finish with a gap. */
    private fun signal(carrierHz: Int, pattern: List<Int>) =
        IrSignal(carrierHz, (if (pattern.size % 2 == 0) pattern else pattern + 20000).toIntArray())
}

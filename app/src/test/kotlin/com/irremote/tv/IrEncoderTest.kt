package com.irremote.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected waveforms are written out from the protocol specifications, independently of the encoder. */
class IrEncoderTest {
    private fun pattern(code: String, toggle: Boolean = false) = IrEncoder.encode(code, toggle).pattern.toList()

    private fun pulseBits(p: List<Int>, threshold: Int) =
        p.drop(2).chunked(2).dropLast(1).joinToString("") { if (it[1] > threshold) "1" else "0" }

    private fun lsb(vararg bytes: Int) =
        bytes.joinToString("") { b -> (0..7).joinToString("") { (b shr it and 1).toString() } }

    @Test fun nec() {
        val p = pattern("NEC,4,8")
        assertEquals(listOf(9000, 4500), p.take(2))
        assertEquals(lsb(0x04, 0xFB, 0x08, 0xF7), pulseBits(p, 1000))
    }

    @Test fun necExtendedSendsBothBytesAsGiven() =
        assertEquals(lsb(0x00, 0xBF, 0xF2, 0x00), pulseBits(pattern("NECext,BF00,F2"), 1000))

    @Test fun samsungRepeatsAddress() {
        val p = pattern("Samsung32,7,2")
        assertEquals(listOf(4500, 4500), p.take(2))
        assertEquals(lsb(0x07, 0x07, 0x02, 0xFD), pulseBits(p, 1000))
    }

    @Test fun panasonicPower() = // Well-known Panasonic TV power code 40 04 01 00 BC BD, bytes MSB first.
        assertEquals(lsb(0x02, 0x20, 0x80, 0x00, 0x3D, 0xBD), pulseBits(pattern("Kaseikyo,200280,3D0"), 900))

    @Test fun sonyPowerIsThreeFrames45msApart() {
        val s = IrEncoder.encode("SIRC,1,15", false)
        assertEquals(40000, s.carrierHz)
        val frame = s.pattern.take(25)
        assertEquals("101010010000", frame.drop(1).chunked(2).joinToString("") { if (it[1] == 1200) "1" else "0" })
        assertEquals(45000, s.pattern.take(26).sum())
        assertEquals(frame, s.pattern.toList().subList(52, 77))
    }

    @Test fun rc5() {
        // S1=1 S2=1 T=0, address 0, command 0x0C (power): 11 0 00000 001100
        val p = pattern("RC5,0,C")
        assertEquals(888, p[0])
        assertEquals(28 * 888 - 888 - 888, p.dropLast(1).sum())
        assertTrue(pattern("RC5,0,C", true) != p)
    }

    @Test fun rc6HasDoubleWidthToggle() {
        val p = pattern("RC6,0,C")
        // Leader, start bit 1, mode 000, then toggle 0 (888 space + 888 mark) joined to the neighbouring half-bits.
        assertEquals(listOf(2666, 889, 444, 888, 444, 444, 444, 444, 444, 888, 888), p.take(8) + p.drop(8).take(3))
        assertTrue(pattern("RC6,0,C", true) != p)
    }

    @Test fun rawIsPassedThroughInPairs() {
        val s = IrEncoder.encode("raw,38000,900 450 560", false)
        assertEquals(listOf(900, 450, 560, 20000), s.pattern.toList())
    }
}

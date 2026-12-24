package com.irremote.tv

/** What a Bluetooth mouse and keyboard sends, as defined by the USB HID specification. */
object HidReports {
    const val MOUSE_ID = 1
    const val KEYBOARD_ID = 2

    const val LEFT = 1
    const val RIGHT = 2

    const val ENTER = 0x28
    const val BACKSPACE = 0x2A
    private const val LEFT_SHIFT = 2

    /** Tells the TV the layout of the reports below. */
    val DESCRIPTOR: ByteArray = intArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, // Generic Desktop, Mouse, collection
        0x85, MOUSE_ID, 0x09, 0x01, 0xA1, 0x00, // report id, Pointer, collection
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02, // 3 buttons
        0x95, 0x01, 0x75, 0x05, 0x81, 0x03, // 5 bits of padding
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, // X, Y, Wheel
        0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06, // -127..127, relative
        0xC0, 0xC0,
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, KEYBOARD_ID, // Generic Desktop, Keyboard
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02, // modifiers
        0x95, 0x01, 0x75, 0x08, 0x81, 0x03, // reserved byte
        0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00, // up to 6 keys
        0xC0,
    ).map { it.toByte() }.toByteArray()

    /** One report moves at most 127 steps, so longer moves become several. */
    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int = 0): List<ByteArray> {
        val count = maxOf(1, listOf(dx, dy, wheel).maxOf { (Math.abs(it) + 126) / 127 })
        fun part(total: Int, i: Int) = (total * (i + 1) / count - total * i / count).toByte()
        return List(count) { byteArrayOf(buttons.toByte(), part(dx, it), part(dy, it), part(wheel, it)) }
    }

    /** Pressing and letting go of one key. */
    fun key(usage: Int, shift: Boolean = false): List<ByteArray> =
        listOf(byteArrayOf((if (shift) LEFT_SHIFT else 0).toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0), ByteArray(8))

    /** Reports that type [text] on a US keyboard, which has no accents or emoji: those are left out. */
    fun type(text: String): List<ByteArray> = text.flatMap { c ->
        when (c) {
            in 'a'..'z' -> key(4 + (c - 'a'))
            in 'A'..'Z' -> key(4 + (c - 'A'), shift = true)
            in '1'..'9' -> key(0x1E + (c - '1'))
            '0' -> key(0x27)
            ' ' -> key(0x2C)
            '\n' -> key(ENTER)
            in PLAIN -> key(FIRST_SYMBOL + PLAIN.indexOf(c))
            in SHIFTED -> key(FIRST_SYMBOL + SHIFTED.indexOf(c), shift = true)
            in SHIFTED_DIGITS -> key(0x1E + SHIFTED_DIGITS.indexOf(c), shift = true)
            else -> emptyList()
        }
    }

    // Usages 0x2D..0x38 in order; 0x32 is the non-US hash key, which has no place on this layout.
    private const val FIRST_SYMBOL = 0x2D
    private const val PLAIN = "-=[]\\\u0000;'`,./"
    private const val SHIFTED = "_+{}|\u0000:\"~<>?"
    private const val SHIFTED_DIGITS = "!@#$%^&*()"
}

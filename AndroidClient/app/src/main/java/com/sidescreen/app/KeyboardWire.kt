package com.sidescreen.app

/**
 * Wire format of keyboard input (type 40, client → server):
 * `[kind][modifiers][count][count × 3 bytes]`, each unit being 16 bits split in 2 + 7 + 7.
 * Every payload byte has the high bit set, so a Mac app that predates this message skips it
 * byte by byte, like the other client messages.
 */
object KeyboardWire {
    const val KIND_TEXT = 1
    const val KIND_KEY = 2

    const val MOD_COMMAND = 1
    const val MOD_OPTION = 2
    const val MOD_CONTROL = 4
    const val MOD_SHIFT = 8

    /** macOS virtual key codes (kVK_*). */
    const val KEY_RETURN = 36
    const val KEY_TAB = 48
    const val KEY_BACKSPACE = 51
    const val KEY_ESCAPE = 53
    const val KEY_FORWARD_DELETE = 117
    const val KEY_LEFT = 123
    const val KEY_RIGHT = 124
    const val KEY_DOWN = 125
    const val KEY_UP = 126

    const val MAX_UNITS = 64

    fun encodeKey(
        keyCode: Int,
        modifiers: Int,
    ): ByteArray = encode(KIND_KEY, modifiers, intArrayOf(keyCode))

    /** One payload per chunk of at most [MAX_UNITS] UTF-16 units; never splits a surrogate pair. */
    fun encodeText(
        text: String,
        modifiers: Int,
    ): List<ByteArray> {
        val payloads = mutableListOf<ByteArray>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + MAX_UNITS, text.length)
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
            payloads += encode(KIND_TEXT, modifiers, IntArray(end - start) { text[start + it].code })
            start = end
        }
        return payloads
    }

    private fun encode(
        kind: Int,
        modifiers: Int,
        units: IntArray,
    ): ByteArray {
        val out = ByteArray(3 + 3 * units.size)
        out[0] = marked(kind)
        out[1] = marked(modifiers)
        out[2] = marked(units.size)
        units.forEachIndexed { i, unit ->
            out[3 + 3 * i] = marked(unit shr 14)
            out[4 + 3 * i] = marked(unit shr 7)
            out[5 + 3 * i] = marked(unit)
        }
        return out
    }

    private fun marked(value: Int): Byte = ((value and 0x7F) or 0x80).toByte()
}

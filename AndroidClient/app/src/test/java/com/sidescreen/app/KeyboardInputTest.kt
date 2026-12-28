package com.sidescreen.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardInputTest {
    /** What a Mac text field would hold after the composer's output. */
    private class FakeMac {
        val text = StringBuilder()
        val composer =
            ImeTextComposer(
                sendText = { text.append(it) },
                sendBackspace = { if (text.isNotEmpty()) text.setLength(text.offsetByCodePoints(text.length, -1)) },
            )
    }

    @Test
    fun composingWordIsTypedOnce() {
        val mac = FakeMac()
        listOf("h", "ho", "hol", "hola").forEach(mac.composer::setComposing)
        mac.composer.commit("hola ")
        mac.composer.commit("mundo")
        assertEquals("hola mundo", mac.text.toString())
    }

    @Test
    fun correctionReplacesOnlyTheCurrentWord() {
        val mac = FakeMac()
        mac.composer.commit("la ")
        mac.composer.setComposing("cancion")
        mac.composer.commit("canción")
        assertEquals("la canción", mac.text.toString())
    }

    @Test
    fun emojiIsReplacedWhole() {
        val mac = FakeMac()
        mac.composer.setComposing("😀")
        mac.composer.setComposing("😁")
        assertEquals("😁", mac.text.toString())
    }

    @Test
    fun finishedWordIsNotRewritten() {
        val mac = FakeMac()
        mac.composer.setComposing("uno")
        mac.composer.finish()
        mac.composer.setComposing("dos")
        assertEquals("unodos", mac.text.toString())
    }

    @Test
    fun payloadBytesAllHaveTheHighBit() {
        val bytes = KeyboardWire.encodeText("ñ€😀", 0).single() + KeyboardWire.encodeKey(126, 15)
        assertTrue(bytes.all { it.toInt() and 0x80 != 0 })
    }

    /** Same bytes as KeyboardWireTests on the Mac. */
    @Test
    fun knownBytes() {
        val expected = intArrayOf(0x81, 0x81, 0x81, 0x80, 0x81, 0xF1).map { it.toByte() }.toByteArray()
        assertArrayEquals(expected, KeyboardWire.encodeText("ñ", KeyboardWire.MOD_COMMAND).single())
    }

    @Test
    fun longTextNeverSplitsAnEmoji() {
        val chunks = KeyboardWire.encodeText("a".repeat(63) + "😀b", 0)
        assertEquals(listOf(63, 3), chunks.map { it[2].toInt() and 0x7F })
    }
}

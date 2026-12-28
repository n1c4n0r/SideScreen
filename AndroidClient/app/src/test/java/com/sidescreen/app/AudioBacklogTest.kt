package com.sidescreen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBacklogTest {
    private val twentyMs = 20 * 48 * 4

    private fun chunk(id: Int) = ByteArray(twentyMs).also { it[0] = id.toByte() }

    @Test
    fun waitsForAFewChunksAndKeepsTheOrder() {
        val backlog = AudioBacklog()
        backlog.add(chunk(1))
        backlog.add(chunk(2))
        assertEquals(null, backlog.next())
        backlog.add(chunk(3))
        assertEquals(listOf(1, 2, 3), List(3) { backlog.next()!![0].toInt() })
    }

    @Test
    fun waitsAgainAfterRunningDry() {
        val backlog = AudioBacklog()
        repeat(3) { backlog.add(chunk(it)) }
        repeat(3) { backlog.next() }
        assertEquals(null, backlog.next())
        backlog.add(chunk(4))
        assertEquals(null, backlog.next())
    }

    @Test
    fun dropsTheOldestInsteadOfFallingBehind() {
        val backlog = AudioBacklog()
        repeat(100) { backlog.add(chunk(it)) }
        var last = -1
        var left = 0
        while (true) {
            last = (backlog.next() ?: break)[0].toInt()
            left++
        }
        assertEquals(99, last)
        assertTrue(left <= AudioBacklog.MAX_MS / 20)
    }
}

package com.sidescreen.app

/**
 * Sound received and not played yet. WiFi delivers in bursts: too little here and the sound
 * breaks up, too much and it falls behind the picture. So playing waits for [START_MS], and
 * past [MAX_MS] the oldest is thrown away. Not thread safe.
 */
class AudioBacklog {
    private val chunks = ArrayDeque<ByteArray>()
    private var bytes = 0
    private var buffering = true

    fun add(chunk: ByteArray) {
        chunks.addLast(chunk)
        bytes += chunk.size
        if (bytes > MAX_MS * BYTES_PER_MS) {
            while (bytes > START_MS * BYTES_PER_MS && chunks.size > 1) bytes -= chunks.removeFirst().size
        }
        if (bytes >= START_MS * BYTES_PER_MS) buffering = false
    }

    /** Next chunk to play, or null while there is not enough. */
    fun next(): ByteArray? {
        if (buffering) return null
        val chunk = chunks.removeFirstOrNull()
        if (chunk == null) {
            buffering = true
            return null
        }
        bytes -= chunk.size
        return chunk
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        private const val BYTES_PER_MS = SAMPLE_RATE / 1000 * 2 * 2 // 16-bit stereo
        const val START_MS = 60
        const val MAX_MS = 200
    }
}

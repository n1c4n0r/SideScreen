package com.sidescreen.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Plays the Mac's sound (wire type 42: 48 kHz stereo, 16-bit little-endian PCM). */
class AudioPlayer {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val backlog = AudioBacklog()
    private var worker: Thread? = null

    @Volatile private var released = false

    /** Never blocks on playback: it runs on the thread that also receives the video. */
    fun play(chunk: ByteArray) {
        if (released) return
        lock.withLock {
            backlog.add(chunk)
            arrived.signal()
        }
        if (worker == null) worker = thread(name = "AudioPlayer") { run() }
    }

    fun release() {
        released = true
        lock.withLock { arrived.signal() }
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var track: AudioTrack? = null
        try {
            track = createTrack()
            track.play()
            while (!released) {
                val chunk =
                    lock.withLock {
                        var next = backlog.next()
                        while (next == null && !released) {
                            arrived.await()
                            next = backlog.next()
                        }
                        next
                    } ?: break
                if (track.write(chunk, 0, chunk.size) < 0) break
            }
        } catch (e: Exception) {
            DiagLog.log("AP", "Audio playback failed: ${e.message}")
        } finally {
            released = true
            track?.release()
        }
    }

    private fun createTrack(): AudioTrack {
        val format =
            AudioFormat
                .Builder()
                .setSampleRate(AudioBacklog.SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()
        val minimum =
            AudioTrack.getMinBufferSize(
                AudioBacklog.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        return AudioTrack
            .Builder()
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            ).setAudioFormat(format)
            .setBufferSizeInBytes(minimum)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }
}

package com.astream.app.stream

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import kotlin.concurrent.thread

/**
 * Envía silencio en PCM para que el RTMP lleve una pista AAC aunque el usuario elija "Sin audio".
 * Twitch y YouTube suelen rechazar una transmisión sin audio.
 */
class SilentAudioSource : AudioSource() {
    @Volatile
    private var running = false
    private var worker: Thread? = null

    override fun create(
        sampleRate: Int,
        isStereo: Boolean,
        echoCanceler: Boolean,
        noiseSuppressor: Boolean,
    ): Boolean = sampleRate > 0

    override fun start(getMicrophoneData: GetMicrophoneData) {
        if (running) return
        running = true
        val channels = if (isStereo) 2 else 1
        val samplesPerChunk = 1024
        val chunk = ByteArray(samplesPerChunk * channels * 2)
        val sleepMs = ((samplesPerChunk * 1000L) / sampleRate).coerceAtLeast(1L)
        worker = thread(name = "AstreamSilentAudio", isDaemon = true) {
            while (running) {
                val timestampUs = System.nanoTime() / 1_000L
                getMicrophoneData.inputPCMData(Frame(chunk, 0, chunk.size, timestampUs))
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    override fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    override fun isRunning(): Boolean = running

    override fun release() {
        stop()
    }
}

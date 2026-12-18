package com.polyphemus.feature.workspace

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** One held recording: 16 kHz mono, at most the seconds [start] was given, kept in memory only. */
class VoiceClip(private val scope: CoroutineScope) {
    private val _level = MutableStateFlow(0f)

    /** Loudness 0..1 while recording. */
    val level: StateFlow<Float> = _level.asStateFlow()

    @Volatile private var running = false
    private var recording: Deferred<ByteArray?>? = null
    private var limitS = MAX_S

    /** The caller holds RECORD_AUDIO. False when the microphone cannot be opened. */
    @SuppressLint("MissingPermission")
    fun start(maxS: Int = MAX_S): Boolean {
        if (running) return true
        limitS = maxS
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(least, RATE / 2),
            )
        }.getOrNull() ?: return false
        if (mic.state != AudioRecord.STATE_INITIALIZED) {
            mic.release()
            return false
        }
        running = true
        recording = scope.async(Dispatchers.IO) { record(mic) }
        return true
    }

    /** The clip as WAV; null when it was too short to hold a word. */
    suspend fun stop(): ByteArray? {
        running = false
        return recording?.await().also { recording = null }
    }

    fun cancel() {
        running = false
        recording = null
    }

    private fun record(mic: AudioRecord): ByteArray? {
        val pcm = ByteArrayOutputStream()
        val buf = ShortArray(RATE / 20)
        try {
            mic.startRecording()
            while (running && pcm.size() < limitS * RATE * 2) {
                val n = mic.read(buf, 0, buf.size)
                if (n <= 0) break
                val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                var sum = 0.0
                for (i in 0 until n) {
                    bytes.putShort(buf[i])
                    sum += buf[i].toDouble() * buf[i]
                }
                pcm.write(bytes.array())
                _level.value = (sqrt(sum / n) / 6_000.0).toFloat().coerceIn(0f, 1f)
            }
        } finally {
            running = false
            _level.value = 0f
            runCatching { mic.stop() }
            mic.release()
        }
        return pcm.toByteArray().takeIf { it.size >= MIN_BYTES }?.let(::wav)
    }

    companion object {
        const val RATE = 16_000

        /** Gemma's audio encoder takes no more. */
        const val MAX_S = 30

        /** Transcribed on the phone, so the audio encoder's limit does not apply. */
        const val DICTATION_S = 120
        private const val MIN_BYTES = RATE * 2 * 4 / 10

        internal fun wav(pcm: ByteArray): ByteArray {
            val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            b.putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
            return b.array()
        }
    }
}

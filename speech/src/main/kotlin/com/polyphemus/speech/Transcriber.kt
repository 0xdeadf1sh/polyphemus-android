package com.polyphemus.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** Speech to text on the phone's CPU; the recognizer is loaded on demand and dropped when idle. */
class Transcriber(private val store: SpeechStore, private val scope: CoroutineScope) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "polyphemus-speech") }.asCoroutineDispatcher()
    private var loaded: Pair<SpeechModel, OfflineRecognizer>? = null
    private var idle: Job? = null

    /** Starts loading while the user is still speaking. */
    fun warm() {
        idle?.cancel()
        scope.launch(worker) { recognizer() }
    }

    /** [wav]: 16-bit mono PCM at [SpeechModel.RATE] after a 44-byte header. Null: nothing heard. */
    suspend fun transcribe(wav: ByteArray): String? = withContext(worker) {
        idle?.cancel()
        val r = recognizer() ?: return@withContext null
        val began = System.nanoTime()
        val text = r.createStream().let { s ->
            try {
                s.acceptWaveform(samples(wav), SpeechModel.RATE)
                r.decode(s)
                r.getResult(s).text.trim()
            } finally {
                s.release()
            }
        }
        Timber.tag(TAG).i("%d ms of audio in %d ms", (wav.size - 44) / 32, (System.nanoTime() - began) / 1_000_000)
        idle = scope.launch(worker) {
            delay(IDLE_MS)
            drop()
        }
        text.ifEmpty { null }
    }

    suspend fun release() = withContext(worker) { drop() }

    private fun drop() {
        loaded?.second?.release()
        loaded = null
    }

    private fun recognizer(): OfflineRecognizer? {
        val m = store.state.value.active
        if (loaded?.first == m) return loaded?.second
        drop()
        if (m == null) return null
        val began = System.nanoTime()
        return runCatching { OfflineRecognizer(null, config(m)) }
            .onFailure { Timber.tag(TAG).e(it, "load %s", m) }
            .getOrNull()
            ?.also {
                loaded = m to it
                Timber.tag(TAG).i("%s loaded in %d ms", m, (System.nanoTime() - began) / 1_000_000)
            }
    }

    private fun config(m: SpeechModel): OfflineRecognizerConfig {
        val d = store.dir(m).absolutePath
        val model = when (m) {
            SpeechModel.PARAKEET -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "$d/encoder.int8.onnx",
                    decoder = "$d/decoder.int8.onnx",
                    joiner = "$d/joiner.int8.onnx",
                ),
                modelType = "nemo_transducer",
                tokens = "$d/tokens.txt",
                numThreads = THREADS,
            )
            SpeechModel.MOONSHINE -> OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    encoder = "$d/encoder_model.ort",
                    mergedDecoder = "$d/decoder_model_merged.ort",
                ),
                tokens = "$d/tokens.txt",
                numThreads = THREADS,
            )
        }
        return OfflineRecognizerConfig(featConfig = FeatureConfig(sampleRate = SpeechModel.RATE, featureDim = 80), modelConfig = model)
    }

    companion object {
        private const val TAG = "Transcriber"
        private const val THREADS = 4
        private const val IDLE_MS = 120_000L

        internal fun samples(wav: ByteArray): FloatArray {
            val b = ByteBuffer.wrap(wav, 44, wav.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return FloatArray(b.remaining()) { b.get(it) / 32_768f }
        }
    }
}

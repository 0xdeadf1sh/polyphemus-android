package com.polyphemus.speech

import com.polyphemus.core.common.PolyphemusDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** The speech models on the phone, and the one the microphone uses. */
class SpeechStore(
    private val dir: File,
    private val dispatchers: PolyphemusDispatchers,
    private val base: String = BASE,
    private val open: (url: String, from: Long) -> Body = ::httpGet,
) {
    enum class Failure { NETWORK, SPACE, CORRUPT }

    /** A response body; [start] is the byte it begins at, 0 when the server ignored the range. */
    class Body(val stream: InputStream, val start: Long)

    data class State(
        val installed: Set<SpeechModel> = emptySet(),
        val chosen: SpeechModel? = null,
        /** Model to the fraction downloaded. */
        val downloading: Map<SpeechModel, Float> = emptyMap(),
        val failed: Map<SpeechModel, Failure> = emptyMap(),
    ) {
        /** The model the microphone transcribes with; null when none is ready. */
        val active: SpeechModel? get() = chosen?.takeIf { it in installed }
    }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val chosenFile get() = File(dir, "chosen")

    fun dir(m: SpeechModel): File = File(dir, m.name.lowercase())

    private fun marker(m: SpeechModel) = File(dir(m), READY)

    suspend fun load() = withContext(dispatchers.io) {
        val installed = SpeechModel.entries.filter { runCatching { marker(it).readText() == it.revision }.getOrDefault(false) }.toSet()
        val chosen = runCatching { SpeechModel.valueOf(chosenFile.readText().trim()) }.getOrNull()
        _state.update { it.copy(installed = installed, chosen = chosen ?: installed.firstOrNull()) }
    }

    /** Every file of [m], each hash-checked; a broken download resumes where it stopped. */
    suspend fun download(m: SpeechModel): Boolean {
        if (!claim(m)) return false
        return try {
            withContext(dispatchers.io) { fetch(m) }
            mutex.withLock {
                _state.update { s -> s.copy(installed = s.installed + m, failed = s.failed - m, chosen = s.chosen ?: m) }
                if (_state.value.chosen == m) withContext(dispatchers.io) { writeChosen(m) }
            }
            true
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Timber.tag(TAG).w("download %s failed: %s", m, t.message)
            val why = when (t) {
                is NoSpace -> Failure.SPACE
                is Corrupt -> Failure.CORRUPT
                else -> Failure.NETWORK
            }
            _state.update { it.copy(failed = it.failed + (m to why)) }
            false
        } finally {
            _state.update { it.copy(downloading = it.downloading - m) }
        }
    }

    /** The caller has released the recognizer first. */
    suspend fun remove(m: SpeechModel) = mutex.withLock {
        withContext(dispatchers.io) { dir(m).deleteRecursively() }
        _state.update { s ->
            val left = s.installed - m
            s.copy(installed = left, failed = s.failed - m, chosen = if (s.chosen == m) left.firstOrNull() else s.chosen)
        }
        withContext(dispatchers.io) { _state.value.chosen?.let(::writeChosen) ?: chosenFile.delete() }
    }

    suspend fun choose(m: SpeechModel) = mutex.withLock {
        if (m !in _state.value.installed) return@withLock
        _state.update { it.copy(chosen = m) }
        withContext(dispatchers.io) { writeChosen(m) }
    }

    private fun writeChosen(m: SpeechModel) {
        dir.mkdirs()
        chosenFile.writeText(m.name)
    }

    private fun claim(m: SpeechModel): Boolean {
        var won = false
        _state.update {
            won = m !in it.downloading && m !in it.installed
            if (won) it.copy(downloading = it.downloading + (m to 0f)) else it
        }
        return won
    }

    private suspend fun fetch(m: SpeechModel) {
        val to = dir(m).apply { mkdirs() }
        marker(m).delete()
        val have = m.files.sumOf { f -> File(to, f.name).takeIf { it.length() == f.size }?.length() ?: File(to, f.name + PART).length() }
        if (to.usableSpace < m.bytes - have + HEADROOM) throw NoSpace()
        var done = have
        fun progress(n: Long) {
            done += n
            _state.update { it.copy(downloading = it.downloading + (m to done.toFloat() / m.bytes)) }
        }
        progress(0)
        for (f in m.files) {
            val whole = File(to, f.name)
            if (whole.length() == f.size && sha256(whole) == f.sha256) continue
            whole.delete()
            val part = File(to, f.name + PART)
            if (part.length() > f.size) part.delete()
            val digest = MessageDigest.getInstance("SHA-256")
            var at = part.length()
            if (at > 0) part.inputStream().use { feed(it, digest) }
            open("$base/${m.repo}/resolve/${m.revision}/${f.name}", at).let { body ->
                if (body.start != at) {
                    progress(-at)
                    at = 0
                    digest.reset()
                }
                body.stream.use { input ->
                    FileOutputStream(part, at > 0).use { out -> copy(input, out, digest, f.size - at, ::progress) }
                }
            }
            if (part.length() != f.size || digest.digest().hex() != f.sha256) {
                part.delete()
                throw Corrupt(f.name)
            }
            check(part.renameTo(whole)) { "rename ${f.name}" }
        }
        marker(m).writeText(m.revision)
    }

    private suspend fun copy(input: InputStream, out: FileOutputStream, digest: MessageDigest, left: Long, onBytes: (Long) -> Unit) {
        val buf = ByteArray(1 shl 16)
        var n = 0L
        while (n < left) {
            coroutineContext.ensureActive()
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            digest.update(buf, 0, r)
            n += r
            onBytes(r.toLong())
        }
    }

    private class NoSpace : Exception("no space")

    private class Corrupt(name: String) : Exception("$name: hash mismatch")

    companion object {
        const val BASE = "https://huggingface.co"
        private const val TAG = "SpeechStore"
        private const val READY = "ready"
        private const val PART = ".part"
        private const val HEADROOM = 64L shl 20

        private fun feed(input: InputStream, digest: MessageDigest) {
            val buf = ByteArray(1 shl 16)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }

        private fun sha256(f: File): String =
            MessageDigest.getInstance("SHA-256").also { d -> f.inputStream().use { feed(it, d) } }.digest().hex()

        private fun httpGet(url: String, from: Long): Body {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            return when (c.responseCode) {
                200 -> Body(c.inputStream, 0)
                206 -> Body(c.inputStream, from)
                else -> {
                    c.disconnect()
                    error("HTTP ${c.responseCode} for $url")
                }
            }
        }
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

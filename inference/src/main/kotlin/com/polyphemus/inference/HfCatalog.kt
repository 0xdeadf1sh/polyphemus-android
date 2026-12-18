package com.polyphemus.inference

import com.polyphemus.core.common.PolyphemusDispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** The forecaster collection on Hugging Face: what it lists, and what of it is on the phone. */
class HfCatalog(
    private val modelsDir: File,
    private val stateDir: File,
    private val dispatchers: PolyphemusDispatchers,
    private val collection: String = COLLECTION,
    private val base: String = BASE,
    private val get: (String) -> InputStream = ::httpGet,
) {
    data class State(
        /** Repo ids in collection order; the cached list while offline. */
        val repos: List<String> = emptyList(),
        /** Repo id to the model ids its download installed. */
        val installed: Map<String, List<String>> = emptyMap(),
        /** Repo id to the fraction downloaded. */
        val downloading: Map<String, Float> = emptyMap(),
        val offline: Boolean = false,
        val failed: Set<String> = emptySet(),
        val syncing: Boolean = false,
    )

    private class Blob(val name: String, val size: Long, val sha256: String?, val gitSha1: String?)

    private val mutex = Mutex()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val listFile get() = File(stateDir, "collection.json")
    private val installedFile get() = File(stateDir, "installed.json")

    /** Disk only: the cached list and the install record. */
    suspend fun load() = withContext(dispatchers.io) {
        val repos = runCatching { JSONArray(listFile.readText()).strings() }.getOrDefault(emptyList())
        val installed = runCatching { readInstalled() }.getOrDefault(emptyMap())
        _state.update { it.copy(repos = it.repos.ifEmpty { repos }, installed = installed) }
    }

    suspend fun refresh() = withContext(dispatchers.io) {
        _state.update { it.copy(syncing = true) }
        val fetched = runCatching { parseCollection(get("$base/api/collections/$collection").readAll()) }
            .onFailure { Timber.tag(TAG).w("collection fetch failed: %s", it.message) }
            .getOrNull()
        if (fetched == null) {
            _state.update { it.copy(offline = true, syncing = false) }
            return@withContext
        }
        stateDir.mkdirs()
        runCatching { listFile.writeText(JSONArray(fetched).toString()) }
        _state.update { it.copy(repos = fetched, offline = false, syncing = false) }
    }

    /** Every root descriptor and artifact of [repo], each hash-checked; the installed ids. */
    suspend fun download(repo: String): List<String>? {
        if (!claim(repo)) return null
        return try {
            withContext(dispatchers.io) { fetchRepo(repo) }.also { ids ->
                mutex.withLock {
                    val next = _state.value.installed + (repo to ids)
                    writeInstalled(next)
                    _state.update { it.copy(installed = next, failed = it.failed - repo) }
                }
            }
        } catch (t: Throwable) {
            Timber.tag(TAG).w("download %s failed: %s", repo, t.message)
            _state.update { it.copy(failed = it.failed + repo) }
            coroutineContext.ensureActive()
            null
        } finally {
            _state.update { it.copy(downloading = it.downloading - repo) }
        }
    }

    /** Drops the record; the caller removes the model ids it returns. */
    suspend fun forget(repo: String): List<String> = mutex.withLock {
        val ids = _state.value.installed[repo].orEmpty()
        val next = _state.value.installed - repo
        withContext(dispatchers.io) { writeInstalled(next) }
        _state.update { it.copy(installed = next) }
        ids
    }

    private fun claim(repo: String): Boolean {
        var won = false
        _state.update {
            won = repo !in it.downloading
            if (won) it.copy(downloading = it.downloading + (repo to 0f)) else it
        }
        return won
    }

    /** Each root descriptor, then exactly the artifact and head file it names; nothing else. */
    private suspend fun fetchRepo(repo: String): List<String> {
        val blobs = parseBlobs(get("$base/api/models/$repo?blobs=true").readAll()).associateBy { it.name }
        val descs = blobs.values.filter { it.name.endsWith(DESCRIPTOR) }
        require(descs.isNotEmpty()) { "$repo has no descriptor" }
        val texts = descs.associateWith { b ->
            val buf = java.io.ByteArrayOutputStream()
            get("$base/$repo/resolve/main/${b.name}").use { copyHashed(it, buf, b) {} }
            buf.toByteArray()
        }
        val named = texts.values.flatMap { bytes ->
            val obj = JSONObject(bytes.decodeToString())
            listOfNotNull(
                obj.getString("artifact"),
                obj.optJSONObject("head")?.optString("file")?.ifBlank { null },
            )
        }.distinct().map { name -> requireNotNull(blobs[name]) { "$repo has no $name" } }
        modelsDir.mkdirs()
        val total = named.sumOf { it.size }.coerceAtLeast(1L)
        var done = 0L
        // Artifacts and heads first: a descriptor never lands without the files it names.
        for (b in named) {
            install(b.name) { out ->
                get("$base/$repo/resolve/main/${b.name}").use { input ->
                    copyHashed(input, out, b) { n ->
                        done += n
                        _state.update { it.copy(downloading = it.downloading + (repo to done.toFloat() / total)) }
                    }
                }
            }
        }
        texts.forEach { (b, bytes) -> install(b.name) { it.write(bytes) } }
        return texts.values.map { JSONObject(it.decodeToString()).getString("id") }
    }

    private inline fun install(name: String, write: (java.io.OutputStream) -> Unit) {
        val part = File(modelsDir, "$name.part")
        try {
            part.outputStream().use(write)
            check(part.renameTo(File(modelsDir, name))) { "rename $name" }
        } finally {
            part.delete()
        }
    }

    private suspend fun copyHashed(input: InputStream, out: java.io.OutputStream, b: Blob, onBytes: (Long) -> Unit) {
        val sha256 = MessageDigest.getInstance("SHA-256")
        val sha1 = MessageDigest.getInstance("SHA-1").apply { update("blob ${b.size}\u0000".toByteArray()) }
        val buf = ByteArray(1 shl 16)
        var n = 0L
        while (true) {
            coroutineContext.ensureActive()
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            sha256.update(buf, 0, r)
            sha1.update(buf, 0, r)
            n += r
            onBytes(r.toLong())
        }
        check(n == b.size) { "${b.name}: $n of ${b.size} bytes" }
        b.sha256?.let { check(sha256.digest().hex() == it) { "${b.name}: sha256 mismatch" } }
            ?: b.gitSha1?.let { check(sha1.digest().hex() == it) { "${b.name}: sha1 mismatch" } }
    }

    private fun readInstalled(): Map<String, List<String>> {
        val obj = JSONObject(installedFile.readText())
        return obj.keys().asSequence().associateWith { obj.getJSONArray(it).strings() }
    }

    private fun writeInstalled(m: Map<String, List<String>>) {
        stateDir.mkdirs()
        val obj = JSONObject()
        m.forEach { (repo, ids) -> obj.put(repo, JSONArray(ids)) }
        val tmp = File(stateDir, "installed.json.tmp")
        tmp.writeText(obj.toString())
        check(tmp.renameTo(installedFile)) { "rename installed.json" }
    }

    companion object {
        const val COLLECTION = "0xdeadf1sh/blood-glucose-forecasters"
        const val BASE = "https://huggingface.co"
        private const val DESCRIPTOR = ".descriptor.json"
        private const val TAG = "HfCatalog"
        private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")

        internal fun parseCollection(json: String): List<String> {
            val items = JSONObject(json).getJSONArray("items")
            return (0 until items.length()).map { items.getJSONObject(it) }
                .filter { it.optString("type") == "model" }
                .map { it.getString("id") }
        }

        /** Root files with safe names; a descriptor naming any other file is refused. */
        private fun parseBlobs(json: String): List<Blob> {
            val sib = JSONObject(json).getJSONArray("siblings")
            return (0 until sib.length()).map { sib.getJSONObject(it) }
                .filter { s -> s.getString("rfilename").let { SAFE_NAME.matches(it) && !it.startsWith(".") } }
                .map { s ->
                    val name = s.getString("rfilename")
                    val lfs = s.optJSONObject("lfs")
                    Blob(name, s.getLong("size"), lfs?.optString("sha256")?.ifBlank { null }, s.optString("blobId").ifBlank { null })
                }
        }

        private fun httpGet(url: String): InputStream {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) {
                c.disconnect()
                error("HTTP ${c.responseCode} for $url")
            }
            return c.inputStream
        }
    }
}

private fun InputStream.readAll(): String = use { it.readBytes().decodeToString() }

private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

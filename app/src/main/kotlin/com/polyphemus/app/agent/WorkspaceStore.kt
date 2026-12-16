package com.polyphemus.app.agent

import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.AgentPrefs
import com.polyphemus.agent.Workspace
import com.polyphemus.agent.WorkspaceSummary
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.turns
import com.polyphemus.analyze.store.BlobCrypt
import com.polyphemus.analyze.store.KeyLostException
import com.polyphemus.analyze.store.Sealer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.util.UUID

/** Workspaces, their media and the shared notes; every file is sealed by [BlobCrypt]. */
class WorkspaceStore(
    private val dir: File,
    sealer: Sealer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val crypt = BlobCrypt(File(dir, "key"), sealer)
    private val lock = Mutex()
    private val _items = MutableStateFlow<List<WorkspaceSummary>?>(null)

    /** Newest first; null until [load]. */
    val items: StateFlow<List<WorkspaceSummary>?> = _items.asStateFlow()

    private val _notes = MutableStateFlow<List<AgentNote>>(emptyList())

    /** The notes every workspace shares, oldest first; empty until [notes] has read them. */
    val shared: StateFlow<List<AgentNote>> = _notes.asStateFlow()

    suspend fun load() = lock.withLock {
        if (_items.value != null) return@withLock
        _items.value = withContext(io) {
            dir.listFiles { f -> f.name.endsWith(SPACE) }.orEmpty()
                .mapNotNull { read(it.name.removeSuffix(SPACE)) }
                .map(::summary).sortedByDescending { it.updatedMs }
        }
    }

    /** [named]: the user chose [name]; otherwise the model may pick a better one. */
    suspend fun create(name: String, named: Boolean = true, prefs: AgentPrefs = AgentPrefs()): Workspace {
        val now = clock()
        return Workspace(newId(), name, now, now, sampling = prefs.sampling, privateNotes = prefs.privateNotes, named = named).also { save(it) }
    }

    suspend fun open(id: String): Workspace? = lock.withLock { withContext(io) { read(id) } }

    /** Writes [w] and drops the media it no longer names. */
    suspend fun save(w: Workspace) = lock.withLock {
        withContext(io) { write(w.id + SPACE, json.encodeToString(Workspace.serializer(), w).toByteArray()) }
        _items.update { old -> (old.orEmpty().filter { it.id != w.id } + summary(w)).sortedByDescending { it.updatedMs } }
    }

    suspend fun rename(id: String, name: String) {
        open(id)?.let { save(it.copy(name = name, named = true)) }
    }

    /** The copy has its own media files, so deleting either leaves the other whole. */
    suspend fun duplicate(id: String, name: String): Workspace? {
        val old = open(id) ?: return null
        val now = clock()
        val copy = old.copy(id = newId(), name = name, createdMs = now, updatedMs = now)
        withContext(io) {
            old.media.forEach { m -> runCatching { write(media(copy.id, m), readBlob(media(old.id, m))) } }
        }
        save(copy)
        return copy
    }

    suspend fun delete(id: String) = lock.withLock {
        withContext(io) { dir.listFiles { f -> f.name.startsWith(id) }.orEmpty().forEach { it.delete() } }
        _items.update { old -> old?.filter { it.id != id } }
    }

    suspend fun addMedia(id: String, kind: MediaKind, mime: String, bytes: ByteArray): MediaRef = withContext(io) {
        val ref = MediaRef(newId(), kind, mime)
        write(media(id, ref.id), bytes)
        ref
    }

    suspend fun mediaBytes(id: String, ref: MediaRef): ByteArray? = withContext(io) {
        runCatching { readBlob(media(id, ref.id)) }.onFailure { Timber.w("workspace media unreadable") }.getOrNull()
    }

    /** Media left by removed cards and messages; run when a workspace is closed. */
    suspend fun sweep(w: Workspace) = lock.withLock {
        withContext(io) {
            val keep = w.media.map { media(w.id, it) }.toSet()
            dir.listFiles { f -> f.name.startsWith(w.id) && f.name.endsWith(MEDIA) && f.name !in keep }.orEmpty().forEach { it.delete() }
        }
    }

    suspend fun notes(): List<AgentNote> = lock.withLock {
        withContext(io) {
            if (!File(dir, NOTES).isFile) return@withContext emptyList()
            readNotes()
        }.also { _notes.value = it }
    }

    /** Reads and writes under one lock, so a note the model adds meanwhile is not lost. */
    suspend fun changeNotes(change: (List<AgentNote>) -> List<AgentNote>) = lock.withLock {
        val now = withContext(io) {
            val old = if (File(dir, NOTES).isFile) readNotes() else emptyList()
            change(old).also { if (it != old) write(NOTES, json.encodeToString(NOTE_LIST, it).toByteArray()) }
        }
        _notes.value = now
    }

    private fun readNotes(): List<AgentNote> =
        runCatching { json.decodeFromString(NOTE_LIST, String(readBlob(NOTES))) }.getOrDefault(emptyList())

    suspend fun wipe() = lock.withLock {
        withContext(io) {
            dir.listFiles()?.forEach { it.delete() }
            crypt.destroy()
        }
        _items.value = emptyList()
        _notes.value = emptyList()
    }

    private fun read(id: String): Workspace? = try {
        json.decodeFromString(Workspace.serializer(), String(readBlob(id + SPACE)))
    } catch (e: KeyLostException) {
        // A restored phone has the files but not the key; nothing can open them again.
        Timber.w("workspace unreadable: key lost")
        null
    } catch (e: Exception) {
        Timber.w("workspace skipped: %s", e.javaClass.simpleName)
        null
    }

    private fun summary(w: Workspace): WorkspaceSummary {
        val last = w.turns().lastOrNull()
        return WorkspaceSummary(w.id, w.name, w.updatedMs, last?.let { it.question.ifBlank { it.expired("…") } }.orEmpty().take(PREVIEW))
    }

    private fun media(id: String, ref: String) = "$id.$ref$MEDIA"

    private fun readBlob(name: String): ByteArray = crypt.open(name, File(dir, name).readBytes())

    private fun write(name: String, plain: ByteArray) = BlobCrypt.writeAtomic(File(dir, name), crypt.seal(name, plain))

    private companion object {
        const val SPACE = ".space"
        const val MEDIA = ".media"
        const val NOTES = "notes"
        const val PREVIEW = 120
        val NOTE_LIST = ListSerializer(AgentNote.serializer())
        val json = Json { ignoreUnknownKeys = true }
    }
}

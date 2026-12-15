package com.polyphemus.analyze.store

import java.io.File

/** App-private layout of the feature's files. */
class AnalyzeFiles(val root: File) {
    val client = File(root, "client")
    val server = File(root, "server")
    val models = File(root, "models")
    val layouts = File(root, "layouts")
    val jobs = File(root, "jobs")
    val sealedSecret = File(client, "secret.key.enc")
    val clientLayout = File(client, "layout.txt")
    private val uploaded = File(server, "uploaded")
    private val badKeysFile = File(server, "bad_keys")
    private val committed = File(client, "committed")
    private val lost = File(client, "lost")
    private val keysIdFile = File(client, "keys_id")
    private val unansweredFile = File(server, "unanswered")
    private val keyInfoFile = File(client, "info.json")
    private val paramSetFile = File(client, "param_set")
    private val staleFile = File(client, "stale")

    /** Lives in [client], so it goes with the key set. */
    var keyInfo: KeyInfo?
        get() = runCatching { KeyInfo.parse(keyInfoFile.readText()) }.getOrNull()
        set(v) {
            if (v == null) keyInfoFile.delete() else writeAtomic(keyInfoFile, v.toJson().toByteArray())
        }

    /** The parameter set the key set was made in; written last, so it marks a complete key set. */
    var paramSet: String?
        get() = runCatching { paramSetFile.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        set(v) {
            if (v == null) paramSetFile.delete() else writeAtomic(paramSetFile, v.toByteArray())
        }

    fun hasKeySet(): Boolean =
        paramSet != null && sealedSecret.isFile && clientLayout.isFile && File(client, "cc.bin").isFile &&
            File(client, "public.key").isFile

    /** Key material without a parameter set is not a key set; it goes with its jobs. */
    fun dropIncompleteKeySet(): Boolean {
        if (paramSet != null || !client.exists()) return false
        dropKeySet()
        jobs.deleteRecursively()
        return true
    }

    fun partFile(part: String): File = File(server, PART_FILES.getValue(part))

    fun serverPartsPresent(): Boolean = PARTS.all { partFile(it).isFile }

    fun uploadedParts(): Set<String> =
        if (uploaded.isFile) uploaded.readLines().map { it.trim() }.filter { it in PARTS }.toSet() else emptySet()

    fun markUploaded(part: String) {
        server.mkdirs()
        writeAtomic(uploaded, (uploadedParts() + part).joinToString("\n").toByteArray())
    }

    fun clearUploaded() {
        uploaded.delete()
    }

    /** Commits the server rejected with `bad_keys` since this key set was made. */
    var badKeys: Int
        get() = runCatching { badKeysFile.readText().trim().toInt() }.getOrDefault(0)
        set(v) {
            if (v <= 0) {
                badKeysFile.delete()
            } else {
                server.mkdirs()
                writeAtomic(badKeysFile, v.toString().toByteArray())
            }
        }

    var isCommitted: Boolean
        get() = committed.isFile
        set(v) {
            if (v) writeAtomic(committed, "1".toByteArray()) else committed.delete()
        }

    /** The 32-hex id this key set is committed under (SPEC §3 Key set id); null when never set. */
    var keysId: String?
        get() = runCatching { keysIdFile.readText().trim() }.getOrNull()
            ?.takeIf { s -> s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' } }
        set(v) {
            if (v == null) keysIdFile.delete() else writeAtomic(keysIdFile, v.toByteArray())
        }

    /** A commit of this key set got no reply: the server may hold, still run or have dropped it. */
    var commitUnanswered: Boolean
        get() = unansweredFile.isFile
        set(v) {
            if (v) writeAtomic(unansweredFile, "1".toByteArray()) else unansweredFile.delete()
        }

    /** The secret key of this key set cannot be opened; set until the user discards the key set. */
    var keysLost: Boolean
        get() = lost.isFile
        set(v) {
            if (v) writeAtomic(lost, "1".toByteArray()) else lost.delete()
        }

    /** A committed key set stopped being usable and the user has not yet answered the prompt. */
    val askKeySync: Boolean
        get() = runCatching { staleFile.readText() }.getOrNull() == "ask"

    fun markStale() = writeAtomic(staleFile, "ask".toByteArray())

    fun keySyncAnswered() {
        staleFile.delete()
    }

    /** Rotations the key set was made for, as the native keygen lists them; null when unlisted. */
    fun keyRotations(): Set<Int>? = runCatching {
        File(client, "rotations.txt").readLines().filter { it.isNotBlank() }.map { it.trim().toInt() }.toSet()
    }.getOrNull()

    /** Server-side state belongs to one token; a new token starts without it. */
    fun resetTokenState() {
        keySyncAnswered()
        clearUploaded()
        isCommitted = false
        commitUnanswered = false
        badKeys = 0
        jobs.deleteRecursively()
    }

    fun modelDir(id: String): File = File(models, id)

    /** File name to SHA-256 of each downloaded file of pack [id] that passed its check. */
    fun verified(id: String): Map<String, String> {
        val record = File(modelDir(id), VERIFIED)
        if (!record.isFile) return emptyMap()
        return record.readLines().mapNotNull { l -> l.split(' ').takeIf { it.size == 2 } }.associate { it[0] to it[1] }
    }

    fun setVerified(id: String, shas: Map<String, String>) {
        val text = shas.entries.joinToString("\n") { "${it.key} ${it.value}" }
        writeAtomic(File(modelDir(id), VERIFIED), text.toByteArray())
    }

    fun prepareKeyDirs() {
        client.deleteRecursively()
        server.deleteRecursively()
        client.mkdirs()
        server.mkdirs()
    }

    /** The local key set and its upload state; the token, packs and pending jobs stay. */
    fun dropKeySet() {
        client.deleteRecursively()
        server.deleteRecursively()
    }

    fun dropServerParts() {
        server.deleteRecursively()
    }

    fun pendingJobs(): List<PendingJob> =
        jobs.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> runCatching { PendingJob.parse(f.readText()) }.getOrNull() }
            .sortedBy { it.submittedAt }

    fun savePending(p: PendingJob) {
        jobs.mkdirs()
        writeAtomic(File(jobs, "${p.id}.json"), p.toJson().toByteArray())
    }

    fun dropPending(id: String) {
        File(jobs, "$id.json").delete()
    }

    fun wipe() {
        root.deleteRecursively()
    }

    companion object {
        val PARTS = listOf("cc", "mult", "rot")
        const val VERIFIED = "verified"
        const val VERSION = "version"
        const val NEXT = "next"

        /** What every pack of [id] holds beside its `.pte`. */
        fun packFiles(id: String): List<String> =
            listOf("heads_packed.json", "heads_packed.hdr") + if (id == "face") emptyList() else listOf("proj.bin")

        private val PART_FILES = mapOf("cc" to "cc.bin", "mult" to "mult.key", "rot" to "rot.key")

        /** Temp file in the same directory, then rename, so a reader never sees a torn file. */
        fun writeAtomic(dest: File, bytes: ByteArray) {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete()
                error("cannot rename ${tmp.name}")
            }
        }
    }
}

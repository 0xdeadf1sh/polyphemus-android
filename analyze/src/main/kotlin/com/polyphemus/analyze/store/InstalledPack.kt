package com.polyphemus.analyze.store

import com.polyphemus.analyze.face.FaceCrop
import com.polyphemus.analyze.pipeline.Embedder
import com.polyphemus.analyze.specialist.SpecialistMeta
import java.io.File

/** A model pack whose every file is on the phone and passed its SHA-256 check. */
data class InstalledPack(
    val id: String,
    /** The pack's `version` file; null when it has none. */
    val version: String?,
    /** When the newest model file was downloaded. */
    val fetchedAt: Long,
    /** All pack files together. */
    val bytes: Long,
    /** Input side in pixels; null when the metadata cannot be decoded. */
    val side: Int?,
    val dim: Int,
    /** Of the embedder's `.pte`. */
    val sha256: String,
) {
    companion object {
        private val VERSION = Regex("[A-Za-z0-9._-]{1,24}")

        fun read(files: AnalyzeFiles, id: String): InstalledPack? {
            val dir = files.modelDir(id)
            val have = files.verified(id).filterKeys { File(dir, it).isFile }
            val sha = have.entries.firstOrNull { it.key.endsWith(".pte") }?.value ?: return null
            if (!have.keys.containsAll(AnalyzeFiles.packFiles(id))) return null
            val version = if (AnalyzeFiles.VERSION in have) {
                File(dir, AnalyzeFiles.VERSION).takeIf { it.length() <= 64 }?.readText()?.trim()?.takeIf(VERSION::matches)
            } else {
                null
            }
            val side = if (id == "face") {
                FaceCrop.SIZE
            } else {
                runCatching { SpecialistMeta.parse(File(dir, "heads_packed.json").readText()).res }.getOrNull()
            }
            return InstalledPack(
                id = id,
                version = version,
                fetchedAt = (have.keys - AnalyzeFiles.VERSION).maxOf { File(dir, it).lastModified() },
                bytes = have.keys.sumOf { File(dir, it).length() },
                side = side,
                dim = Embedder.DIM,
                sha256 = sha,
            )
        }
    }
}

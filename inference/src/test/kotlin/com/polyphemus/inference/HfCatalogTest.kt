package com.polyphemus.inference

import com.polyphemus.core.common.PolyphemusDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class HfCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val repo = "u/lstm-metabonet"
    private val pte = ByteArray(1000) { it.toByte() }
    private val desc = """{"format":"t1dm-zoo-1","id":"zoo-lstm"}""".toByteArray()

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).hex()
    private fun gitSha1(b: ByteArray) = MessageDigest.getInstance("SHA-1")
        .apply { update("blob ${b.size}\u0000".toByteArray()) }.digest(b).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun siblings(pteSha: String = sha256(pte)) = JSONObject().put(
        "siblings",
        JSONArray()
            .put(JSONObject().put("rfilename", "README.md").put("size", 1))
            .put(JSONObject().put("rfilename", "zoo-lstm.descriptor.json").put("size", desc.size).put("blobId", gitSha1(desc)))
            .put(
                JSONObject().put("rfilename", "zoo-lstm.xnnpack.pte").put("size", pte.size)
                    .put("lfs", JSONObject().put("sha256", pteSha)),
            ),
    ).toString()

    private fun catalog(models: File, routes: Map<String, ByteArray>) = HfCatalog(
        models, tmp.newFolder("hf"), Unconfined, collection = "u/c", base = "https://h",
        get = { url -> ByteArrayInputStream(routes[url] ?: throw IOException("404 $url")) },
    )

    @Test fun collectionKeepsModelsInOrder() {
        val json = """{"items":[{"type":"model","id":"u/a"},{"type":"dataset","id":"u/d"},{"type":"model","id":"u/b"}]}"""
        assertEquals(listOf("u/a", "u/b"), HfCatalog.parseCollection(json))
    }

    @Test fun downloadInstallsDescriptorAndArtifactOnly() = runTest {
        val models = tmp.newFolder("models")
        val c = catalog(
            models,
            mapOf(
                "https://h/api/models/$repo?blobs=true" to siblings().toByteArray(),
                "https://h/$repo/resolve/main/zoo-lstm.descriptor.json" to desc,
                "https://h/$repo/resolve/main/zoo-lstm.xnnpack.pte" to pte,
            ),
        )
        assertEquals(listOf("zoo-lstm"), c.download(repo))
        assertEquals(setOf("zoo-lstm.descriptor.json", "zoo-lstm.xnnpack.pte"), models.list()!!.toSet())
        assertEquals(mapOf(repo to listOf("zoo-lstm")), c.state.value.installed)
        assertTrue(c.state.value.downloading.isEmpty())
        assertEquals(listOf("zoo-lstm"), c.forget(repo))
        assertTrue(c.state.value.installed.isEmpty())
    }

    @Test fun aHashMismatchInstallsNothing() = runTest {
        val models = tmp.newFolder("models")
        val c = catalog(
            models,
            mapOf(
                "https://h/api/models/$repo?blobs=true" to siblings(pteSha = "0".repeat(64)).toByteArray(),
                "https://h/$repo/resolve/main/zoo-lstm.descriptor.json" to desc,
                "https://h/$repo/resolve/main/zoo-lstm.xnnpack.pte" to pte,
            ),
        )
        assertNull(c.download(repo))
        assertTrue(models.list()!!.isEmpty())
        assertTrue(repo in c.state.value.failed)
        assertFalse(repo in c.state.value.installed)
    }

    @Test fun offlineKeepsTheCachedList() = runTest {
        val models = tmp.newFolder("models")
        val list = """{"items":[{"type":"model","id":"u/a"}]}""".toByteArray()
        val routes = mutableMapOf("https://h/api/collections/u/c" to list)
        val hf = tmp.newFolder("state")
        fun make() = HfCatalog(models, hf, Unconfined, "u/c", "https://h", { url ->
            ByteArrayInputStream(routes[url] ?: throw IOException("404"))
        })
        make().refresh()
        routes.clear()
        val c = make()
        c.load()
        c.refresh()
        assertEquals(listOf("u/a"), c.state.value.repos)
        assertTrue(c.state.value.offline)
    }

    private object Unconfined : PolyphemusDispatchers {
        override val main = Dispatchers.Unconfined
        override val default = Dispatchers.Unconfined
        override val io = Dispatchers.Unconfined
        override val inference = Dispatchers.Unconfined
        override val game = Dispatchers.Unconfined
    }
}

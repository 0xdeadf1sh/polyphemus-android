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
    private val desc = """{"format":"t1dm-zoo-1","id":"zoo-lstm","artifact":"zoo-lstm.xnnpack.pte"}""".toByteArray()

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

    private val t1dRepo = "u/t1dmai-d16-t1d-cgm"
    private val head = ByteArray(300) { (it * 7).toByte() }
    private val stray = ByteArray(10)
    private fun t1dDesc(headFile: String) =
        """{"id":"t1dmai-d16","artifact":"t1dmai-d16.xnnpack.pte","head":{"file":"$headFile"}}""".toByteArray()

    private fun t1dSiblings(d: ByteArray) = JSONObject().put(
        "siblings",
        JSONArray()
            .put(JSONObject().put("rfilename", "README.md").put("size", 1))
            .put(JSONObject().put("rfilename", "figures/clarke.png").put("size", 1))
            .put(JSONObject().put("rfilename", "stray.bin").put("size", stray.size).put("blobId", gitSha1(stray)))
            .put(JSONObject().put("rfilename", "t1dmai-d16.xnnpack.descriptor.json").put("size", d.size).put("blobId", gitSha1(d)))
            .put(JSONObject().put("rfilename", "t1dmai-d16.head.bin").put("size", head.size).put("blobId", gitSha1(head)))
            .put(
                JSONObject().put("rfilename", "t1dmai-d16.xnnpack.pte").put("size", pte.size)
                    .put("lfs", JSONObject().put("sha256", sha256(pte))),
            ),
    ).toString()

    private fun t1dRoutes(d: ByteArray) = mapOf(
        "https://h/api/models/$t1dRepo?blobs=true" to t1dSiblings(d).toByteArray(),
        "https://h/$t1dRepo/resolve/main/t1dmai-d16.xnnpack.descriptor.json" to d,
        "https://h/$t1dRepo/resolve/main/t1dmai-d16.xnnpack.pte" to pte,
        "https://h/$t1dRepo/resolve/main/t1dmai-d16.head.bin" to head,
        "https://h/$t1dRepo/resolve/main/stray.bin" to stray,
    )

    @Test fun downloadInstallsTheHeadTheDescriptorNames() = runTest {
        val models = tmp.newFolder("models")
        val c = catalog(models, t1dRoutes(t1dDesc("t1dmai-d16.head.bin")))
        assertEquals(listOf("t1dmai-d16"), c.download(t1dRepo))
        assertEquals(
            setOf("t1dmai-d16.xnnpack.descriptor.json", "t1dmai-d16.xnnpack.pte", "t1dmai-d16.head.bin"),
            models.list()!!.toSet(),
        )
        assertTrue(head.contentEquals(File(models, "t1dmai-d16.head.bin").readBytes()))
    }

    @Test fun aDescriptorNamingAMissingFileInstallsNothing() = runTest {
        val models = tmp.newFolder("models")
        val c = catalog(models, t1dRoutes(t1dDesc("absent.head.bin")))
        assertNull(c.download(t1dRepo))
        assertTrue(models.list()!!.isEmpty())
        assertTrue(t1dRepo in c.state.value.failed)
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

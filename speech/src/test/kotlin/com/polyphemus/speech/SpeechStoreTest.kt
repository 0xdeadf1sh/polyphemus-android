package com.polyphemus.speech

import com.polyphemus.core.common.DefaultPolyphemusDispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class SpeechStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatchers = DefaultPolyphemusDispatchers(main = Dispatchers.Unconfined, io = Dispatchers.Unconfined)

    @Test fun wrongBytesAreCorruptAndNotInstalled() = runTest {
        val m = SpeechModel.MOONSHINE
        val store = SpeechStore(tmp.root, dispatchers) { url, _ ->
            val f = m.files.first { url.endsWith("/${it.name}") }
            SpeechStore.Body(ByteArrayInputStream(ByteArray(minOf(f.size, 1024).toInt())), 0)
        }
        if (tmp.root.usableSpace < m.bytes + (64L shl 20)) return@runTest
        assertFalse(store.download(m))
        assertEquals(SpeechStore.Failure.CORRUPT, store.state.value.failed[m])
        assertTrue(m !in store.state.value.installed)
        assertFalse(File(store.dir(m), "ready").exists())
    }

    @Test fun pinsEveryFileToTheRevision() = runTest {
        val m = SpeechModel.PARAKEET
        val asked = mutableListOf<String>()
        val store = SpeechStore(tmp.root, dispatchers, base = "https://h") { url, _ -> asked += url; error("offline") }
        if (tmp.root.usableSpace < m.bytes + (64L shl 20)) return@runTest
        assertFalse(store.download(m))
        assertEquals("https://h/${m.repo}/resolve/${m.revision}/${m.files[0].name}", asked.single())
        assertEquals(SpeechStore.Failure.NETWORK, store.state.value.failed[m])
    }

    @Test fun loadReadsTheMarkerAndTheChoice() = runTest {
        File(tmp.root, "moonshine").apply { mkdirs() }.resolve("ready").writeText(SpeechModel.MOONSHINE.revision)
        File(tmp.root, "parakeet").apply { mkdirs() }.resolve("ready").writeText("stale")
        val store = SpeechStore(tmp.root, dispatchers) { _, _ -> error("no") }
        store.load()
        assertEquals(setOf(SpeechModel.MOONSHINE), store.state.value.installed)
        assertEquals(SpeechModel.MOONSHINE, store.state.value.active)
    }

    @Test fun samplesSkipTheHeader() {
        val wav = ByteArray(44) + byteArrayOf(0x00, 0x40, 0x00, 0xC0.toByte())
        val s = Transcriber.samples(wav)
        assertEquals(2, s.size)
        assertEquals(0.5f, s[0], 1e-6f)
        assertEquals(-0.5f, s[1], 1e-6f)
    }
}

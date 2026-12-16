package com.polyphemus.agent

import com.polyphemus.sync.InMemoryTokenStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentServersTest {
    private val kv = HashMap<String, String>()
    private val tokens = InMemoryTokenStore()
    private var ids = 0
    private val store = AgentServers({ kv[it] }, { k, v, _ -> kv[k] = v }, tokens, { 0L }, { "s${ids++}" })

    private fun draft(url: String, id: String? = null, key: String = "", http: Boolean = false, clear: Boolean = false) =
        ServerDraft(id, "pc", url, http, key, clear)

    @Test fun remoteIsOffUntilSwitchedOn() = runTest {
        assertFalse(store.remoteAllowed())
        kv[AgentKeys.REMOTE] = "1"
        assertTrue(store.remoteAllowed())
    }

    @Test fun theKeyNeverReachesKv() = runTest {
        store.save(draft("https://pc:8080", key = "hunter2"))
        assertEquals("hunter2", store.apiKey("s0"))
        assertTrue(kv.values.none { "hunter2" in it })
    }

    @Test fun aBlankKeyKeepsTheStoredOne() = runTest {
        store.save(draft("https://pc:8080", key = "k"))
        store.save(draft("https://pc:8080/llm", id = "s0"))
        assertEquals("k", store.apiKey("s0"))
        assertEquals("https://pc:8080/llm", store.all().single().url)
    }

    @Test fun anotherOriginDropsTheKeyAndTheModel() = runTest {
        store.save(draft("https://pc:8080", key = "k"))
        store.pick("s0", "qwen")
        store.save(draft("https://other:8080", id = "s0"))
        assertNull(store.apiKey("s0"))
        assertNull(store.all().single().model)
    }

    @Test fun clearingRemovesTheKey() = runTest {
        store.save(draft("https://pc:8080", key = "k"))
        store.save(draft("https://pc:8080", id = "s0", clear = true))
        assertNull(store.apiKey("s0"))
    }

    @Test fun plainHttpIsBoundToTheHostItWasAllowedFor() = runTest {
        assertEquals("pc", store.save(draft("http://pc:8080", http = true))!!.cleartextHost)
        assertNull(store.save(draft("http://pc:8080"))!!.cleartextHost)
        assertNull(store.save(draft("https://pc:8080", http = true))!!.cleartextHost)
    }

    @Test fun anInvalidUrlWritesNothing() = runTest {
        assertNull(store.save(draft("ftp://pc", key = "k")))
        assertNull(store.save(draft("https://user:pw@pc", key = "k")))
        assertTrue(kv.isEmpty())
    }

    @Test fun removingForgetsKeyAndSelection() = runTest {
        store.save(draft("https://pc:8080", key = "k"))
        store.pick("s0", "qwen")
        assertEquals("s0", store.selectedId())
        store.remove("s0")
        assertTrue(store.all().isEmpty())
        assertNull(store.apiKey("s0"))
        assertNull(store.selectedId())
    }

    @Test fun anOlderServerGetsTheNewSwitchesOnAndKeepsItsOwnChoices() = runTest {
        kv[AgentKeys.SERVERS] = """[{"id":"s0","name":"pc","url":"https://pc:8080","groups":["GLUCOSE","MEALS"]}]"""
        val was = store.all().single()
        assertTrue(was.groups.containsAll(setOf(DataGroup.GLUCOSE, DataGroup.ROUTES, DataGroup.SETTINGS)))
        assertFalse("switched off by hand", DataGroup.INSULIN in was.groups)
        store.save(ServerDraft("s0", "pc", "https://pc:8080", false, groups = was.groups - DataGroup.ROUTES))
        store.pick("s0", "m")
        assertFalse("stays off", DataGroup.ROUTES in store.all().single().groups)
    }

    @Test fun anUnreadableListIsEmpty() = runTest {
        kv[AgentKeys.SERVERS] = "{"
        assertTrue(store.all().isEmpty())
    }
}

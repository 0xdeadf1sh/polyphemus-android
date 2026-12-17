package com.polyphemus.agent

import com.polyphemus.core.common.cleartextHostOf
import com.polyphemus.core.common.serverUrlValid
import com.polyphemus.sync.TokenStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import java.util.UUID

/** One copy of each kv key. */
object AgentKeys {
    /** The privacy switch; off unless "1". */
    const val REMOTE = "privacy.agent_remote"

    /** After a reply, the conversation is sent once more to guess the next question. */
    const val GUESS = "privacy.agent_guess"
    const val SERVERS = "agent.servers"
    const val SELECTED = "agent.server"

    /** [AgentPrefs]. */
    const val PREFS = "agent.prefs"

    /** [ModelScores]. */
    const val SCORES = "agent.scores"
    internal const val TOKEN_PREFIX = "agent."
}

/** A llama.cpp server the user added. Its API key is in the [TokenStore], never here. */
@Serializable
data class AgentServer(
    val id: String,
    val name: String,
    val url: String,
    /** The one host plain http may reach; null = https only. */
    val cleartextHost: String? = null,
    val model: String? = null,
    /** What this server may be shown. */
    val groups: Set<DataGroup> = DataGroup.DEFAULT,
    /** The switches there were when [groups] was stored; a later one starts on. */
    val offered: Set<DataGroup> = DataGroup.FIRST,
) {
    internal fun caughtUp(): AgentServer {
        val all = DataGroup.entries.toSet()
        return if (offered == all) this else copy(groups = groups + (all - offered), offered = all)
    }
}

/** What the editor hands over; null [id] adds a server. */
data class ServerDraft(
    val id: String?,
    val name: String,
    val url: String,
    val allowCleartext: Boolean,
    /** Blank keeps the stored key, unless the URL moved to another origin. */
    val apiKey: String = "",
    val clearKey: Boolean = false,
    val groups: Set<DataGroup> = DataGroup.DEFAULT,
)

class AgentServers(
    private val getKv: suspend (String) -> String?,
    private val putKv: suspend (String, String, Long) -> Unit,
    private val tokens: TokenStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val writes = Mutex()

    suspend fun remoteAllowed(): Boolean = getKv(AgentKeys.REMOTE) == "1"

    suspend fun all(): List<AgentServer> {
        val raw = getKv(AgentKeys.SERVERS)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<AgentServer>>(raw).map { it.caughtUp() } }
            .onFailure { Timber.tag(TAG).w("server list unreadable: %s", it.javaClass.simpleName) }
            .getOrDefault(emptyList())
    }

    suspend fun selectedId(): String? = getKv(AgentKeys.SELECTED)?.takeIf { it.isNotBlank() }

    /** Null when the URL is invalid; nothing is written then. */
    suspend fun save(draft: ServerDraft): AgentServer? = writes.withLock {
        val url = draft.url.trim().trimEnd('/')
        if (!serverUrlValid(url) || url.toHttpUrlOrNull() == null) return null
        val list = all()
        val old = list.firstOrNull { it.id == draft.id }
        val moved = old != null && originOf(old.url) != originOf(url)
        val server = AgentServer(
            id = old?.id ?: newId(),
            name = draft.name.trim().ifEmpty { url.toHttpUrlOrNull()?.host.orEmpty() },
            url = url,
            cleartextHost = if (draft.allowCleartext) cleartextHostOf(url) else null,
            model = old?.model.takeIf { !moved },
            groups = draft.groups,
            offered = DataGroup.entries.toSet(),
        )
        // The old key goes before the new URL lands, so it can never be sent to the new origin.
        if (moved || draft.clearKey) tokens.remove(tokenId(server.id))
        write(if (old == null) list + server else list.map { if (it.id == server.id) server else it })
        if (draft.apiKey.isNotBlank()) tokens.put(tokenId(server.id), draft.apiKey.trim())
        server
    }

    suspend fun remove(id: String) = writes.withLock {
        tokens.remove(tokenId(id))
        write(all().filter { it.id != id })
        if (selectedId() == id) putKv(AgentKeys.SELECTED, "", clock())
    }

    /** Makes [model] on server [id] the one the workspace talks to. */
    suspend fun pick(id: String, model: String) = writes.withLock {
        val list = all()
        if (list.none { it.id == id }) return@withLock
        write(list.map { if (it.id == id) it.copy(model = model) else it })
        putKv(AgentKeys.SELECTED, id, clock())
    }

    /** Unreadable counts as absent: a restore brings the wrapped blob but not its Keystore key. */
    suspend fun apiKey(id: String): String? = try {
        tokens.get(tokenId(id))?.takeIf { it.isNotBlank() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.tag(TAG).w("API key unreadable: %s", e.javaClass.simpleName)
        null
    }

    private suspend fun write(list: List<AgentServer>) =
        putKv(AgentKeys.SERVERS, json.encodeToString(list), clock())

    private fun tokenId(id: String) = AgentKeys.TOKEN_PREFIX + id

    private companion object {
        const val TAG = "AgentServers"
        val json = Json { ignoreUnknownKeys = true }

        fun originOf(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }
    }
}

package com.polyphemus.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/** What a server said the last time it was asked in this process. */
sealed interface ServerStatus {
    data object Checking : ServerStatus
    data class Up(val models: List<RemoteModel>) : ServerStatus
    data class Down(val why: AgentFail, val httpStatus: Int?) : ServerStatus
}

data class AgentState(
    /** Null until the store has been read. */
    val servers: List<AgentServer>? = null,
    val selectedId: String? = null,
    /** Servers with a stored API key. */
    val keyed: Set<String> = emptySet(),
    val status: Map<String, ServerStatus> = emptyMap(),
)

/** Servers are contacted on request only, never by opening a screen. */
class AgentController(
    private val servers: AgentServers,
    private val client: LlamaClient,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = _state.asStateFlow()

    private val checks = HashMap<String, Job>()

    /** Disk only. */
    fun load() = act { reload() }

    fun save(draft: ServerDraft) = act {
        val saved = servers.save(draft) ?: return@act
        reload()
        check(saved.id)
    }

    fun remove(id: String) = act {
        cancelCheck(id)
        servers.remove(id)
        reload()
    }

    fun pick(id: String, model: String) = act {
        servers.pick(id, model)
        reload()
    }

    fun check(id: String) {
        synchronized(checks) {
            checks.remove(id)?.cancel()
            checks[id] = scope.launch { runCheck(id) }
        }
    }

    /** The switch went off or Offline on: requests in flight stop and their answers are dropped. */
    fun stop() {
        synchronized(checks) {
            checks.values.forEach { it.cancel() }
            checks.clear()
        }
        _state.update { it.copy(status = emptyMap()) }
    }

    private suspend fun runCheck(id: String) {
        val status = try {
            val server = servers.all().firstOrNull { it.id == id } ?: return
            show(id, ServerStatus.Checking)
            ServerStatus.Up(client.models(server))
        } catch (e: AgentException) {
            ServerStatus.Down(e.why, e.status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w("check failed: %s", e.javaClass.simpleName)
            ServerStatus.Down(AgentFail.UNREACHABLE, null)
        }
        show(id, status)
    }

    /** Written under the lock that cancels, so a cancelled check cannot publish after [stop]. */
    private suspend fun show(id: String, status: ServerStatus) {
        val me = kotlin.coroutines.coroutineContext[Job]
        synchronized(checks) {
            if (me?.isActive == false) return
            _state.update { it.copy(status = it.status + (id to status)) }
        }
    }

    private fun cancelCheck(id: String) = synchronized(checks) {
        checks.remove(id)?.cancel()
        _state.update { it.copy(status = it.status - id) }
    }

    private suspend fun reload() {
        val list = servers.all()
        val keyed = list.filter { servers.apiKey(it.id) != null }.map { it.id }.toSet()
        val selected = servers.selectedId()?.takeIf { id -> list.any { it.id == id } }
        _state.update { it.copy(servers = list, selectedId = selected, keyed = keyed) }
    }

    /** The scope has no handler, so a storage failure is logged here rather than thrown into it. */
    private fun act(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "server store failed")
        }
    }

    private companion object {
        const val TAG = "AgentController"
    }
}

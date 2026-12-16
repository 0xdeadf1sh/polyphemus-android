package com.polyphemus.app.agent

import com.polyphemus.agent.LowAlert
import com.polyphemus.agent.Trouble
import com.polyphemus.app.di.AppContainer
import com.polyphemus.app.notify.BgGlanceComputer
import com.polyphemus.app.notify.GlyStatus
import com.polyphemus.app.notify.PredictiveCrossing
import com.polyphemus.app.notify.STALE_MIN
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** What stops the workspace from opening; null when a model is chosen and may be reached. */
suspend fun AppContainer.workspaceBlock(): Trouble? {
    val chosen = agentServers.selectedId()?.let { id -> agentServers.all().firstOrNull { it.id == id } }
    return when {
        chosen?.model == null -> Trouble.NO_SERVER
        !agentServers.remoteAllowed() -> Trouble.OFF
        settingsStore.currentOffline() -> Trouble.OFFLINE
        else -> null
    }
}

/** The header's own low status, so the workspace and its model never disagree with it. */
suspend fun AppContainer.lowAlert(): LowAlert? {
    val readings = withTimeoutOrNull(READ_MS) { glanceReadings.first() }?.first ?: return null
    val now = System.currentTimeMillis()
    val age = readings.latest?.rxWallMs?.let { (now - it).coerceAtLeast(0L) }
    val status = BgGlanceComputer.status(
        inferenceState.value, alarmConfigFlow.value.thresholds, alarmFanEdges, now, age, STALE_MIN, readings.lastMeasured,
    )
    return when {
        status is GlyStatus.Now && status.kind == PredictiveCrossing.Kind.HYPO -> LowAlert(null)
        status is GlyStatus.Excursion && status.kind == PredictiveCrossing.Kind.HYPO -> LowAlert(status.atMs)
        else -> null
    }
}

private const val READ_MS = 2_000L

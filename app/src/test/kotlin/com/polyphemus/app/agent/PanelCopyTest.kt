package com.polyphemus.app.agent

import com.polyphemus.core.model.CgmSourceDescriptor
import com.polyphemus.core.model.CgmSourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PanelCopyTest {
    @Test fun onlyPlainSettingsFromTheAllowlistAreCopied() {
        val kv = mapOf(
            "calc.target_low" to "70", "alarm.low_mgdl" to "75",
            "agent.servers" to "[]", "agent.server" to "s0", "backup.tree_uri" to "content://x",
            "nightscout.token" to "abc", "privacy.app_lock" to "1",
            "alerts.sound" to "content://media/1", "ui.note" to "https://pc:8080",
        )
        assertEquals(listOf(listOf("alarm.low_mgdl", "75"), listOf("calc.target_low", "70")), PanelCopy.settings(kv))
        assertEquals("thresholds go with glucose", emptyList<Any>(), PanelCopy.settings(kv, glucose = false))
    }

    @Test fun aSensorIsNamedByItsCounter() {
        val d = CgmSourceDescriptor(
            id = CgmSourceId("x"), vendorId = "aidexx", sensorModelId = "aidex_x", advertName = "AiDEX X-SERIAL1",
            displayName = "AiDEX X SERIAL1", serialSuffix = "SERIAL1", warmupWindowMin = 60, passiveOnly = false, ordinal = 3,
        )
        assertEquals("CGM #3", PanelCopy.label(d))
        assertFalse("SERIAL" in PanelCopy.label(d))
    }
}

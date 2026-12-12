package com.example

import com.example.audio.PcStudioScriptGenerator
import com.example.audio.StreamSessionState
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun defaultAutoShutdown_isThirtyMinutes() {
        val config = StreamConfig()
        assertEquals(30, config.autoShutdownMinutes)
    }

    @Test
    fun pcStudioScript_includesRmicAckHeartbeat() {
        val script = PcStudioScriptGenerator.generatePythonReceiver(StreamConfig())
        assertTrue(script.contains("NOMIC_ACK"))
        assertTrue(script.contains("<BBBBIHHII"))
    }

    @Test
    fun triggerAutoShutdown_updatesStateAndEmitsEvent() {
        val before = StreamSessionState.autoShutdownEvents.value
        StreamSessionState.triggerAutoShutdown("Auto-shutdown: no PC connected for 30m")
        val after = StreamSessionState.autoShutdownEvents.value
        val telemetry = StreamSessionState.telemetry.value
        assertTrue(after >= before && after > 0L)
        assertEquals(StreamStatus.STANDBY, telemetry.status)
        assertNotNull(telemetry.autoShutdownMessage)
        StreamSessionState.resetToStandby()
    }
}


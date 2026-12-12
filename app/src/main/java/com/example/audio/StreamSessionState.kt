package com.example.audio

import com.example.model.StreamTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight immutable 30Hz meter snapshot decoupled from StreamTelemetry so
 * live VU animations ONLY redraw the Canvas microphone/meter layer (zero Scaffold recomposition).
 */
data class LiveMeterSnapshot(
    val ch1PeakDb: Float = -60f,
    val ch2PeakDb: Float = -60f,
    val ch1RmsDb: Float = -60f,
    val ch2RmsDb: Float = -60f,
    val ch1Clipped: Boolean = false,
    val ch2Clipped: Boolean = false
)

object StreamSessionState {

    private val _telemetry = MutableStateFlow(StreamTelemetry())
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _meters = MutableStateFlow(LiveMeterSnapshot())
    val meters: StateFlow<LiveMeterSnapshot> = _meters.asStateFlow()

    val isUiForegrounded = AtomicBoolean(true)
    val clipResetRequested = AtomicBoolean(false)

    fun setUiForegrounded(foregrounded: Boolean) {
        isUiForegrounded.set(foregrounded)
        _telemetry.update { it.copy(isMeteringSuspended = !foregrounded) }
        if (!foregrounded) {
            _meters.value = LiveMeterSnapshot()
        }
    }

    fun requestClipReset() {
        clipResetRequested.set(true)
        _meters.update { it.copy(ch1Clipped = false, ch2Clipped = false) }
        _telemetry.update { state ->
            state.copy(channelClipped = List(state.channelClipped.size) { false })
        }
    }

    fun publishMeters(
        ch1PeakDb: Float,
        ch2PeakDb: Float,
        ch1RmsDb: Float,
        ch2RmsDb: Float,
        ch1Clip: Boolean,
        ch2Clip: Boolean
    ) {
        _meters.value = LiveMeterSnapshot(
            ch1PeakDb = ch1PeakDb,
            ch2PeakDb = ch2PeakDb,
            ch1RmsDb = ch1RmsDb,
            ch2RmsDb = ch2RmsDb,
            ch1Clipped = ch1Clip,
            ch2Clipped = ch2Clip
        )
    }

    private val _autoShutdownEvents = MutableStateFlow(0L)
    val autoShutdownEvents: StateFlow<Long> = _autoShutdownEvents.asStateFlow()

    fun updateTelemetry(transform: (StreamTelemetry) -> StreamTelemetry) {
        _telemetry.update(transform)
    }

    fun triggerAutoShutdown(reason: String) {
        _meters.value = LiveMeterSnapshot()
        _telemetry.value = StreamTelemetry(
            isMeteringSuspended = !isUiForegrounded.get(),
            autoShutdownMessage = reason
        )
        _autoShutdownEvents.value = System.currentTimeMillis()
    }

    fun resetToStandby() {
        _meters.value = LiveMeterSnapshot()
        _telemetry.value = StreamTelemetry(
            isMeteringSuspended = !isUiForegrounded.get()
        )
    }
}

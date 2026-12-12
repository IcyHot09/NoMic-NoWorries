package com.example.audio

import com.example.model.StreamTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared in-process state bridge between MicStreamService and ConsoleViewModel.
 * Also coordinates zero-load screen-off meter suspension.
 */
object StreamSessionState {

    private val _telemetry = MutableStateFlow(StreamTelemetry())
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    val isUiForegrounded = AtomicBoolean(true)
    val clipResetRequested = AtomicBoolean(false)

    fun setUiForegrounded(foregrounded: Boolean) {
        isUiForegrounded.set(foregrounded)
        _telemetry.update { it.copy(isMeteringSuspended = !foregrounded) }
    }

    fun requestClipReset() {
        clipResetRequested.set(true)
        _telemetry.update { state ->
            state.copy(channelClipped = List(state.channelClipped.size) { false })
        }
    }

    fun updateTelemetry(transform: (StreamTelemetry) -> StreamTelemetry) {
        _telemetry.update(transform)
    }

    fun resetToStandby() {
        _telemetry.value = StreamTelemetry(
            isMeteringSuspended = !isUiForegrounded.get()
        )
    }
}

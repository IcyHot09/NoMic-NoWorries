package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.HardwareMicProber
import com.example.audio.MicStreamService
import com.example.audio.PcStudioScriptGenerator
import com.example.audio.StreamSessionState
import com.example.data.ConfigRepository
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.PhoneDspMode
import com.example.model.PrimaryMicChoice
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class ConsoleViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = ConfigRepository(application.applicationContext)

    val config: StateFlow<StreamConfig> = repo.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = StreamConfig()
    )

    val telemetry: StateFlow<StreamTelemetry> = StreamSessionState.telemetry

    val meters: StateFlow<com.example.audio.LiveMeterSnapshot> = StreamSessionState.meters

    private val _probe = MutableStateFlow(HardwareMicProber.probe(application.applicationContext))
    val probe: StateFlow<HardwareMicProbe> = _probe.asStateFlow()

    private val _pingResult = MutableStateFlow<String?>(null)
    val pingResult: StateFlow<String?> = _pingResult.asStateFlow()

    private val _userBanner = MutableStateFlow<String?>(null)
    val userBanner: StateFlow<String?> = _userBanner.asStateFlow()

    fun reprobeHardware() {
        _probe.value = HardwareMicProber.probe(getApplication())
    }

    fun clearUserBanner() {
        _userBanner.value = null
    }

    fun selectOutputMode(mode: OutputMode) {
        viewModelScope.launch {
            val current = config.value
            val updatedPort = when (mode) {
                OutputMode.VBAN_WIFI -> if (current.port in listOf(6985, 8080, 0)) 6980 else current.port
                OutputMode.RMIC_STUDIO_WIFI -> if (current.port in listOf(6980, 8080, 0)) 6985 else current.port
                OutputMode.WEB_OBS_LINK -> if (current.port in listOf(6980, 6985, 0)) 8080 else current.port
                OutputMode.WIRED_LINE_OUT -> 0
            }
            repo.updateConfig { it.copy(outputMode = mode, port = updatedPort) }
            reprobeHardware()
            if (telemetry.value.status == StreamStatus.STREAMING) {
                restartStreamWith(config.value.copy(outputMode = mode, port = updatedPort))
            }
        }
    }

    fun updateNetworkTarget(ip: String, portText: String, streamName: String) {
        val parsedPort = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: config.value.port
        viewModelScope.launch {
            repo.updateConfig {
                it.copy(
                    targetIp = ip.trim(),
                    port = parsedPort,
                    streamName = streamName.trim().take(16).ifBlank { "NoMic" }
                )
            }
        }
    }

    fun saveHostPreset(label: String, ip: String, portText: String, mode: OutputMode) {
        val cleanIp = ip.trim()
        if (!isValidHostOrIp(cleanIp)) {
            _userBanner.value = "Enter a valid Windows PC IPv4 address (e.g. 192.168.1.42)."
            return
        }
        val parsedPort = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: mode.defaultPort
        val cleanLabel = label.trim().ifBlank { "$cleanIp (${mode.shortLabel})" }
        viewModelScope.launch {
            repo.updateConfig { current ->
                val filtered = current.savedHosts.filterNot {
                    it.ip == cleanIp && it.port == parsedPort && it.mode == mode
                }
                current.copy(
                    targetIp = cleanIp,
                    port = parsedPort,
                    outputMode = mode,
                    savedHosts = (listOf(SavedHostPreset(cleanLabel, cleanIp, parsedPort, mode)) + filtered).take(8)
                )
            }
            _userBanner.value = "Saved host preset \"$cleanLabel\""
        }
    }

    fun applyHostPreset(preset: SavedHostPreset) {
        viewModelScope.launch {
            repo.updateConfig {
                it.copy(
                    outputMode = preset.mode,
                    targetIp = preset.ip,
                    port = preset.port
                )
            }
            if (telemetry.value.status == StreamStatus.STREAMING) {
                restartStreamWith(
                    config.value.copy(
                        outputMode = preset.mode,
                        targetIp = preset.ip,
                        port = preset.port
                    )
                )
            }
        }
    }

    fun deleteHostPreset(preset: SavedHostPreset) {
        viewModelScope.launch {
            repo.updateConfig { current ->
                current.copy(savedHosts = current.savedHosts.filterNot { it == preset })
            }
        }
    }

    fun selectAudioSource(source: AudioSourceOption) {
        updateAndRestartIfLive { current ->
            // Smart gain staging: RAW (UNPROCESSED) sits ~24-36 dB lower by Android CDD spec
            val smartGain = when {
                source == AudioSourceOption.UNPROCESSED && current.preampGainDb == 0 -> 24
                source != AudioSourceOption.UNPROCESSED && current.audioSource == AudioSourceOption.UNPROCESSED && current.preampGainDb == 24 -> 0
                else -> current.preampGainDb
            }
            current.copy(audioSource = source, preampGainDb = smartGain)
        }
    }

    fun selectChannelMode(channelMode: ChannelModeOption) {
        updateAndRestartIfLive { it.copy(channelMode = channelMode) }
    }

    fun selectSampleRate(rateHz: Int) {
        updateAndRestartIfLive { it.copy(sampleRateHz = rateHz) }
    }

    fun selectBitDepth(bitDepth: BitDepthOption) {
        updateAndRestartIfLive { it.copy(bitDepth = bitDepth) }
    }

    fun selectSamplesPerPacket(samples: Int) {
        updateAndRestartIfLive { it.copy(samplesPerPacket = samples) }
    }

    fun selectPreferredInputDevice(deviceId: Int?) {
        updateAndRestartIfLive { it.copy(preferredInputDeviceId = deviceId) }
    }

    fun selectPreampGainDb(gainDb: Int) {
        updateAndRestartIfLive { it.copy(preampGainDb = gainDb.coerceIn(0, 42)) }
    }

    fun toggleAutoLevelBoost() {
        updateAndRestartIfLive { it.copy(autoLevelBoost = !it.autoLevelBoost) }
    }

    fun selectPrimaryMicChoice(choice: PrimaryMicChoice) {
        updateAndRestartIfLive { it.copy(primaryMicChoice = choice) }
    }

    fun selectPhoneDspMode(mode: PhoneDspMode) {
        updateAndRestartIfLive { it.copy(phoneDspMode = mode) }
    }

    fun selectAutoShutdownMinutes(minutes: Int) {
        updateAndRestartIfLive { it.copy(autoShutdownMinutes = minutes.coerceAtLeast(0)) }
    }

    private fun updateAndRestartIfLive(transform: (StreamConfig) -> StreamConfig) {
        viewModelScope.launch {
            val next = transform(config.value)
            repo.updateConfig { next }
            if (telemetry.value.status == StreamStatus.STREAMING) {
                restartStreamWith(next)
            }
        }
    }

    fun startStream() {
        val current = config.value
        val currentProbe = HardwareMicProber.probe(getApplication())
        _probe.value = currentProbe

        when (current.outputMode) {
            OutputMode.VBAN_WIFI, OutputMode.RMIC_STUDIO_WIFI -> {
                if (!isValidHostOrIp(current.targetIp)) {
                    _userBanner.value = "Set a valid Windows PC IP address on the PC Link tab first."
                    return
                }
                if (currentProbe.localWifiIp == null) {
                    _userBanner.value = "Phone is not connected to a local Wi-Fi network."
                    return
                }
            }
            OutputMode.WEB_OBS_LINK -> {
                if (currentProbe.localWifiIp == null) {
                    _userBanner.value = "Connect to Wi-Fi so your Windows PC can reach the phone URL."
                    return
                }
            }
            OutputMode.WIRED_LINE_OUT -> {
                if (currentProbe.wiredOutputDeviceId == null) {
                    _userBanner.value = "Plug in a 3.5mm cable or USB-C DAC first (speaker disabled to prevent feedback)."
                    return
                }
            }
        }

        val ctx = getApplication<Application>()
        val intent = MicStreamService.createStartIntent(ctx, current)
        ContextCompat.startForegroundService(ctx, intent)
    }

    fun stopStream() {
        val ctx = getApplication<Application>()
        ctx.stopService(android.content.Intent(ctx, MicStreamService::class.java))
    }

    private fun restartStreamWith(updated: StreamConfig) {
        val ctx = getApplication<Application>()
        if (updated.outputMode == OutputMode.WIRED_LINE_OUT && probe.value.wiredOutputDeviceId == null) {
            stopStream()
            _userBanner.value = "Plug in a 3.5mm or USB-C DAC cable to activate Wired Line-Out."
            return
        }
        ContextCompat.startForegroundService(ctx, MicStreamService.createStartIntent(ctx, updated))
    }

    fun resetClipLeds() {
        StreamSessionState.requestClipReset()
    }

    fun sendUdpDiagnosticPing() {
        val current = config.value
        val ip = current.targetIp.trim()
        val port = current.port.coerceIn(1024, 65535)
        if (!isValidHostOrIp(ip)) {
            _pingResult.value = "Invalid IP address."
            return
        }
        _pingResult.value = "Sending UDP probe to $ip:$port..."
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val startNs = System.nanoTime()
                    val addr = InetAddress.getByName(ip)
                    val reachable = addr.isReachable(1200)
                    val msg = "NOMIC_PING".toByteArray(Charsets.US_ASCII)
                    DatagramSocket().use { sock ->
                        sock.send(DatagramPacket(msg, msg.size, addr, port))
                    }
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    if (reachable) {
                        "Host $ip reachable (~${elapsedMs}ms) · UDP probe sent to :$port"
                    } else {
                        "UDP probe dispatched to $ip:$port (ICMP ping filtered by Windows Firewall)"
                    }
                }.getOrElse { err ->
                    "Network error: ${err.message ?: err.javaClass.simpleName}"
                }
            }
            _pingResult.value = result
        }
    }

    fun generatePcScript(): String = PcStudioScriptGenerator.generatePythonReceiver(config.value)

    fun createExportScriptUri(): Uri? {
        return runCatching {
            val ctx = getApplication<Application>()
            val exportDir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "nomic_pc_studio.py")
            file.writeText(generatePcScript(), Charsets.UTF_8)
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        }.getOrNull()
    }

    fun isValidHostOrIp(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        val ipv4 = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")
        val hostname = Regex("^[a-zA-Z0-9][a-zA-Z0-9.-]{1,62}$")
        return ipv4.matches(trimmed) || hostname.matches(trimmed)
    }
}

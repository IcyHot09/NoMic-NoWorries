package com.example.viewmodel

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.HardwareMicProber
import com.example.audio.MicStreamService
import com.example.audio.StreamSessionState
import com.example.data.ConfigRepository
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.DiscoveredPc
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.PairedPcDevice
import com.example.model.PhoneDspMode
import com.example.model.PrimaryMicChoice
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import com.example.network.LanDiscoveryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    @Volatile
    private var resolvedPhoneId: String = ""
    @Volatile
    private var userManuallyStopped: Boolean = false
    @Volatile
    private var autoConnectInFlight: Boolean = false
    @Volatile
    private var uiForegrounded: Boolean = true

    private val discoveryManager = LanDiscoveryManager(
        scope = viewModelScope,
        phoneIdProvider = { resolvedPhoneId.ifBlank { config.value.phoneDeviceId } },
        micCountProvider = { _probe.value.microphones.size.coerceAtLeast(1) },
        pairedPcIdsProvider = { config.value.pairedPcs.map { it.pcId }.toSet() },
        onPcBeaconSeen = ::handlePcBeaconSeen,
        onPairConfirmedByPc = { pc ->
            viewModelScope.launch {
                savePairedPc(pc)
                _userBanner.value = "Paired with ${pc.pcName}"
            }
        }
    )

    val discoveredPcs: StateFlow<List<DiscoveredPc>> = discoveryManager.discoveredPcs

    init {
        viewModelScope.launch {
            resolvedPhoneId = repo.ensurePhoneDeviceId()
            discoveryManager.start()
        }
        viewModelScope.launch {
            telemetry
                .map { it.status == StreamStatus.STREAMING || it.status == StreamStatus.STARTING }
                .distinctUntilChanged()
                .collect { live ->
                    discoveryManager.setPowerState(streaming = live, foregrounded = uiForegrounded)
                }
        }
    }

    override fun onCleared() {
        discoveryManager.stop()
        super.onCleared()
    }

    fun onUiForegroundChanged(foregrounded: Boolean) {
        uiForegrounded = foregrounded
        val live = telemetry.value.status == StreamStatus.STREAMING ||
            telemetry.value.status == StreamStatus.STARTING
        discoveryManager.setPowerState(streaming = live, foregrounded = foregrounded)
        if (foregrounded && !live) {
            discoveryManager.triggerImmediateScan()
        }
    }

    fun reprobeHardware() {
        _probe.value = HardwareMicProber.probe(getApplication())
        if (telemetry.value.status != StreamStatus.STREAMING) {
            discoveryManager.triggerImmediateScan()
        }
    }

    fun refreshLanDiscovery() {
        discoveryManager.triggerImmediateScan()
    }

    fun clearUserBanner() {
        _userBanner.value = null
    }

    fun toggleAutoConnectPaired() {
        viewModelScope.launch {
            val nextVal = !config.value.autoConnectPaired
            repo.updateConfig { it.copy(autoConnectPaired = nextVal) }
            if (nextVal) {
                userManuallyStopped = false
                discoveryManager.triggerImmediateScan()
            }
        }
    }

    fun pairAndConnectPc(pc: DiscoveredPc, startIfPermitted: Boolean = true) {
        userManuallyStopped = false
        viewModelScope.launch {
            savePairedPc(pc)
            discoveryManager.sendPairRequest(pc.ip, pc.pairToken)
            val updated = config.value.copy(
                outputMode = OutputMode.RMIC_STUDIO_WIFI,
                targetIp = pc.ip,
                port = pc.port,
                phoneDeviceId = resolvedPhoneId.ifBlank { config.value.phoneDeviceId }
            )
            repo.updateConfig {
                it.copy(
                    outputMode = OutputMode.RMIC_STUDIO_WIFI,
                    targetIp = pc.ip,
                    port = pc.port
                )
            }
            _userBanner.value = "Linked to ${pc.pcName} (${pc.ip})"
            if (startIfPermitted && hasRecordAudioPermission()) {
                if (telemetry.value.status == StreamStatus.STREAMING) {
                    restartStreamWith(updated)
                } else {
                    startStreamWithConfig(updated)
                }
            }
        }
    }

    fun connectPairedPc(paired: PairedPcDevice) {
        val liveMatch = discoveredPcs.value.firstOrNull { it.pcId == paired.pcId }
        val targetIp = liveMatch?.ip ?: paired.lastIp
        val targetPort = liveMatch?.port ?: paired.port
        pairAndConnectPc(
            DiscoveredPc(
                pcId = paired.pcId,
                pcName = paired.pcName,
                ip = targetIp,
                port = targetPort,
                pairToken = liveMatch?.pairToken?.ifBlank { paired.pairToken } ?: paired.pairToken,
                lastSeenMs = System.currentTimeMillis()
            ),
            startIfPermitted = true
        )
    }

    fun removePairedPc(pcId: String) {
        viewModelScope.launch {
            repo.updateConfig { current ->
                current.copy(pairedPcs = current.pairedPcs.filterNot { it.pcId == pcId })
            }
        }
    }

    fun handleScannedQr(rawQr: String): Boolean {
        val parsed = LanDiscoveryManager.parsePairingQr(rawQr)
        if (parsed == null) {
            _userBanner.value = "Not a NoMic NoWorries PC QR code."
            return false
        }
        pairAndConnectPc(parsed, startIfPermitted = true)
        return true
    }

    private fun handlePcBeaconSeen(pc: DiscoveredPc) {
        val current = config.value
        val existingPaired = current.pairedPcs.firstOrNull { it.pcId == pc.pcId } ?: return

        viewModelScope.launch {
            // Silently refresh DHCP IP / port if the paired PC's LAN IP changed
            if (existingPaired.lastIp != pc.ip || existingPaired.port != pc.port || existingPaired.pcName != pc.pcName) {
                savePairedPc(pc)
            }

            // Auto-connect when paired PC appears on Wi-Fi!
            if (current.autoConnectPaired &&
                !userManuallyStopped &&
                !autoConnectInFlight &&
                telemetry.value.status == StreamStatus.STANDBY &&
                hasRecordAudioPermission()
            ) {
                autoConnectInFlight = true
                try {
                    val updated = config.value.copy(
                        outputMode = OutputMode.RMIC_STUDIO_WIFI,
                        targetIp = pc.ip,
                        port = pc.port,
                        phoneDeviceId = resolvedPhoneId.ifBlank { config.value.phoneDeviceId }
                    )
                    repo.updateConfig {
                        it.copy(
                            outputMode = OutputMode.RMIC_STUDIO_WIFI,
                            targetIp = pc.ip,
                            port = pc.port
                        )
                    }
                    startStreamWithConfig(updated)
                    _userBanner.value = "Auto-connected to ${pc.pcName}"
                } finally {
                    autoConnectInFlight = false
                }
            }
        }
    }

    private suspend fun savePairedPc(pc: DiscoveredPc) {
        repo.updateConfig { current ->
            val filtered = current.pairedPcs.filterNot { it.pcId == pc.pcId }
            val entry = PairedPcDevice(
                pcId = pc.pcId,
                pcName = pc.pcName,
                lastIp = pc.ip,
                port = pc.port,
                pairToken = pc.pairToken,
                pairedAtMs = System.currentTimeMillis()
            )
            current.copy(pairedPcs = (listOf(entry) + filtered).take(8))
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            getApplication(),
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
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
            val smartGain = when {
                source == AudioSourceOption.UNPROCESSED && current.preampGainDb == 0 -> 12
                source != AudioSourceOption.UNPROCESSED && current.audioSource == AudioSourceOption.UNPROCESSED -> 0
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
        userManuallyStopped = false
        val current = config.value.copy(
            phoneDeviceId = resolvedPhoneId.ifBlank { config.value.phoneDeviceId }
        )
        startStreamWithConfig(current)
    }

    private fun startStreamWithConfig(current: StreamConfig) {
        val currentProbe = HardwareMicProber.probe(getApplication())
        _probe.value = currentProbe

        when (current.outputMode) {
            OutputMode.VBAN_WIFI, OutputMode.RMIC_STUDIO_WIFI -> {
                if (!isValidHostOrIp(current.targetIp)) {
                    _userBanner.value = "Pair a Windows PC via QR or Auto-Detect on PC Link first."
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
        userManuallyStopped = true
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
        val withId = updated.copy(phoneDeviceId = resolvedPhoneId.ifBlank { updated.phoneDeviceId })
        ContextCompat.startForegroundService(ctx, MicStreamService.createStartIntent(ctx, withId))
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

    fun isValidHostOrIp(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        val ipv4 = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")
        val hostname = Regex("^[a-zA-Z0-9][a-zA-Z0-9.-]{1,62}$")
        return ipv4.matches(trimmed) || hostname.matches(trimmed)
    }
}

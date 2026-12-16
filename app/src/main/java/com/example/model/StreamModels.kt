package com.example.model

enum class OutputMode(
    val shortLabel: String,
    val fullTitle: String,
    val defaultPort: Int,
    val subtitle: String,
    val requiresTargetIp: Boolean
) {
    VBAN_WIFI(
        shortLabel = "VBAN",
        fullTitle = "VBAN Wi-Fi",
        defaultPort = 6980,
        subtitle = "Voicemeeter / VBAN Receptor (UDP)",
        requiresTargetIp = true
    ),
    RMIC_STUDIO_WIFI(
        shortLabel = "RMIC",
        fullTitle = "PC Studio App",
        defaultPort = 6985,
        subtitle = "NoMic NoWorries Windows App -> VB-Cable",
        requiresTargetIp = true
    ),
    WEB_OBS_LINK(
        shortLabel = "Web/OBS",
        fullTitle = "Web / OBS Link",
        defaultPort = 8080,
        subtitle = "Zero-install browser & OBS studio",
        requiresTargetIp = false
    ),
    WIRED_LINE_OUT(
        shortLabel = "Line-Out",
        fullTitle = "Wired Line-Out",
        defaultPort = 0,
        subtitle = "Zero PC software (3.5mm/DAC -> Mic-In)",
        requiresTargetIp = false
    )
}

enum class AudioSourceOption(
    val label: String,
    val badge: String,
    val description: String
) {
    UNPROCESSED(
        label = "UNPROCESSED",
        badge = "RAW",
        description = "Flat measurement ADC path (-36 dBFS). Needs digital gain which raises electronic hiss on most phones."
    ),
    VOICE_RECOGNITION(
        label = "VOICE_RECOGNITION",
        badge = "VOICE",
        description = "Hardware analog PGA preamp with AGC/NS off by CDD — lowest static floor for NVIDIA Broadcast & Discord."
    ),
    CAMCORDER(
        label = "CAMCORDER",
        badge = "CAM",
        description = "Video mic path; unlocks stereo & rear camera capsule on phones where RAW/VOICE mute the 3rd mic."
    )
}

enum class ChannelModeOption(
    val label: String,
    val requestedChannels: Int,
    val description: String
) {
    DUAL_MIC_STEREO(
        label = "Dual-Mic (2ch)",
        requestedChannels = 2,
        description = "Primary voice capsule + ambient reference capsule."
    ),
    MULTI_MIC_PROBE(
        label = "3-Mic Array (3ch+)",
        requestedChannels = 3,
        description = "Attempts 3-mic (0x07: Bottom + Top + Rear Camera) and 4-mic (0x0F) capture; auto-falls back to 2ch."
    ),
    MONO_PRIMARY(
        label = "Mono (1ch)",
        requestedChannels = 1,
        description = "Single voice capsule; lowest Wi-Fi bandwidth."
    )
}

enum class PrimaryMicChoice(val shortLabel: String) {
    AUTO("AUTO"),
    BOTTOM("BOTTOM"),
    TOP("TOP"),
    REAR_CAM("REAR")
}

enum class PhoneDspMode(val shortLabel: String) {
    OFF("OFF (PC)"),
    NATURAL("ANC BEAM"),
    STUDIO("STUDIO PRO")
}

enum class MicPhysicalRole(val shortLabel: String) {
    BOTTOM_VOICE("BOTTOM"),
    TOP_AMBIENT("TOP"),
    REAR_CAMERA("REAR CAM"),
    FRONT_SIDE("FRONT"),
    UNKNOWN("MIC")
}

enum class BitDepthOption(
    val label: String,
    val bytesPerSample: Int,
    val vbanDataType: Int,
    val rmicFormatCode: Int
) {
    PCM_16(
        label = "16-bit PCM",
        bytesPerSample = 2,
        vbanDataType = 0x01, // VBAN_DATATYPE_INT16
        rmicFormatCode = 1
    ),
    PCM_24_PACKED(
        label = "24-bit Packed",
        bytesPerSample = 3,
        vbanDataType = 0x02, // VBAN_DATATYPE_INT24
        rmicFormatCode = 2
    ),
    PCM_32_FLOAT(
        label = "32-bit Float",
        bytesPerSample = 4,
        vbanDataType = 0x04, // VBAN_DATATYPE_FLOAT32
        rmicFormatCode = 4
    )
}

data class SavedHostPreset(
    val label: String,
    val ip: String,
    val port: Int,
    val mode: OutputMode
)

data class DiscoveredPc(
    val pcId: String,
    val pcName: String,
    val ip: String,
    val port: Int,
    val pairToken: String,
    val lastSeenMs: Long
)

data class PairedPcDevice(
    val pcId: String,
    val pcName: String,
    val lastIp: String,
    val port: Int,
    val pairToken: String,
    val pairedAtMs: Long
)

data class StreamConfig(
    val outputMode: OutputMode = OutputMode.RMIC_STUDIO_WIFI,
    val targetIp: String = "192.168.1.100",
    val port: Int = 6985,
    val streamName: String = "NoMic",
    val audioSource: AudioSourceOption = AudioSourceOption.VOICE_RECOGNITION,
    val channelMode: ChannelModeOption = ChannelModeOption.MULTI_MIC_PROBE,
    val sampleRateHz: Int = 48000,
    val bitDepth: BitDepthOption = BitDepthOption.PCM_24_PACKED,
    val samplesPerPacket: Int = 192,
    val preferredInputDeviceId: Int? = null,
    val preampGainDb: Int = 0,
    val autoLevelBoost: Boolean = false,
    val primaryMicChoice: PrimaryMicChoice = PrimaryMicChoice.AUTO,
    val phoneDspMode: PhoneDspMode = PhoneDspMode.OFF,
    val autoShutdownMinutes: Int = 30,
    val autoConnectPaired: Boolean = true,
    val phoneDeviceId: String = "",
    val pairedPcs: List<PairedPcDevice> = emptyList(),
    val savedHosts: List<SavedHostPreset> = listOf(
        SavedHostPreset("Studio PC (App)", "192.168.1.100", 6985, OutputMode.RMIC_STUDIO_WIFI),
        SavedHostPreset("Studio PC (VBAN)", "192.168.1.100", 6980, OutputMode.VBAN_WIFI)
    )
) {
    fun effectiveTxChannels(capturedChannels: Int = channelMode.requestedChannels): Int =
        if (phoneDspMode != PhoneDspMode.OFF) 1 else capturedChannels

    fun headerBytes(): Int = when (outputMode) {
        OutputMode.VBAN_WIFI -> 28
        OutputMode.RMIC_STUDIO_WIFI -> 24
        OutputMode.WEB_OBS_LINK -> 12
        OutputMode.WIRED_LINE_OUT -> 0
    }

    fun estimatedPayloadBytes(channels: Int = effectiveTxChannels()): Int =
        samplesPerPacket * channels * bitDepth.bytesPerSample

    fun estimatedTotalUdpBytes(channels: Int = effectiveTxChannels()): Int =
        headerBytes() + estimatedPayloadBytes(channels)

    fun isMtuSafe(channels: Int = effectiveTxChannels()): Boolean =
        estimatedTotalUdpBytes(channels) <= 1400

    fun frameDurationMs(): Float = (samplesPerPacket.toFloat() / sampleRateHz.toFloat()) * 1000f

    fun estimatedBitrateKbps(channels: Int = effectiveTxChannels()): Int {
        val bitsPerSecond = sampleRateHz.toLong() * channels * bitDepth.bytesPerSample * 8L
        return (bitsPerSecond / 1000L).toInt()
    }
}

data class DetectedMicCapsule(
    val id: Int,
    val description: String,
    val address: String = "",
    val role: MicPhysicalRole = MicPhysicalRole.UNKNOWN,
    val locationLabel: String,
    val directionalityLabel: String,
    val posXmm: Float?,
    val posYmm: Float?,
    val posZmm: Float?,
    val orientX: Float? = null,
    val orientY: Float? = null,
    val orientZ: Float? = null,
    val sensitivityDb: Float?
)

data class InputAudioDevice(
    val id: Int,
    val productName: String,
    val typeLabel: String,
    val channelCounts: List<Int>,
    val sampleRates: List<Int>
)

data class HardwareMicProbe(
    val supportsUnprocessed: Boolean = false,
    val nativeSampleRateHz: Int = 48000,
    val nativeFramesPerBuffer: Int = 192,
    val localWifiIp: String? = null,
    val wiredOutputDeviceId: Int? = null,
    val wiredOutputDeviceName: String? = null,
    val microphones: List<DetectedMicCapsule> = emptyList(),
    val inputDevices: List<InputAudioDevice> = emptyList()
)

enum class StreamStatus {
    STANDBY,
    STARTING,
    STREAMING,
    ERROR
}

data class StreamTelemetry(
    val status: StreamStatus = StreamStatus.STANDBY,
    val activeMode: OutputMode = OutputMode.VBAN_WIFI,
    val activeEndpointLabel: String = "",
    val activeSourceLabel: String = "VOICE_RECOGNITION",
    val activeChannelCount: Int = 2,
    val activeSampleRateHz: Int = 48000,
    val activeBitDepth: BitDepthOption = BitDepthOption.PCM_24_PACKED,
    val activeSamplesPerPacket: Int = 192,
    val connectedWebClients: Int = 0,
    val fallbackNotice: String? = null,
    val errorMessage: String? = null,
    val channelPeakDb: List<Float> = listOf(-60f, -60f),
    val channelRmsDb: List<Float> = listOf(-60f, -60f),
    val channelClipped: List<Boolean> = listOf(false, false),
    val activeChannelRoles: List<String> = emptyList(),
    val channelSwapCorrected: Boolean = false,
    val activeGainDb: Float = 0f,
    val noiseReductionDb: Float = 0f,
    val packetsSent: Long = 0L,
    val packetsDropped: Long = 0L,
    val currentBitrateKbps: Int = 0,
    val packetIntervalMs: Float = 0f,
    val uptimeSeconds: Long = 0L,
    val isMeteringSuspended: Boolean = false,
    val isPcConnected: Boolean = false,
    val idleDisconnectSeconds: Long = 0L,
    val autoShutdownMessage: String? = null
)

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
        fullTitle = "RMIC Studio",
        defaultPort = 6985,
        subtitle = "Dual-Mic PC DSP Script -> VB-Cable",
        requiresTargetIp = true
    ),
    WEB_OBS_LINK(
        shortLabel = "Web/OBS",
        fullTitle = "Web / OBS Link",
        defaultPort = 8080,
        subtitle = "Zero-install browser & OBS source",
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
        description = "Bypasses OEM AGC, noise suppression, and echo cancellation for studio purity."
    ),
    VOICE_RECOGNITION(
        label = "VOICE_RECOGNITION",
        badge = "CLEAN",
        description = "Recommended universal fallback; disables aggressive AGC on most OEM HALs."
    ),
    CAMCORDER(
        label = "CAMCORDER",
        badge = "STEREO",
        description = "OEM video mic path; useful if your phone unlocks dual-mic stereo only on camcorder."
    )
}

enum class ChannelModeOption(
    val label: String,
    val requestedChannels: Int,
    val description: String
) {
    DUAL_MIC_STEREO(
        label = "Dual-Mic Stereo (2ch)",
        requestedChannels = 2,
        description = "Primary voice capsule (CH1) + secondary ambient reference capsule (CH2)."
    ),
    MULTI_MIC_PROBE(
        label = "Multi-Mic Probe (4ch)",
        requestedChannels = 4,
        description = "Attempts raw 4-capsule channel index mask (0x0F); auto-falls back to stereo if HAL blocks."
    ),
    MONO_PRIMARY(
        label = "Mono Primary (1ch)",
        requestedChannels = 1,
        description = "Single primary capsule; half the Wi-Fi bandwidth for congested 2.4 GHz networks."
    )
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

data class StreamConfig(
    val outputMode: OutputMode = OutputMode.VBAN_WIFI,
    val targetIp: String = "192.168.1.100",
    val port: Int = 6980,
    val streamName: String = "NoMic",
    val audioSource: AudioSourceOption = AudioSourceOption.UNPROCESSED,
    val channelMode: ChannelModeOption = ChannelModeOption.DUAL_MIC_STEREO,
    val sampleRateHz: Int = 48000,
    val bitDepth: BitDepthOption = BitDepthOption.PCM_16,
    val samplesPerPacket: Int = 128,
    val preferredInputDeviceId: Int? = null,
    val autoShutdownMinutes: Int = 30,
    val savedHosts: List<SavedHostPreset> = listOf(
        SavedHostPreset("Studio PC (VBAN)", "192.168.1.100", 6980, OutputMode.VBAN_WIFI),
        SavedHostPreset("Studio PC (RMIC DSP)", "192.168.1.100", 6985, OutputMode.RMIC_STUDIO_WIFI)
    )
) {
    fun headerBytes(): Int = when (outputMode) {
        OutputMode.VBAN_WIFI -> 28
        OutputMode.RMIC_STUDIO_WIFI -> 24
        OutputMode.WEB_OBS_LINK -> 12
        OutputMode.WIRED_LINE_OUT -> 0
    }

    fun estimatedPayloadBytes(channels: Int = channelMode.requestedChannels): Int =
        samplesPerPacket * channels * bitDepth.bytesPerSample

    fun estimatedTotalUdpBytes(channels: Int = channelMode.requestedChannels): Int =
        headerBytes() + estimatedPayloadBytes(channels)

    fun isMtuSafe(channels: Int = channelMode.requestedChannels): Boolean =
        estimatedTotalUdpBytes(channels) <= 1400

    fun frameDurationMs(): Float = (samplesPerPacket.toFloat() / sampleRateHz.toFloat()) * 1000f

    fun estimatedBitrateKbps(channels: Int = channelMode.requestedChannels): Int {
        val bitsPerSecond = sampleRateHz.toLong() * channels * bitDepth.bytesPerSample * 8L
        return (bitsPerSecond / 1000L).toInt()
    }
}

data class DetectedMicCapsule(
    val id: Int,
    val description: String,
    val locationLabel: String,
    val directionalityLabel: String,
    val posXmm: Float?,
    val posYmm: Float?,
    val posZmm: Float?,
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
    val activeSourceLabel: String = "UNPROCESSED",
    val activeChannelCount: Int = 2,
    val activeSampleRateHz: Int = 48000,
    val activeBitDepth: BitDepthOption = BitDepthOption.PCM_16,
    val activeSamplesPerPacket: Int = 128,
    val connectedWebClients: Int = 0,
    val fallbackNotice: String? = null,
    val errorMessage: String? = null,
    val channelPeakDb: List<Float> = listOf(-60f, -60f),
    val channelRmsDb: List<Float> = listOf(-60f, -60f),
    val channelClipped: List<Boolean> = listOf(false, false),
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

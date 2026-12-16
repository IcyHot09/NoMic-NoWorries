package com.example.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MicrophoneInfo
import android.os.Build
import com.example.model.DetectedMicCapsule
import com.example.model.HardwareMicProbe
import com.example.model.InputAudioDevice
import com.example.model.MicPhysicalRole
import com.example.model.PrimaryMicChoice
import java.net.Inet4Address
import java.net.NetworkInterface

data class ResolvedChannelRouting(
    /** permutation[outChannel] = rawHalChannel */
    val permutation: IntArray,
    /** Human-readable role per output channel (index 0 = Primary Voice) */
    val channelLabels: List<String>,
    /** True when the phone HAL returned a non-bottom mic on Ch0 and we reordered it */
    val swapCorrected: Boolean
)

object HardwareMicProber {

    fun probe(context: Context): HardwareMicProbe {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val supportsUnprocessed = audioManager
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
            ?.equals("true", ignoreCase = true) == true

        val nativeRate = audioManager
            .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull() ?: 48000

        val nativeFrames = audioManager
            .getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
            ?.toIntOrNull() ?: 192

        val capsules = probeMicrophones(audioManager)
        val inputs = probeInputDevices(audioManager)
        val wiredOutput = findWiredOutputDevice(audioManager)
        val localIp = findLocalWifiIpv4()

        return HardwareMicProbe(
            supportsUnprocessed = supportsUnprocessed,
            nativeSampleRateHz = nativeRate,
            nativeFramesPerBuffer = nativeFrames,
            localWifiIp = localIp,
            wiredOutputDeviceId = wiredOutput?.id,
            wiredOutputDeviceName = wiredOutput?.let {
                "${it.productName} (${deviceTypeLabel(it.type)})"
            },
            microphones = capsules,
            inputDevices = inputs
        )
    }

    fun findWiredOutputDevice(audioManager: AudioManager): AudioDeviceInfo? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val preferredTypes = listOf(
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_AUX_LINE
        )
        for (type in preferredTypes) {
            val match = outputs.firstOrNull { it.type == type }
            if (match != null) return match
        }
        return null
    }

    /**
     * Matches a physical microphone role (e.g. REAR_CAMERA) to a specific built-in AudioDeviceInfo
     * via MicrophoneInfo.address / AudioDeviceInfo.address (API 28+) so AudioRecord.preferredDevice
     * can explicitly activate the rear camera capsule on OEM HALs that otherwise mute it.
     */
    fun findBuiltInInputDeviceForRole(
        audioManager: AudioManager,
        targetRole: MicPhysicalRole
    ): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val builtInInputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtInInputs.isEmpty()) return null

        val rawMics = runCatching { audioManager.microphones }.getOrDefault(emptyList())
        val roles = classifyMicrophones(rawMics)
        val matchedAddresses = rawMics.zip(roles)
            .filter { (_, role) -> role == targetRole }
            .mapNotNull { (mic, _) -> runCatching { mic.address }.getOrNull()?.takeIf { it.isNotBlank() } }

        for (addr in matchedAddresses) {
            val exact = builtInInputs.firstOrNull { dev ->
                runCatching { dev.address }.getOrDefault("").equals(addr, ignoreCase = true)
            }
            if (exact != null) return exact
        }

        if (targetRole == MicPhysicalRole.REAR_CAMERA) {
            return builtInInputs.firstOrNull { dev ->
                val addr = runCatching { dev.address }.getOrDefault("").lowercase()
                addr.contains("back") || addr.contains("rear") || addr.contains("cam")
            }
        }
        return null
    }

    /**
     * Queries AudioRecord.getActiveMicrophones() (API 28+) AFTER startRecording() to discover
     * the exact HAL channel-to-physical-capsule mapping, preventing inverted Top/Bottom channels
     * and enabling 3rd Rear Camera mic awareness.
     */
    fun resolveActiveChannelRouting(
        audioRecord: AudioRecord,
        actualChannels: Int,
        preferredPrimary: PrimaryMicChoice
    ): ResolvedChannelRouting {
        val identity = IntArray(actualChannels) { it }
        if (actualChannels <= 1) {
            return ResolvedChannelRouting(
                permutation = identity,
                channelLabels = listOf("CH1: VOICE"),
                swapCorrected = false
            )
        }

        val rawRoles = Array(actualChannels) { idx ->
            when (idx) {
                0 -> MicPhysicalRole.BOTTOM_VOICE
                1 -> MicPhysicalRole.TOP_AMBIENT
                2 -> MicPhysicalRole.REAR_CAMERA
                else -> MicPhysicalRole.UNKNOWN
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val activeMics = runCatching { audioRecord.activeMicrophones }.getOrDefault(emptyList())
            if (activeMics.isNotEmpty()) {
                val classified = classifyMicrophones(activeMics)
                for ((mic, role) in activeMics.zip(classified)) {
                    val mappings = runCatching { mic.channelMapping }.getOrDefault(emptyList())
                    for (pair in mappings) {
                        val chIdx = pair.first
                        if (chIdx in 0 until actualChannels) {
                            rawRoles[chIdx] = role
                        }
                    }
                }
            }
        }

        // Determine which raw HAL channel should be placed into Output Channel 0 (Primary Voice)
        val targetRole = when (preferredPrimary) {
            PrimaryMicChoice.AUTO, PrimaryMicChoice.BOTTOM -> MicPhysicalRole.BOTTOM_VOICE
            PrimaryMicChoice.TOP -> MicPhysicalRole.TOP_AMBIENT
            PrimaryMicChoice.REAR_CAM -> MicPhysicalRole.REAR_CAMERA
        }

        val preferredRawIdx = when (preferredPrimary) {
            PrimaryMicChoice.TOP -> rawRoles.indexOfFirst { it == MicPhysicalRole.TOP_AMBIENT }
                .takeIf { it >= 0 } ?: minOf(1, actualChannels - 1)
            PrimaryMicChoice.REAR_CAM -> rawRoles.indexOfFirst { it == MicPhysicalRole.REAR_CAMERA }
                .takeIf { it >= 0 } ?: (actualChannels - 1)
            PrimaryMicChoice.BOTTOM, PrimaryMicChoice.AUTO -> {
                rawRoles.indexOfFirst { it == targetRole }.takeIf { it >= 0 } ?: 0
            }
        }

        val perm = IntArray(actualChannels)
        perm[0] = preferredRawIdx
        var outSlot = 1
        for (rawIdx in 0 until actualChannels) {
            if (rawIdx != preferredRawIdx && outSlot < actualChannels) {
                perm[outSlot++] = rawIdx
            }
        }

        val labels = (0 until actualChannels).map { outCh ->
            val role = rawRoles[perm[outCh]]
            "CH${outCh + 1}:${role.shortLabel}"
        }

        return ResolvedChannelRouting(
            permutation = perm,
            channelLabels = labels,
            swapCorrected = (preferredPrimary == PrimaryMicChoice.AUTO && preferredRawIdx != 0)
        )
    }

    private fun probeMicrophones(audioManager: AudioManager): List<DetectedMicCapsule> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return listOf(
                DetectedMicCapsule(
                    id = 0,
                    description = "Primary Built-in Mic",
                    role = MicPhysicalRole.BOTTOM_VOICE,
                    locationLabel = "Bottom Voice",
                    directionalityLabel = "Omnidirectional",
                    posXmm = null,
                    posYmm = null,
                    posZmm = null,
                    sensitivityDb = null
                )
            )
        }

        val rawMics = runCatching { audioManager.microphones }.getOrDefault(emptyList())
        if (rawMics.isEmpty()) return emptyList()

        val roles = classifyMicrophones(rawMics)
        return rawMics.zip(roles).map { (mic, role) ->
            val pos = mic.position
            val orient = mic.orientation
            val hasPos = pos != MicrophoneInfo.POSITION_UNKNOWN
            val hasOrient = orient != MicrophoneInfo.ORIENTATION_UNKNOWN
            val sens = mic.sensitivity.takeIf { it != MicrophoneInfo.SENSITIVITY_UNKNOWN }
            val addr = runCatching { mic.address }.getOrDefault("")

            DetectedMicCapsule(
                id = mic.id,
                description = mic.description.ifBlank { "Built-in Capsule #${mic.id}" },
                address = addr,
                role = role,
                locationLabel = when (role) {
                    MicPhysicalRole.BOTTOM_VOICE -> "Bottom (Voice)"
                    MicPhysicalRole.TOP_AMBIENT -> "Top (Ambient)"
                    MicPhysicalRole.REAR_CAMERA -> "Rear Camera (3rd Mic)"
                    MicPhysicalRole.FRONT_SIDE -> "Front / Earpiece"
                    MicPhysicalRole.UNKNOWN -> when (mic.location) {
                        MicrophoneInfo.LOCATION_MAINBODY -> "Main Body"
                        MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "Movable Body"
                        MicrophoneInfo.LOCATION_PERIPHERAL -> "External"
                        else -> "Built-in"
                    }
                },
                directionalityLabel = when (mic.directionality) {
                    MicrophoneInfo.DIRECTIONALITY_OMNI -> "Omni"
                    MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> "Bi-Dir"
                    MicrophoneInfo.DIRECTIONALITY_CARDIOID -> "Cardioid"
                    MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> "Hyper-Cardioid"
                    MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> "Super-Cardioid"
                    else -> "Omni"
                },
                posXmm = if (hasPos) pos.x * 1000f else null,
                posYmm = if (hasPos) pos.y * 1000f else null,
                posZmm = if (hasPos) pos.z * 1000f else null,
                orientX = if (hasOrient) orient.x else null,
                orientY = if (hasOrient) orient.y else null,
                orientZ = if (hasOrient) orient.z else null,
                sensitivityDb = sens
            )
        }
    }

    /**
     * Classifies physical microphones accurately using Android's 3D coordinate system:
     * Origin (0,0,0) = bottom-left-back corner in portrait:
     *   x = left -> right, y = bottom -> top, z = back -> front (screen).
     *   orientation.z < -0.5 = rear-facing (camera module mic).
     */
    private fun classifyMicrophones(mics: List<MicrophoneInfo>): List<MicPhysicalRole> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyList()

        val validY = mics.mapNotNull { m ->
            m.position.takeIf { it != MicrophoneInfo.POSITION_UNKNOWN }?.y
        }
        val minY = validY.minOrNull() ?: 0f
        val maxY = validY.maxOrNull() ?: 0.15f
        val spanY = (maxY - minY).coerceAtLeast(0.02f)

        val assigned = MutableList(mics.size) { MicPhysicalRole.UNKNOWN }

        for ((i, mic) in mics.withIndex()) {
            val text = "${mic.description} ${runCatching { mic.address }.getOrDefault("")}".lowercase()
            val pos = mic.position.takeIf { it != MicrophoneInfo.POSITION_UNKNOWN }
            val orient = mic.orientation.takeIf { it != MicrophoneInfo.ORIENTATION_UNKNOWN }

            // 1. Explicit Rear / Camera mic cues (orientation pointing backward OR description)
            if (text.contains("back") || text.contains("rear") || text.contains("cam") ||
                (orient != null && orient.z < -0.55f)
            ) {
                assigned[i] = MicPhysicalRole.REAR_CAMERA
                continue
            }

            // 2. Explicit Bottom / Primary cues
            if (text.contains("bottom") || text.contains("main") || text.contains("handset") ||
                text.contains("primary")
            ) {
                assigned[i] = MicPhysicalRole.BOTTOM_VOICE
                continue
            }

            // 3. Explicit Top / Secondary cues
            if (text.contains("top") || text.contains("secondary") || text.contains("sub") ||
                text.contains("anc") || text.contains("noise")
            ) {
                assigned[i] = MicPhysicalRole.TOP_AMBIENT
                continue
            }

            // 4. 3D geometric fallback using normalized Y (bottom=0..top=1) and Z orientation
            if (pos != null) {
                val yNorm = (pos.y - minY) / spanY
                assigned[i] = when {
                    yNorm <= 0.30f -> MicPhysicalRole.BOTTOM_VOICE
                    yNorm >= 0.72f -> MicPhysicalRole.TOP_AMBIENT
                    orient != null && orient.z < -0.25f -> MicPhysicalRole.REAR_CAMERA
                    orient != null && orient.z > 0.55f -> MicPhysicalRole.FRONT_SIDE
                    else -> MicPhysicalRole.REAR_CAMERA
                }
            }
        }

        // If 3+ built-in mics exist and none got REAR_CAMERA yet, tag the middle-Y or back-most one
        if (mics.size >= 3 && assigned.none { it == MicPhysicalRole.REAR_CAMERA }) {
            val candidate = mics.indices.firstOrNull { assigned[it] == MicPhysicalRole.UNKNOWN }
                ?: mics.indices.lastOrNull { assigned[it] == MicPhysicalRole.TOP_AMBIENT }
            if (candidate != null) {
                assigned[candidate] = MicPhysicalRole.REAR_CAMERA
            }
        }

        // Fallback when OEM returns POSITION_UNKNOWN for all mics
        for (i in assigned.indices) {
            if (assigned[i] == MicPhysicalRole.UNKNOWN) {
                assigned[i] = when (i) {
                    0 -> MicPhysicalRole.BOTTOM_VOICE
                    1 -> MicPhysicalRole.TOP_AMBIENT
                    2 -> MicPhysicalRole.REAR_CAMERA
                    else -> MicPhysicalRole.FRONT_SIDE
                }
            }
        }

        return assigned
    }

    private fun probeInputDevices(audioManager: AudioManager): List<InputAudioDevice> {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return inputs
            .filter {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_LINE_ANALOG
            }
            .map { dev ->
                InputAudioDevice(
                    id = dev.id,
                    productName = dev.productName?.toString()?.ifBlank { "Microphone" } ?: "Microphone",
                    typeLabel = deviceTypeLabel(dev.type),
                    channelCounts = dev.channelCounts.toList().ifEmpty { listOf(1, 2) },
                    sampleRates = dev.sampleRates.toList().ifEmpty { listOf(44100, 48000) }
                )
            }
    }

    fun deviceTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "3.5mm Headphones"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C DAC"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Analog Line"
        AudioDeviceInfo.TYPE_AUX_LINE -> "Aux Line"
        else -> "Audio Device"
    }

    fun findLocalWifiIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val ordered = interfaces.sortedByDescending {
                it.name.startsWith("wlan", ignoreCase = true) ||
                    it.name.startsWith("eth", ignoreCase = true)
            }
            for (iface in ordered) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }
}

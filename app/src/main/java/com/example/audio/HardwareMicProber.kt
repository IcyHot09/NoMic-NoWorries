package com.example.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.os.Build
import com.example.model.DetectedMicCapsule
import com.example.model.HardwareMicProbe
import com.example.model.InputAudioDevice
import java.net.Inet4Address
import java.net.NetworkInterface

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

    private fun probeMicrophones(audioManager: AudioManager): List<DetectedMicCapsule> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return listOf(
                DetectedMicCapsule(
                    id = 0,
                    description = "Primary Built-in Mic",
                    locationLabel = "Main Body",
                    directionalityLabel = "Omnidirectional",
                    posXmm = null,
                    posYmm = null,
                    posZmm = null,
                    sensitivityDb = null
                )
            )
        }

        val rawMics = runCatching { audioManager.microphones }.getOrDefault(emptyList())
        return rawMics.map { mic ->
            val pos = mic.position
            val hasPos = pos != MicrophoneInfo.POSITION_UNKNOWN
            val sens = mic.sensitivity.takeIf { it != MicrophoneInfo.SENSITIVITY_UNKNOWN }
            DetectedMicCapsule(
                id = mic.id,
                description = mic.description.ifBlank { "Built-in Capsule #${mic.id}" },
                locationLabel = when (mic.location) {
                    MicrophoneInfo.LOCATION_MAINBODY -> "Main Body (Front/Bottom)"
                    MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "Movable Body"
                    MicrophoneInfo.LOCATION_PERIPHERAL -> "External / Peripheral"
                    else -> "Unspecified"
                },
                directionalityLabel = when (mic.directionality) {
                    MicrophoneInfo.DIRECTIONALITY_OMNI -> "Omnidirectional"
                    MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> "Bi-Directional"
                    MicrophoneInfo.DIRECTIONALITY_CARDIOID -> "Cardioid"
                    MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> "Hyper-Cardioid"
                    MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> "Super-Cardioid"
                    else -> "Unknown"
                },
                posXmm = if (hasPos) pos.x * 1000f else null,
                posYmm = if (hasPos) pos.y * 1000f else null,
                posZmm = if (hasPos) pos.z * 1000f else null,
                sensitivityDb = sens
            )
        }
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
            // Prefer wlan interfaces first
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

package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.OutputMode
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.configDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nomic_noworries_config"
)

class ConfigRepository(private val context: Context) {

    private object Keys {
        val OUTPUT_MODE = stringPreferencesKey("output_mode")
        val TARGET_IP = stringPreferencesKey("target_ip")
        val PORT = intPreferencesKey("port")
        val STREAM_NAME = stringPreferencesKey("stream_name")
        val AUDIO_SOURCE = stringPreferencesKey("audio_source")
        val CHANNEL_MODE = stringPreferencesKey("channel_mode")
        val SAMPLE_RATE = intPreferencesKey("sample_rate")
        val BIT_DEPTH = stringPreferencesKey("bit_depth")
        val SAMPLES_PER_PACKET = intPreferencesKey("samples_per_packet")
        val PREFERRED_DEVICE_ID = intPreferencesKey("preferred_device_id")
        val AUTO_SHUTDOWN_MINUTES = intPreferencesKey("auto_shutdown_minutes")
        val SAVED_HOSTS = stringPreferencesKey("saved_hosts")
    }

    val configFlow: Flow<StreamConfig> = context.configDataStore.data.map { prefs ->
        val defaultConfig = StreamConfig()
        val mode = prefs[Keys.OUTPUT_MODE]
            ?.let { runCatching { OutputMode.valueOf(it) }.getOrNull() }
            ?: defaultConfig.outputMode
        val source = prefs[Keys.AUDIO_SOURCE]
            ?.let { runCatching { AudioSourceOption.valueOf(it) }.getOrNull() }
            ?: defaultConfig.audioSource
        val channelMode = prefs[Keys.CHANNEL_MODE]
            ?.let { runCatching { ChannelModeOption.valueOf(it) }.getOrNull() }
            ?: defaultConfig.channelMode
        val bitDepth = prefs[Keys.BIT_DEPTH]
            ?.let { runCatching { BitDepthOption.valueOf(it) }.getOrNull() }
            ?: defaultConfig.bitDepth
        val savedHosts = prefs[Keys.SAVED_HOSTS]
            ?.let { deserializeHosts(it) }
            ?: defaultConfig.savedHosts
        val deviceId = prefs[Keys.PREFERRED_DEVICE_ID]?.takeIf { it >= 0 }

        StreamConfig(
            outputMode = mode,
            targetIp = prefs[Keys.TARGET_IP] ?: defaultConfig.targetIp,
            port = prefs[Keys.PORT] ?: mode.defaultPort,
            streamName = prefs[Keys.STREAM_NAME] ?: defaultConfig.streamName,
            audioSource = source,
            channelMode = channelMode,
            sampleRateHz = prefs[Keys.SAMPLE_RATE] ?: defaultConfig.sampleRateHz,
            bitDepth = bitDepth,
            samplesPerPacket = prefs[Keys.SAMPLES_PER_PACKET] ?: defaultConfig.samplesPerPacket,
            preferredInputDeviceId = deviceId,
            autoShutdownMinutes = prefs[Keys.AUTO_SHUTDOWN_MINUTES] ?: defaultConfig.autoShutdownMinutes,
            savedHosts = savedHosts
        )
    }

    suspend fun updateConfig(transform: (StreamConfig) -> StreamConfig) {
        context.configDataStore.edit { prefs ->
            val current = readFromPrefs(prefs)
            val updated = transform(current)
            prefs[Keys.OUTPUT_MODE] = updated.outputMode.name
            prefs[Keys.TARGET_IP] = updated.targetIp.trim()
            prefs[Keys.PORT] = updated.port
            prefs[Keys.STREAM_NAME] = updated.streamName.take(16).ifBlank { "NoMic" }
            prefs[Keys.AUDIO_SOURCE] = updated.audioSource.name
            prefs[Keys.CHANNEL_MODE] = updated.channelMode.name
            prefs[Keys.SAMPLE_RATE] = updated.sampleRateHz
            prefs[Keys.BIT_DEPTH] = updated.bitDepth.name
            prefs[Keys.SAMPLES_PER_PACKET] = updated.samplesPerPacket
            prefs[Keys.PREFERRED_DEVICE_ID] = updated.preferredInputDeviceId ?: -1
            prefs[Keys.AUTO_SHUTDOWN_MINUTES] = updated.autoShutdownMinutes
            prefs[Keys.SAVED_HOSTS] = serializeHosts(updated.savedHosts)
        }
    }

    private fun readFromPrefs(prefs: Preferences): StreamConfig {
        val defaultConfig = StreamConfig()
        val mode = prefs[Keys.OUTPUT_MODE]
            ?.let { runCatching { OutputMode.valueOf(it) }.getOrNull() }
            ?: defaultConfig.outputMode
        return StreamConfig(
            outputMode = mode,
            targetIp = prefs[Keys.TARGET_IP] ?: defaultConfig.targetIp,
            port = prefs[Keys.PORT] ?: mode.defaultPort,
            streamName = prefs[Keys.STREAM_NAME] ?: defaultConfig.streamName,
            audioSource = prefs[Keys.AUDIO_SOURCE]
                ?.let { runCatching { AudioSourceOption.valueOf(it) }.getOrNull() }
                ?: defaultConfig.audioSource,
            channelMode = prefs[Keys.CHANNEL_MODE]
                ?.let { runCatching { ChannelModeOption.valueOf(it) }.getOrNull() }
                ?: defaultConfig.channelMode,
            sampleRateHz = prefs[Keys.SAMPLE_RATE] ?: defaultConfig.sampleRateHz,
            bitDepth = prefs[Keys.BIT_DEPTH]
                ?.let { runCatching { BitDepthOption.valueOf(it) }.getOrNull() }
                ?: defaultConfig.bitDepth,
            samplesPerPacket = prefs[Keys.SAMPLES_PER_PACKET] ?: defaultConfig.samplesPerPacket,
            preferredInputDeviceId = prefs[Keys.PREFERRED_DEVICE_ID]?.takeIf { it >= 0 },
            autoShutdownMinutes = prefs[Keys.AUTO_SHUTDOWN_MINUTES] ?: defaultConfig.autoShutdownMinutes,
            savedHosts = prefs[Keys.SAVED_HOSTS]
                ?.let { deserializeHosts(it) }
                ?: defaultConfig.savedHosts
        )
    }

    private fun serializeHosts(hosts: List<SavedHostPreset>): String {
        return hosts.joinToString("\n") { host ->
            val safeLabel = host.label.replace("|", " ").replace("\n", " ").trim()
            val safeIp = host.ip.replace("|", "").replace("\n", "").trim()
            "$safeLabel|$safeIp|${host.port}|${host.mode.name}"
        }
    }

    private fun deserializeHosts(raw: String): List<SavedHostPreset> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 4) return@mapNotNull null
            val port = parts[2].toIntOrNull() ?: return@mapNotNull null
            val mode = runCatching { OutputMode.valueOf(parts[3]) }.getOrNull() ?: return@mapNotNull null
            SavedHostPreset(
                label = parts[0],
                ip = parts[1],
                port = port,
                mode = mode
            )
        }
    }
}

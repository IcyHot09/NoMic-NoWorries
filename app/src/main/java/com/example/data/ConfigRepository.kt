package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.OutputMode
import com.example.model.PairedPcDevice
import com.example.model.PhoneDspMode
import com.example.model.PrimaryMicChoice
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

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
        val PREAMP_GAIN_DB = intPreferencesKey("preamp_gain_db")
        val AUTO_LEVEL_BOOST = booleanPreferencesKey("auto_level_boost")
        val PRIMARY_MIC_CHOICE = stringPreferencesKey("primary_mic_choice")
        val PHONE_DSP_MODE = stringPreferencesKey("phone_dsp_mode")
        val AUTO_SHUTDOWN_MINUTES = intPreferencesKey("auto_shutdown_minutes")
        val AUTO_CONNECT_PAIRED = booleanPreferencesKey("auto_connect_paired")
        val PHONE_DEVICE_ID = stringPreferencesKey("phone_device_id")
        val PAIRED_PCS = stringPreferencesKey("paired_pcs")
        val SAVED_HOSTS = stringPreferencesKey("saved_hosts")
    }

    val configFlow: Flow<StreamConfig> = context.configDataStore.data.map { prefs ->
        readFromPrefs(prefs)
    }

    suspend fun ensurePhoneDeviceId(): String {
        var resolved = ""
        context.configDataStore.edit { prefs ->
            val existing = prefs[Keys.PHONE_DEVICE_ID]
            if (!existing.isNullOrBlank()) {
                resolved = existing
            } else {
                val created = UUID.randomUUID().toString().replace("-", "").take(12)
                prefs[Keys.PHONE_DEVICE_ID] = created
                resolved = created
            }
        }
        return resolved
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
            prefs[Keys.PREAMP_GAIN_DB] = updated.preampGainDb.coerceIn(0, 42)
            prefs[Keys.AUTO_LEVEL_BOOST] = updated.autoLevelBoost
            prefs[Keys.PRIMARY_MIC_CHOICE] = updated.primaryMicChoice.name
            prefs[Keys.PHONE_DSP_MODE] = updated.phoneDspMode.name
            prefs[Keys.AUTO_SHUTDOWN_MINUTES] = updated.autoShutdownMinutes
            prefs[Keys.AUTO_CONNECT_PAIRED] = updated.autoConnectPaired
            if (updated.phoneDeviceId.isNotBlank()) {
                prefs[Keys.PHONE_DEVICE_ID] = updated.phoneDeviceId
            }
            prefs[Keys.PAIRED_PCS] = serializePairedPcs(updated.pairedPcs)
            prefs[Keys.SAVED_HOSTS] = serializeHosts(updated.savedHosts)
        }
    }

    private fun readFromPrefs(prefs: Preferences): StreamConfig {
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
        val primaryMic = prefs[Keys.PRIMARY_MIC_CHOICE]
            ?.let { runCatching { PrimaryMicChoice.valueOf(it) }.getOrNull() }
            ?: defaultConfig.primaryMicChoice
        val phoneDsp = prefs[Keys.PHONE_DSP_MODE]
            ?.let { runCatching { PhoneDspMode.valueOf(it) }.getOrNull() }
            ?: defaultConfig.phoneDspMode
        val pairedPcs = prefs[Keys.PAIRED_PCS]
            ?.let { deserializePairedPcs(it) }
            ?: emptyList()
        val savedHosts = prefs[Keys.SAVED_HOSTS]
            ?.let { deserializeHosts(it) }
            ?: defaultConfig.savedHosts
        val deviceId = prefs[Keys.PREFERRED_DEVICE_ID]?.takeIf { it >= 0 }

        return StreamConfig(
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
            preampGainDb = prefs[Keys.PREAMP_GAIN_DB] ?: defaultConfig.preampGainDb,
            autoLevelBoost = prefs[Keys.AUTO_LEVEL_BOOST] ?: defaultConfig.autoLevelBoost,
            primaryMicChoice = primaryMic,
            phoneDspMode = phoneDsp,
            autoShutdownMinutes = prefs[Keys.AUTO_SHUTDOWN_MINUTES] ?: defaultConfig.autoShutdownMinutes,
            autoConnectPaired = prefs[Keys.AUTO_CONNECT_PAIRED] ?: defaultConfig.autoConnectPaired,
            phoneDeviceId = prefs[Keys.PHONE_DEVICE_ID] ?: "",
            pairedPcs = pairedPcs,
            savedHosts = savedHosts
        )
    }

    private fun serializePairedPcs(pcs: List<PairedPcDevice>): String {
        return pcs.joinToString("\n") { p ->
            val safeName = p.pcName.replace("|", " ").replace("\n", " ")
            "${p.pcId}|$safeName|${p.lastIp}|${p.port}|${p.pairToken}|${p.pairedAtMs}"
        }
    }

    private fun deserializePairedPcs(raw: String): List<PairedPcDevice> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 6) return@mapNotNull null
            val port = parts[3].toIntOrNull() ?: return@mapNotNull null
            val ts = parts[5].toLongOrNull() ?: 0L
            PairedPcDevice(
                pcId = parts[0],
                pcName = parts[1],
                lastIp = parts[2],
                port = port,
                pairToken = parts[4],
                pairedAtMs = ts
            )
        }
    }

    private fun serializeHosts(hosts: List<SavedHostPreset>): String {
        return hosts.joinToString("\n") { h ->
            val safeLabel = h.label.replace("|", " ").replace("\n", " ")
            "$safeLabel|${h.ip}|${h.port}|${h.mode.name}"
        }
    }

    private fun deserializeHosts(raw: String): List<SavedHostPreset> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 4) return@mapNotNull null
            val port = parts[2].toIntOrNull() ?: return@mapNotNull null
            val mode = runCatching { OutputMode.valueOf(parts[3]) }.getOrNull() ?: return@mapNotNull null
            SavedHostPreset(parts[0], parts[1], port, mode)
        }
    }
}

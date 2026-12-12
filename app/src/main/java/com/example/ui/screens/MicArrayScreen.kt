package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.HardwareMicProbe
import com.example.model.StreamConfig
import com.example.ui.components.HardwarePill
import com.example.ui.components.PhoneCapsuleSchematic
import com.example.ui.components.RackPanel
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.OscilloscopeCyanDark
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber
import java.util.Locale

@Composable
fun MicArrayScreen(
    config: StreamConfig,
    probe: HardwareMicProbe,
    onReprobe: () -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onSelectChannelMode: (ChannelModeOption) -> Unit,
    onSelectSampleRate: (Int) -> Unit,
    onSelectBitDepth: (BitDepthOption) -> Unit,
    onSelectSamplesPerPacket: (Int) -> Unit,
    onSelectInputDevice: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val totalUdpBytes = config.estimatedTotalUdpBytes()
    val mtuSafe = config.isMtuSafe()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "MIC ARRAY & HAL",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Hardware capsule map & raw capture parameters",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
                OutlinedButton(
                    onClick = onReprobe,
                    modifier = Modifier.testTag("reprobe_hardware_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Re-probe microphones",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Probe")
                }
            }

            // Hardware Capsule Schematic
            RackPanel(
                title = "Detected Microphone Geometry",
                badge = "${probe.microphones.size} CAPSULES",
                badgeColor = OscilloscopeCyan
            ) {
                PhoneCapsuleSchematic(
                    capsules = probe.microphones,
                    activeChannels = config.channelMode.requestedChannels
                )

                Spacer(modifier = Modifier.height(10.dp))

                if (probe.microphones.isEmpty()) {
                    Text(
                        text = "Device HAL did not expose MicrophoneInfo metadata; standard primary/stereo path will be used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        probe.microphones.forEach { mic ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeterWellBlack)
                                    .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mic.description,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val coords = if (mic.posXmm != null && mic.posYmm != null && mic.posZmm != null) {
                                        String.format(
                                            Locale.US,
                                            "XYZ: (%.0f, %.0f, %.0f) mm · %s",
                                            mic.posXmm, mic.posYmm, mic.posZmm, mic.directionalityLabel
                                        )
                                    } else {
                                        "${mic.locationLabel} · ${mic.directionalityLabel}"
                                    }
                                    Text(
                                        text = coords,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary
                                    )
                                }
                                HardwarePill(
                                    text = "ID ${mic.id}",
                                    accentColor = OscilloscopeCyan
                                )
                            }
                        }
                    }
                }
            }

            // Audio Source Selector (UNPROCESSED vs VOICE_RECOGNITION vs CAMCORDER)
            RackPanel(
                title = "Android Capture Source",
                badge = if (probe.supportsUnprocessed) "UNPROCESSED SUPPORTED" else "HAL FALLBACK LIKELY",
                badgeColor = if (probe.supportsUnprocessed) SignalEmerald else VuAmber
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioSourceOption.entries.forEach { option ->
                        val selected = config.audioSource == option
                        SelectableOptionRow(
                            title = option.label,
                            badge = option.badge,
                            description = option.description,
                            selected = selected,
                            onClick = { onSelectAudioSource(option) },
                            tag = "audio_source_${option.name}"
                        )
                    }
                }
            }

            // Multi-Mic Channel Topology
            RackPanel(
                title = "Multi-Mic Channel Routing",
                badge = "${config.channelMode.requestedChannels} CHANNELS",
                badgeColor = SignalEmerald
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChannelModeOption.entries.forEach { option ->
                        SelectableOptionRow(
                            title = option.label,
                            badge = "${option.requestedChannels}CH",
                            description = option.description,
                            selected = config.channelMode == option,
                            onClick = { onSelectChannelMode(option) },
                            tag = "channel_mode_${option.name}"
                        )
                    }
                }
            }

            // PCM Format & Packet Burst Tuning + Live MTU Calculator
            RackPanel(
                title = "PCM Format & Packet Burst",
                badge = if (mtuSafe) "$totalUdpBytes B · MTU SAFE" else "$totalUdpBytes B · FRAGMENTS",
                badgeColor = if (mtuSafe) SignalEmerald else VuAmber
            ) {
                Text(
                    text = "SAMPLE RATE (Native HAL: ${probe.nativeSampleRateHz} Hz)",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(48000 to "48.0 kHz (Studio)", 44100 to "44.1 kHz (CD)").forEach { (rate, label) ->
                        SegmentChip(
                            label = label,
                            selected = config.sampleRateHz == rate,
                            onClick = { onSelectSampleRate(rate) },
                            modifier = Modifier.weight(1f).testTag("rate_$rate")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "BIT DEPTH",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BitDepthOption.entries.forEach { depth ->
                        SegmentChip(
                            label = depth.label,
                            selected = config.bitDepth == depth,
                            onClick = { onSelectBitDepth(depth) },
                            modifier = Modifier.weight(1f).testTag("depth_${depth.name}")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "SAMPLES PER UDP PACKET (Lower = less latency)",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(64, 128, 256).forEach { count ->
                        val ms = String.format(Locale.US, "%.1fms", count * 1000f / config.sampleRateHz)
                        SegmentChip(
                            label = "$count ($ms)",
                            selected = config.samplesPerPacket == count,
                            onClick = { onSelectSamplesPerPacket(count) },
                            modifier = Modifier.weight(1f).testTag("samples_$count")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MeterWellBlack)
                        .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Wire payload: ${config.estimatedPayloadBytes()} B + ${config.headerBytes()} B hdr",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                    Text(
                        text = "${config.estimatedBitrateKbps()} kbps",
                        style = MaterialTheme.typography.labelMedium,
                        color = OscilloscopeCyan
                    )
                }
            }

            // Preferred Input Device Override (Built-in vs External USB-C Mic)
            if (probe.inputDevices.isNotEmpty()) {
                RackPanel(title = "Preferred Input Hardware") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectableOptionRow(
                            title = "Auto (System Default Built-in Array)",
                            badge = "AUTO",
                            description = "Lets AudioSource.UNPROCESSED select the phone's primary multi-mic array.",
                            selected = config.preferredInputDeviceId == null,
                            onClick = { onSelectInputDevice(null) },
                            tag = "input_device_auto"
                        )
                        probe.inputDevices.forEach { dev ->
                            SelectableOptionRow(
                                title = "${dev.productName} (${dev.typeLabel})",
                                badge = "ID ${dev.id}",
                                description = "Channels: ${dev.channelCounts.joinToString("/")} · Rates: ${dev.sampleRates.take(3).joinToString("/")}",
                                selected = config.preferredInputDeviceId == dev.id,
                                onClick = { onSelectInputDevice(dev.id) },
                                tag = "input_device_${dev.id}"
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SelectableOptionRow(
    title: String,
    badge: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) SignalEmeraldDark.copy(alpha = 0.65f) else MeterWellBlack)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) SignalEmerald else EtchedBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                HardwarePill(
                    text = badge,
                    accentColor = if (selected) SignalEmerald else OscilloscopeCyan
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "Selected",
                tint = SignalEmerald,
                modifier = Modifier.padding(start = 8.dp).size(20.dp)
            )
        }
    }
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) OscilloscopeCyanDark else MeterWellBlack)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) OscilloscopeCyan else EtchedBorder,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else InkSecondary,
            maxLines = 1
        )
    }
}

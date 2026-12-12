package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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

/**
 * Compact, low-text Hardware Tuning drawer (opened from top-right Tune icon).
 */
@Composable
fun HardwareSheetContent(
    config: StreamConfig,
    probe: HardwareMicProbe,
    onReprobe: () -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onSelectChannelMode: (ChannelModeOption) -> Unit,
    onSelectSampleRate: (Int) -> Unit,
    onSelectBitDepth: (BitDepthOption) -> Unit,
    onSelectSamplesPerPacket: (Int) -> Unit,
    onSelectInputDevice: (Int?) -> Unit,
    onSelectAutoShutdownMinutes: (Int) -> Unit
) {
    val totalBytes = config.estimatedTotalUdpBytes()
    val mtuSafe = config.isMtuSafe()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "HARDWARE",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                HardwarePill(
                    text = if (mtuSafe) "$totalBytes B · MTU OK" else "$totalBytes B",
                    accentColor = if (mtuSafe) SignalEmerald else VuAmber
                )
            }
            IconButton(
                onClick = onReprobe,
                modifier = Modifier.testTag("reprobe_hardware_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Re-probe mics",
                    tint = OscilloscopeCyan
                )
            }
        }

        PhoneCapsuleSchematic(
            capsules = probe.microphones,
            activeChannels = config.channelMode.requestedChannels
        )

        // Capture Source
        SheetLabel("SOURCE")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                AudioSourceOption.UNPROCESSED to "RAW",
                AudioSourceOption.VOICE_RECOGNITION to "VOICE",
                AudioSourceOption.CAMCORDER to "CAM"
            ).forEach { (src, label) ->
                CompactChip(
                    label = label,
                    selected = config.audioSource == src,
                    onClick = { onSelectAudioSource(src) },
                    modifier = Modifier.weight(1f).testTag("audio_source_${src.name}")
                )
            }
        }

        // Channels
        SheetLabel("CAPSULES")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                ChannelModeOption.DUAL_MIC_STEREO to "2CH DUAL",
                ChannelModeOption.MULTI_MIC_PROBE to "4CH PROBE",
                ChannelModeOption.MONO_PRIMARY to "1CH MONO"
            ).forEach { (ch, label) ->
                CompactChip(
                    label = label,
                    selected = config.channelMode == ch,
                    onClick = { onSelectChannelMode(ch) },
                    modifier = Modifier.weight(1f).testTag("channel_mode_${ch.name}")
                )
            }
        }

        // Sample Rate & Bit Depth
        SheetLabel("RATE · DEPTH")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactChip(
                label = "48 kHz",
                selected = config.sampleRateHz == 48000,
                onClick = { onSelectSampleRate(48000) },
                modifier = Modifier.weight(1f).testTag("rate_48000")
            )
            CompactChip(
                label = "44.1 kHz",
                selected = config.sampleRateHz == 44100,
                onClick = { onSelectSampleRate(44100) },
                modifier = Modifier.weight(1f).testTag("rate_44100")
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                BitDepthOption.PCM_16 to "16-BIT",
                BitDepthOption.PCM_24_PACKED to "24-BIT",
                BitDepthOption.PCM_32_FLOAT to "32F"
            ).forEach { (depth, label) ->
                CompactChip(
                    label = label,
                    selected = config.bitDepth == depth,
                    onClick = { onSelectBitDepth(depth) },
                    modifier = Modifier.weight(1f).testTag("depth_${depth.name}")
                )
            }
        }

        // Frame Burst
        SheetLabel("PACKET BURST")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(64, 128, 256).forEach { count ->
                val ms = String.format(Locale.US, "%.1fms", count * 1000f / config.sampleRateHz)
                CompactChip(
                    label = "$count · $ms",
                    selected = config.samplesPerPacket == count,
                    onClick = { onSelectSamplesPerPacket(count) },
                    modifier = Modifier.weight(1f).testTag("samples_$count")
                )
            }
        }

        // Auto-Shutdown Watchdog (when no PC connected)
        SheetLabel("AUTO SHUTDOWN · NO PC")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(15 to "15m", 30 to "30m", 60 to "60m", 0 to "OFF").forEach { (mins, label) ->
                CompactChip(
                    label = label,
                    selected = config.autoShutdownMinutes == mins,
                    onClick = { onSelectAutoShutdownMinutes(mins) },
                    modifier = Modifier.weight(1f).testTag("auto_shutdown_$mins")
                )
            }
        }

        // Input Hardware Override (only when external/multiple inputs exist)
        if (probe.inputDevices.size > 1) {
            SheetLabel("INPUT")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompactChip(
                    label = "AUTO",
                    selected = config.preferredInputDeviceId == null,
                    onClick = { onSelectInputDevice(null) },
                    modifier = Modifier.weight(1f)
                )
                probe.inputDevices.take(2).forEach { dev ->
                    CompactChip(
                        label = dev.typeLabel.uppercase(),
                        selected = config.preferredInputDeviceId == dev.id,
                        onClick = { onSelectInputDevice(dev.id) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun SheetLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = InkMuted
    )
}

@Composable
private fun CompactChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) SignalEmeraldDark else MeterWellBlack)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) SignalEmerald else EtchedBorder,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) SignalEmerald else InkSecondary,
            maxLines = 1
        )
    }
}

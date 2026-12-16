package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.HardwareMicProbe
import com.example.model.PhoneDspMode
import com.example.model.PrimaryMicChoice
import com.example.model.StreamConfig
import com.example.model.StreamTelemetry
import com.example.ui.components.HardwarePill
import com.example.ui.components.PhoneCapsuleSchematic
import com.example.ui.theme.DotMatrixFontFamily
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.GlyphWhite
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.TitaniumSpecular
import com.example.ui.theme.VuAmber
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Tactile Apple × Nothing low-text hardware rack drawer.
 */
@Composable
fun HardwareSheetContent(
    config: StreamConfig,
    probe: HardwareMicProbe,
    telemetry: StreamTelemetry,
    onReprobe: () -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onSelectChannelMode: (ChannelModeOption) -> Unit,
    onSelectPrimaryMic: (PrimaryMicChoice) -> Unit,
    onSelectPreampGainDb: (Int) -> Unit,
    onToggleAutoLevel: () -> Unit,
    onSelectPhoneDspMode: (PhoneDspMode) -> Unit,
    onSelectSampleRate: (Int) -> Unit,
    onSelectBitDepth: (BitDepthOption) -> Unit,
    onSelectSamplesPerPacket: (Int) -> Unit,
    onSelectInputDevice: (Int?) -> Unit,
    onSelectAutoShutdownMinutes: (Int) -> Unit
) {
    val haptic = LocalHapticFeedback.current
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
        // Minimal Dot-Matrix Header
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
                    fontFamily = DotMatrixFontFamily,
                    style = MaterialTheme.typography.titleLarge,
                    color = GlyphWhite
                )
                HardwarePill(
                    text = "${totalBytes}B",
                    accentColor = if (mtuSafe) SignalEmerald else VuAmber,
                    showDot = true
                )
            }
            IconButton(
                onClick = onReprobe,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MeterWellBlack)
                    .border(1.dp, EtchedBorder, CircleShape)
                    .testTag("reprobe_hardware_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Re-probe mics",
                    tint = GlyphWhite
                )
            }
        }

        // Animated Nothing-style Capsule Blueprint
        PhoneCapsuleSchematic(
            capsules = probe.microphones,
            activeChannels = telemetry.activeChannelCount.coerceAtLeast(config.channelMode.requestedChannels),
            activeChannelRoles = telemetry.activeChannelRoles,
            swapCorrected = telemetry.channelSwapCorrected
        )

        // SOURCE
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
                TitaniumKeyChip(
                    label = label,
                    selected = config.audioSource == src,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectAudioSource(src)
                    },
                    modifier = Modifier.weight(1f).testTag("audio_source_${src.name}")
                )
            }
        }

        // PHONE ANC BEAM
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SheetLabel("ANC BEAM")
            if (telemetry.noiseReductionDb > 0.5f) {
                HardwarePill(
                    text = "-${telemetry.noiseReductionDb.roundToInt()} dB",
                    accentColor = OscilloscopeCyan
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                PhoneDspMode.OFF to "OFF",
                PhoneDspMode.NATURAL to "ANC",
                PhoneDspMode.STUDIO to "PRO"
            ).forEach { (mode, label) ->
                TitaniumKeyChip(
                    label = label,
                    selected = config.phoneDspMode == mode,
                    accent = if (mode == PhoneDspMode.OFF) GlyphWhite else SignalEmerald,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectPhoneDspMode(mode)
                    },
                    modifier = Modifier.weight(1f).testTag("phone_dsp_${mode.name}")
                )
            }
        }

        // GAIN FADER + AUTO
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SheetLabel("GAIN · +${config.preampGainDb} dB")
            TitaniumKeyChip(
                label = if (config.autoLevelBoost) "AUTO ON" else "AUTO",
                selected = config.autoLevelBoost,
                accent = OscilloscopeCyan,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleAutoLevel()
                },
                modifier = Modifier.testTag("auto_level_toggle")
            )
        }
        Slider(
            value = config.preampGainDb.toFloat(),
            onValueChange = { onSelectPreampGainDb((it / 3f).roundToInt() * 3) },
            valueRange = 0f..42f,
            steps = 13,
            colors = SliderDefaults.colors(
                thumbColor = GlyphWhite,
                activeTrackColor = SignalEmerald,
                inactiveTrackColor = EtchedBorder
            ),
            modifier = Modifier.fillMaxWidth().testTag("preamp_gain_slider")
        )

        // ARRAY + ROUTE
        SheetLabel("ARRAY")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                ChannelModeOption.DUAL_MIC_STEREO to "2CH",
                ChannelModeOption.MULTI_MIC_PROBE to "3CH+",
                ChannelModeOption.MONO_PRIMARY to "1CH"
            ).forEach { (ch, label) ->
                TitaniumKeyChip(
                    label = label,
                    selected = config.channelMode == ch,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectChannelMode(ch)
                    },
                    modifier = Modifier.weight(1f).testTag("channel_mode_${ch.name}")
                )
            }
        }

        SheetLabel("CAPSULE")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                PrimaryMicChoice.AUTO to "AUTO",
                PrimaryMicChoice.BOTTOM to "BTM",
                PrimaryMicChoice.TOP to "TOP",
                PrimaryMicChoice.REAR_CAM to "CAM"
            ).forEach { (choice, label) ->
                TitaniumKeyChip(
                    label = label,
                    selected = config.primaryMicChoice == choice,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectPrimaryMic(choice)
                    },
                    modifier = Modifier.weight(1f).testTag("primary_mic_${choice.name}")
                )
            }
        }

        // CLOCK & BURST
        SheetLabel("CLOCK")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TitaniumKeyChip(
                label = "48K",
                selected = config.sampleRateHz == 48000,
                onClick = { onSelectSampleRate(48000) },
                modifier = Modifier.weight(1f).testTag("rate_48000")
            )
            TitaniumKeyChip(
                label = "44.1K",
                selected = config.sampleRateHz == 44100,
                onClick = { onSelectSampleRate(44100) },
                modifier = Modifier.weight(1f).testTag("rate_44100")
            )
            listOf(
                BitDepthOption.PCM_16 to "16B",
                BitDepthOption.PCM_24_PACKED to "24B",
                BitDepthOption.PCM_32_FLOAT to "32F"
            ).forEach { (depth, label) ->
                TitaniumKeyChip(
                    label = label,
                    selected = config.bitDepth == depth,
                    onClick = { onSelectBitDepth(depth) },
                    modifier = Modifier.weight(0.9f).testTag("depth_${depth.name}")
                )
            }
        }

        SheetLabel("BURST")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(128, 192, 256).forEach { count ->
                val ms = String.format(Locale.US, "%.1fms", count * 1000f / config.sampleRateHz)
                TitaniumKeyChip(
                    label = ms,
                    selected = config.samplesPerPacket == count,
                    onClick = { onSelectSamplesPerPacket(count) },
                    modifier = Modifier.weight(1f).testTag("samples_$count")
                )
            }
        }

        SheetLabel("SLEEP")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(15 to "15m", 30 to "30m", 60 to "60m", 0 to "OFF").forEach { (mins, label) ->
                TitaniumKeyChip(
                    label = label,
                    selected = config.autoShutdownMinutes == mins,
                    onClick = { onSelectAutoShutdownMinutes(mins) },
                    modifier = Modifier.weight(1f).testTag("auto_shutdown_$mins")
                )
            }
        }

        if (probe.inputDevices.size > 1) {
            SheetLabel("INPUT")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TitaniumKeyChip(
                    label = "AUTO",
                    selected = config.preferredInputDeviceId == null,
                    onClick = { onSelectInputDevice(null) },
                    modifier = Modifier.weight(1f)
                )
                probe.inputDevices.take(2).forEach { dev ->
                    TitaniumKeyChip(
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
private fun TitaniumKeyChip(
    label: String,
    selected: Boolean,
    accent: Color = SignalEmerald,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.0f else 0.985f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chip_scale"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) accent else InkSecondary,
        label = "chip_text"
    )
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(
                if (selected) {
                    Brush.verticalGradient(
                        colors = listOf(
                            if (accent == SignalEmerald) SignalEmeraldDark else Color(0xFF1E2430),
                            Color(0xFF0A0D12)
                        )
                    )
                } else {
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF141820), MeterWellBlack)
                    )
                }
            )
            .border(
                width = if (selected) 1.2.dp else 1.dp,
                brush = Brush.verticalGradient(
                    colors = if (selected) {
                        listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.35f))
                    } else {
                        listOf(TitaniumSpecular.copy(alpha = 0.35f), Color(0xFF171B23))
                    }
                ),
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            maxLines = 1
        )
    }
}

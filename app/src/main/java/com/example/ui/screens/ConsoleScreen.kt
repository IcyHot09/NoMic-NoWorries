package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audio.LiveMeterSnapshot
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import com.example.ui.components.RealWorldStudioMic
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.BroadcastCrimsonDark
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.VuAmber
import com.example.ui.theme.VuAmberDark
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Unorthodox, ultra-minimal studio stage screen.
 * The entire viewport is a single living physical studio condenser microphone with zero card clutter.
 * Hardware tuning and PC link / script export live in sleek slide-up hardware drawers.
 */
@Composable
fun ConsoleScreen(
    config: StreamConfig,
    probe: HardwareMicProbe,
    telemetry: StreamTelemetry,
    discoveredPcCount: Int,
    metersFlow: StateFlow<LiveMeterSnapshot>,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onToggleStream: () -> Unit,
    onSelectOutputMode: (OutputMode) -> Unit,
    onResetClipLeds: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onOpenHardwareSheet: () -> Unit,
    onOpenPcLinkSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLive = telemetry.status == StreamStatus.STREAMING
    val activeRate = if (isLive) telemetry.activeSampleRateHz else config.sampleRateHz
    val activeCh = if (isLive) telemetry.activeChannelCount else config.channelMode.requestedChannels

    val pairedLabel = config.pairedPcs.firstOrNull { it.lastIp == config.targetIp }?.pcName
    val gainTag = if (config.preampGainDb > 0) " · +${config.preampGainDb}dB" else ""
    val nrTag = if (config.phoneDspMode != com.example.model.PhoneDspMode.OFF) " · NR" else ""
    val oledPrimary = "${activeRate / 1000}k · ${activeCh}CH$gainTag$nrTag"
    val oledSecondary = when (config.outputMode) {
        OutputMode.VBAN_WIFI -> "${config.targetIp}:${config.port}"
        OutputMode.RMIC_STUDIO_WIFI -> pairedLabel ?: "${config.targetIp}:${config.port}"
        OutputMode.WEB_OBS_LINK -> "http://${probe.localWifiIp ?: "wi-fi"}:${config.port}"
        OutputMode.WIRED_LINE_OUT -> probe.wiredOutputDeviceName ?: "PLUG 3.5mm / DAC"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF141821), ObsidianChassis),
                    radius = 1200f
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // === MINIMAL TOP ENGRAVED BAR ===
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when (telemetry.status) {
                                    StreamStatus.STREAMING -> BroadcastCrimson
                                    StreamStatus.STARTING -> VuAmber
                                    StreamStatus.ERROR -> BroadcastCrimson
                                    StreamStatus.STANDBY -> Color(0xFF394457)
                                }
                            )
                    )
                    Text(
                        text = when (telemetry.status) {
                            StreamStatus.STREAMING -> "ON AIR · ${formatClock(telemetry.uptimeSeconds)}"
                            StreamStatus.STARTING -> "ARMING"
                            StreamStatus.ERROR -> "FAULT"
                            StreamStatus.STANDBY -> "NOMIC NOWORRIES"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isLive) BroadcastCrimson else InkSecondary
                    )
                }

                // Two machined hardware drawer buttons (no wordy bottom nav!)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MachinedIconKey(
                        icon = Icons.Rounded.Tune,
                        contentDesc = "Microphone hardware tuning",
                        accent = if (telemetry.fallbackNotice != null) VuAmber else InkPrimary,
                        onClick = onOpenHardwareSheet,
                        tag = "open_hardware_sheet_button"
                    )
                    MachinedIconKey(
                        icon = Icons.Rounded.Link,
                        contentDesc = "Windows PC link and QR pairing",
                        accent = if (discoveredPcCount > 0) SignalEmerald else OscilloscopeCyan,
                        onClick = onOpenPcLinkSheet,
                        tag = "open_pc_link_sheet_button"
                    )
                }
            }

            // === HERO: REAL-WORLD LIVING STUDIO MICROPHONE ===
            RealWorldStudioMic(
                status = telemetry.status,
                outputMode = config.outputMode,
                oledPrimaryLine = oledPrimary,
                oledSecondaryLine = oledSecondary,
                metersFlow = metersFlow,
                onToggleLive = onToggleStream,
                onSelectMode = onSelectOutputMode,
                onTapOled = onOpenPcLinkSheet,
                onResetClip = onResetClipLeds
            )

            // === ULTRA-MINIMAL CONTEXTUAL FOOTER (1 LINE MAX) ===
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AnimatedVisibility(visible = !hasMicPermission) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(VuAmberDark)
                                .border(1.dp, VuAmber, CircleShape)
                                .clickable(onClick = onRequestMicPermission)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("grant_mic_permission_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = "Grant microphone access",
                                tint = VuAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "ALLOW MIC",
                                style = MaterialTheme.typography.labelMedium,
                                color = VuAmber
                            )
                        }

                        MachinedIconKey(
                            icon = Icons.Rounded.Settings,
                            contentDesc = "Open App Settings",
                            accent = InkSecondary,
                            onClick = onOpenAppSettings,
                            tag = "open_app_settings_button"
                        )
                    }
                }

                AnimatedVisibility(visible = telemetry.errorMessage != null) {
                    telemetry.errorMessage?.let { err ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(BroadcastCrimsonDark)
                                .border(1.dp, BroadcastCrimson.copy(alpha = 0.7f), CircleShape)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (config.outputMode == OutputMode.WEB_OBS_LINK && probe.localWifiIp != null) {
                    val webUrl = "http://${probe.localWifiIp}:${config.port}"
                    Row(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .background(RackPanelDark)
                            .border(1.dp, OscilloscopeCyan.copy(alpha = 0.55f), CircleShape)
                            .clickable { onCopyText(webUrl, "URL copied") }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("console_copy_web_url"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = webUrl,
                            style = MaterialTheme.typography.labelMedium,
                            color = OscilloscopeCyan
                        )
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy Web OBS URL",
                            tint = OscilloscopeCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                } else {
                    val burstMs = String.format(
                        Locale.US,
                        "%.1fms",
                        if (isLive) telemetry.packetIntervalMs else config.frameDurationMs()
                    )
                    val remainingSec = (config.autoShutdownMinutes * 60L - telemetry.idleDisconnectSeconds)
                        .coerceAtLeast(0L)
                    val waitingForPc = isLive && !telemetry.isPcConnected && config.autoShutdownMinutes > 0
                    val roleSummary = telemetry.activeChannelRoles.take(3).joinToString(" · ")
                    val whisper = when {
                        telemetry.autoShutdownMessage != null -> telemetry.autoShutdownMessage
                        waitingForPc -> "NO PC · AUTO-OFF ${formatClock(remainingSec)}"
                        isLive && telemetry.fallbackNotice != null -> telemetry.fallbackNotice
                        isLive && roleSummary.isNotBlank() -> "PC LINKED · $roleSummary"
                        isLive -> "PC LINKED · $burstMs · ${telemetry.currentBitrateKbps} kbps"
                        config.autoShutdownMinutes > 0 -> "${config.audioSource.badge} +${config.preampGainDb}dB · $burstMs · OFF ${config.autoShutdownMinutes}m"
                        else -> "${config.audioSource.badge} +${config.preampGainDb}dB · $burstMs"
                    }
                    Text(
                        text = whisper,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            waitingForPc -> VuAmber
                            isLive && telemetry.fallbackNotice != null -> VuAmber
                            isLive && telemetry.isPcConnected -> SignalEmerald
                            else -> InkMuted
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun MachinedIconKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    accent: Color,
    onClick: () -> Unit,
    tag: String
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(RackPanelDark)
            .border(1.dp, EtchedBorder, CircleShape)
            .testTag(tag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
    }
}

private fun formatClock(seconds: Long): String {
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}

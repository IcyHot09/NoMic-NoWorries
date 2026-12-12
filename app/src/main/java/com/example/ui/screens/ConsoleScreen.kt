package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import com.example.ui.components.HardwarePill
import com.example.ui.components.OnAirTransportButton
import com.example.ui.components.RackPanel
import com.example.ui.components.StudioVuMeterBank
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.BroadcastCrimsonDark
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.OscilloscopeCyanDark
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.RackPanelElevated
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber
import com.example.ui.theme.VuAmberDark
import java.util.Locale

@Composable
fun ConsoleScreen(
    config: StreamConfig,
    probe: HardwareMicProbe,
    telemetry: StreamTelemetry,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onToggleStream: () -> Unit,
    onSelectOutputMode: (OutputMode) -> Unit,
    onApplyPreset: (SavedHostPreset) -> Unit,
    onResetClipLeds: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onNavigateToPcLink: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLive = telemetry.status == StreamStatus.STREAMING
    val displayedChannels = if (isLive) telemetry.activeChannelCount else config.channelMode.requestedChannels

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
            // Studio Faceplate Hero Strip
            StudioFaceplateHeader(
                probe = probe,
                config = config,
                telemetry = telemetry
            )

            // Runtime Mic Permission Banner (if not yet granted)
            AnimatedVisibility(visible = !hasMicPermission) {
                PermissionCard(
                    onGrant = onRequestMicPermission,
                    onOpenSettings = onOpenAppSettings
                )
            }

            // Fault / Error Banner
            AnimatedVisibility(visible = telemetry.errorMessage != null) {
                telemetry.errorMessage?.let { err ->
                    AdvisoryBanner(
                        title = "LINK FAULT",
                        message = err,
                        accent = BroadcastCrimson,
                        bg = BroadcastCrimsonDark,
                        icon = Icons.Default.ErrorOutline
                    )
                }
            }

            // Audio HAL Fallback Advisory
            AnimatedVisibility(visible = telemetry.fallbackNotice != null && isLive) {
                telemetry.fallbackNotice?.let { note ->
                    AdvisoryBanner(
                        title = "AUDIO HAL FALLBACK ACTIVE",
                        message = note,
                        accent = VuAmber,
                        bg = VuAmberDark,
                        icon = Icons.Default.WarningAmber
                    )
                }
            }

            // 4-Mode Output Routing Strip
            RackPanel(
                title = "Output Bus Routing",
                badge = config.outputMode.shortLabel.uppercase(),
                badgeColor = if (isLive) SignalEmerald else OscilloscopeCyan
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutputMode.entries.forEach { mode ->
                        val selected = config.outputMode == mode
                        OutputModeTile(
                            mode = mode,
                            selected = selected,
                            onClick = { onSelectOutputMode(mode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Mode-specific live endpoint readout / action
                EndpointStatusStrip(
                    config = config,
                    probe = probe,
                    telemetry = telemetry,
                    onCopyUrl = { url -> onCopyText(url, "Web/OBS link copied") },
                    onOpenPcLink = onNavigateToPcLink
                )
            }

            // Primary Tactile ON AIR / STANDBY Transport Button
            val transportSubtitle = when (config.outputMode) {
                OutputMode.VBAN_WIFI -> "VBAN UDP -> ${config.targetIp}:${config.port} · ${config.streamName}"
                OutputMode.RMIC_STUDIO_WIFI -> "RMIC Raw UDP -> ${config.targetIp}:${config.port}"
                OutputMode.WEB_OBS_LINK -> {
                    val ip = probe.localWifiIp ?: "Wi-Fi required"
                    "Web/OBS Server -> http://$ip:${config.port}"
                }
                OutputMode.WIRED_LINE_OUT -> probe.wiredOutputDeviceName ?: "Plug in 3.5mm or USB-C DAC cable"
            }
            OnAirTransportButton(
                status = telemetry.status,
                subtitle = transportSubtitle,
                onClick = onToggleStream
            )

            // Calibrated Dual/Multi-Channel Segmented LED VU Meters
            StudioVuMeterBank(
                channelPeaksDb = telemetry.channelPeakDb,
                channelRmsDb = telemetry.channelRmsDb,
                channelClipped = telemetry.channelClipped,
                activeChannelCount = displayedChannels,
                isLive = isLive,
                onResetClip = onResetClipLeds
            )

            // Live Zero-Load Passthrough Telemetry Matrix
            RackPanel(
                title = "Passthrough Telemetry",
                badge = "ZERO PHONE DSP",
                badgeColor = SignalEmerald
            ) {
                val activeRate = if (isLive) telemetry.activeSampleRateHz else config.sampleRateHz
                val activeBit = if (isLive) telemetry.activeBitDepth else config.bitDepth
                val bitrate = if (isLive) telemetry.currentBitrateKbps else config.estimatedBitrateKbps()
                val latencyMs = if (isLive) telemetry.packetIntervalMs else config.frameDurationMs()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryCell(
                        label = "FORMAT",
                        value = "${activeRate / 1000}k · ${activeBit.bytesPerSample * 8}b",
                        accent = OscilloscopeCyan,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryCell(
                        label = "FRAME BURST",
                        value = String.format(Locale.US, "%.2f ms", latencyMs),
                        accent = SignalEmerald,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryCell(
                        label = "BITRATE",
                        value = "$bitrate kbps",
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryCell(
                        label = if (config.outputMode == OutputMode.WEB_OBS_LINK) "WEB CLIENTS" else "PACKETS SENT",
                        value = if (config.outputMode == OutputMode.WEB_OBS_LINK) {
                            "${telemetry.connectedWebClients}"
                        } else {
                            formatCompactCount(telemetry.packetsSent)
                        },
                        accent = SignalEmerald,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryCell(
                        label = "DROPPED",
                        value = telemetry.packetsDropped.toString(),
                        accent = if (telemetry.packetsDropped > 0) VuAmber else InkSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryCell(
                        label = "UPTIME",
                        value = formatUptime(telemetry.uptimeSeconds),
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MeterWellBlack)
                        .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PowerOff,
                        contentDescription = "Screen off power saving",
                        tint = SignalEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Screen-Off Ready: Lock your phone after going ON AIR—UI meters suspend automatically while foreground passthrough keeps streaming.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
            }

            // Quick Host Presets (for Wi-Fi UDP modes)
            if (config.outputMode.requiresTargetIp && config.savedHosts.isNotEmpty()) {
                RackPanel(title = "Quick Windows PC Targets") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        config.savedHosts.forEach { preset ->
                            val active = preset.ip == config.targetIp &&
                                preset.port == config.port &&
                                preset.mode == config.outputMode
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) SignalEmeraldDark else MeterWellBlack)
                                    .border(
                                        1.dp,
                                        if (active) SignalEmerald else EtchedBorder,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onApplyPreset(preset) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                    .testTag("quick_preset_${preset.label}")
                            ) {
                                Column {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (active) SignalEmerald else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${preset.ip}:${preset.port} · ${preset.mode.shortLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StudioFaceplateHeader(
    probe: HardwareMicProbe,
    config: StreamConfig,
    telemetry: StreamTelemetry
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(116.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, EtchedBorder, RoundedCornerShape(18.dp))
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_studio_grille_1797051614108),
            contentDescription = "Anodized studio console faceplate",
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize()
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            ObsidianChassis.copy(alpha = 0.94f),
                            ObsidianChassis.copy(alpha = 0.78f),
                            ObsidianChassis.copy(alpha = 0.45f)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "RAWMIC LINK",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "UNPROCESSED MULTI-MIC PASSTHROUGH",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                }
                HardwarePill(
                    text = if (telemetry.status == StreamStatus.STREAMING) "ON AIR" else "STANDBY",
                    accentColor = if (telemetry.status == StreamStatus.STREAMING) BroadcastCrimson else SignalEmerald,
                    showDot = true
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HardwarePill(
                    text = if (probe.supportsUnprocessed) "RAW HAL OK" else "VOICE_REC HAL",
                    accentColor = if (probe.supportsUnprocessed) SignalEmerald else VuAmber
                )
                HardwarePill(
                    text = "${probe.microphones.size.coerceAtLeast(1)} MICS",
                    accentColor = OscilloscopeCyan
                )
                HardwarePill(
                    text = probe.localWifiIp ?: "NO WI-FI",
                    accentColor = if (probe.localWifiIp != null) InkSecondary else VuAmber
                )
            }
        }
    }
}

@Composable
private fun OutputModeTile(
    mode: OutputMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val icon: ImageVector = when (mode) {
        OutputMode.VBAN_WIFI -> Icons.Default.Wifi
        OutputMode.RMIC_STUDIO_WIFI -> Icons.Default.GraphicEq
        OutputMode.WEB_OBS_LINK -> Icons.Default.Language
        OutputMode.WIRED_LINE_OUT -> Icons.Default.Cable
    }
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) OscilloscopeCyanDark else MeterWellBlack)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) OscilloscopeCyan else EtchedBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp)
            .testTag("mode_tile_${mode.name}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = mode.fullTitle,
            tint = if (selected) OscilloscopeCyan else InkSecondary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = mode.shortLabel,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else InkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EndpointStatusStrip(
    config: StreamConfig,
    probe: HardwareMicProbe,
    telemetry: StreamTelemetry,
    onCopyUrl: (String) -> Unit,
    onOpenPcLink: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MeterWellBlack)
            .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = config.outputMode.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(2.dp))
            val endpointText = when (config.outputMode) {
                OutputMode.VBAN_WIFI -> "Target ${config.targetIp}:${config.port} · Stream \"${config.streamName}\""
                OutputMode.RMIC_STUDIO_WIFI -> "Target ${config.targetIp}:${config.port} · PC Dual-Mic NLMS"
                OutputMode.WEB_OBS_LINK -> {
                    val ip = probe.localWifiIp ?: "<connect Wi-Fi>"
                    "http://$ip:${config.port}"
                }
                OutputMode.WIRED_LINE_OUT -> probe.wiredOutputDeviceName
                    ?: "No wired 3.5mm/USB-C DAC detected"
            }
            Text(
                text = endpointText,
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    config.outputMode == OutputMode.WIRED_LINE_OUT && probe.wiredOutputDeviceName == null -> VuAmber
                    telemetry.status == StreamStatus.STREAMING -> SignalEmerald
                    else -> OscilloscopeCyan
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (config.outputMode == OutputMode.WEB_OBS_LINK && probe.localWifiIp != null) {
            val url = "http://${probe.localWifiIp}:${config.port}"
            OutlinedButton(
                onClick = { onCopyUrl(url) },
                modifier = Modifier.testTag("console_copy_web_url")
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy Web OBS URL",
                    modifier = Modifier.size(16.dp)
                )
            }
        } else if (config.outputMode.requiresTargetIp) {
            OutlinedButton(
                onClick = onOpenPcLink,
                modifier = Modifier.testTag("console_edit_pc_target")
            ) {
                Text("Edit IP", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MeterWellBlack)
            .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = InkMuted,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = accent,
            maxLines = 1
        )
    }
}

@Composable
private fun PermissionCard(
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VuAmberDark)
            .border(1.dp, VuAmber, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = "Microphone permission",
                tint = VuAmber
            )
            Text(
                text = stringResource(R.string.permission_mic_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = stringResource(R.string.permission_mic_body),
            style = MaterialTheme.typography.bodySmall,
            color = InkSecondary
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onGrant,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VuAmber,
                    contentColor = ObsidianChassis
                ),
                modifier = Modifier.testTag("grant_mic_permission_button")
            ) {
                Text(stringResource(R.string.permission_grant))
            }
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("open_app_settings_button")
            ) {
                Text("App Settings")
            }
        }
    }
}

@Composable
private fun AdvisoryBanner(
    title: String,
    message: String,
    accent: Color,
    bg: Color,
    icon: ImageVector
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, accent.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = title, tint = accent, modifier = Modifier.size(20.dp))
        Column {
            Text(text = title, style = MaterialTheme.typography.labelMedium, color = accent)
            Text(text = message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private fun formatUptime(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatCompactCount(count: Long): String = when {
    count >= 1_000_000 -> String.format(Locale.US, "%.2fM", count / 1_000_000.0)
    count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000.0)
    else -> count.toString()
}

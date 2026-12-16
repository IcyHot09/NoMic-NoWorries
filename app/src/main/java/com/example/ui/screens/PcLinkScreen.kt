package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.NetworkPing
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.model.DiscoveredPc
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.PairedPcDevice
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import com.example.ui.components.HardwarePill
import com.example.ui.theme.DotMatrixFontFamily
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.GlyphWhite
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.TitaniumSpecular
import com.example.ui.theme.VuAmber

/**
 * Minimal Apple × Nothing PC Link drawer:
 * - Animated Wi-Fi radar pulse for instant PC discovery
 * - 1-tap QR scanner & Auto-Connect toggle
 * - Compact paired chips + clean manual IP/Web fallback
 */
@Composable
fun PcLinkSheetContent(
    config: StreamConfig,
    probe: HardwareMicProbe,
    discoveredPcs: List<DiscoveredPc>,
    pingResult: String?,
    onScanQrClick: () -> Unit,
    onRefreshDiscovery: () -> Unit,
    onToggleAutoConnect: () -> Unit,
    onPairAndConnectPc: (DiscoveredPc) -> Unit,
    onConnectPairedPc: (PairedPcDevice) -> Unit,
    onRemovePairedPc: (String) -> Unit,
    onUpdateNetwork: (String, String, String) -> Unit,
    onSavePreset: (String, String, String, OutputMode) -> Unit,
    onApplyPreset: (SavedHostPreset) -> Unit,
    onDeletePreset: (SavedHostPreset) -> Unit,
    onTestUdpPing: () -> Unit,
    onCopyText: (String, String) -> Unit
) {
    var ipField by remember(config.targetIp) { mutableStateOf(config.targetIp) }
    var portField by remember(config.port) { mutableStateOf(config.port.toString()) }
    var streamNameField by remember(config.streamName) { mutableStateOf(config.streamName) }

    val webPort = if (config.outputMode == OutputMode.WEB_OBS_LINK) config.port else 8080
    val webUrl = "http://${probe.localWifiIp ?: "192.168.x.x"}:$webPort"
    val pairedIds = remember(config.pairedPcs) { config.pairedPcs.map { it.pcId }.toSet() }

    val radar = rememberInfiniteTransition(label = "lan_radar")
    val radarWave by radar.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_wave"
    )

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
            Text(
                text = "PC LINK",
                fontFamily = DotMatrixFontFamily,
                style = MaterialTheme.typography.titleLarge,
                color = GlyphWhite
            )
            HardwarePill(
                text = probe.localWifiIp ?: "OFFLINE",
                accentColor = if (probe.localWifiIp != null) SignalEmerald else VuAmber,
                showDot = true
            )
        }

        // Primary Tactile Row: QR · AUTO · SCAN
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onScanQrClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = GlyphWhite,
                    contentColor = ObsidianChassis
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1.35f)
                    .minimumInteractiveComponentSize()
                    .testTag("scan_pc_qr_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = "Scan PC QR",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(text = "QR PAIR", style = MaterialTheme.typography.labelMedium)
            }

            Row(
                modifier = Modifier
                    .weight(1.05f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (config.autoConnectPaired) SignalEmeraldDark else MeterWellBlack)
                    .border(
                        1.dp,
                        if (config.autoConnectPaired) SignalEmerald else EtchedBorder,
                        RoundedCornerShape(14.dp)
                    )
                    .clickable(onClick = onToggleAutoConnect)
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .testTag("toggle_auto_connect_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = "Toggle auto connect",
                    tint = if (config.autoConnectPaired) SignalEmerald else InkMuted,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.size(5.dp))
                Text(
                    text = if (config.autoConnectPaired) "AUTO" else "MANUAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (config.autoConnectPaired) SignalEmerald else InkMuted
                )
            }

            OutlinedButton(
                onClick = onRefreshDiscovery,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("refresh_lan_discovery_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh radar",
                    tint = GlyphWhite,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // NEARBY PCS RADAR WELL
        val wellShape = RoundedCornerShape(18.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(wellShape)
                .background(MeterWellBlack)
                .border(
                    1.dp,
                    Brush.verticalGradient(listOf(TitaniumSpecular.copy(alpha = 0.4f), EtchedBorder)),
                    wellShape
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Canvas(modifier = Modifier.size(16.dp)) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        drawCircle(
                            color = SignalEmerald.copy(alpha = (1f - radarWave) * 0.7f),
                            radius = size.minDimension * (0.2f + radarWave * 0.42f),
                            center = c,
                            style = Stroke(width = 1.4.dp.toPx())
                        )
                        drawCircle(
                            color = SignalEmerald,
                            radius = 2.6.dp.toPx(),
                            center = c
                        )
                    }
                    Text(
                        text = "RADAR",
                        fontFamily = DotMatrixFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = SignalEmerald
                    )
                }
                Text(
                    text = if (discoveredPcs.isEmpty()) "SCAN" else "${discoveredPcs.size} PC",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (discoveredPcs.isEmpty()) InkMuted else OscilloscopeCyan
                )
            }

            if (discoveredPcs.isEmpty()) {
                Text(
                    text = "SAME WI-FI · AUTO",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
            } else {
                discoveredPcs.forEach { pc ->
                    val isPaired = pc.pcId in pairedIds
                    val isActiveTarget = pc.ip == config.targetIp && config.outputMode == OutputMode.RMIC_STUDIO_WIFI
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isActiveTarget) SignalEmeraldDark else ObsidianChassis)
                            .border(
                                1.dp,
                                if (isActiveTarget) SignalEmerald else EtchedBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable { onPairAndConnectPc(pc) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("discovered_pc_${pc.pcId}"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Computer,
                                contentDescription = null,
                                tint = if (isPaired) SignalEmerald else GlyphWhite,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = pc.pcName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = InkPrimary
                                )
                                Text(
                                    text = pc.ip,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkMuted
                                )
                            }
                        }
                        HardwarePill(
                            text = if (isPaired) "LINK" else "PAIR",
                            accentColor = if (isPaired) SignalEmerald else OscilloscopeCyan
                        )
                    }
                }
            }
        }

        // PAIRED CHIPS
        if (config.pairedPcs.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                config.pairedPcs.forEach { paired ->
                    val active = paired.lastIp == config.targetIp && config.outputMode == OutputMode.RMIC_STUDIO_WIFI
                    Row(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .background(if (active) SignalEmeraldDark else MeterWellBlack)
                            .border(1.dp, if (active) SignalEmerald else EtchedBorder, CircleShape)
                            .clickable { onConnectPairedPc(paired) }
                            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
                            .testTag("paired_pc_${paired.pcId}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = paired.pcName,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) SignalEmerald else InkSecondary
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Unpair PC",
                            tint = InkMuted,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { onRemovePairedPc(paired.pcId) }
                        )
                    }
                }
            }
        }

        // Manual IP / Port
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = ipField,
                onValueChange = {
                    ipField = it
                    onUpdateNetwork(it, portField, streamNameField)
                },
                label = { Text("IP") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1.7f).testTag("pc_ip_input")
            )
            OutlinedTextField(
                value = portField,
                onValueChange = {
                    val digits = it.filter { ch -> ch.isDigit() }.take(5)
                    portField = digits
                    onUpdateNetwork(ipField, digits, streamNameField)
                },
                label = { Text("PORT") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).testTag("pc_port_input")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = streamNameField,
                onValueChange = {
                    val clean = it.take(16)
                    streamNameField = clean
                    onUpdateNetwork(ipField, portField, clean)
                },
                label = { Text("VBAN") },
                singleLine = true,
                modifier = Modifier.weight(1.2f).testTag("vban_stream_name_input")
            )
            OutlinedButton(
                onClick = {
                    val presetMode = if (config.outputMode.requiresTargetIp) config.outputMode else OutputMode.RMIC_STUDIO_WIFI
                    onSavePreset("", ipField, portField, presetMode)
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("save_host_preset_button")
            ) {
                Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Save host", modifier = Modifier.size(18.dp))
            }
            OutlinedButton(
                onClick = onTestUdpPing,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("test_udp_ping_button")
            ) {
                Icon(Icons.Rounded.NetworkPing, contentDescription = "Ping PC", modifier = Modifier.size(18.dp))
            }
        }

        if (pingResult != null) {
            Text(
                text = pingResult,
                style = MaterialTheme.typography.labelSmall,
                color = OscilloscopeCyan
            )
        }

        if (config.savedHosts.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                config.savedHosts.forEach { preset ->
                    val active = preset.ip == config.targetIp && preset.port == config.port
                    Row(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .background(if (active) SignalEmeraldDark else MeterWellBlack)
                            .border(1.dp, if (active) SignalEmerald else EtchedBorder, CircleShape)
                            .clickable { onApplyPreset(preset) }
                            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${preset.ip}:${preset.port}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) SignalEmerald else InkSecondary
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Delete preset",
                            tint = InkMuted,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { onDeletePreset(preset) }
                        )
                    }
                }
            }
        }

        // Compact Web/OBS Copy Pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MeterWellBlack)
                .border(1.dp, EtchedBorder, RoundedCornerShape(14.dp))
                .clickable { onCopyText(webUrl, "URL copied") }
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("copy_web_obs_url_button"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = webUrl, style = MaterialTheme.typography.labelMedium, color = OscilloscopeCyan)
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = "Copy URL",
                tint = OscilloscopeCyan,
                modifier = Modifier.size(16.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

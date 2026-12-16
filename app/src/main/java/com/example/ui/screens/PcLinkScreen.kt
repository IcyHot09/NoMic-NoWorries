package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber

/**
 * Instant-Connect PC Link drawer:
 * - Zero-config LAN Auto-Detect radar for nearby Windows PCs
 * - 1-tap QR Code Scanner for instant pairing
 * - Paired PCs list with Auto-Connect toggle
 * - Manual IP/Port fallback + Zero-Install Web/OBS URL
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Phone IP
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PC LINK",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            HardwarePill(
                text = probe.localWifiIp ?: "NO WI-FI",
                accentColor = if (probe.localWifiIp != null) SignalEmerald else VuAmber
            )
        }

        // Primary Instant-Pair Action Row: SCAN PC QR + AUTO-CONNECT + REFRESH LAN
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onScanQrClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SignalEmerald,
                    contentColor = ObsidianChassis
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1.35f)
                    .minimumInteractiveComponentSize()
                    .testTag("scan_pc_qr_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = "Scan PC QR code",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(text = "SCAN QR", style = MaterialTheme.typography.labelMedium)
            }

            Row(
                modifier = Modifier
                    .weight(1.1f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (config.autoConnectPaired) SignalEmeraldDark else MeterWellBlack)
                    .border(
                        1.dp,
                        if (config.autoConnectPaired) SignalEmerald else EtchedBorder,
                        RoundedCornerShape(10.dp)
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
                    text = if (config.autoConnectPaired) "AUTO ON" else "AUTO OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (config.autoConnectPaired) SignalEmerald else InkMuted
                )
            }

            OutlinedButton(
                onClick = onRefreshDiscovery,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("refresh_lan_discovery_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Scan Wi-Fi for PCs",
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // AUTO-DETECTED WINDOWS PCS ON WI-FI
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MeterWellBlack)
                .border(1.dp, EtchedBorder, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "NEARBY PCS (AUTO-DETECT)",
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalEmerald
                )
                Text(
                    text = if (discoveredPcs.isEmpty()) "SCANNING WI-FI..." else "${discoveredPcs.size} FOUND",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (discoveredPcs.isEmpty()) InkMuted else OscilloscopeCyan
                )
            }

            if (discoveredPcs.isEmpty()) {
                Text(
                    text = "Open NoMicNoWorries-PC.exe on Windows (same Wi-Fi) — it appears here automatically.",
                    style = MaterialTheme.typography.bodySmall,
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isActiveTarget) SignalEmeraldDark else ObsidianChassis)
                            .border(
                                1.dp,
                                if (isActiveTarget) SignalEmerald else EtchedBorder,
                                RoundedCornerShape(10.dp)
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
                                tint = if (isPaired) SignalEmerald else OscilloscopeCyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    text = pc.pcName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = InkPrimary
                                )
                                Text(
                                    text = "${pc.ip}:${pc.port}",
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

        // PAIRED PCS LIST
        if (config.pairedPcs.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "PAIRED PCS",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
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
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) SignalEmeraldDark else MeterWellBlack)
                                .border(1.dp, if (active) SignalEmerald else EtchedBorder, RoundedCornerShape(10.dp))
                                .clickable { onConnectPairedPc(paired) }
                                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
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
        }

        // Manual IP / Port Fallback (for VBAN / static setups)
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
                label = { Text("Manual PC IP") },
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
                label = { Text("Port") },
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
                label = { Text("VBAN Name") },
                singleLine = true,
                modifier = Modifier.weight(1.2f).testTag("vban_stream_name_input")
            )
            OutlinedButton(
                onClick = {
                    val presetMode = if (config.outputMode.requiresTargetIp) config.outputMode else OutputMode.RMIC_STUDIO_WIFI
                    onSavePreset("", ipField, portField, presetMode)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("save_host_preset_button")
            ) {
                Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Save host", modifier = Modifier.size(18.dp))
            }
            OutlinedButton(
                onClick = onTestUdpPing,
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) SignalEmeraldDark else MeterWellBlack)
                            .border(1.dp, if (active) SignalEmerald else EtchedBorder, RoundedCornerShape(10.dp))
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

        // Zero-Install Web / OBS URL
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MeterWellBlack)
                .border(1.dp, EtchedBorder, RoundedCornerShape(12.dp))
                .clickable { onCopyText(webUrl, "URL copied") }
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("copy_web_obs_url_button"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "WEB / OBS (ZERO INSTALL)", style = MaterialTheme.typography.labelSmall, color = InkMuted)
                Text(text = webUrl, style = MaterialTheme.typography.labelMedium, color = OscilloscopeCyan)
            }
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = "Copy URL",
                tint = OscilloscopeCyan,
                modifier = Modifier.size(18.dp)
            )
        }

        Text(
            text = "PC App: Rust + GPUI native studio (Pure Pass for NVIDIA Broadcast & Discord Krisp)",
            style = MaterialTheme.typography.labelSmall,
            color = InkMuted
        )

        Spacer(modifier = Modifier.height(6.dp))
    }
}

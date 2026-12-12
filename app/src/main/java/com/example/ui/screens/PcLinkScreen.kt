package com.example.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.NetworkPing
import androidx.compose.material.icons.rounded.Share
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
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.SavedHostPreset
import com.example.model.StreamConfig
import com.example.ui.components.HardwarePill
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber

/**
 * Compact, low-text PC Link & Script Export drawer (opened from Link button or OLED display tap).
 */
@Composable
fun PcLinkSheetContent(
    config: StreamConfig,
    probe: HardwareMicProbe,
    pingResult: String?,
    pythonScript: String,
    onUpdateNetwork: (String, String, String) -> Unit,
    onSavePreset: (String, String, String, OutputMode) -> Unit,
    onApplyPreset: (SavedHostPreset) -> Unit,
    onDeletePreset: (SavedHostPreset) -> Unit,
    onTestUdpPing: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onExportScriptFile: () -> Unit
) {
    var ipField by remember(config.targetIp) { mutableStateOf(config.targetIp) }
    var portField by remember(config.port) { mutableStateOf(config.port.toString()) }
    var streamNameField by remember(config.streamName) { mutableStateOf(config.streamName) }

    val webPort = if (config.outputMode == OutputMode.WEB_OBS_LINK) config.port else 8080
    val webUrl = "http://${probe.localWifiIp ?: "192.168.x.x"}:$webPort"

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

        // Target PC IP / Port / Stream Name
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
                label = { Text("PC IP") },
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
                    val presetMode = if (config.outputMode.requiresTargetIp) config.outputMode else OutputMode.VBAN_WIFI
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

        // Saved Hosts Row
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

        // PC Dual-Mic Studio DSP Script Export
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MeterWellBlack)
                .border(1.dp, EtchedBorder, RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "PC DUAL-MIC DSP (.py)",
                    style = MaterialTheme.typography.labelMedium,
                    color = SignalEmerald
                )
                Text(
                    text = "VB-Cable · BLAS NLMS",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onCopyText(pythonScript, "rawmic_pc_studio.py copied") },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SignalEmerald,
                        contentColor = ObsidianChassis
                    ),
                    modifier = Modifier.weight(1f).testTag("copy_pc_script_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy script", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy .py")
                }
                OutlinedButton(
                    onClick = onExportScriptFile,
                    modifier = Modifier.weight(1f).testTag("export_pc_script_button")
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share script", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share .py")
                }
            }
        }

        // Ultra-short 1-line-per-mode cheat sheet
        Text(
            text = "VBAN -> Voicemeeter :6980  ·  RMIC -> rawmic_pc_studio.py :6985\nWEB -> Open URL in Edge/OBS  ·  AUX -> 3.5mm/DAC to PC Line-In",
            style = MaterialTheme.typography.labelSmall,
            color = InkMuted
        )

        Spacer(modifier = Modifier.height(6.dp))
    }
}

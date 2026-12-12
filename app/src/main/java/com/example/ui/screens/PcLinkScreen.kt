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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.example.ui.components.RackPanel
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.OscilloscopeCyanDark
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber

@Composable
fun PcLinkScreen(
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
    onExportScriptFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ipField by remember(config.targetIp) { mutableStateOf(config.targetIp) }
    var portField by remember(config.port) { mutableStateOf(config.port.toString()) }
    var streamNameField by remember(config.streamName) { mutableStateOf(config.streamName) }
    var presetLabelField by remember { mutableStateOf("") }
    var activeGuideTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(config.outputMode) {
        activeGuideTab = when (config.outputMode) {
            OutputMode.VBAN_WIFI -> 0
            OutputMode.RMIC_STUDIO_WIFI -> 1
            OutputMode.WEB_OBS_LINK -> 2
            OutputMode.WIRED_LINE_OUT -> 3
        }
    }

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
            Column {
                Text(
                    text = "WINDOWS PC LINK",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Target network config, zero-install URL & dual-mic PC DSP script",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
            }

            // Local Phone Network & Zero-Install Web/OBS Link Card
            RackPanel(
                title = "This Phone on Local Wi-Fi",
                badge = if (probe.localWifiIp != null) "LAN READY" else "OFFLINE",
                badgeColor = if (probe.localWifiIp != null) SignalEmerald else VuAmber
            ) {
                val localIp = probe.localWifiIp ?: "Connect to same Wi-Fi as PC"
                val webPort = if (config.outputMode == OutputMode.WEB_OBS_LINK) config.port else 8080
                val webUrl = "http://${probe.localWifiIp ?: "192.168.x.x"}:$webPort"

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(text = "PHONE WI-FI IP", style = MaterialTheme.typography.labelSmall, color = InkMuted)
                        Text(text = localIp, style = MaterialTheme.typography.titleMedium, color = SignalEmerald)
                    }
                    HardwarePill(
                        text = probe.wiredOutputDeviceName ?: "NO WIRED DAC",
                        accentColor = if (probe.wiredOutputDeviceName != null) SignalEmerald else InkSecondary
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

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
                            text = "ZERO-INSTALL WEB / OBS URL",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkMuted
                        )
                        Text(
                            text = webUrl,
                            style = MaterialTheme.typography.labelMedium,
                            color = OscilloscopeCyan
                        )
                    }
                    OutlinedButton(
                        onClick = { onCopyText(webUrl, "Web/OBS URL copied") },
                        modifier = Modifier.testTag("copy_web_obs_url_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy URL",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy")
                    }
                }
            }

            // Windows PC UDP Target Configurator (VBAN & RMIC)
            RackPanel(
                title = "Target Windows PC (UDP)",
                badge = "PORT ${portField.ifBlank { "6980" }}",
                badgeColor = OscilloscopeCyan
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = ipField,
                        onValueChange = {
                            ipField = it
                            onUpdateNetwork(it, portField, streamNameField)
                        },
                        label = { Text("Windows PC IPv4") },
                        placeholder = { Text("192.168.1.42") },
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

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = streamNameField,
                        onValueChange = {
                            val clean = it.take(16)
                            streamNameField = clean
                            onUpdateNetwork(ipField, portField, clean)
                        },
                        label = { Text("VBAN Stream Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("vban_stream_name_input")
                    )
                    OutlinedTextField(
                        value = presetLabelField,
                        onValueChange = { presetLabelField = it.take(24) },
                        label = { Text("Preset Label") },
                        placeholder = { Text("Desk PC") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("preset_label_input")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val presetMode = if (config.outputMode.requiresTargetIp) {
                                config.outputMode
                            } else {
                                OutputMode.VBAN_WIFI
                            }
                            onSavePreset(presetLabelField, ipField, portField, presetMode)
                            presetLabelField = ""
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SignalEmerald,
                            contentColor = ObsidianChassis
                        ),
                        modifier = Modifier.weight(1f).testTag("save_host_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BookmarkAdd,
                            contentDescription = "Save host preset",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Preset")
                    }

                    OutlinedButton(
                        onClick = onTestUdpPing,
                        modifier = Modifier.weight(1f).testTag("test_udp_ping_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.NetworkPing,
                            contentDescription = "Test UDP Ping",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("UDP Ping")
                    }
                }

                if (pingResult != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = pingResult,
                        style = MaterialTheme.typography.labelSmall,
                        color = OscilloscopeCyan
                    )
                }

                if (config.savedHosts.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "SAVED WINDOWS TARGETS",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkMuted
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        config.savedHosts.forEach { preset ->
                            val isCurrent = preset.ip == config.targetIp &&
                                preset.port == config.port &&
                                preset.mode == config.outputMode
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isCurrent) SignalEmeraldDark.copy(alpha = 0.5f) else MeterWellBlack)
                                    .border(
                                        1.dp,
                                        if (isCurrent) SignalEmerald else EtchedBorder,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onApplyPreset(preset) }
                                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${preset.ip}:${preset.port} · ${preset.mode.fullTitle}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary
                                    )
                                }
                                IconButton(
                                    onClick = { onDeletePreset(preset) },
                                    modifier = Modifier.testTag("delete_preset_${preset.label}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Delete preset ${preset.label}",
                                        tint = InkSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Windows Receiver Guides & Exportable Dual-Mic Studio DSP Script
            RackPanel(
                title = "Windows Receiver Setup & DSP Script",
                badge = "4 REAL PATHS",
                badgeColor = SignalEmerald
            ) {
                val tabs = listOf("Voicemeeter VBAN", "Python Dual-Mic DSP", "Zero-Install Web/OBS", "Wired Line-In")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    tabs.forEachIndexed { idx, label ->
                        val selected = activeGuideTab == idx
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) OscilloscopeCyanDark else MeterWellBlack)
                                .border(
                                    1.dp,
                                    if (selected) OscilloscopeCyan else EtchedBorder,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { activeGuideTab = idx }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("guide_tab_$idx"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else InkSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                when (activeGuideTab) {
                    0 -> GuideStepsBox(
                        heading = "Plug-and-Play System Mic via Voicemeeter VBAN",
                        steps = listOf(
                            "1. Open free Voicemeeter on Windows and click VBAN -> ON (top bar).",
                            "2. Under Incoming Streams, set Stream Name = \"${config.streamName}\", IP From = ${probe.localWifiIp ?: "<phone Wi-Fi IP>"}, Port = ${if (config.outputMode == OutputMode.VBAN_WIFI) config.port else 6980}, and route to Bus B1.",
                            "3. Set RawMic Link mode to VBAN, enter your PC's IP (ipconfig), and tap GO ON AIR.",
                            "4. In Discord / OBS / Zoom, pick \"Voicemeeter Out B1\" as your studio microphone."
                        )
                    )
                    1 -> {
                        GuideStepsBox(
                            heading = "PC-Side Dual-Mic Adaptive Noise Cancellation (rawmic_pc_studio.py)",
                            steps = listOf(
                                "1. Install free VB-Cable on Windows (creates a native virtual mic endpoint).",
                                "2. On Windows PowerShell, run: pip install numpy scipy sounddevice",
                                "3. Export or copy the pre-configured script below to your PC and run: python rawmic_pc_studio.py",
                                "4. Select \"CABLE Output (VB-Audio Virtual Cable)\" as your mic in Discord, Zoom, or OBS. Your PC CPU runs real dual-mic NLMS noise cancellation + studio EQ while your phone stays near 0% DSP load."
                            )
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onCopyText(pythonScript, "rawmic_pc_studio.py copied to clipboard") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SignalEmerald,
                                    contentColor = ObsidianChassis
                                ),
                                modifier = Modifier.weight(1f).testTag("copy_pc_script_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy Python script",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy Script")
                            }

                            OutlinedButton(
                                onClick = onExportScriptFile,
                                modifier = Modifier.weight(1f).testTag("export_pc_script_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Share Python script file",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share .py")
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Scrollable monospaced preview of the live pre-filled script
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(210.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MeterWellBlack)
                                .border(1.dp, EtchedBorder, RoundedCornerShape(10.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = pythonScript,
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                    2 -> GuideStepsBox(
                        heading = "Zero-Install Wi-Fi Audio (Chrome, Edge, or OBS Browser Source)",
                        steps = listOf(
                            "1. Switch RawMic Link mode to Web/OBS and tap GO ON AIR.",
                            "2. On your Windows PC, open http://${probe.localWifiIp ?: "<phone-ip>"}:${if (config.outputMode == OutputMode.WEB_OBS_LINK) config.port else 8080} in Chrome/Edge—nothing to install on Windows.",
                            "3. Click \"Start Audio Monitor\" for live dual-mic subtraction & one-click studio WAV recording.",
                            "4. For OBS Studio: add a Browser Source with that URL and check \"Control audio via OBS\"."
                        )
                    )
                    3 -> GuideStepsBox(
                        heading = "100% Zero Windows Software via Analog Line-In Cable",
                        steps = listOf(
                            "1. Connect a 3.5mm TRS aux cable (or USB-C DAC dongle -> 3.5mm TRS cable) from your phone to your PC's blue Line-In or pink Mic-In port.",
                            "2. Switch RawMic Link mode to Line-Out and tap GO ON AIR.",
                            "3. Built-in loudspeaker is hard-blocked automatically (auto-stops if unplugged) so there is zero acoustic feedback.",
                            "4. Windows immediately sees your phone as a native hardware Line-In / Microphone with zero Windows software or Wi-Fi jitter."
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GuideStepsBox(
    heading: String,
    steps: List<String>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MeterWellBlack)
            .border(1.dp, EtchedBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = heading,
            style = MaterialTheme.typography.titleMedium,
            color = SignalEmerald
        )
        steps.forEach { step ->
            Text(
                text = step,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

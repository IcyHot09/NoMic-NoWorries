package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.LiveMeterSnapshot
import com.example.model.HardwareMicProbe
import com.example.model.OutputMode
import com.example.model.PhoneDspMode
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import com.example.ui.components.RealWorldStudioMic
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.BroadcastCrimsonDark
import com.example.ui.theme.DotMatrixFontFamily
import com.example.ui.theme.GlyphWhite
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TitaniumSpecular
import com.example.ui.theme.VuAmber
import com.example.ui.theme.VuAmberDark
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Unorthodox Apple × Nothing zero-clutter studio stage.
 * Full-bleed brushed titanium backdrop + single tactile 3D acoustic monolith.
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
    val gainTag = if (config.preampGainDb > 0) " +${config.preampGainDb}dB" else ""
    val nrTag = when (config.phoneDspMode) {
        PhoneDspMode.OFF -> ""
        PhoneDspMode.NATURAL -> " · ANC"
        PhoneDspMode.STUDIO -> " · PRO"
    }
    val oledPrimary = "${activeRate / 1000}K · ${activeCh}CH$nrTag$gainTag"
    val oledSecondary = when (config.outputMode) {
        OutputMode.VBAN_WIFI -> "${config.targetIp}:${config.port}"
        OutputMode.RMIC_STUDIO_WIFI -> pairedLabel ?: config.targetIp
        OutputMode.WEB_OBS_LINK -> "${probe.localWifiIp ?: "WI-FI"}:${config.port}"
        OutputMode.WIRED_LINE_OUT -> probe.wiredOutputDeviceName ?: "LINE-OUT"
    }

    val pulse = rememberInfiniteTransition(label = "top_tally")
    val tallyAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "tally_alpha"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianChassis),
        contentAlignment = Alignment.Center
    ) {
        // Subtle bead-blasted Space Black titanium studio backdrop texture
        Image(
            painter = painterResource(id = R.drawable.img_brushed_titanium_chassis_1797391602112),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .alpha(0.14f)
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x221B202C), ObsidianChassis.copy(alpha = 0.92f)),
                        radius = 1250f
                    )
                )
        )

        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // === MINIMAL NOTHING DOT-MATRIX TOP BAR ===
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MeterWellBlack.copy(alpha = 0.85f))
                        .border(
                            width = 1.dp,
                            color = if (isLive) BroadcastCrimson.copy(alpha = 0.55f) else Color(0xFF232833),
                            shape = CircleShape
                        )
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when (telemetry.status) {
                                    StreamStatus.STREAMING -> BroadcastCrimson.copy(alpha = tallyAlpha)
                                    StreamStatus.STARTING -> VuAmber
                                    StreamStatus.ERROR -> BroadcastCrimson
                                    StreamStatus.STANDBY -> Color(0xFF424959)
                                }
                            )
                    )
                    Text(
                        text = when (telemetry.status) {
                            StreamStatus.STREAMING -> formatClock(telemetry.uptimeSeconds)
                            StreamStatus.STARTING -> "ARM"
                            StreamStatus.ERROR -> "ERR"
                            StreamStatus.STANDBY -> "NOMIC"
                        },
                        fontFamily = DotMatrixFontFamily,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isLive) GlyphWhite else InkSecondary
                    )
                }

                // Machined 3D Titanium Action Keys (Tune + Link)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MachinedTitaniumKey(
                        icon = Icons.Rounded.Tune,
                        contentDesc = "Microphone hardware",
                        accent = if (telemetry.fallbackNotice != null) VuAmber else GlyphWhite,
                        badgeDot = config.phoneDspMode != PhoneDspMode.OFF,
                        badgeColor = SignalEmerald,
                        onClick = onOpenHardwareSheet,
                        tag = "open_hardware_sheet_button"
                    )
                    MachinedTitaniumKey(
                        icon = Icons.Rounded.Link,
                        contentDesc = "PC Link and QR pairing",
                        accent = if (discoveredPcCount > 0 || telemetry.isPcConnected) SignalEmerald else GlyphWhite,
                        badgeDot = discoveredPcCount > 0,
                        badgeColor = SignalEmerald,
                        onClick = onOpenPcLinkSheet,
                        tag = "open_pc_link_sheet_button"
                    )
                }
            }

            // === HERO: 3D PHOTO-MESH STUDIO MONOLITH ===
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

            // === ULTRA-MINIMAL WHISPER FOOTER (ALMOST ZERO TEXT) ===
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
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
                                contentDescription = "Allow mic",
                                tint = VuAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "ALLOW MIC",
                                fontFamily = DotMatrixFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = VuAmber
                            )
                        }

                        MachinedTitaniumKey(
                            icon = Icons.Rounded.Settings,
                            contentDesc = "App Settings",
                            accent = InkSecondary,
                            badgeDot = false,
                            badgeColor = Color.Transparent,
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
                                .padding(horizontal = 14.dp, vertical = 6.dp)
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
                            .border(1.dp, OscilloscopeCyan.copy(alpha = 0.5f), CircleShape)
                            .clickable { onCopyText(webUrl, "URL copied") }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("console_copy_web_url"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = webUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = OscilloscopeCyan
                        )
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy Web URL",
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
                    val whisper = when {
                        telemetry.autoShutdownMessage != null -> "AUTO OFF"
                        waitingForPc -> "WAIT PC · ${formatClock(remainingSec)}"
                        isLive && telemetry.noiseReductionDb > 1.0f -> "LINKED · -${telemetry.noiseReductionDb.toInt()}dB · ${telemetry.currentBitrateKbps}k"
                        isLive -> "LINKED · $burstMs · ${telemetry.currentBitrateKbps}k"
                        else -> "${config.audioSource.badge} · $burstMs"
                    }
                    Text(
                        text = whisper,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            waitingForPc -> VuAmber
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
private fun MachinedTitaniumKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    accent: Color,
    badgeDot: Boolean,
    badgeColor: Color,
    onClick: () -> Unit,
    tag: String
) {
    Box(modifier = Modifier.size(48.dp)) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxSize()
                .shadow(10.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF212630), Color(0xFF0E1015))
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(TitaniumSpecular.copy(alpha = 0.65f), Color(0xFF171B23))
                    ),
                    shape = CircleShape
                )
                .testTag(tag)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDesc,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
        }
        if (badgeDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.5.dp, ObsidianChassis, CircleShape)
            )
        }
    }
}

private fun formatClock(seconds: Long): String {
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}

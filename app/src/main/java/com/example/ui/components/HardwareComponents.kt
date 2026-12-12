package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.model.DetectedMicCapsule
import com.example.model.StreamStatus
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.BroadcastCrimsonDark
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.RackPanelElevated
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.ui.theme.VuAmber

@Composable
fun RackPanel(
    title: String? = null,
    badge: String? = null,
    badgeColor: Color = OscilloscopeCyan,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(RackPanelElevated.copy(alpha = 0.7f), RackPanelDark)
                )
            )
            .border(1.dp, EtchedBorder, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        if (title != null || badge != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (title != null) {
                    Text(
                        text = title.uppercase(),
                        style = MaterialTheme.typography.titleSmall,
                        color = InkSecondary
                    )
                }
                if (badge != null) {
                    HardwarePill(text = badge, accentColor = badgeColor)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
        content()
    }
}

@Composable
fun HardwarePill(
    text: String,
    accentColor: Color = SignalEmerald,
    showDot: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MeterWellBlack)
            .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor
        )
    }
}

@Composable
fun OnAirTransportButton(
    status: StreamStatus,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLive = status == StreamStatus.STREAMING
    val isStarting = status == StreamStatus.STARTING

    val accentColor by animateColorAsState(
        targetValue = when (status) {
            StreamStatus.STREAMING -> BroadcastCrimson
            StreamStatus.STARTING -> VuAmber
            StreamStatus.ERROR -> BroadcastCrimson
            StreamStatus.STANDBY -> SignalEmerald
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "transport_accent"
    )

    val containerBg by animateColorAsState(
        targetValue = when (status) {
            StreamStatus.STREAMING -> BroadcastCrimsonDark
            StreamStatus.STARTING -> Color(0xFF332308)
            StreamStatus.ERROR -> BroadcastCrimsonDark
            StreamStatus.STANDBY -> SignalEmeraldDark
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "transport_bg"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "tally_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(containerBg, RackPanelDark)
                )
            )
            .border(
                width = if (isLive) 2.dp else 1.5.dp,
                color = if (isLive) accentColor.copy(alpha = pulseAlpha) else accentColor.copy(alpha = 0.65f),
                shape = RoundedCornerShape(18.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .testTag("on_air_transport_button"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = if (isLive) 0.24f else 0.16f))
                    .border(1.5.dp, accentColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        isLive -> Icons.Default.Stop
                        isStarting -> Icons.Default.GraphicEq
                        else -> Icons.Default.PowerSettingsNew
                    },
                    contentDescription = if (isLive) "Stop live audio link" else "Start live audio link",
                    tint = accentColor,
                    modifier = Modifier.size(26.dp)
                )
            }

            Column {
                Text(
                    text = when (status) {
                        StreamStatus.STREAMING -> "ON AIR · TAP TO STOP"
                        StreamStatus.STARTING -> "ARMING AUDIO HAL..."
                        StreamStatus.ERROR -> "FAULT · TAP TO RETRY"
                        StreamStatus.STANDBY -> "GO ON AIR"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor
                )
            }
        }

        HardwarePill(
            text = when (status) {
                StreamStatus.STREAMING -> "LIVE"
                StreamStatus.STARTING -> "WAIT"
                StreamStatus.ERROR -> "ERR"
                StreamStatus.STANDBY -> "IDLE"
            },
            accentColor = accentColor,
            showDot = true
        )
    }
}

/**
 * 2D hardware wireframe schematic showing the phone chassis and REAL detected physical mic capsules
 * (Bottom, Top, and 3rd Rear Camera mic) with live HAL channel mapping.
 */
@Composable
fun PhoneCapsuleSchematic(
    capsules: List<DetectedMicCapsule>,
    activeChannels: Int,
    activeChannelRoles: List<String> = emptyList(),
    swapCorrected: Boolean = false,
    modifier: Modifier = Modifier
) {
    val hasBottom = capsules.any { it.role == com.example.model.MicPhysicalRole.BOTTOM_VOICE } || capsules.isNotEmpty()
    val hasTop = capsules.any { it.role == com.example.model.MicPhysicalRole.TOP_AMBIENT } || capsules.size >= 2
    val hasRearCam = capsules.any { it.role == com.example.model.MicPhysicalRole.REAR_CAMERA } || capsules.size >= 3

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(178.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MeterWellBlack)
            .border(1.dp, EtchedBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
            .semantics {
                contentDescription = "Detected microphone array schematic with ${capsules.size} capsules"
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val phoneW = size.height * 0.56f
            val phoneH = size.height * 0.88f
            val phoneLeft = size.width * 0.08f
            val phoneTop = (size.height - phoneH) / 2f

            // Subtle technical grid
            val gridStep = 18.dp.toPx()
            var gx = 0f
            while (gx < size.width) {
                drawLine(
                    color = Color(0xFF131822),
                    start = Offset(gx, 0f),
                    end = Offset(gx, size.height),
                    strokeWidth = 1f
                )
                gx += gridStep
            }

            // Phone silhouette + subtle camera bump on upper-right back
            drawRoundRect(
                color = Color(0xFF151A24),
                topLeft = Offset(phoneLeft, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
            )
            drawRoundRect(
                color = EtchedBorder,
                topLeft = Offset(phoneLeft, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx())
            )
            // Rear camera island outline
            drawRoundRect(
                color = Color(0xFF232B3A),
                topLeft = Offset(phoneLeft + phoneW * 0.54f, phoneTop + phoneH * 0.14f),
                size = Size(phoneW * 0.34f, phoneH * 0.24f),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                style = Stroke(width = 1.dp.toPx())
            )

            val bottomPos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + phoneH - 12.dp.toPx())
            val topPos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + 12.dp.toPx())
            val rearCamPos = Offset(phoneLeft + phoneW * 0.71f, phoneTop + phoneH * 0.26f)

            // Bottom Primary Capsule
            val bottomColor = if (hasBottom) SignalEmerald else InkMuted
            drawCircle(color = bottomColor.copy(alpha = 0.22f), radius = 13.dp.toPx(), center = bottomPos)
            drawCircle(color = bottomColor, radius = 4.5.dp.toPx(), center = bottomPos)
            drawLine(
                color = bottomColor.copy(alpha = 0.65f),
                start = Offset(bottomPos.x + 8.dp.toPx(), bottomPos.y),
                end = Offset(phoneLeft + phoneW + 20.dp.toPx(), bottomPos.y),
                strokeWidth = 1.3.dp.toPx()
            )

            // Top Ambient Capsule
            val topColor = if (hasTop && activeChannels >= 2) OscilloscopeCyan else InkMuted
            drawCircle(color = topColor.copy(alpha = 0.22f), radius = 12.dp.toPx(), center = topPos)
            drawCircle(color = topColor, radius = 4.5.dp.toPx(), center = topPos)
            drawLine(
                color = topColor.copy(alpha = 0.65f),
                start = Offset(topPos.x + 8.dp.toPx(), topPos.y),
                end = Offset(phoneLeft + phoneW + 20.dp.toPx(), topPos.y),
                strokeWidth = 1.3.dp.toPx()
            )

            // 3rd Rear Camera Capsule
            if (hasRearCam) {
                val rearColor = if (activeChannels >= 3) VuAmber else VuAmber.copy(alpha = 0.45f)
                drawCircle(color = rearColor.copy(alpha = 0.22f), radius = 11.dp.toPx(), center = rearCamPos)
                drawCircle(color = rearColor, radius = 4.dp.toPx(), center = rearCamPos)
                drawLine(
                    color = rearColor.copy(alpha = 0.65f),
                    start = Offset(rearCamPos.x + 7.dp.toPx(), rearCamPos.y),
                    end = Offset(phoneLeft + phoneW + 20.dp.toPx(), rearCamPos.y),
                    strokeWidth = 1.3.dp.toPx()
                )
            }
        }

        // Right-side real detected capsule callouts
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxWidth(0.60f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    text = "TOP · AMBIENT REF",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (hasTop && activeChannels >= 2) OscilloscopeCyan else InkMuted
                )
                Text(
                    text = if (swapCorrected) "HAL swap fixed automatically" else "${capsules.size} physical mics probed",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (swapCorrected) VuAmber else InkSecondary
                )
            }

            if (hasRearCam) {
                Column {
                    Text(
                        text = "REAR CAM · 3RD MIC",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (activeChannels >= 3) VuAmber else InkMuted
                    )
                    Text(
                        text = if (activeChannels >= 3) "Active (3ch spatial array)" else "Select 3CH+ CAM to probe",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
            }

            Column {
                Text(
                    text = "BOTTOM · VOICE MIC",
                    style = MaterialTheme.typography.labelMedium,
                    color = SignalEmerald
                )
                Text(
                    text = if (activeChannelRoles.isNotEmpty()) {
                        activeChannelRoles.joinToString(" · ")
                    } else {
                        "Auto-routed to CH1 primary"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
            }
        }
    }
}

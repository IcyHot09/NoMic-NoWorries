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
 * 2D hardware wireframe schematic showing the phone chassis and detected physical mic capsules.
 */
@Composable
fun PhoneCapsuleSchematic(
    capsules: List<DetectedMicCapsule>,
    activeChannels: Int,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(172.dp)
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
            val phoneLeft = size.width * 0.12f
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

            // Phone silhouette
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

            // Plot Primary Bottom Mic (CH1) and Top Ambient Mic (CH2)
            val ch1Pos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + phoneH - 12.dp.toPx())
            val ch2Pos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + 12.dp.toPx())
            val ch3Pos = Offset(phoneLeft + phoneW * 0.78f, phoneTop + phoneH * 0.34f)

            // CH1 Primary Capsule
            drawCircle(color = SignalEmerald.copy(alpha = 0.22f), radius = 14.dp.toPx(), center = ch1Pos)
            drawCircle(color = SignalEmerald, radius = 5.dp.toPx(), center = ch1Pos)
            drawLine(
                color = SignalEmerald.copy(alpha = 0.65f),
                start = Offset(ch1Pos.x + 8.dp.toPx(), ch1Pos.y),
                end = Offset(phoneLeft + phoneW + 26.dp.toPx(), ch1Pos.y),
                strokeWidth = 1.5.dp.toPx()
            )

            // CH2 Top Ambient Capsule
            val ch2Color = if (activeChannels >= 2) OscilloscopeCyan else InkMuted
            drawCircle(color = ch2Color.copy(alpha = 0.22f), radius = 13.dp.toPx(), center = ch2Pos)
            drawCircle(color = ch2Color, radius = 5.dp.toPx(), center = ch2Pos)
            drawLine(
                color = ch2Color.copy(alpha = 0.65f),
                start = Offset(ch2Pos.x + 8.dp.toPx(), ch2Pos.y),
                end = Offset(phoneLeft + phoneW + 26.dp.toPx(), ch2Pos.y),
                strokeWidth = 1.5.dp.toPx()
            )

            // Optional 3rd/Rear capsule indicator if hardware reports >= 3 mics
            if (capsules.size >= 3) {
                val ch3Color = if (activeChannels >= 3) VuAmber else InkMuted
                drawCircle(color = ch3Color.copy(alpha = 0.2f), radius = 10.dp.toPx(), center = ch3Pos)
                drawCircle(color = ch3Color, radius = 4.dp.toPx(), center = ch3Pos)
            }
        }

        // Right-side callout labels
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxWidth(0.56f),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column {
                Text(
                    text = "CH2 · TOP AMBIENT REF",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (activeChannels >= 2) OscilloscopeCyan else InkMuted
                )
                Text(
                    text = if (activeChannels >= 2) {
                        "Feeds PC dual-mic NLMS noise canceller"
                    } else {
                        "Inactive in Mono mode"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
            }

            Column {
                Text(
                    text = "CH1 · BOTTOM PRIMARY",
                    style = MaterialTheme.typography.labelMedium,
                    color = SignalEmerald
                )
                Text(
                    text = "Point bottom edge 10-20cm toward voice",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
            }
        }
    }
}

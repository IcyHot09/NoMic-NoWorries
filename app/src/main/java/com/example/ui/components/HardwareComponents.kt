package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.model.DetectedMicCapsule
import com.example.model.MicPhysicalRole
import com.example.ui.theme.DotMatrixFontFamily
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.GlyphWhite
import com.example.ui.theme.InkMuted
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TitaniumSpecular
import com.example.ui.theme.VuAmber

@Composable
fun HardwarePill(
    text: String,
    accentColor: Color = SignalEmerald,
    showDot: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(MeterWellBlack)
            .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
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

/**
 * Nothing-style transparent acoustic blueprint showing REAL detected physical mic capsules
 * with fluid pulsing acoustic wave rings and minimal 1-word dot-matrix callouts.
 */
@Composable
fun PhoneCapsuleSchematic(
    capsules: List<DetectedMicCapsule>,
    activeChannels: Int,
    activeChannelRoles: List<String> = emptyList(),
    swapCorrected: Boolean = false,
    modifier: Modifier = Modifier
) {
    val hasBottom = capsules.any { it.role == MicPhysicalRole.BOTTOM_VOICE } || capsules.isNotEmpty()
    val hasTop = capsules.any { it.role == MicPhysicalRole.TOP_AMBIENT } || capsules.size >= 2
    val hasRearCam = capsules.any { it.role == MicPhysicalRole.REAR_CAMERA } || capsules.size >= 3

    val infinite = rememberInfiniteTransition(label = "schematic_wave")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(152.dp)
            .clip(shape)
            .background(MeterWellBlack)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(TitaniumSpecular.copy(alpha = 0.45f), EtchedBorder)
                ),
                shape = shape
            )
            .padding(14.dp)
            .semantics {
                contentDescription = "Detected microphone array with ${capsules.size} capsules"
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val phoneW = size.height * 0.56f
            val phoneH = size.height * 0.88f
            val phoneLeft = size.width * 0.08f
            val phoneTop = (size.height - phoneH) / 2f

            // Nothing-style subtle dot matrix grid background
            val step = 12.dp.toPx()
            var gx = step
            while (gx < size.width) {
                var gy = step
                while (gy < size.height) {
                    drawCircle(
                        color = Color(0xFF191E28),
                        radius = 1.dp.toPx(),
                        center = Offset(gx, gy)
                    )
                    gy += step
                }
                gx += step
            }

            // Transparent glass phone chassis silhouette
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF1A1F2A), Color(0xFF0E1117)),
                    start = Offset(phoneLeft, phoneTop),
                    end = Offset(phoneLeft + phoneW, phoneTop + phoneH)
                ),
                topLeft = Offset(phoneLeft, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
            )
            drawRoundRect(
                color = TitaniumSpecular.copy(alpha = 0.6f),
                topLeft = Offset(phoneLeft, phoneTop),
                size = Size(phoneW, phoneH),
                cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                style = Stroke(width = 1.3.dp.toPx())
            )

            // Camera island ring
            drawRoundRect(
                color = Color(0xFF2B3242),
                topLeft = Offset(phoneLeft + phoneW * 0.54f, phoneTop + phoneH * 0.14f),
                size = Size(phoneW * 0.34f, phoneH * 0.25f),
                cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
                style = Stroke(width = 1.dp.toPx())
            )

            val bottomPos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + phoneH - 11.dp.toPx())
            val topPos = Offset(phoneLeft + phoneW * 0.5f, phoneTop + 11.dp.toPx())
            val rearPos = Offset(phoneLeft + phoneW * 0.71f, phoneTop + phoneH * 0.26f)

            fun drawPulseNode(pos: Offset, color: Color, active: Boolean) {
                if (active) {
                    drawCircle(
                        color = color.copy(alpha = (1f - pulse) * 0.48f),
                        radius = (6f + pulse * 14f).dp.toPx(),
                        center = pos,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                }
                drawCircle(color = color.copy(alpha = if (active) 0.28f else 0.10f), radius = 9.dp.toPx(), center = pos)
                drawCircle(color = if (active) color else InkMuted, radius = 3.8.dp.toPx(), center = pos)
                drawLine(
                    color = (if (active) color else InkMuted).copy(alpha = 0.55f),
                    start = Offset(pos.x + 8.dp.toPx(), pos.y),
                    end = Offset(phoneLeft + phoneW + 22.dp.toPx(), pos.y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            drawPulseNode(topPos, OscilloscopeCyan, hasTop && activeChannels >= 2)
            if (hasRearCam) {
                drawPulseNode(rearPos, VuAmber, activeChannels >= 3)
            }
            drawPulseNode(bottomPos, SignalEmerald, hasBottom)
        }

        // Ultra-minimal dot-matrix capsule callouts
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxWidth(0.56f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CapsuleReadoutRow(
                tag = "TOP",
                badge = if (hasTop && activeChannels >= 2) "REF" else "OFF",
                color = if (hasTop && activeChannels >= 2) OscilloscopeCyan else InkMuted
            )
            if (hasRearCam) {
                CapsuleReadoutRow(
                    tag = "CAM",
                    badge = if (activeChannels >= 3) "3RD" else "IDLE",
                    color = if (activeChannels >= 3) VuAmber else InkMuted
                )
            }
            CapsuleReadoutRow(
                tag = "BTM",
                badge = if (swapCorrected) "FIX" else "VOX",
                color = SignalEmerald
            )
            Text(
                text = "${capsules.size} MICS · ${activeChannelRoles.take(3).joinToString("/").ifBlank { "${activeChannels}CH" }}",
                style = MaterialTheme.typography.labelSmall,
                color = InkMuted
            )
        }
    }
}

@Composable
private fun CapsuleReadoutRow(
    tag: String,
    badge: String,
    color: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = tag,
            fontFamily = DotMatrixFontFamily,
            style = MaterialTheme.typography.labelMedium,
            color = GlyphWhite
        )
        Text(
            text = badge,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

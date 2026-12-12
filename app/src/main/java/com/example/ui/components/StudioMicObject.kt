package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.LiveMeterSnapshot
import com.example.model.OutputMode
import com.example.model.StreamStatus
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.VuAmber
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tactile, physical real-world large-diaphragm studio condenser microphone.
 *
 * - Tap the woven acoustic mesh capsule to toggle ON AIR / STANDBY (with haptic click).
 * - Inner condenser core illuminates and breathes live with voice energy (CH1 emerald -> amber -> crimson).
 * - Dual luminous radial VU arcs wrap the left (CH1 voice) and right (CH2 ambient ref) sides of the head.
 * - Engraved OLED micro-window on the body displays the active link (tap to edit PC target).
 * - Physical detented rotary selector dial switches cleanly between VBAN · RMIC · WEB · AUX.
 */
@Composable
fun RealWorldStudioMic(
    status: StreamStatus,
    outputMode: OutputMode,
    oledPrimaryLine: String,
    oledSecondaryLine: String,
    metersFlow: StateFlow<LiveMeterSnapshot>,
    onToggleLive: () -> Unit,
    onSelectMode: (OutputMode) -> Unit,
    onTapOled: () -> Unit,
    onResetClip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isLive = status == StreamStatus.STREAMING
    val isStarting = status == StreamStatus.STARTING

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // === 1. LIVING ACOUSTIC CAPSULE HEAD (TAP TO TOGGLE ON AIR) ===
        InteractiveMicCapsuleHead(
            isLive = isLive,
            isStarting = isStarting,
            metersFlow = metersFlow,
            onToggleLive = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onToggleLive()
            },
            onResetClip = onResetClip
        )

        // === 2. MACHINED ANODIZED MICROPHONE CHASSIS ===
        Box(
            modifier = Modifier
                .width(236.dp)
                .clip(
                    RoundedCornerShape(
                        topStart = 10.dp,
                        topEnd = 10.dp,
                        bottomStart = 42.dp,
                        bottomEnd = 42.dp
                    )
                )
                .background(
                    Brush.horizontalGradient(
                        0.00f to Color(0xFF101319),
                        0.22f to Color(0xFF232934),
                        0.48f to Color(0xFF1A1F28),
                        0.82f to Color(0xFF12161D),
                        1.00f to Color(0xFF0B0E13)
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFF3A4354), Color(0xFF1B202A))
                    ),
                    shape = RoundedCornerShape(
                        topStart = 10.dp,
                        topEnd = 10.dp,
                        bottomStart = 42.dp,
                        bottomEnd = 42.dp
                    )
                )
                .padding(top = 16.dp, bottom = 22.dp, start = 18.dp, end = 18.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                // Machined Collar Ring Accent
                val collarGlow by animateColorAsState(
                    targetValue = when {
                        isLive -> BroadcastCrimson
                        isStarting -> VuAmber
                        else -> Color(0xFF2D3544)
                    },
                    animationSpec = tween(250),
                    label = "collar_glow"
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(collarGlow)
                )

                // Recessed OLED Micro-Display Window (tap to open PC Link)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MeterWellBlack)
                        .border(1.dp, Color(0xFF27303E), RoundedCornerShape(10.dp))
                        .clickable(onClick = onTapOled)
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                        .testTag("mic_oled_display"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = oledPrimaryLine,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isLive) SignalEmerald else OscilloscopeCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = oledSecondaryLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Tactile Detented Rotary Mode Dial (VBAN / RMIC / WEB / AUX)
                RotaryModeDial(
                    selectedMode = outputMode,
                    isLive = isLive,
                    onSelectMode = { mode ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectMode(mode)
                    }
                )
            }
        }

        // === 3. SHOCK-MOUNT BASE & XLR FOOT ===
        ShockMountFoot(isLive = isLive)
    }
}

@Composable
private fun InteractiveMicCapsuleHead(
    isLive: Boolean,
    isStarting: Boolean,
    metersFlow: StateFlow<LiveMeterSnapshot>,
    onToggleLive: () -> Unit,
    onResetClip: () -> Unit
) {
    // Collect 30Hz meters ONLY inside this isolated composable so parent UI never recomposes!
    val meters by metersFlow.collectAsStateWithLifecycle()

    val ch1NormTarget = if (isLive) ((meters.ch1PeakDb + 60f) / 60f).coerceIn(0f, 1f) else 0f
    val ch2NormTarget = if (isLive) ((meters.ch2PeakDb + 60f) / 60f).coerceIn(0f, 1f) else 0f

    val ch1Level by animateFloatAsState(
        targetValue = ch1NormTarget,
        animationSpec = tween(durationMillis = 55),
        label = "ch1_arc"
    )
    val ch2Level by animateFloatAsState(
        targetValue = ch2NormTarget,
        animationSpec = tween(durationMillis = 55),
        label = "ch2_arc"
    )

    val idlePulseTransition = rememberInfiniteTransition(label = "standby_breath")
    val standbyBreath by idlePulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.60f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath_val"
    )

    val isClipped = isLive && (meters.ch1Clipped || meters.ch2Clipped)

    Box(
        modifier = Modifier
            .size(258.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = {
                    if (isClipped) onResetClip() else onToggleLive()
                }
            )
            .semantics {
                contentDescription = if (isLive) {
                    "Studio microphone live. Tap capsule to mute."
                } else {
                    "Studio microphone standby. Tap capsule to go on air."
                }
            }
            .testTag("on_air_transport_button"),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height * 0.52f
            val capsuleW = size.width * 0.62f
            val capsuleH = size.height * 0.80f
            val left = cx - capsuleW / 2f
            val top = cy - capsuleH / 2f

            // Ambient halo bloom behind mic grille when ON AIR
            val coreColor = when {
                isClipped -> BroadcastCrimson
                isLive && ch1Level > 0.72f -> VuAmber
                isLive -> SignalEmerald
                isStarting -> VuAmber
                else -> SignalEmerald
            }
            val bloomAlpha = when {
                isLive -> (0.14f + ch1Level * 0.36f).coerceIn(0.14f, 0.50f)
                isStarting -> 0.22f
                else -> 0.04f * standbyBreath
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(coreColor.copy(alpha = bloomAlpha), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = size.width * 0.50f
                ),
                radius = size.width * 0.50f,
                center = Offset(cx, cy)
            )

            // Dual Radial VU Arcs hugging the left (CH1 Voice) & right (CH2 Ambient) of the head
            val arcMargin = 10.dp.toPx()
            val arcRect = Rect(
                left = arcMargin,
                top = arcMargin,
                right = size.width - arcMargin,
                bottom = size.height - arcMargin
            )
            // Left track (CH1)
            drawArc(
                color = Color(0xFF19202B),
                startAngle = 128f,
                sweepAngle = 104f,
                useCenter = false,
                topLeft = arcRect.topLeft,
                size = arcRect.size,
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
            // Right track (CH2)
            drawArc(
                color = Color(0xFF19202B),
                startAngle = 52f,
                sweepAngle = -104f,
                useCenter = false,
                topLeft = arcRect.topLeft,
                size = arcRect.size,
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
            if (isLive) {
                if (ch1Level > 0.01f) {
                    drawArc(
                        color = if (ch1Level > 0.88f) BroadcastCrimson else if (ch1Level > 0.70f) VuAmber else SignalEmerald,
                        startAngle = 128f,
                        sweepAngle = 104f * ch1Level,
                        useCenter = false,
                        topLeft = arcRect.topLeft,
                        size = arcRect.size,
                        style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                if (ch2Level > 0.01f) {
                    drawArc(
                        color = if (ch2Level > 0.88f) BroadcastCrimson else OscilloscopeCyan,
                        startAngle = 52f,
                        sweepAngle = -104f * ch2Level,
                        useCenter = false,
                        topLeft = arcRect.topLeft,
                        size = arcRect.size,
                        style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // Rounded cylindrical condenser capsule silhouette
            val capsulePath = Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = left,
                        top = top,
                        right = left + capsuleW,
                        bottom = top + capsuleH,
                        topLeftCornerRadius = CornerRadius(capsuleW * 0.5f, capsuleW * 0.46f),
                        topRightCornerRadius = CornerRadius(capsuleW * 0.5f, capsuleW * 0.46f),
                        bottomLeftCornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        bottomRightCornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
                    )
                )
            }

            // Dark acoustic cavity + glowing gold/emerald large-diaphragm capsule inside
            clipPath(capsulePath) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color(0xFF0A0C10),
                        0.32f to Color(0xFF191E27),
                        0.68f to Color(0xFF141820),
                        1.0f to Color(0xFF080A0E)
                    ),
                    topLeft = Offset(left, top),
                    size = Size(capsuleW, capsuleH)
                )

                // Brass large-diaphragm condenser capsule element behind the wire mesh
                val diaphragmR = capsuleW * 0.27f
                val diaphragmCenter = Offset(cx, cy - capsuleH * 0.05f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFC8A054).copy(alpha = if (isLive) 0.52f else 0.22f),
                            Color(0xFF5D4621).copy(alpha = if (isLive) 0.35f else 0.14f),
                            Color.Transparent
                        ),
                        center = diaphragmCenter,
                        radius = diaphragmR * 1.45f
                    ),
                    radius = diaphragmR * 1.45f,
                    center = diaphragmCenter
                )
                drawCircle(
                    color = Color(0xFFD6B067).copy(alpha = if (isLive) 0.65f else 0.25f),
                    radius = diaphragmR,
                    center = diaphragmCenter,
                    style = Stroke(width = 2.dp.toPx())
                )

                // Voice-reactive inner LED glow core
                val innerGlowAlpha = if (isLive) (0.20f + ch1Level * 0.65f) else (0.06f * standbyBreath)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(coreColor.copy(alpha = innerGlowAlpha), Color.Transparent),
                        center = diaphragmCenter,
                        radius = capsuleW * 0.55f
                    ),
                    radius = capsuleW * 0.55f,
                    center = diaphragmCenter
                )

                // Precision diagonal woven metal wire mesh grille
                val step = 8.5.dp.toPx()
                val meshColor = Color(0xFF2F3746).copy(alpha = 0.72f)
                val meshShadow = Color(0xFF07090D).copy(alpha = 0.75f)
                var d = -capsuleH
                while (d < capsuleW + capsuleH) {
                    drawLine(
                        color = meshShadow,
                        start = Offset(left + d, top),
                        end = Offset(left + d - capsuleH, top + capsuleH),
                        strokeWidth = 2.0.dp.toPx()
                    )
                    drawLine(
                        color = meshColor,
                        start = Offset(left + d + 1f, top),
                        end = Offset(left + d - capsuleH + 1f, top + capsuleH),
                        strokeWidth = 1.0.dp.toPx()
                    )
                    drawLine(
                        color = meshShadow,
                        start = Offset(left + d, top),
                        end = Offset(left + d + capsuleH, top + capsuleH),
                        strokeWidth = 2.0.dp.toPx()
                    )
                    drawLine(
                        color = meshColor,
                        start = Offset(left + d - 1f, top),
                        end = Offset(left + d + capsuleH - 1f, top + capsuleH),
                        strokeWidth = 1.0.dp.toPx()
                    )
                    d += step
                }

                // Metallic center structural band (classic studio condenser equator ring)
                val bandY = top + capsuleH * 0.54f
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color(0xFF151922),
                        0.30f to Color(0xFF3E4859),
                        0.65f to Color(0xFF252C38),
                        1.0f to Color(0xFF0D1016)
                    ),
                    topLeft = Offset(left, bandY),
                    size = Size(capsuleW, 9.dp.toPx())
                )

                // Specular glass/chrome cylindrical rim highlight on left edge
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.08f), Color.Transparent)
                    ),
                    topLeft = Offset(left + capsuleW * 0.14f, top),
                    size = Size(capsuleW * 0.16f, capsuleH)
                )
            }

            // Outer machined capsule frame bevel
            drawPath(
                path = capsulePath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        if (isLive) coreColor.copy(alpha = 0.85f) else Color(0xFF475266),
                        Color(0xFF252D3B)
                    )
                ),
                style = Stroke(width = if (isLive) 2.2.dp.toPx() else 1.5.dp.toPx())
            )
        }

        // Subtle laser-etched tap cue ONLY when standby or clipped
        if (!isLive || isClipped) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC090B0E))
                    .border(
                        1.dp,
                        if (isClipped) BroadcastCrimson else Color(0xFF333C4D),
                        CircleShape
                    )
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (isClipped) "CLIP · TAP" else "TAP MIC",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isClipped) BroadcastCrimson else InkSecondary
                )
            }
        }
    }
}

@Composable
private fun RotaryModeDial(
    selectedMode: OutputMode,
    isLive: Boolean,
    onSelectMode: (OutputMode) -> Unit
) {
    val modes = OutputMode.entries
    val selectedIdx = modes.indexOf(selectedMode).coerceAtLeast(0)
    // Detent angles along upper arc: -135°, -45°, +45°, +135° (measured from top 0°)
    val detentAngles = listOf(-120f, -40f, 40f, 120f)
    val dialAngle by animateFloatAsState(
        targetValue = detentAngles[selectedIdx],
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "rotary_angle"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Machined Rotary Knob (tap to cycle detents)
        Box(
            modifier = Modifier
                .size(86.dp)
                .clip(CircleShape)
                .clickable {
                    val next = modes[(selectedIdx + 1) % modes.size]
                    onSelectMode(next)
                }
                .semantics {
                    contentDescription = "Mode dial: ${selectedMode.shortLabel}. Tap to switch output mode."
                }
                .testTag("rotary_mode_dial"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(r, r)

                // Recessed dial well
                drawCircle(color = Color(0xFF07090C), radius = r, center = center)

                // 4 detent LED pips around perimeter
                detentAngles.forEachIndexed { idx, deg ->
                    val rad = ((deg - 90f) * PI / 180.0).toFloat()
                    val pipOffset = Offset(
                        center.x + cos(rad) * (r - 5.dp.toPx()),
                        center.y + sin(rad) * (r - 5.dp.toPx())
                    )
                    val active = idx == selectedIdx
                    drawCircle(
                        color = if (active) (if (isLive) SignalEmerald else OscilloscopeCyan) else Color(0xFF2A3240),
                        radius = if (active) 3.dp.toPx() else 2.dp.toPx(),
                        center = pipOffset
                    )
                }

                // Knurled anodized aluminum knob body
                val knobR = r - 11.dp.toPx()
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF3A4354), Color(0xFF151922)),
                        start = Offset(center.x - knobR, center.y - knobR),
                        end = Offset(center.x + knobR, center.y + knobR)
                    ),
                    radius = knobR,
                    center = center
                )
                drawCircle(
                    color = Color(0xFF4B566B),
                    radius = knobR,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )

                // Illuminated machined pointer notch
                val rad = ((dialAngle - 90f) * PI / 180.0).toFloat()
                val start = Offset(
                    center.x + cos(rad) * (knobR * 0.25f),
                    center.y + sin(rad) * (knobR * 0.25f)
                )
                val end = Offset(
                    center.x + cos(rad) * (knobR - 4.dp.toPx()),
                    center.y + sin(rad) * (knobR - 4.dp.toPx())
                )
                drawLine(
                    color = if (isLive) SignalEmerald else OscilloscopeCyan,
                    start = start,
                    end = end,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // Crisp 1-word engraved detent labels directly selectable
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val shortCodes = listOf("VBAN", "RMIC", "WEB", "AUX")
            modes.forEachIndexed { idx, mode ->
                val active = mode == selectedMode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                        .testTag("mode_tile_${mode.name}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = shortCodes[idx],
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) {
                            if (isLive) SignalEmerald else OscilloscopeCyan
                        } else {
                            InkMuted
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ShockMountFoot(isLive: Boolean) {
    Canvas(
        modifier = Modifier
            .width(196.dp)
            .height(32.dp)
    ) {
        val w = size.width
        val h = size.height
        val strokeColor = Color(0xFF28303E)
        // Left & right shock-mount suspension struts
        drawLine(
            color = strokeColor,
            start = Offset(w * 0.16f, 0f),
            end = Offset(w * 0.34f, h * 0.85f),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = strokeColor,
            start = Offset(w * 0.84f, 0f),
            end = Offset(w * 0.66f, h * 0.85f),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )
        // Center XLR stem
        drawRoundRect(
            color = Color(0xFF171C24),
            topLeft = Offset(w * 0.42f, 0f),
            size = Size(w * 0.16f, h * 0.72f),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        // Subtle glowing base tally pin
        drawCircle(
            color = if (isLive) BroadcastCrimson else Color(0xFF2D3544),
            radius = 3.dp.toPx(),
            center = Offset(w * 0.5f, h * 0.44f)
        )
    }
}

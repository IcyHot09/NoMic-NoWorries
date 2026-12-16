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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.LiveMeterSnapshot
import com.example.model.OutputMode
import com.example.model.StreamStatus
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.DotMatrixFontFamily
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.GlyphWhite
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.LedOffSegment
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.OscilloscopeCyan
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TitaniumSpecular
import com.example.ui.theme.VuAmber
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unorthodox Apple Pro × Nothing tactile 3D studio acoustic monolith.
 *
 * - Real photorealistic gunmetal woven condenser mesh + golden brass diaphragm texture.
 * - True 3D perspective press/tilt physics with spring rebound + acoustic ripple rings.
 * - 40-segment Nothing Glyph LED ring orbiting the capsule (Left: Voice, Right: Ambient, Top: Tally).
 * - Brushed titanium monolith body with recessed sapphire dot-matrix OLED strip.
 * - Machined 3D knurled aluminum rotary selector wheel with spring detents.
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
            .padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)
    ) {
        // === 1. LIVING 3D PHOTO-MESH CAPSULE + NOTHING GLYPH LED RING ===
        Interactive3DGlyphCapsule(
            isLive = isLive,
            isStarting = isStarting,
            metersFlow = metersFlow,
            onToggleLive = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onToggleLive()
            },
            onResetClip = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onResetClip()
            }
        )

        // === 2. SCULPTED BRUSHED TITANIUM CONSOLE BLOCK ===
        val chassisShape = RoundedCornerShape(28.dp)
        Box(
            modifier = Modifier
                .width(274.dp)
                .shadow(
                    elevation = 24.dp,
                    shape = chassisShape,
                    ambientColor = Color.Black,
                    spotColor = if (isLive) BroadcastCrimson.copy(alpha = 0.28f) else Color.Black
                )
                .clip(chassisShape)
                .background(RackPanelDark)
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(TitaniumSpecular.copy(alpha = 0.65f), Color(0xFF14171F))
                    ),
                    shape = chassisShape
                )
        ) {
            // Subtle photorealistic bead-blasted brushed titanium texture overlay
            Image(
                painter = painterResource(id = R.drawable.img_brushed_titanium_chassis_1797391602112),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .alpha(0.22f)
            )
            // Cylindrical 3D lighting gradient across the titanium face
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xCC090B0E),
                            0.24f to Color(0x55222732),
                            0.50f to Color(0x33161A22),
                            0.78f to Color(0x660E1117),
                            1.0f to Color(0xDD060709)
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Recessed Sapphire-Glass Dot-Matrix OLED Strip (tap -> PC Link)
                SapphireOledDisplay(
                    primaryLine = oledPrimaryLine,
                    secondaryLine = oledSecondaryLine,
                    isLive = isLive,
                    isStarting = isStarting,
                    onClick = onTapOled
                )

                // Tactile 3D Knurled Aluminum Rotary Selector (VBAN · PC · WEB · AUX)
                MachinedRotaryWheel(
                    selectedMode = outputMode,
                    isLive = isLive,
                    onSelectMode = { mode ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectMode(mode)
                    }
                )
            }
        }
    }
}

@Composable
private fun Interactive3DGlyphCapsule(
    isLive: Boolean,
    isStarting: Boolean,
    metersFlow: StateFlow<LiveMeterSnapshot>,
    onToggleLive: () -> Unit,
    onResetClip: () -> Unit
) {
    val density = LocalDensity.current.density
    val meters by metersFlow.collectAsStateWithLifecycle()

    // 3D physical press + tilt coordinates
    var isPressed by remember { mutableStateOf(false) }
    var tiltTargetX by remember { mutableFloatStateOf(0f) }
    var tiltTargetY by remember { mutableFloatStateOf(0f) }

    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.945f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "capsule_press_scale"
    )
    val rotX by animateFloatAsState(
        targetValue = if (isPressed) tiltTargetX else 0f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "capsule_rot_x"
    )
    val rotY by animateFloatAsState(
        targetValue = if (isPressed) tiltTargetY else 0f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "capsule_rot_y"
    )

    val ch1NormTarget = if (isLive) ((meters.ch1PeakDb + 60f) / 60f).coerceIn(0f, 1f) else 0f
    val ch2NormTarget = if (isLive) ((meters.ch2PeakDb + 60f) / 60f).coerceIn(0f, 1f) else 0f

    val ch1Level by animateFloatAsState(
        targetValue = ch1NormTarget,
        animationSpec = tween(durationMillis = 48),
        label = "glyph_ch1"
    )
    val ch2Level by animateFloatAsState(
        targetValue = ch2NormTarget,
        animationSpec = tween(durationMillis = 48),
        label = "glyph_ch2"
    )

    // Fluid breathing halo & acoustic wave ripple
    val infinite = rememberInfiniteTransition(label = "capsule_life")
    val breath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )
    val ripplePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple"
    )

    val isClipped = isLive && (meters.ch1Clipped || meters.ch2Clipped)

    val accentColor by animateColorAsState(
        targetValue = when {
            isClipped -> BroadcastCrimson
            isLive -> BroadcastCrimson
            isStarting -> VuAmber
            else -> GlyphWhite
        },
        animationSpec = tween(280),
        label = "capsule_accent"
    )

    Box(
        modifier = Modifier
            .size(286.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                rotationX = rotX
                rotationY = rotY
                cameraDistance = 14f * density
            }
            .pointerInput(isClipped, isLive) {
                detectTapGestures(
                    onPress = { offset ->
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        // Authentic 3D push-tilt: pushing bottom tilts bottom away (+rotX)
                        tiltTargetX = -((offset.y - cy) / cy).coerceIn(-1f, 1f) * 11f
                        tiltTargetY = ((offset.x - cx) / cx).coerceIn(-1f, 1f) * 11f
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = {
                        if (isClipped) onResetClip() else onToggleLive()
                    }
                )
            }
            .semantics {
                contentDescription = if (isLive) {
                    "Live microphone capsule. Tap to stop."
                } else {
                    "Standby microphone capsule. Tap to go live."
                }
            }
            .testTag("on_air_transport_button"),
        contentAlignment = Alignment.Center
    ) {
        // LAYER 1: Ambient 3D studio light field + Nothing 40-Segment Glyph LED Ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val outerR = size.minDimension / 2f

            // Dynamic voice-reactive acoustic aura bloom
            val haloColor = when {
                isClipped -> BroadcastCrimson
                isLive && ch1Level > 0.78f -> VuAmber
                isLive -> BroadcastCrimson
                isStarting -> VuAmber
                else -> GlyphWhite
            }
            val haloAlpha = when {
                isLive -> (0.14f + ch1Level * 0.34f + breath * 0.05f).coerceIn(0.14f, 0.52f)
                isStarting -> 0.16f + breath * 0.10f
                else -> 0.03f + breath * 0.03f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(haloColor.copy(alpha = haloAlpha), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = outerR
                ),
                radius = outerR,
                center = Offset(cx, cy)
            )

            // Expanding fluid acoustic wave rings when live voice energy is active
            if (isLive && ch1Level > 0.08f) {
                val r1 = outerR * (0.72f + ripplePhase * 0.27f)
                val a1 = ((1f - ripplePhase) * (0.10f + ch1Level * 0.28f)).coerceIn(0f, 0.38f)
                drawCircle(
                    color = (if (ch1Level > 0.85f) VuAmber else SignalEmerald).copy(alpha = a1),
                    radius = r1,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            // Nothing-style 40-segment radial Glyph LED Ring around the 3D capsule
            val glyphRingR = outerR - 14.dp.toPx()
            val segLen = 9.dp.toPx()
            val segWidth = 3.2.dp.toPx()

            // Left arc: 18 Voice (CH1) Glyph LEDs from bottom-left (145°) up to top-left (255°)
            val leftSegments = 18
            for (i in 0 until leftSegments) {
                val frac = i.toFloat() / (leftSegments - 1)
                val deg = 132f + frac * 116f
                val rad = (deg * PI / 180.0).toFloat()
                val lit = isLive && ch1Level >= (frac * 0.94f + 0.03f)
                val color = when {
                    !lit -> LedOffSegment
                    frac > 0.86f -> BroadcastCrimson
                    frac > 0.68f -> VuAmber
                    frac > 0.36f -> SignalEmerald
                    else -> GlyphWhite
                }
                val start = Offset(cx + cos(rad) * (glyphRingR - segLen * 0.5f), cy + sin(rad) * (glyphRingR - segLen * 0.5f))
                val end = Offset(cx + cos(rad) * (glyphRingR + segLen * 0.5f), cy + sin(rad) * (glyphRingR + segLen * 0.5f))
                drawLine(
                    color = color,
                    start = start,
                    end = end,
                    strokeWidth = if (lit) segWidth else segWidth * 0.78f,
                    cap = StrokeCap.Round
                )
            }

            // Right arc: 18 Ambient / ANC Ref (CH2) Glyph LEDs mirrored from bottom-right (48°) up to (-68°)
            val rightSegments = 18
            for (i in 0 until rightSegments) {
                val frac = i.toFloat() / (rightSegments - 1)
                val deg = 48f - frac * 116f
                val rad = (deg * PI / 180.0).toFloat()
                val lit = isLive && ch2Level >= (frac * 0.94f + 0.03f)
                val color = when {
                    !lit -> LedOffSegment
                    frac > 0.86f -> BroadcastCrimson
                    frac > 0.55f -> OscilloscopeCyan
                    else -> GlyphWhite.copy(alpha = 0.88f)
                }
                val start = Offset(cx + cos(rad) * (glyphRingR - segLen * 0.5f), cy + sin(rad) * (glyphRingR - segLen * 0.5f))
                val end = Offset(cx + cos(rad) * (glyphRingR + segLen * 0.5f), cy + sin(rad) * (glyphRingR + segLen * 0.5f))
                drawLine(
                    color = color,
                    start = start,
                    end = end,
                    strokeWidth = if (lit) segWidth else segWidth * 0.78f,
                    cap = StrokeCap.Round
                )
            }

            // Top 4-segment Nothing Red Tally Arc (-100° to -80°)
            for (i in 0 until 4) {
                val deg = -101f + i * 7.3f
                val rad = (deg * PI / 180.0).toFloat()
                val tallyColor = when {
                    isLive -> BroadcastCrimson.copy(alpha = 0.72f + breath * 0.28f)
                    isStarting -> VuAmber.copy(alpha = 0.55f + breath * 0.45f)
                    else -> Color(0xFF282E3A)
                }
                val start = Offset(cx + cos(rad) * (glyphRingR - 3.dp.toPx()), cy + sin(rad) * (glyphRingR - 3.dp.toPx()))
                val end = Offset(cx + cos(rad) * (glyphRingR + 5.dp.toPx()), cy + sin(rad) * (glyphRingR + 5.dp.toPx()))
                drawLine(
                    color = tallyColor,
                    start = start,
                    end = end,
                    strokeWidth = 3.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // LAYER 2: 3D Sculpted Anodized Titanium Bezel Ring + Photorealistic Woven Mesh Capsule
        val innerSize = 212.dp
        Box(
            modifier = Modifier
                .size(innerSize)
                .shadow(
                    elevation = if (isPressed) 8.dp else 22.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF3E4554), Color(0xFF13161D), Color(0xFF07080B)),
                        start = Offset(0f, 0f),
                        end = Offset(500f, 500f)
                    )
                )
                .padding(7.dp)
                .clip(CircleShape)
                .border(
                    width = if (isLive) 2.dp else 1.2.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            accentColor.copy(alpha = if (isLive) 0.92f else 0.45f),
                            Color(0xFF1A1F29)
                        )
                    ),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            // Photorealistic woven studio condenser wire mesh & golden brass diaphragm!
            Image(
                painter = painterResource(id = R.drawable.img_woven_mic_mesh_1797391603446),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val pulseScale = 1.06f + if (isLive) ch1Level * 0.045f else breath * 0.012f
                        scaleX = pulseScale
                        scaleY = pulseScale
                    }
            )

            // Dynamic voice-reactive internal diaphragm luminance + 3D curved sapphire dome sheen
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = size.minDimension / 2f

                // Deep recessed rim vignette gives authentic spherical 3D dome curvature
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.Transparent,
                        0.66f to Color(0x33050608),
                        1.0f to Color(0xDD040507),
                        center = Offset(cx, cy),
                        radius = r
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )

                // Voice-reactive inner condenser core illumination
                val glowAlpha = when {
                    isClipped -> 0.55f
                    isLive -> (0.14f + ch1Level * 0.48f).coerceIn(0.14f, 0.62f)
                    isStarting -> 0.18f + breath * 0.14f
                    else -> 0.0f
                }
                if (glowAlpha > 0.01f) {
                    val coreTint = when {
                        isClipped -> BroadcastCrimson
                        isLive && ch1Level > 0.72f -> VuAmber
                        isLive -> SignalEmerald
                        else -> VuAmber
                    }
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(coreTint.copy(alpha = glowAlpha), Color.Transparent),
                            center = Offset(cx, cy),
                            radius = r * 0.78f
                        ),
                        radius = r * 0.78f,
                        center = Offset(cx, cy)
                    )
                }

                // Dynamic 3D specular curved glass highlight that shifts opposite the 3D tilt!
                val sheenCenter = Offset(
                    x = cx * (0.64f - rotY * 0.018f),
                    y = cy * (0.52f + rotX * 0.018f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.15f), Color.Transparent),
                        center = sheenCenter,
                        radius = r * 0.55f
                    ),
                    radius = r * 0.55f,
                    center = sheenCenter
                )
            }

            // Ultra-minimal center tactile status lens (ZERO clutter!)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC060709))
                    .border(
                        width = 1.dp,
                        color = when {
                            isClipped -> BroadcastCrimson
                            isLive -> BroadcastCrimson.copy(alpha = 0.85f)
                            else -> Color(0xFF3A4150)
                        },
                        shape = CircleShape
                    )
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isClipped -> BroadcastCrimson
                                    isLive -> BroadcastCrimson
                                    isStarting -> VuAmber
                                    else -> InkMuted
                                }
                            )
                    )
                    Text(
                        text = when {
                            isClipped -> "CLIP"
                            isLive -> "LIVE"
                            isStarting -> "ARM"
                            else -> "REC"
                        },
                        fontFamily = DotMatrixFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isLive || isClipped) GlyphWhite else InkSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun SapphireOledDisplay(
    primaryLine: String,
    secondaryLine: String,
    isLive: Boolean,
    isStarting: Boolean,
    onClick: () -> Unit
) {
    val wellShape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(wellShape)
            .background(MeterWellBlack)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF040507),
                        if (isLive) SignalEmerald.copy(alpha = 0.38f) else EtchedBorder
                    )
                ),
                shape = wellShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("mic_oled_display")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = primaryLine.uppercase(),
                fontFamily = DotMatrixFontFamily,
                style = MaterialTheme.typography.titleSmall,
                color = when {
                    isLive -> SignalEmerald
                    isStarting -> VuAmber
                    else -> GlyphWhite
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = secondaryLine,
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MachinedRotaryWheel(
    selectedMode: OutputMode,
    isLive: Boolean,
    onSelectMode: (OutputMode) -> Unit
) {
    val modes = OutputMode.entries
    val selectedIdx = modes.indexOf(selectedMode).coerceAtLeast(0)
    val detentAngles = listOf(-120f, -40f, 40f, 120f)
    val dialAngle by animateFloatAsState(
        targetValue = detentAngles[selectedIdx],
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "rotary_angle"
    )
    val activeAccent = if (isLive) SignalEmerald else GlyphWhite

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 3D Machined Knurled Aluminum Dial
        Box(
            modifier = Modifier
                .size(86.dp)
                .shadow(14.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(CircleShape)
                .clickable {
                    onSelectMode(modes[(selectedIdx + 1) % modes.size])
                }
                .semantics {
                    contentDescription = "Mode dial: ${selectedMode.shortLabel}. Tap to cycle."
                }
                .testTag("rotary_mode_dial"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(r, r)

                // Deep recessed anodized dial well
                drawCircle(color = ObsidianChassis, radius = r, center = center)

                // 4 illuminated detent micro-dots
                detentAngles.forEachIndexed { idx, deg ->
                    val rad = ((deg - 90f) * PI / 180.0).toFloat()
                    val pip = Offset(
                        center.x + cos(rad) * (r - 4.5.dp.toPx()),
                        center.y + sin(rad) * (r - 4.5.dp.toPx())
                    )
                    val active = idx == selectedIdx
                    drawCircle(
                        color = if (active) activeAccent else Color(0xFF282E3A),
                        radius = if (active) 3.dp.toPx() else 1.8.dp.toPx(),
                        center = pip
                    )
                }

                // Knurled titanium outer rim (36 micro-machined grooves)
                val knobR = r - 10.dp.toPx()
                for (t in 0 until 36) {
                    val a = (t * 10f * PI / 180.0).toFloat()
                    drawLine(
                        color = if (t % 2 == 0) Color(0xFF3E4554) else Color(0xFF141820),
                        start = Offset(center.x + cos(a) * (knobR - 2.dp.toPx()), center.y + sin(a) * (knobR - 2.dp.toPx())),
                        end = Offset(center.x + cos(a) * (knobR + 1.5.dp.toPx()), center.y + sin(a) * (knobR + 1.5.dp.toPx())),
                        strokeWidth = 1.4.dp.toPx()
                    )
                }

                // Conical brushed-aluminum top face (Apple Pro Display / Teenage Engineering sheen!)
                drawCircle(
                    brush = Brush.sweepGradient(
                        0.00f to Color(0xFF2B313D),
                        0.22f to Color(0xFF12151C),
                        0.48f to Color(0xFF383F4E),
                        0.74f to Color(0xFF101319),
                        1.00f to Color(0xFF2B313D),
                        center = center
                    ),
                    radius = knobR - 1.5.dp.toPx(),
                    center = center
                )

                // Crisp top-edge chamfer highlight
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.25f), Color.Transparent)
                    ),
                    radius = knobR - 1.5.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )

                // Recessed glowing index needle
                val rad = ((dialAngle - 90f) * PI / 180.0).toFloat()
                drawLine(
                    color = activeAccent,
                    start = Offset(center.x + cos(rad) * (knobR * 0.28f), center.y + sin(rad) * (knobR * 0.28f)),
                    end = Offset(center.x + cos(rad) * (knobR - 5.dp.toPx()), center.y + sin(rad) * (knobR - 5.dp.toPx())),
                    strokeWidth = 3.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // Ultra-minimal engraved 1-word detent pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val shortCodes = listOf("VBAN", "PC", "WEB", "AUX")
            modes.forEachIndexed { idx, mode ->
                val active = mode == selectedMode
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) Color(0xFF1D222C) else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (active) activeAccent.copy(alpha = 0.45f) else Color.Transparent,
                            shape = CircleShape
                        )
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                        .testTag("mode_tile_${mode.name}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = shortCodes[idx],
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) activeAccent else InkMuted
                    )
                }
            }
        }
    }
}

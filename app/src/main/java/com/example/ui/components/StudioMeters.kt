package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.EtchedBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.LedOffSegment
import com.example.ui.theme.MeterWellBlack
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.VuAmber
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Dual-channel (or multi-channel) studio segmented LED VU + peak-hold meter bank.
 * Renders inside a recessed obsidian meter well with calibrated -60 dBFS to 0 dBFS markings.
 */
@Composable
fun StudioVuMeterBank(
    channelPeaksDb: List<Float>,
    channelRmsDb: List<Float>,
    channelClipped: List<Boolean>,
    activeChannelCount: Int,
    isLive: Boolean,
    onResetClip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visibleChannels = activeChannelCount.coerceIn(1, 4)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MeterWellBlack)
            .border(1.dp, EtchedBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("studio_vu_meter_bank")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "INPUT METERS // dBFS",
                style = MaterialTheme.typography.labelMedium,
                color = InkSecondary
            )
            Text(
                text = if (isLive) "TAP CLIP LED TO CLEAR" else "STANDBY · NO SIGNAL",
                style = MaterialTheme.typography.labelSmall,
                color = InkMuted
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        for (ch in 0 until visibleChannels) {
            val peakDb = if (isLive) channelPeaksDb.getOrElse(ch) { -60f } else -60f
            val rmsDb = if (isLive) channelRmsDb.getOrElse(ch) { -60f } else -60f
            val clipped = isLive && channelClipped.getOrElse(ch) { false }

            val channelLabel = when (ch) {
                0 -> if (visibleChannels == 1) "CH1 PRIMARY" else "CH1 VOICE"
                1 -> "CH2 AMBIENT"
                else -> "CH${ch + 1} ARRAY"
            }

            SingleLedMeterStrip(
                label = channelLabel,
                peakDb = peakDb,
                rmsDb = rmsDb,
                isClipped = clipped,
                isLive = isLive,
                onClipClick = onResetClip
            )
            if (ch < visibleChannels - 1) {
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Calibrated dBFS ruler
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 44.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("-60", "-36", "-24", "-12", "-6", "-3", "0").forEach { tick ->
                Text(
                    text = tick,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (tick == "0") BroadcastCrimson else InkMuted
                )
            }
        }
    }
}

@Composable
private fun SingleLedMeterStrip(
    label: String,
    peakDb: Float,
    rmsDb: Float,
    isClipped: Boolean,
    isLive: Boolean,
    onClipClick: () -> Unit
) {
    // Normalize -60 dBFS..0 dBFS -> 0f..1f
    val targetLevel = ((peakDb + 60f) / 60f).coerceIn(0f, 1f)
    val smoothLevel by animateFloatAsState(
        targetValue = targetLevel,
        animationSpec = tween(durationMillis = 55),
        label = "meter_level"
    )

    var peakHold by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(targetLevel, isLive) {
        if (!isLive) {
            peakHold = 0f
        } else if (targetLevel >= peakHold) {
            peakHold = targetLevel
        } else {
            delay(280)
            while (peakHold > targetLevel) {
                peakHold = (peakHold - 0.025f).coerceAtLeast(targetLevel)
                delay(40)
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (isLive && peakDb > -59.5f) {
                    String.format(Locale.US, "PK %+.1f · RMS %+.1f dB", peakDb, rmsDb)
                } else {
                    "-∞ dBFS"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (isClipped) BroadcastCrimson else InkSecondary
            )
        }

        Spacer(modifier = Modifier.height(5.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(18.dp)
                    .semantics {
                        contentDescription = "$label level ${peakDb.toInt()} decibels"
                    }
            ) {
                val segmentCount = 28
                val gapPx = 2.5.dp.toPx()
                val segWidth = (size.width - gapPx * (segmentCount - 1)) / segmentCount
                val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                val litSegments = (smoothLevel * segmentCount).toInt()
                val holdIdx = ((peakHold * (segmentCount - 1)).toInt()).coerceIn(0, segmentCount - 1)

                for (i in 0 until segmentCount) {
                    val x = i * (segWidth + gapPx)
                    val ratio = i.toFloat() / (segmentCount - 1).toFloat()
                    val activeColor = when {
                        ratio >= 0.90f -> BroadcastCrimson
                        ratio >= 0.72f -> VuAmber
                        else -> SignalEmerald
                    }
                    val isLit = i < litSegments
                    val isHold = isLive && peakHold > 0.03f && i == holdIdx
                    val segColor = when {
                        isLit -> activeColor
                        isHold -> activeColor.copy(alpha = 0.85f)
                        else -> LedOffSegment
                    }
                    drawRoundRect(
                        color = segColor,
                        topLeft = Offset(x, 0f),
                        size = Size(segWidth, size.height),
                        cornerRadius = corner
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Latching Clip LED (minimum accessible hit zone via padding/clickable)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isClipped) BroadcastCrimson else LedOffSegment)
                    .border(
                        width = 1.dp,
                        color = if (isClipped) BroadcastCrimson else EtchedBorder,
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable(onClick = onClipClick)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("clip_led_$label"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "CLIP",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isClipped) MaterialTheme.colorScheme.onError else InkMuted
                )
            }
        }
    }
}

package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val NoMicDarkColorScheme = darkColorScheme(
    primary = SignalEmerald,
    onPrimary = ObsidianChassis,
    primaryContainer = SignalEmeraldDark,
    onPrimaryContainer = SignalEmerald,
    secondary = OscilloscopeCyan,
    onSecondary = ObsidianChassis,
    secondaryContainer = OscilloscopeCyanDark,
    onSecondaryContainer = OscilloscopeCyan,
    tertiary = VuAmber,
    onTertiary = ObsidianChassis,
    tertiaryContainer = VuAmberDark,
    onTertiaryContainer = VuAmber,
    error = BroadcastCrimson,
    onError = InkPrimary,
    errorContainer = BroadcastCrimsonDark,
    onErrorContainer = BroadcastCrimson,
    background = ObsidianChassis,
    onBackground = InkPrimary,
    surface = ObsidianChassis,
    onSurface = InkPrimary,
    surfaceVariant = RackPanelElevated,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = MeterWellBlack,
    surfaceContainerLow = RackPanelDark,
    surfaceContainer = RackPanelDark,
    surfaceContainerHigh = RackPanelElevated,
    surfaceContainerHighest = RackPanelHighest,
    outline = EtchedBorder,
    outlineVariant = SubtleDivider
)

private val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun NoMicNoWorriesTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = NoMicDarkColorScheme,
        typography = StudioTypography,
        shapes = StudioShapes,
        content = content
    )
}

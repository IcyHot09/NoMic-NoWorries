package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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
    onError = GlyphWhite,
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
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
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

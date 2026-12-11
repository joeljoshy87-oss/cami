package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val OpticDarkColorScheme = darkColorScheme(
    primary = LaserCyan,
    onPrimary = LaserCyanDark,
    primaryContainer = LaserCyanContainer,
    onPrimaryContainer = LaserCyan,
    secondary = OpticalAmber,
    onSecondary = OpticalAmberDark,
    secondaryContainer = OpticalAmberContainer,
    onSecondaryContainer = OpticalAmber,
    tertiary = EmeraldSignal,
    onTertiary = ObsidianVoid,
    background = ObsidianVoid,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = GraphitePanel,
    onSurfaceVariant = TextSecondary,
    surfaceContainerHigh = GraphiteElevated,
    outline = GraphiteBorder,
    outlineVariant = GraphiteElevated,
    error = CrimsonShutter,
    onError = TextPrimary
)

val OpticStackShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun OpticStackTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = OpticDarkColorScheme,
        typography = OpticStackTypography,
        shapes = OpticStackShapes,
        content = content
    )
}

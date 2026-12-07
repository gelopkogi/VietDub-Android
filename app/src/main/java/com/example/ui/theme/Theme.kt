package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val VietDubDarkColorScheme = darkColorScheme(
    primary = VietDubAccent,
    onPrimary = VietDubOnAccent,
    primaryContainer = VietDubSelected,
    onPrimaryContainer = VietDubAccent,
    secondary = VietDubCyan,
    onSecondary = VietDubOnCyan,
    secondaryContainer = VietDubSurface2,
    onSecondaryContainer = VietDubCyan,
    tertiary = VietDubWarning,
    onTertiary = VietDubOnWarning,
    background = VietDubBg,
    onBackground = VietDubTextPrimary,
    surface = VietDubSurface,
    onSurface = VietDubTextPrimary,
    surfaceVariant = VietDubSurface2,
    onSurfaceVariant = VietDubTextSecondary,
    surfaceContainerLowest = VietDubBg,
    surfaceContainerLow = VietDubSurface,
    surfaceContainer = VietDubSurface,
    surfaceContainerHigh = VietDubSurface2,
    surfaceContainerHighest = VietDubSelected,
    outline = VietDubBorder,
    outlineVariant = VietDubBorder,
    error = VietDubDanger,
    onError = VietDubOnDanger,
    errorContainer = VietDubSurface2,
    onErrorContainer = VietDubDanger,
)

private val VietDubShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun VietDubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VietDubDarkColorScheme,
        typography = VietDubTypography,
        shapes = VietDubShapes,
        content = content
    )
}

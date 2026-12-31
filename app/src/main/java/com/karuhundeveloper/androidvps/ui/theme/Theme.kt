package com.karuhundeveloper.androidvps.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp

enum class ThemeMode { AUTO, LIGHT, DARK }

private fun scheme(c: VpsColors) = if (c.isLight) lightColorScheme(
    primary = c.accent,
    onPrimary = c.accentInk,
    primaryContainer = c.accentSoft,
    onPrimaryContainer = c.accent2,
    secondary = c.muted,
    onSecondary = c.bg,
    background = c.bg,
    onBackground = c.text,
    surface = c.surface,
    onSurface = c.text,
    surfaceVariant = c.surface2,
    onSurfaceVariant = c.muted,
    outline = c.surface3,
    outlineVariant = c.line,
    error = c.bad,
    onError = c.accentInk,
) else darkColorScheme(
    primary = c.accent,
    onPrimary = c.accentInk,
    primaryContainer = c.accentSoft,
    onPrimaryContainer = c.accent2,
    secondary = c.muted,
    onSecondary = c.bg,
    background = c.bg,
    onBackground = c.text,
    surface = c.surface,
    onSurface = c.text,
    surfaceVariant = c.surface2,
    onSurfaceVariant = c.muted,
    outline = c.surface3,
    outlineVariant = c.line,
    error = c.bad,
    onError = c.accentInk,
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun AndroidVpsTheme(
    mode: ThemeMode = ThemeMode.AUTO,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.AUTO -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colors = if (dark) DarkVpsColors else LightVpsColors
    CompositionLocalProvider(LocalVpsColors provides colors) {
        MaterialTheme(
            colorScheme = scheme(colors),
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

@Composable
fun vpsColors(): VpsColors = LocalVpsColors.current

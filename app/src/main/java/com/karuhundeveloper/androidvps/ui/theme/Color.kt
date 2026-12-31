package com.karuhundeveloper.androidvps.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Full palette for one mode. Screens read it through [LocalVpsColors] / vpsColors(). */
data class VpsColors(
    val isLight: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accent2: Color,
    val accentInk: Color,
    val accentSoft: Color,
    val accentLine: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val termBg: Color,
    val termFg: Color,
    val logoA: Color,
    val logoB: Color,
    val scrim: Color,
)

val DarkVpsColors = VpsColors(
    isLight = false,
    bg = Color(0xFF0C1017),
    surface = Color(0xFF141A24),
    surface2 = Color(0xFF1B2331),
    surface3 = Color(0xFF242F40),
    line = Color(0x14FFFFFF),
    text = Color(0xFFEEF3FA),
    muted = Color(0xFF8D9AAF),
    accent = Color(0xFF6FA8FF),
    accent2 = Color(0xFF9CC4FF),
    accentInk = Color(0xFF06101F),
    accentSoft = Color(0x1F6FA8FF),
    accentLine = Color(0x336FA8FF),
    ok = Color(0xFF34D399),
    okSoft = Color(0x1F34D399),
    warn = Color(0xFFFBBF24),
    warnSoft = Color(0x1FFBBF24),
    bad = Color(0xFFF87171),
    badSoft = Color(0x24F87171),
    termBg = Color(0xFF07090D),
    termFg = Color(0xFFD6E0EC),
    logoA = Color(0xFF8FBFFF),
    logoB = Color(0xFF3D7BE0),
    scrim = Color(0x8C000000),
)

val LightVpsColors = VpsColors(
    isLight = true,
    bg = Color(0xFFF2F5FA),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFEEF2F8),
    surface3 = Color(0xFFE1E8F2),
    line = Color(0x14000000),
    text = Color(0xFF0E1626),
    muted = Color(0xFF5F6C82),
    accent = Color(0xFF2F6FE0),
    accent2 = Color(0xFF2559B8),
    accentInk = Color(0xFFFFFFFF),
    accentSoft = Color(0x1A2F6FE0),
    accentLine = Color(0x332F6FE0),
    ok = Color(0xFF0E8F62),
    okSoft = Color(0x1A0E8F62),
    warn = Color(0xFFB26A00),
    warnSoft = Color(0x1AB26A00),
    bad = Color(0xFFC73636),
    badSoft = Color(0x1AC73636),
    termBg = Color(0xFF0B1119),
    termFg = Color(0xFFD6E0EC),
    logoA = Color(0xFF6FA8FF),
    logoB = Color(0xFF2F6FE0),
    scrim = Color(0x59000000),
)

val LocalVpsColors = staticCompositionLocalOf { DarkVpsColors }

// Legacy token names kept so every screen that has not been migrated still compiles.
val Ink = DarkVpsColors.bg
val Surface = DarkVpsColors.surface
val SurfaceRaised = DarkVpsColors.surface2
val Line = DarkVpsColors.surface3
val TextPrimary = DarkVpsColors.text
val TextSecondary = DarkVpsColors.muted
val Accent = DarkVpsColors.accent
val AccentInk = DarkVpsColors.accentInk
val Success = DarkVpsColors.ok
val Danger = DarkVpsColors.bad

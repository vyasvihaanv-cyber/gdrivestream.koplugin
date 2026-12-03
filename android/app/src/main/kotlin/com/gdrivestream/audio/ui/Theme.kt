package com.gdrivestream.audio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object GdsColors {
    val Bg = Color(0xFF0F1116)
    val Card = Color(0xFF181C24)
    val CardAlt = Color(0xFF212632)
    val Border = Color(0xFF2B3242)
    val TextPrimary = Color(0xFFF3F4F6)
    val TextMuted = Color(0xFF9AA3B2)
    val Accent = Color(0xFF5B8CFF)
    val Green = Color(0xFF22C55E)
    val GreenBg = Color(0xFF10291A)
    val GreenText = Color(0xFF86EFAC)
    val WarnBg = Color(0xFF261D09)
    val WarnText = Color(0xFFFCD34D)
    val Danger = Color(0xFF991B1B)
    val DangerBg = Color(0xFF7F1D1D)
    val DangerText = Color(0xFFFEE2E2)
    val BlueBadgeBg = Color(0xFF1A2540)
    val BlueBadgeText = Color(0xFF93C5FD)
}

private val GdsDarkScheme = darkColorScheme(
    primary = GdsColors.Accent,
    onPrimary = Color.White,
    secondary = GdsColors.Green,
    onSecondary = Color.White,
    background = GdsColors.Bg,
    onBackground = GdsColors.TextPrimary,
    surface = GdsColors.Card,
    onSurface = GdsColors.TextPrimary,
    surfaceVariant = GdsColors.CardAlt,
    onSurfaceVariant = GdsColors.TextMuted,
    outline = GdsColors.Border,
    error = Color(0xFFEF4444),
)

@Composable
fun GdsTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GdsDarkScheme,
        content = content,
    )
}

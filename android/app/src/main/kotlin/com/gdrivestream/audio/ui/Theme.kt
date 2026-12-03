package com.gdrivestream.audio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object GdsColors {
    val Bg = Color(0xFF0B0E14)
    val SurfaceElevated = Color(0xFF111620)
    val Card = Color(0xFF161B26)
    val CardAlt = Color(0xFF1E2534)
    val Border = Color(0xFF283142)
    val BorderBright = Color(0xFF364258)
    val TextPrimary = Color(0xFFF3F5F9)
    val TextMuted = Color(0xFF96A0B5)
    val Accent = Color(0xFF5B8CFF)
    val AccentSoft = Color(0xFF182542)
    val Green = Color(0xFF22C55E)
    val GreenStrong = Color(0xFF16A34A)
    val GreenBg = Color(0xFF10291B)
    val GreenBorder = Color(0xFF1E4D2E)
    val GreenText = Color(0xFF86EFAC)
    val WarnBg = Color(0xFF261D09)
    val WarnBorder = Color(0xFF5C4312)
    val WarnText = Color(0xFFFCD34D)
    val Danger = Color(0xFFB91C1C)
    val DangerBg = Color(0xFF2B1215)
    val DangerBorder = Color(0xFF6B2326)
    val DangerText = Color(0xFFFCA5A5)
    val BlueBadgeBg = Color(0xFF172542)
    val BlueBadgeBorder = Color(0xFF2C4578)
    val BlueBadgeText = Color(0xFF93C5FD)
    val FolderAmber = Color(0xFFFBBF24)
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

package com.gdrivestream.audio.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Design tokens live here (see DESIGN.md). Screens should prefer
 * MaterialTheme.colorScheme / typography / shapes over raw values.
 */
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
    val StreakAmber = Color(0xFFF59E0B)
    val StreakGold = Color(0xFFFBBF24)
    val DownloadBg = Color(0xFF10203A)
    val ActiveCardBg = Color(0xFF151E30)
    val ActiveAccountBg = Color(0xFF152033)
    val LiveKindleBg = Color(0xFF141D2F)
    val MiniPlayerBg = Color(0xFF141A28)
    val HeroGradientTop = Color(0xFF192236)
    val WelcomeIconStart = Color(0xFF1A294B)
    val WelcomeIconEnd = Color(0xFF3963C8)
    val FolderTintBg = Color(0xFF282010)
    val LightButtonBg = Color(0xFFF8FAFC)
    val LightButtonContent = Color(0xFF0F172A)
    val OfflineBadgeBg = Color(0xFF0F294A)
    val OfflineBadgeBorder = Color(0xFF2563EB)
    val QueueBadgeText = Color(0xFFFDE68A)
    val QueueBadgeBg = Color(0xFF3B2A09)
    val QueueBadgeBorder = Color(0xFFB45309)
    val GoogleRed = Color(0xFFEA4335)
    val GoogleYellow = Color(0xFFFBBC05)
    val GoogleGreen = Color(0xFF34A853)
    val GoogleBlue = Color(0xFF4285F4)
    val CoverPalettes = listOf(
        listOf(Color(0xFF1D2B4F), Color(0xFF3963C8)),
        listOf(Color(0xFF17362D), Color(0xFF1F8A5B)),
        listOf(Color(0xFF341F48), Color(0xFF7B3FB5)),
        listOf(Color(0xFF42231B), Color(0xFFB4532A)),
        listOf(Color(0xFF183344), Color(0xFF217A9B)),
        listOf(Color(0xFF3B1B2E), Color(0xFFA23363)),
    )
}

private val GdsDarkScheme = darkColorScheme(
    primary = GdsColors.Accent,
    onPrimary = Color.White,
    primaryContainer = GdsColors.AccentSoft,
    onPrimaryContainer = GdsColors.BlueBadgeText,
    secondary = GdsColors.Green,
    onSecondary = Color.White,
    secondaryContainer = GdsColors.GreenBg,
    onSecondaryContainer = GdsColors.GreenText,
    background = GdsColors.Bg,
    onBackground = GdsColors.TextPrimary,
    surface = GdsColors.Card,
    onSurface = GdsColors.TextPrimary,
    surfaceVariant = GdsColors.CardAlt,
    onSurfaceVariant = GdsColors.TextMuted,
    outline = GdsColors.Border,
    outlineVariant = GdsColors.BorderBright,
    error = Color(0xFFEF4444),
    onError = Color.White,
    errorContainer = GdsColors.DangerBg,
    onErrorContainer = GdsColors.DangerText,
)

private val GdsLightScheme = lightColorScheme(
    primary = Color(0xFF2F5FD0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF),
    onPrimaryContainer = Color(0xFF0B1B3B),
    secondary = GdsColors.GreenStrong,
    onSecondary = Color.White,
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF14171C),
    surface = Color.White,
    onSurface = Color(0xFF14171C),
    surfaceVariant = Color(0xFFEDEFF3),
    onSurfaceVariant = Color(0xFF5A6273),
    outline = Color(0xFFCBD1DB),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

/** Material 3 type scale, tuned for a media app (larger titles, readable body). */
private val GdsTypography = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp),
)

/** Rounded, Material 3 shape scale. */
private val GdsShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun GdsTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) GdsDarkScheme else GdsLightScheme,
        typography = GdsTypography,
        shapes = GdsShapes,
        content = content,
    )
}

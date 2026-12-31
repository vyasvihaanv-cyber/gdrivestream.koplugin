package com.gdrivestream.audio.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.ThemeMode

/**
 * Design tokens live here (see DESIGN.md). Screens should prefer
 * MaterialTheme.colorScheme / typography / shapes or GdsColors (backed by LocalGdsPalette).
 */
@Immutable
data class GdsPalette(
    val bg: Color,
    val surfaceElevated: Color,
    val card: Color,
    val cardAlt: Color,
    val border: Color,
    val borderBright: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val green: Color,
    val greenStrong: Color,
    val greenBg: Color,
    val greenBorder: Color,
    val greenText: Color,
    val warnBg: Color,
    val warnBorder: Color,
    val warnText: Color,
    val danger: Color,
    val dangerBg: Color,
    val dangerBorder: Color,
    val dangerText: Color,
    val blueBadgeBg: Color,
    val blueBadgeBorder: Color,
    val blueBadgeText: Color,
    val folderAmber: Color,
    val streakAmber: Color,
    val streakGold: Color,
    val downloadBg: Color,
    val activeCardBg: Color,
    val activeAccountBg: Color,
    val liveKindleBg: Color,
    val miniPlayerBg: Color,
    val heroGradientTop: Color,
    val welcomeIconStart: Color,
    val welcomeIconEnd: Color,
    val folderTintBg: Color,
    val lightButtonBg: Color,
    val lightButtonContent: Color,
    val offlineBadgeBg: Color,
    val offlineBadgeBorder: Color,
    val queueBadgeText: Color,
    val queueBadgeBg: Color,
    val queueBadgeBorder: Color,
    val isLight: Boolean,
    val isAmoled: Boolean,
)

val DarkGdsPalette = GdsPalette(
    bg = Color(0xFF0B0E14),
    surfaceElevated = Color(0xFF111620),
    card = Color(0xFF161B26),
    cardAlt = Color(0xFF1E2534),
    border = Color(0xFF283142),
    borderBright = Color(0xFF364258),
    textPrimary = Color(0xFFF3F5F9),
    textMuted = Color(0xFF96A0B5),
    accent = Color(0xFF5B8CFF),
    accentSoft = Color(0xFF182542),
    green = Color(0xFF22C55E),
    greenStrong = Color(0xFF16A34A),
    greenBg = Color(0xFF10291B),
    greenBorder = Color(0xFF1E4D2E),
    greenText = Color(0xFF86EFAC),
    warnBg = Color(0xFF261D09),
    warnBorder = Color(0xFF5C4312),
    warnText = Color(0xFFFCD34D),
    danger = Color(0xFFB91C1C),
    dangerBg = Color(0xFF2B1215),
    dangerBorder = Color(0xFF6B2326),
    dangerText = Color(0xFFFCA5A5),
    blueBadgeBg = Color(0xFF172542),
    blueBadgeBorder = Color(0xFF2C4578),
    blueBadgeText = Color(0xFF93C5FD),
    folderAmber = Color(0xFFFBBF24),
    streakAmber = Color(0xFFF59E0B),
    streakGold = Color(0xFFFBBF24),
    downloadBg = Color(0xFF10203A),
    activeCardBg = Color(0xFF151E30),
    activeAccountBg = Color(0xFF152033),
    liveKindleBg = Color(0xFF141D2F),
    miniPlayerBg = Color(0xFF141A28),
    heroGradientTop = Color(0xFF192236),
    welcomeIconStart = Color(0xFF1A294B),
    welcomeIconEnd = Color(0xFF3963C8),
    folderTintBg = Color(0xFF282010),
    lightButtonBg = Color(0xFFF8FAFC),
    lightButtonContent = Color(0xFF0F172A),
    offlineBadgeBg = Color(0xFF0F294A),
    offlineBadgeBorder = Color(0xFF2563EB),
    queueBadgeText = Color(0xFFFDE68A),
    queueBadgeBg = Color(0xFF3B2A09),
    queueBadgeBorder = Color(0xFFB45309),
    isLight = false,
    isAmoled = false,
)

val AmoledGdsPalette = DarkGdsPalette.copy(
    bg = Color(0xFF000000),
    surfaceElevated = Color(0xFF05070B),
    card = Color(0xFF0B0E14),
    cardAlt = Color(0xFF121722),
    border = Color(0xFF1C2331),
    borderBright = Color(0xFF2B3549),
    accentSoft = Color(0xFF101B33),
    activeCardBg = Color(0xFF0D1422),
    activeAccountBg = Color(0xFF0E1626),
    liveKindleBg = Color(0xFF0B1220),
    miniPlayerBg = Color(0xFF080B10),
    heroGradientTop = Color(0xFF0D1320),
    welcomeIconStart = Color(0xFF121E38),
    isAmoled = true,
)

val LightGdsPalette = GdsPalette(
    bg = Color(0xFFF5F7FB),
    surfaceElevated = Color(0xFFFFFFFF),
    card = Color(0xFFFFFFFF),
    cardAlt = Color(0xFFEEF2F8),
    border = Color(0xFFDCE3EF),
    borderBright = Color(0xFFC0CCE0),
    textPrimary = Color(0xFF0F172A),
    textMuted = Color(0xFF526077),
    accent = Color(0xFF2F64E8),
    accentSoft = Color(0xFFE7EFFD),
    green = Color(0xFF16A34A),
    greenStrong = Color(0xFF15803D),
    greenBg = Color(0xFFDCFCE7),
    greenBorder = Color(0xFF86EFAC),
    greenText = Color(0xFF166534),
    warnBg = Color(0xFFFEF3C7),
    warnBorder = Color(0xFFF59E0B),
    warnText = Color(0xFF92400E),
    danger = Color(0xFFDC2626),
    dangerBg = Color(0xFFFEE2E2),
    dangerBorder = Color(0xFFFCA5A5),
    dangerText = Color(0xFF991B1B),
    blueBadgeBg = Color(0xFFDBEAFE),
    blueBadgeBorder = Color(0xFF93C5FD),
    blueBadgeText = Color(0xFF1D4ED8),
    folderAmber = Color(0xFFD97706),
    streakAmber = Color(0xFFD97706),
    streakGold = Color(0xFFB45309),
    downloadBg = Color(0xFFE0ECFF),
    activeCardBg = Color(0xFFEDF3FF),
    activeAccountBg = Color(0xFFEBF2FF),
    liveKindleBg = Color(0xFFECF2FF),
    miniPlayerBg = Color(0xFFFFFFFF),
    heroGradientTop = Color(0xFFE7EFFD),
    welcomeIconStart = Color(0xFF2F64E8),
    welcomeIconEnd = Color(0xFF1D4ED8),
    folderTintBg = Color(0xFFFEF3C7),
    lightButtonBg = Color(0xFFFFFFFF),
    lightButtonContent = Color(0xFF0F172A),
    offlineBadgeBg = Color(0xFFDBEAFE),
    offlineBadgeBorder = Color(0xFF60A5FA),
    queueBadgeText = Color(0xFF92400E),
    queueBadgeBg = Color(0xFFFEF3C7),
    queueBadgeBorder = Color(0xFFF59E0B),
    isLight = true,
    isAmoled = false,
)

val LocalGdsPalette = staticCompositionLocalOf { DarkGdsPalette }

fun isLightModeResolved(themeMode: ThemeMode, systemDark: Boolean): Boolean = when (themeMode) {
    ThemeMode.LIGHT -> true
    ThemeMode.SYSTEM -> !systemDark
    ThemeMode.DARK, ThemeMode.AMOLED -> false
}

object GdsColors {
    val Bg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.bg
    val SurfaceElevated: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.surfaceElevated
    val Card: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.card
    val CardAlt: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.cardAlt
    val Border: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.border
    val BorderBright: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.borderBright
    val TextPrimary: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.textPrimary
    val TextMuted: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.textMuted
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.accent
    val AccentSoft: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.accentSoft
    val Green: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.green
    val GreenStrong: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.greenStrong
    val GreenBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.greenBg
    val GreenBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.greenBorder
    val GreenText: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.greenText
    val WarnBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.warnBg
    val WarnBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.warnBorder
    val WarnText: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.warnText
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.danger
    val DangerBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.dangerBg
    val DangerBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.dangerBorder
    val DangerText: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.dangerText
    val BlueBadgeBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.blueBadgeBg
    val BlueBadgeBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.blueBadgeBorder
    val BlueBadgeText: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.blueBadgeText
    val FolderAmber: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.folderAmber
    val StreakAmber: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.streakAmber
    val StreakGold: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.streakGold
    val DownloadBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.downloadBg
    val ActiveCardBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.activeCardBg
    val ActiveAccountBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.activeAccountBg
    val LiveKindleBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.liveKindleBg
    val MiniPlayerBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.miniPlayerBg
    val HeroGradientTop: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.heroGradientTop
    val WelcomeIconStart: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.welcomeIconStart
    val WelcomeIconEnd: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.welcomeIconEnd
    val FolderTintBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.folderTintBg
    val LightButtonBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.lightButtonBg
    val LightButtonContent: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.lightButtonContent
    val OfflineBadgeBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.offlineBadgeBg
    val OfflineBadgeBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.offlineBadgeBorder
    val QueueBadgeText: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.queueBadgeText
    val QueueBadgeBg: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.queueBadgeBg
    val QueueBadgeBorder: Color @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.queueBadgeBorder
    val isLight: Boolean @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.isLight
    val isAmoled: Boolean @Composable @ReadOnlyComposable get() = LocalGdsPalette.current.isAmoled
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
    primary = DarkGdsPalette.accent,
    onPrimary = Color.White,
    primaryContainer = DarkGdsPalette.accentSoft,
    onPrimaryContainer = DarkGdsPalette.blueBadgeText,
    secondary = DarkGdsPalette.green,
    onSecondary = Color.White,
    secondaryContainer = DarkGdsPalette.greenBg,
    onSecondaryContainer = DarkGdsPalette.greenText,
    background = DarkGdsPalette.bg,
    onBackground = DarkGdsPalette.textPrimary,
    surface = DarkGdsPalette.card,
    onSurface = DarkGdsPalette.textPrimary,
    surfaceVariant = DarkGdsPalette.cardAlt,
    onSurfaceVariant = DarkGdsPalette.textMuted,
    outline = DarkGdsPalette.border,
    outlineVariant = DarkGdsPalette.borderBright,
    error = Color(0xFFEF4444),
    onError = Color.White,
    errorContainer = DarkGdsPalette.dangerBg,
    onErrorContainer = DarkGdsPalette.dangerText,
)

private val GdsAmoledScheme = darkColorScheme(
    primary = AmoledGdsPalette.accent,
    onPrimary = Color.White,
    primaryContainer = AmoledGdsPalette.accentSoft,
    onPrimaryContainer = AmoledGdsPalette.blueBadgeText,
    secondary = AmoledGdsPalette.green,
    onSecondary = Color.White,
    secondaryContainer = AmoledGdsPalette.greenBg,
    onSecondaryContainer = AmoledGdsPalette.greenText,
    background = AmoledGdsPalette.bg,
    onBackground = AmoledGdsPalette.textPrimary,
    surface = AmoledGdsPalette.card,
    onSurface = AmoledGdsPalette.textPrimary,
    surfaceVariant = AmoledGdsPalette.cardAlt,
    onSurfaceVariant = AmoledGdsPalette.textMuted,
    outline = AmoledGdsPalette.border,
    outlineVariant = AmoledGdsPalette.borderBright,
    error = Color(0xFFEF4444),
    onError = Color.White,
    errorContainer = AmoledGdsPalette.dangerBg,
    onErrorContainer = AmoledGdsPalette.dangerText,
)

private val GdsLightScheme = lightColorScheme(
    primary = LightGdsPalette.accent,
    onPrimary = Color.White,
    primaryContainer = LightGdsPalette.accentSoft,
    onPrimaryContainer = LightGdsPalette.textPrimary,
    secondary = LightGdsPalette.greenStrong,
    onSecondary = Color.White,
    background = LightGdsPalette.bg,
    onBackground = LightGdsPalette.textPrimary,
    surface = LightGdsPalette.card,
    onSurface = LightGdsPalette.textPrimary,
    surfaceVariant = LightGdsPalette.cardAlt,
    onSurfaceVariant = LightGdsPalette.textMuted,
    outline = LightGdsPalette.border,
    outlineVariant = LightGdsPalette.borderBright,
    error = LightGdsPalette.danger,
    onError = Color.White,
    errorContainer = LightGdsPalette.dangerBg,
    onErrorContainer = LightGdsPalette.dangerText,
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
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.DARK, ThemeMode.AMOLED -> true
        ThemeMode.LIGHT -> false
    }
    val palette = when {
        !useDark -> LightGdsPalette
        themeMode == ThemeMode.AMOLED -> AmoledGdsPalette
        else -> DarkGdsPalette
    }
    val colorScheme = when {
        !useDark -> GdsLightScheme
        themeMode == ThemeMode.AMOLED -> GdsAmoledScheme
        else -> GdsDarkScheme
    }
    CompositionLocalProvider(LocalGdsPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = GdsTypography,
            shapes = GdsShapes,
            content = content,
        )
    }
}

@Composable
fun GdsTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    GdsTheme(
        themeMode = if (darkTheme) ThemeMode.DARK else ThemeMode.LIGHT,
        content = content,
    )
}

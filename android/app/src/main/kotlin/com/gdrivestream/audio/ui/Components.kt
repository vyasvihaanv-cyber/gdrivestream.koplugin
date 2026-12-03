package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.LanConfig
import java.util.Locale
import kotlin.math.abs

@Composable
fun GdsCard(
    modifier: Modifier = Modifier,
    borderColor: Color = GdsColors.Border,
    containerColor: Color = GdsColors.Card,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

private val COVER_PALETTES = listOf(
    listOf(Color(0xFF1D2B4F), Color(0xFF3963C8)),
    listOf(Color(0xFF17362D), Color(0xFF1F8A5B)),
    listOf(Color(0xFF341F48), Color(0xFF7B3FB5)),
    listOf(Color(0xFF42231B), Color(0xFFB4532A)),
    listOf(Color(0xFF183344), Color(0xFF217A9B)),
    listOf(Color(0xFF3B1B2E), Color(0xFFA23363)),
)

fun computeBookMonogram(title: String): String {
    val clean = title.trim()
    if (clean.isBlank()) return "AB"
    val words = clean.split(Regex("[\\s._-]+"))
        .map { it.filter { ch -> ch.isLetterOrDigit() } }
        .filter { it.isNotBlank() }
    return when {
        words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase(Locale.US)
        words.size == 1 -> words[0].take(2).uppercase(Locale.US)
        else -> clean.take(2).uppercase(Locale.US)
    }
}

@Composable
fun BookCoverArt(
    title: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    cornerRadius: Dp = 12.dp,
    fontSize: TextUnit = 17.sp,
    isActive: Boolean = false,
) {
    val palette = COVER_PALETTES[abs(title.hashCode()) % COVER_PALETTES.size]
    val border = if (isActive) GdsColors.Accent else Color.White.copy(alpha = 0.14f)
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(Brush.linearGradient(palette))
            .border(if (isActive) 1.5.dp else 1.dp, border, RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = computeBookMonogram(title),
            color = Color.White,
            fontWeight = FontWeight.ExtraBold,
            fontSize = fontSize,
            letterSpacing = 0.5.sp,
        )
        if (isActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(GdsColors.Accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = "Playing",
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
fun GoogleGIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.19f
        val pad = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val tl = Offset(pad, pad)
        // Red top-left arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 200f,
            sweepAngle = 115f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 135f,
            sweepAngle = 68f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 42f,
            sweepAngle = 95f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Blue right arc
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 52f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Horizontal bar of the G
        val cy = size.height * 0.5f
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.50f, cy),
            end = Offset(size.width - pad, cy),
            strokeWidth = stroke,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
fun StatusBadge(
    text: String,
    textColor: Color = GdsColors.TextMuted,
    bgColor: Color = GdsColors.CardAlt,
    borderColor: Color = GdsColors.Border,
) {
    Box(
        modifier = Modifier
            .background(bgColor, RoundedCornerShape(7.dp))
            .border(1.dp, borderColor, RoundedCornerShape(7.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
fun DoneBadge() {
    StatusBadge(
        text = "Done ✓",
        textColor = GdsColors.GreenText,
        bgColor = GdsColors.GreenBg,
        borderColor = GdsColors.GreenBorder,
    )
}

@Composable
fun DeviceBadge(device: String) {
    if (device.isBlank()) return
    StatusBadge(
        text = device.replaceFirstChar { it.uppercase(Locale.US) },
        textColor = GdsColors.BlueBadgeText,
        bgColor = GdsColors.BlueBadgeBg,
        borderColor = GdsColors.BlueBadgeBorder,
    )
}

@Composable
fun ConnectionPill(lan: LanConfig?, creds: DriveCreds?) {
    val provShort = creds?.providerDisplayName()?.let { if (it == "Google Drive") "Drive" else it } ?: "Cloud"
    val (label, dotColor, textColor, bgColor, borderColor) = when {
        lan != null && creds != null -> listOf("Kindle + $provShort", GdsColors.Green, GdsColors.GreenText, GdsColors.GreenBg, GdsColors.GreenBorder)
        lan != null -> listOf("Kindle Wi-Fi", GdsColors.Green, GdsColors.GreenText, GdsColors.GreenBg, GdsColors.GreenBorder)
        creds != null -> listOf("$provShort Ready", GdsColors.Green, GdsColors.GreenText, GdsColors.GreenBg, GdsColors.GreenBorder)
        else -> listOf("Not Linked", GdsColors.WarnText, GdsColors.WarnText, GdsColors.WarnBg, GdsColors.WarnBorder)
    }
    Row(
        modifier = Modifier
            .background(bgColor as Color, RoundedCornerShape(999.dp))
            .border(1.dp, borderColor as Color, RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor as Color),
        )
        Text(
            text = label as String,
            color = textColor as Color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun BannerBox(banner: BannerMessage, onDismiss: () -> Unit) {
    val bg = if (banner.isError) GdsColors.DangerBg else GdsColors.GreenBg
    val border = if (banner.isError) GdsColors.DangerBorder else GdsColors.GreenBorder
    val fg = if (banner.isError) GdsColors.DangerText else Color(0xFFBBF7D0)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        onClick = onDismiss,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (banner.isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text(text = banner.text, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss",
                tint = fg.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.LanConfig

@Composable
fun GdsCard(
    modifier: Modifier = Modifier,
    borderColor: Color = GdsColors.Border,
    containerColor: Color = GdsColors.Card,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            content = content,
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
            .background(bgColor, RoundedCornerShape(6.dp))
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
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
        text = "Done +",
        textColor = GdsColors.GreenText,
        bgColor = GdsColors.GreenBg,
        borderColor = Color(0xFF1E4D2B),
    )
}

@Composable
fun DeviceBadge(device: String) {
    if (device.isBlank()) return
    StatusBadge(
        text = device,
        textColor = GdsColors.BlueBadgeText,
        bgColor = GdsColors.BlueBadgeBg,
        borderColor = Color(0xFF2C4272),
    )
}

@Composable
fun ConnectionPill(lan: LanConfig?, creds: DriveCreds?) {
    val (label, ok) = when {
        lan != null && creds != null -> "Kindle + Drive" to true
        lan != null -> "Kindle Wi-Fi" to true
        creds != null -> "Google Drive" to true
        else -> "Pair Needed" to false
    }
    val textColor = if (ok) GdsColors.GreenText else GdsColors.WarnText
    val bgColor = if (ok) GdsColors.GreenBg else GdsColors.WarnBg
    val borderColor = if (ok) Color(0xFF1E4D2B) else Color(0xFF5C4312)
    Box(
        modifier = Modifier
            .background(bgColor, RoundedCornerShape(999.dp))
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = textColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BannerBox(banner: BannerMessage, onDismiss: () -> Unit) {
    val bg = if (banner.isError) Color(0xFF291214) else GdsColors.GreenBg
    val border = if (banner.isError) Color(0xFF692323) else Color(0xFF1E4D2B)
    val fg = if (banner.isError) Color(0xFFFECACA) else Color(0xFFBBF7D0)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        onClick = onDismiss,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = banner.text, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f))
        }
    }
}

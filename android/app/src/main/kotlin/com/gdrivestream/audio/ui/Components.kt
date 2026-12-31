package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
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
    borderColor: Color? = null,
    containerColor: Color = GdsColors.Card,
    contentPadding: Dp = 14.dp,
    shadowElevation: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val resolvedBorder = borderColor?.let { BorderStroke(1.dp, it) }
        ?: if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = resolvedBorder,
        shadowElevation = shadowElevation,
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

private val COVER_PALETTES get() = GdsColors.CoverPalettes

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
    width: Dp = size,
    height: Dp = size,
    cornerRadius: Dp = 12.dp,
    fontSize: TextUnit = 17.sp,
    isActive: Boolean = false,
    coverKey: String? = null,
    coverFolderId: String? = null,
    coverSampleTrack: com.gdrivestream.audio.model.DriveItem? = null,
) {
    val palette = COVER_PALETTES[abs(title.hashCode()) % COVER_PALETTES.size]
    val border = if (isActive) GdsColors.Accent else Color.White.copy(alpha = 0.14f)
    val app = remember { runCatching { com.gdrivestream.audio.GdsApp.instance }.getOrNull() }
    val revMap = if (app != null) {
        val st by app.coverArt.revisions.collectAsState()
        st
    } else emptyMap()
    val rev = if (coverKey != null) revMap[coverKey] ?: 0 else 0

    val coverBitmap = produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = remember(coverKey, rev) {
            if (coverKey != null && app != null) {
                app.coverArt.getCachedCoverBytes(coverKey)?.let { decodeScaledBitmap(it) }
            } else null
        },
        key1 = coverKey,
        key2 = rev,
        key3 = title,
    ) {
        if (value == null && coverKey != null && app != null && title.isNotBlank()) {
            val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.coverArt.resolveCoverBytes(
                    key = coverKey,
                    title = title,
                    folderId = coverFolderId,
                    sampleTrack = coverSampleTrack,
                    lan = app.currentLan,
                    creds = app.currentCreds,
                    allowExternalLookup = app.currentUserPrefs.autoFetchCovers,
                )
            }
            if (bytes != null) {
                value = decodeScaledBitmap(bytes)
            }
        }
    }.value

    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .background(Brush.linearGradient(palette))
            .then(
                if (isActive) Modifier.border(1.5.dp, GdsColors.Accent, RoundedCornerShape(cornerRadius))
                else if (GdsColors.isAmoled) Modifier.border(0.75.dp, GdsColors.Border, RoundedCornerShape(cornerRadius))
                else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (coverBitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = coverBitmap,
                contentDescription = title,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = computeBookMonogram(title),
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = fontSize,
                letterSpacing = 0.5.sp,
            )
        }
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

private fun decodeScaledBitmap(bytes: ByteArray): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    var sample = 1
    while (opts.outWidth / sample > 512 || opts.outHeight / sample > 512) sample *= 2
    val dec = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec)?.asImageBitmap()
}.getOrNull()

@Composable
fun GoogleGIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.19f
        val pad = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val tl = Offset(pad, pad)
        // Red top-left arc
        drawArc(
            color = GdsColors.GoogleRed,
            startAngle = 200f,
            sweepAngle = 115f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Yellow left arc
        drawArc(
            color = GdsColors.GoogleYellow,
            startAngle = 135f,
            sweepAngle = 68f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Green bottom arc
        drawArc(
            color = GdsColors.GoogleGreen,
            startAngle = 42f,
            sweepAngle = 95f,
            useCenter = false,
            topLeft = tl,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Blue right arc
        drawArc(
            color = GdsColors.GoogleBlue,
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
            color = GdsColors.GoogleBlue,
            start = Offset(size.width * 0.50f, cy),
            end = Offset(size.width - pad, cy),
            strokeWidth = stroke,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
fun DropboxBrandIcon(modifier: Modifier = Modifier, tint: Color = Color(0xFF0061FF)) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val path = androidx.compose.ui.graphics.Path()
        // Top-left diamond
        path.moveTo(cx, h * 0.25f)
        path.lineTo(w * 0.14f, h * 0.08f)
        path.lineTo(w * 0.0f, h * 0.27f)
        path.lineTo(cx * 0.72f, h * 0.45f)
        path.close()
        // Top-right diamond
        path.moveTo(cx, h * 0.25f)
        path.lineTo(w * 0.86f, h * 0.08f)
        path.lineTo(w, h * 0.27f)
        path.lineTo(w - cx * 0.72f, h * 0.45f)
        path.close()
        // Bottom-left diamond
        path.moveTo(cx * 0.72f, h * 0.47f)
        path.lineTo(0f, h * 0.65f)
        path.lineTo(w * 0.24f, h * 0.82f)
        path.lineTo(cx, h * 0.64f)
        path.close()
        // Bottom-right diamond
        path.moveTo(w - cx * 0.72f, h * 0.47f)
        path.lineTo(w, h * 0.65f)
        path.lineTo(w * 0.76f, h * 0.82f)
        path.lineTo(cx, h * 0.64f)
        path.close()
        // Center bottom base diamond
        path.moveTo(cx, h * 0.70f)
        path.lineTo(w * 0.27f, h * 0.87f)
        path.lineTo(cx, h * 0.98f)
        path.lineTo(w * 0.73f, h * 0.87f)
        path.close()
        drawPath(path = path, color = tint)
    }
}

@Composable
fun OneDriveBrandIcon(modifier: Modifier = Modifier, tint: Color = Color(0xFF0078D4)) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val backCloud = androidx.compose.ui.graphics.Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(w * 0.14f, h * 0.24f, w * 0.66f, h * 0.76f))
            addOval(androidx.compose.ui.geometry.Rect(w * 0.44f, h * 0.34f, w * 0.90f, h * 0.80f))
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    left = w * 0.10f,
                    top = h * 0.48f,
                    right = w * 0.92f,
                    bottom = h * 0.82f,
                    radiusX = w * 0.18f,
                    radiusY = w * 0.18f,
                ),
            )
        }
        drawPath(backCloud, color = tint)
        val frontOverlay = androidx.compose.ui.graphics.Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(w * 0.04f, h * 0.44f, w * 0.48f, h * 0.84f))
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    left = w * 0.06f,
                    top = h * 0.56f,
                    right = w * 0.68f,
                    bottom = h * 0.84f,
                    radiusX = w * 0.16f,
                    radiusY = w * 0.16f,
                ),
            )
        }
        drawPath(frontOverlay, color = Color(0xFF28A8EA))
    }
}

@Composable
fun WebDavBrandIcon(modifier: Modifier = Modifier, tint: Color? = null) {
    val iconTint = tint ?: GdsColors.Accent
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = (w * 0.10f).coerceAtLeast(2f))
        // Stacked NAS / server trays
        drawRoundRect(
            color = iconTint,
            topLeft = androidx.compose.ui.geometry.Offset(w * 0.12f, h * 0.14f),
            size = androidx.compose.ui.geometry.Size(w * 0.76f, h * 0.30f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.10f, w * 0.10f),
            style = stroke,
        )
        drawRoundRect(
            color = iconTint,
            topLeft = androidx.compose.ui.geometry.Offset(w * 0.12f, h * 0.56f),
            size = androidx.compose.ui.geometry.Size(w * 0.76f, h * 0.30f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.10f, w * 0.10f),
            style = stroke,
        )
        drawCircle(color = iconTint, radius = w * 0.055f, center = androidx.compose.ui.geometry.Offset(w * 0.28f, h * 0.29f))
        drawCircle(color = iconTint, radius = w * 0.055f, center = androidx.compose.ui.geometry.Offset(w * 0.28f, h * 0.71f))
    }
}

@Composable
fun StatusBadge(
    text: String,
    textColor: Color = GdsColors.TextMuted,
    bgColor: Color = GdsColors.CardAlt,
    borderColor: Color? = null,
) {
    val effectiveBorder = borderColor ?: if (GdsColors.isAmoled) GdsColors.Border else null
    Box(
        modifier = Modifier
            .background(bgColor, RoundedCornerShape(7.dp))
            .then(if (effectiveBorder != null) Modifier.border(0.75.dp, effectiveBorder, RoundedCornerShape(7.dp)) else Modifier)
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
fun OfflineBadge(text: String = "Offline ✓") {
    StatusBadge(
        text = text,
        textColor = GdsColors.BlueBadgeText,
        bgColor = GdsColors.OfflineBadgeBg,
        borderColor = GdsColors.OfflineBadgeBorder,
    )
}

@Composable
fun QueueBadge(text: String = "Queued") {
    StatusBadge(
        text = text,
        textColor = GdsColors.QueueBadgeText,
        bgColor = GdsColors.QueueBadgeBg,
        borderColor = GdsColors.QueueBadgeBorder,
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

/**
 * Snackbar payload that carries severity, so [GdsSnackbarHost] can colour
 * success and error messages differently while still using M3 semantics.
 */
class GdsSnackbarVisuals(
    override val message: String,
    val isError: Boolean = false,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Short,
) : SnackbarVisuals

/** M3 Snackbar host used for all transient status messages. */
/**
 * Extracts a vivid ambient tint color from cover art bytes (downsampled cleanly without extra deps),
 * falling back to a warm palette accent derived deterministically from [fallbackTitle].
 */
fun extractAmbientColor(bytes: ByteArray?, fallbackTitle: String): Color {
    if (bytes != null && bytes.isNotEmpty()) {
        val sample = runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val maxDim = kotlin.math.max(opts.outWidth, opts.outHeight)
            val sampleSize = if (maxDim > 48) (maxDim / 24).coerceAtLeast(1) else 1
            val decodeOpts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: return@runCatching null
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var wSum = 0L
            val w = bmp.width
            val h = bmp.height
            val stepX = (w / 10).coerceAtLeast(1)
            val stepY = (h / 10).coerceAtLeast(1)
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val px = bmp.getPixel(x, y)
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val maxC = kotlin.math.max(r, kotlin.math.max(g, b))
                    val minC = kotlin.math.min(r, kotlin.math.min(g, b))
                    val satWeight = 1 + (maxC - minC) * 2
                    rSum += r * satWeight
                    gSum += g * satWeight
                    bSum += b * satWeight
                    wSum += satWeight
                    x += stepX
                }
                y += stepY
            }
            bmp.recycle()
            if (wSum <= 0L) null
            else Color(
                red = ((rSum / wSum).coerceIn(28L, 235L)).toInt(),
                green = ((gSum / wSum).coerceIn(28L, 235L)).toInt(),
                blue = ((bSum / wSum).coerceIn(28L, 235L)).toInt(),
            )
        }.getOrNull()
        if (sample != null) return sample
    }
    val hash = fallbackTitle.lowercase().hashCode()
    val palette = GdsColors.CoverPalettes[kotlin.math.abs(hash) % GdsColors.CoverPalettes.size]
    return palette.last()
}

/**
 * Compact header status indicator showing an interactive dot + short label in place of wide multi-word pills.
 */
@Composable
fun CompactConnectionDot(
    lan: LanConfig?,
    creds: DriveCreds?,
    onClick: () -> Unit,
) {
    val hasLan = lan != null && lan.baseUrl.isNotBlank()
    val hasCloud = creds != null
    val provShort = creds?.providerDisplayName()?.let { if (it == "Google Drive") "Drive" else it } ?: "Cloud"
    val dotColor = when {
        hasLan && hasCloud -> GdsColors.Green
        hasLan || hasCloud -> GdsColors.Green
        else -> GdsColors.StreakAmber
    }
    val shortLabel = when {
        hasLan && hasCloud -> "Kindle + $provShort"
        hasLan -> "Kindle LAN"
        hasCloud -> provShort
        else -> "Local"
    }
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = Modifier.pressDetent(interactionSource, pressedScale = 0.94f),
        shape = RoundedCornerShape(999.dp),
        color = GdsColors.CardAlt,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape),
            )
            Text(
                text = shortLabel,
                color = GdsColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun GdsSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        val isError = (data.visuals as? GdsSnackbarVisuals)?.isError == true
        Snackbar(
            snackbarData = data,
            shape = RoundedCornerShape(12.dp),
            containerColor = if (isError) GdsColors.DangerBg else GdsColors.Card,
            contentColor = if (isError) GdsColors.DangerText else GdsColors.TextPrimary,
            actionColor = GdsColors.Accent,
            dismissActionContentColor = if (isError) GdsColors.DangerText else GdsColors.TextMuted,
        )
    }
}

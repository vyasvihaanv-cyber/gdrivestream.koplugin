package com.gdrivestream.audio.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.model.EbookHighlight
import com.gdrivestream.audio.model.EbookProgressRecord
import java.io.File
import java.io.FileOutputStream

/**
 * Full-screen highlights and notes reader dialog for a synced KOReader ebook,
 * featuring chapter grouping, search, Markdown export, and PNG Quote Card sharing.
 */
@Composable
fun HighlightsSheet(
    book: EbookProgressRecord,
    inQueue: Boolean,
    onToggleQueue: () -> Unit,
    onExportMarkdown: () -> String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val coverKey = "ebook_${book.fileId}"
    val coverRevs by GdsApp.instance.coverArt.revisions.collectAsState()
    val coverBytes = remember(coverKey, coverRevs[coverKey]) {
        GdsApp.instance.coverArt.getCachedCoverBytes(coverKey)
            ?: GdsApp.instance.coverArt.getCachedCoverBytes(book.fileId)
    }
    val cleanTitle = remember(book.fileName) {
        book.fileName.replace(Regex("\\.[A-Za-z0-9]{2,5}$"), "")
    }
    val ambientColor = remember(coverBytes, cleanTitle) {
        extractAmbientColor(coverBytes, cleanTitle)
    }
    var searchQuery by remember(book.fileId) { mutableStateOf("") }

    val filteredHighlights = remember(book.highlights, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) book.highlights
        else book.highlights.filter { hl ->
            hl.text.lowercase().contains(q) ||
                hl.note.lowercase().contains(q) ||
                hl.chapter.lowercase().contains(q)
        }
    }
    val grouped = remember(filteredHighlights) {
        filteredHighlights.groupBy { it.chapter.trim().ifBlank { "General Notes" } }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
            color = GdsColors.Bg,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header bar
                Surface(
                    color = GdsColors.SurfaceElevated,
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = GdsColors.TextPrimary,
                                )
                            }
                            BookCoverArt(
                                title = cleanTitle,
                                size = 44.dp,
                                cornerRadius = 8.dp,
                                fontSize = 14.sp,
                                coverKey = coverKey,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cleanTitle,
                                    color = GdsColors.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val pct = book.percentFinished.toInt().coerceIn(0, 100)
                                val hlCount = maxOf(book.annotationCount, book.highlights.size)
                                val meta = buildString {
                                    if (book.ext.isNotBlank()) append(book.ext.uppercase()).append(" · ")
                                    append(if (book.status == "complete" || pct >= 98) "Finished" else "$pct%")
                                    if (book.lastPage > 0) append(" · p.${book.lastPage}")
                                    append(" · $hlCount note(s)")
                                }
                                Text(
                                    text = meta,
                                    color = GdsColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = onToggleQueue,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (inQueue) Icons.Default.BookmarkAdded else Icons.Default.BookmarkBorder,
                                    contentDescription = if (inQueue) "Remove from Read Queue" else "Add to Read Queue",
                                    tint = if (inQueue) GdsColors.StreakGold else GdsColors.TextMuted,
                                )
                            }
                            if (book.highlights.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        val md = onExportMarkdown()
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, "$cleanTitle — Highlights")
                                            putExtra(Intent.EXTRA_TEXT, md)
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Export Highlights (.md)"))
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Description,
                                        contentDescription = "Export Markdown notes",
                                        tint = GdsColors.Accent,
                                    )
                                }
                            }
                        }
                        if (book.percentFinished > 0.0) {
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (book.percentFinished / 100.0).toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = ambientColor,
                                trackColor = GdsColors.CardAlt,
                            )
                        }
                    }
                }

                // Search bar
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search quotes, chapters, notes…", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = GdsColors.Accent,
                        unfocusedBorderColor = GdsColors.Border,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )

                // Highlights list
                if (filteredHighlights.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (book.highlights.isEmpty()) {
                                "No highlights or notes synced for this book yet.\nHighlight passages in KOReader and tap Pull Sync."
                            } else {
                                "No highlights match \"$searchQuery\"."
                            },
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        grouped.forEach { (chapterName, chapterHighlights) ->
                            item(key = "hdr_$chapterName") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = chapterName,
                                        color = GdsColors.Accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${chapterHighlights.size}",
                                        color = GdsColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            items(chapterHighlights) { hl ->
                                QuoteCalloutCard(
                                    hl = hl,
                                    accentColor = ambientColor,
                                    bookTitle = cleanTitle,
                                    onShareQuoteCard = {
                                        shareQuoteCardPng(
                                            context = context,
                                            bookTitle = cleanTitle,
                                            hl = hl,
                                            accentColor = ambientColor,
                                        )
                                    },
                                )
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteCalloutCard(
    hl: EbookHighlight,
    accentColor: Color,
    bookTitle: String,
    onShareQuoteCard: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GdsColors.Card,
        border = BorderStroke(1.dp, GdsColors.Border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(accentColor),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val loc = buildString {
                        append(if (hl.page > 0) "Page ${hl.page}" else hl.kind.replaceFirstChar { it.uppercase() })
                        if (hl.chapter.isNotBlank()) append(" · ${hl.chapter}")
                    }
                    StatusBadge(
                        text = loc,
                        textColor = GdsColors.BlueBadgeText,
                        bgColor = GdsColors.BlueBadgeBg,
                        borderColor = GdsColors.BlueBadgeBorder,
                    )
                    if (hl.text.isNotBlank() || hl.note.isNotBlank()) {
                        OutlinedButton(
                            onClick = onShareQuoteCard,
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, GdsColors.BorderBright),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "Share Quote Card image for $bookTitle",
                                modifier = Modifier.size(14.dp),
                                tint = GdsColors.Accent,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "Quote Card",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = GdsColors.TextPrimary,
                            )
                        }
                    }
                }
                if (hl.text.isNotBlank()) {
                    Text(
                        text = "“${hl.text.trim()}”",
                        color = GdsColors.TextPrimary,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                }
                if (hl.note.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = GdsColors.AccentSoft,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Note: ${hl.note.trim()}",
                            color = GdsColors.TextPrimary,
                            fontSize = 12.sp,
                            fontStyle = FontStyle.Italic,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun shareQuoteCardPng(
    context: Context,
    bookTitle: String,
    hl: EbookHighlight,
    accentColor: Color,
) {
    runCatching {
        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val accentArgb = accentColor.toArgb()
        val topArgb = blendArgb(0xFF0E1420.toInt(), accentArgb, 0.34f)
        val bottomArgb = 0xFF0A0D14.toInt()
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(topArgb, bottomArgb),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Card container
        val cardRect = RectF(72f, 96f, width - 72f, height - 96f)
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6141A26.toInt()
        }
        canvas.drawRoundRect(cardRect, 42f, 42f, cardPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = blendArgb(0xFF283142.toInt(), accentArgb, 0.45f)
        }
        canvas.drawRoundRect(cardRect, 42f, 42f, borderPaint)

        // Accent vertical bar inside card
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
        canvas.drawRoundRect(RectF(128f, 220f, 142f, height - 290f), 7f, 7f, barPaint)

        // Opening quote mark
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blendArgb(0xFFFFFFFF.toInt(), accentArgb, 0.65f)
            textSize = 132f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        canvas.drawText("“", 124f, 200f, glyphPaint)

        // Main quote text
        val quoteBody = hl.text.trim().ifBlank { hl.note.trim() }
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF3F5F9.toInt()
            textSize = when {
                quoteBody.length > 420 -> 34f
                quoteBody.length > 240 -> 40f
                else -> 46f
            }
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val textWidth = width - 290
        val quoteLayout = StaticLayout.Builder.obtain(quoteBody, 0, quoteBody.length, textPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(10f, 1.18f)
            .setMaxLines(14)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(178f, 232f)
        quoteLayout.draw(canvas)
        canvas.restore()

        // Optional note below quote
        if (hl.text.isNotBlank() && hl.note.isNotBlank()) {
            val noteText = "Note: ${hl.note.trim()}"
            val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFBAC4D9.toInt()
                textSize = 30f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
            }
            val noteLayout = StaticLayout.Builder.obtain(noteText, 0, noteText.length, notePaint, textWidth)
                .setMaxLines(3)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build()
            val noteY = (232f + quoteLayout.height + 36f).coerceAtMost(height - 360f)
            canvas.save()
            canvas.translate(178f, noteY)
            noteLayout.draw(canvas)
            canvas.restore()
        }

        // Footer divider & book attribution
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF3F5F9.toInt()
            textSize = 34f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF96A0B5.toInt()
            textSize = 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val safeTitle = if (bookTitle.length > 42) bookTitle.take(39) + "…" else bookTitle
        canvas.drawText(safeTitle, 132f, height - 196f, footerPaint)
        val meta = buildString {
            if (hl.chapter.isNotBlank()) append(hl.chapter.take(34)).append(" · ")
            if (hl.page > 0) append("Page ${hl.page} · ")
            append("GDriveStream")
        }
        canvas.drawText(meta, 132f, height - 148f, subPaint)

        val dir = File(context.cacheDir, "quote_cards").apply { mkdirs() }
        val file = File(dir, "quote_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        bitmap.recycle()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "$bookTitle — Quote")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, "Share Quote Card"))
    }
}

private fun blendArgb(base: Int, overlay: Int, ratio: Float): Int {
    val inv = 1f - ratio
    val a = ((base ushr 24) and 0xFF)
    val r = (((base ushr 16) and 0xFF) * inv + ((overlay ushr 16) and 0xFF) * ratio).toInt().coerceIn(0, 255)
    val g = (((base ushr 8) and 0xFF) * inv + ((overlay ushr 8) and 0xFF) * ratio).toInt().coerceIn(0, 255)
    val b = ((base and 0xFF) * inv + (overlay and 0xFF) * ratio).toInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.EbookProgressRecord
import com.gdrivestream.audio.model.ReadingQueueItem

enum class BooksFilter(val label: String) {
    ALL("All Books"),
    QUEUE("Queue"),
    NOTES("Notes"),
}

/**
 * Top-level Books & Notes workspace tab showcasing synced Kindle ebooks,
 * Reading Queue bookmarks, and rich highlight/quote viewers.
 */
@Composable
fun BooksScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
) {
    var filter by rememberSaveable { mutableStateOf(BooksFilter.ALL) }
    var selectedBook by remember { mutableStateOf<EbookProgressRecord?>(null) }

    val sortedBooks = remember(ui.readingBooks) {
        ui.readingBooks.sortedByDescending { it.updatedAt }
    }
    val booksWithNotes = remember(sortedBooks) {
        sortedBooks.filter { it.highlights.isNotEmpty() || it.annotationCount > 0 }
    }
    val totalHighlights = remember(sortedBooks) {
        sortedBooks.sumOf { maxOf(it.annotationCount, it.highlights.size) }
    }
    val sortedQueue = remember(ui.readingQueue) {
        ui.readingQueue.sortedByDescending { it.updatedAt }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Overview header card
        item {
            GdsCard(
                containerColor = GdsColors.SurfaceElevated,
                borderColor = GdsColors.BorderBright,
                contentPadding = 14.dp,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = GdsColors.AccentSoft,
                            border = BorderStroke(1.dp, GdsColors.BorderBright),
                            modifier = Modifier.size(44.dp),
                        ) {
                            androidx.compose.foundation.layout.Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                    contentDescription = null,
                                    tint = GdsColors.Accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "Kindle Books & Notes",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = GdsColors.TextPrimary,
                            )
                            Text(
                                text = "${sortedBooks.size} synced · $totalHighlights highlight(s) · ${sortedQueue.size} queued",
                                fontSize = 12.sp,
                                color = GdsColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { vm.syncAll(interactive = true) },
                        enabled = !ui.isSyncing,
                        modifier = Modifier.defaultMinSize(minHeight = 42.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.BorderBright),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        if (ui.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = GdsColors.Accent,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = "Pull latest Kindle books and notes",
                                tint = GdsColors.Accent,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        Text("Sync", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                    }
                }
            }
        }

        // Filter row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BooksFilter.entries.forEach { tab ->
                    val count = when (tab) {
                        BooksFilter.ALL -> sortedBooks.size
                        BooksFilter.QUEUE -> sortedQueue.size
                        BooksFilter.NOTES -> booksWithNotes.size
                    }
                    val selected = filter == tab
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { filter = tab },
                    ) {
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${tab.label} ($count)",
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (selected) Color.White else GdsColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        when (filter) {
            BooksFilter.QUEUE -> {
                if (sortedQueue.isEmpty()) {
                    item {
                        BooksEmptyCard(
                            title = "Read Queue is empty",
                            subtitle = "Bookmark ebooks from your cloud library or All Books tab to pin them to your Kindle Read Queue.",
                            onBrowseLibrary = { vm.selectTab(MainTab.LIBRARY) },
                        )
                    }
                } else {
                    items(sortedQueue, key = { it.id }) { q ->
                        val linkedBook = remember(q.id, sortedBooks) {
                            sortedBooks.firstOrNull { it.fileId == q.id }
                        }
                        QueueBookCard(
                            item = q,
                            linkedBook = linkedBook,
                            onOpenNotes = { linkedBook?.let { selectedBook = it } },
                            onToggleQueue = {
                                vm.toggleReadingQueue(
                                    id = q.id,
                                    title = q.title,
                                    kind = q.kind,
                                    ext = q.ext,
                                )
                            },
                        )
                    }
                }
            }

            BooksFilter.ALL, BooksFilter.NOTES -> {
                val visibleBooks = if (filter == BooksFilter.NOTES) booksWithNotes else sortedBooks
                if (visibleBooks.isEmpty()) {
                    item {
                        BooksEmptyCard(
                            title = if (filter == BooksFilter.NOTES) "No highlights or notes yet" else "No synced Kindle books yet",
                            subtitle = if (filter == BooksFilter.NOTES) {
                                "Highlight passages or add notes in KOReader on your Kindle, then tap Sync to review and share quote cards."
                            } else {
                                "Open ebooks in KOReader via GDriveStream on your Kindle and tap Sync to track reading progress & highlights here."
                            },
                            onBrowseLibrary = { vm.selectTab(MainTab.LIBRARY) },
                        )
                    }
                } else {
                    items(visibleBooks, key = { it.fileId }) { book ->
                        val inQueue = ui.queuedIds.contains(book.fileId) || book.inQueue
                        SyncedEbookCard(
                            book = book,
                            inQueue = inQueue,
                            onOpenNotes = { selectedBook = book },
                            onToggleQueue = {
                                vm.toggleReadingQueue(
                                    id = book.fileId,
                                    title = book.fileName,
                                    kind = "ebook",
                                    ext = book.ext,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    selectedBook?.let { activeBook ->
        HighlightsSheet(
            book = activeBook,
            inQueue = ui.queuedIds.contains(activeBook.fileId) || activeBook.inQueue,
            onToggleQueue = {
                vm.toggleReadingQueue(
                    id = activeBook.fileId,
                    title = activeBook.fileName,
                    kind = "ebook",
                    ext = activeBook.ext,
                )
            },
            onExportMarkdown = { vm.buildEbookHighlightsMarkdown(activeBook) },
            onDismiss = { selectedBook = null },
        )
    }
}

@Composable
private fun SyncedEbookCard(
    book: EbookProgressRecord,
    inQueue: Boolean,
    onOpenNotes: () -> Unit,
    onToggleQueue: () -> Unit,
) {
    val cleanTitle = remember(book.fileName) {
        book.fileName.replace(Regex("\\.[A-Za-z0-9]{2,5}$"), "")
    }
    val pct = book.percentFinished.toInt().coerceIn(0, 100)
    val isFinished = book.status == "complete" || pct >= 98
    val hlCount = maxOf(book.annotationCount, book.highlights.size)

    GdsCard(
        contentPadding = 12.dp,
        modifier = Modifier.clickable(onClick = onOpenNotes),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BookCoverArt(
                title = cleanTitle,
                size = 56.dp,
                cornerRadius = 10.dp,
                fontSize = 16.sp,
                coverKey = "ebook_${book.fileId}",
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = cleanTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = GdsColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (book.ext.isNotBlank()) {
                        StatusBadge(
                            text = book.ext.uppercase(),
                            textColor = GdsColors.BlueBadgeText,
                            bgColor = GdsColors.BlueBadgeBg,
                            borderColor = GdsColors.BlueBadgeBorder,
                        )
                    }
                    if (isFinished) {
                        DoneBadge()
                    } else {
                        Text(
                            text = buildString {
                                append("$pct%")
                                if (book.lastPage > 0) append(" · p.${book.lastPage}")
                            },
                            fontSize = 11.sp,
                            color = GdsColors.TextMuted,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (hlCount > 0) {
                        StatusBadge(
                            text = "$hlCount notes",
                            textColor = GdsColors.GreenText,
                            bgColor = GdsColors.GreenBg,
                            borderColor = GdsColors.GreenBorder,
                        )
                    }
                }
                if (pct > 0 && !isFinished) {
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = GdsColors.Accent,
                        trackColor = GdsColors.CardAlt,
                    )
                }
                if (book.highlights.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.FormatQuote,
                            contentDescription = null,
                            tint = GdsColors.Accent,
                            modifier = Modifier.size(13.dp),
                        )
                        val snippet = book.highlights.first().text.ifBlank { book.highlights.first().note }
                        Text(
                            text = snippet.trim(),
                            fontSize = 11.sp,
                            color = GdsColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            IconButton(
                onClick = onToggleQueue,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (inQueue) Icons.Default.BookmarkAdded else Icons.Default.BookmarkBorder,
                    contentDescription = if (inQueue) "Remove $cleanTitle from Read Queue" else "Add $cleanTitle to Read Queue",
                    tint = if (inQueue) GdsColors.StreakGold else GdsColors.TextMuted,
                )
            }
        }
    }
}

@Composable
private fun QueueBookCard(
    item: ReadingQueueItem,
    linkedBook: EbookProgressRecord?,
    onOpenNotes: () -> Unit,
    onToggleQueue: () -> Unit,
) {
    val cleanTitle = remember(item.title) {
        item.title.ifBlank { item.id }.replace(Regex("\\.[A-Za-z0-9]{2,5}$"), "")
    }
    GdsCard(
        contentPadding = 12.dp,
        modifier = if (linkedBook != null) Modifier.clickable(onClick = onOpenNotes) else Modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BookCoverArt(
                title = cleanTitle,
                size = 50.dp,
                cornerRadius = 8.dp,
                fontSize = 15.sp,
                coverKey = item.id,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = cleanTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = GdsColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QueueBadge()
                    if (item.ext.isNotBlank()) {
                        StatusBadge(
                            text = item.ext.uppercase(),
                            textColor = GdsColors.BlueBadgeText,
                            bgColor = GdsColors.BlueBadgeBg,
                            borderColor = GdsColors.BlueBadgeBorder,
                        )
                    }
                    if (linkedBook != null) {
                        val hlCount = maxOf(linkedBook.annotationCount, linkedBook.highlights.size)
                        if (hlCount > 0) {
                            Text(
                                text = "$hlCount note(s)",
                                fontSize = 11.sp,
                                color = GdsColors.Accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = onToggleQueue,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.BookmarkAdded,
                    contentDescription = "Remove $cleanTitle from Read Queue",
                    tint = GdsColors.StreakGold,
                )
            }
        }
    }
}

@Composable
private fun BooksEmptyCard(
    title: String,
    subtitle: String,
    onBrowseLibrary: () -> Unit,
) {
    GdsCard(contentPadding = 16.dp) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, fontSize = 12.sp, color = GdsColors.TextMuted, lineHeight = 18.sp)
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onBrowseLibrary,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Browse Cloud Library", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.TextStyle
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
 * Top-level Books & Notes tab showcasing synced Kindle ebooks with 2:3 book covers,
 * Reading Queue items, and concise single-line progress & note summaries.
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
        contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Editorial summary strip (no double-boxed icon frame)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Kindle Books & Notes",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = GdsColors.TextPrimary,
                    )
                    Text(
                        text = "${sortedBooks.size} synced · $totalHighlights highlight(s) · ${sortedQueue.size} queued",
                        fontSize = 12.sp,
                        color = GdsColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
                Surface(
                    onClick = { if (!ui.isSyncing) vm.syncAll(interactive = true) },
                    shape = RoundedCornerShape(10.dp),
                    color = GdsColors.CardAlt,
                    modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                        Text("Sync", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                    }
                }
            }
        }

        // Borderless segmented filter tray
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                                .defaultMinSize(minHeight = 40.dp),
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { filter = tab },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${tab.label} ($count)",
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) Color.White else GdsColors.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                            }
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
                            subtitle = "Bookmark ebooks from your library or All Books list to send them to your Kindle queue.",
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
                                "Highlight passages in KOReader on your Kindle and tap Sync to view notes and quote cards."
                            } else {
                                "Open ebooks via GDriveStream on your Kindle and tap Sync to track progress and notes here."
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
    val interact = remember { MutableInteractionSource() }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GdsColors.Card,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
        onClick = onOpenNotes,
        interactionSource = interact,
        modifier = Modifier
            .fillMaxWidth()
            .pressDetent(interact, pressedScale = 0.985f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BookCoverArt(
                title = cleanTitle,
                width = 48.dp,
                height = 70.dp,
                cornerRadius = 7.dp,
                fontSize = 15.sp,
                coverKey = "ebook_${book.fileId}",
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = cleanTitle,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = GdsColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    if (book.ext.isNotBlank()) append(book.ext.uppercase()).append(" · ")
                    append(if (isFinished) "Finished" else "$pct%")
                    if (book.lastPage > 0) append(" · p.${book.lastPage}")
                    if (hlCount > 0) append(" · $hlCount notes")
                }
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    color = if (isFinished) GdsColors.GreenText else GdsColors.TextMuted,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                if (pct > 0 && !isFinished) {
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(3.dp)),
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
    val interact = remember { MutableInteractionSource() }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GdsColors.Card,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
        onClick = { if (linkedBook != null) onOpenNotes() },
        enabled = linkedBook != null,
        interactionSource = interact,
        modifier = Modifier
            .fillMaxWidth()
            .pressDetent(interact, pressedScale = 0.985f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BookCoverArt(
                title = cleanTitle,
                width = 44.dp,
                height = 64.dp,
                cornerRadius = 6.dp,
                fontSize = 14.sp,
                coverKey = item.id,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = cleanTitle,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = GdsColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    append("Read Queue")
                    if (item.ext.isNotBlank()) append(" · ${item.ext.uppercase()}")
                    val hlCount = linkedBook?.let { maxOf(it.annotationCount, it.highlights.size) } ?: 0
                    if (hlCount > 0) append(" · $hlCount notes")
                }
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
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
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = GdsColors.TextPrimary)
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
            Text("Browse Cloud Library", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }
}

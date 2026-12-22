package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.CoverArtManager
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.model.EbookProgressRecord
import java.util.Locale

private enum class ContinueShelfFilter(val label: String) {
    ALL("All"),
    OFFLINE("Offline"),
    EBOOKS("Kindle Books"),
    QUEUE("Queue"),
}

@Composable
fun ContinueScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onScanQr: () -> Unit,
    onPickLocalAudio: () -> Unit,
    onOpenStats: () -> Unit,
) {
    val scroll = rememberScrollState()
    val stats = ui.listeningStats
    var shelfFilter by remember { mutableStateOf(ContinueShelfFilter.ALL) }
    var inspectingBook by remember { mutableStateOf<EbookProgressRecord?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Active Offline Download Progress Banner
        ui.offlineState.activeDownload?.let { dl ->
            GdsCard(borderColor = GdsColors.Accent, containerColor = GdsColors.DownloadBg, contentPadding = 12.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Downloading: ${dl.title}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = GdsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Track ${dl.completedTracks + 1}/${dl.totalTracks}: ${dl.currentTrackName}", fontSize = 11.sp, color = GdsColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconButton(onClick = { vm.cancelOfflineDownload(dl.key) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel download", tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                val overall = ((dl.completedTracks + dl.currentTrackFraction) / dl.totalTracks.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { overall },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                    color = GdsColors.Accent,
                    trackColor = GdsColors.CardAlt,
                )
            }
        }

        // Compact Streak & Daily Goal Banner
        GdsCard(
            contentPadding = 12.dp,
            borderColor = if (stats.goalMetToday) GdsColors.GreenBorder else GdsColors.Border,
            modifier = Modifier.clickable { onOpenStats() },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.LocalFireDepartment,
                        contentDescription = null,
                        tint = if (stats.currentStreakDays > 0) GdsColors.StreakAmber else GdsColors.TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (stats.currentStreakDays > 0) "${stats.currentStreakDays}-day listening streak"
                            else "Start your listening streak",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = GdsColors.TextPrimary,
                        )
                        val goalTxt = if (stats.goalMetToday) {
                            "Daily goal met! ${stats.todayMinutes}m today · ${ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds)} total"
                        } else {
                            "Today: ${stats.todayMinutes} / ${stats.dailyGoalMinutes} min · ${ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds)} total"
                        }
                        Text(text = goalTxt, fontSize = 11.sp, color = GdsColors.TextMuted)
                    }
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = "Open stats",
                    tint = GdsColors.TextMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { stats.goalProgress },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                color = if (stats.goalMetToday) GdsColors.Green else GdsColors.Accent,
                trackColor = GdsColors.CardAlt,
            )
        }

        ui.kindleLive?.let { kl ->
            GdsCard(borderColor = GdsColors.Accent, containerColor = GdsColors.LiveKindleBg) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(GdsColors.Green),
                        )
                        StatusBadge(
                            text = "LIVE ON KINDLE",
                            textColor = GdsColors.GreenText,
                            bgColor = GdsColors.GreenBg,
                            borderColor = GdsColors.GreenBorder,
                        )
                        if (kotlin.math.abs(kl.speed - 1.0) >= 0.01) {
                            StatusBadge(text = "%.2f×".format(Locale.US, kl.speed))
                        }
                    }
                    Text(
                        text = NaturalSort.formatClock(kl.posSeconds),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GdsColors.Accent,
                    )
                }

                Spacer(Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    BookCoverArt(
                        title = kl.title.ifBlank { kl.trackName },
                        size = 54.dp,
                        coverKey = kl.key,
                        coverFolderId = kl.folderId,
                        coverSampleTrack = kl.tracks.firstOrNull(),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = kl.title.ifBlank { kl.trackName },
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = GdsColors.TextPrimary,
                        )
                        Text(
                            text = "Track ${kl.trackIndex}/${kl.trackCount} · ${kl.trackName}",
                            fontSize = 12.sp,
                            color = GdsColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (kl.durationSeconds != null && kl.durationSeconds > 0L) {
                    val progress = (kl.posSeconds.toFloat() / kl.durationSeconds.toFloat()).coerceIn(0f, 1f)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                        color = GdsColors.Accent,
                        trackColor = GdsColors.CardAlt,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { vm.takeOverFromKindle() },
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Take Over on Phone", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Shelf Header + Sync button
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Your Shelf",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = GdsColors.TextPrimary,
                )
                if (ui.lastSyncAtMillis > 0L) {
                    Text(
                        text = ui.syncStatusText,
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            OutlinedButton(
                onClick = { vm.syncAll(interactive = true) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.Sync, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text("Pull Latest", fontSize = 12.sp, color = GdsColors.TextPrimary)
            }
        }

        // Segmented Shelf Filter Bar (All / Offline / Books / Queue)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ContinueShelfFilter.entries.forEach { tab ->
                val count = when (tab) {
                    ContinueShelfFilter.ALL -> ui.recentBooks.size
                    ContinueShelfFilter.OFFLINE -> ui.offlineState.books.size
                    ContinueShelfFilter.EBOOKS -> ui.readingBooks.size
                    ContinueShelfFilter.QUEUE -> ui.readingQueue.size
                }
                val selected = shelfFilter == tab
                val shortName = if (tab == ContinueShelfFilter.EBOOKS) "Books" else tab.label
                Surface(
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                    border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                    onClick = { shelfFilter = tab },
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (count > 0 && tab != ContinueShelfFilter.ALL) "$shortName ($count)" else shortName,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }

        when (shelfFilter) {
            ContinueShelfFilter.ALL -> {
                if (ui.recentBooks.isEmpty() && ui.offlineState.books.isEmpty()) {
                    GdsCard {
                        Text(
                            text = "Your shelf is ready",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = GdsColors.TextPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        val provLabel = ui.creds?.providerDisplayName() ?: "cloud"
                        Text(
                            text = "Pick an audiobook from your $provLabel library, or link your Kindle to sync audiobooks, ebooks & highlights automatically.",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { vm.selectTab(MainTab.LIBRARY) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Browse ${ui.creds?.providerDisplayName() ?: "Cloud"} Library",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onScanQr,
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GdsColors.Border),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Link Kindle", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onPickLocalAudio,
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GdsColors.Border),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Local File", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                } else {
                    ui.recentBooks.forEach { rec ->
                        val isDone = ui.finishedIds.contains(rec.key)
                        val isLoadedNow = ui.activeKey == rec.key && ui.playlist.isNotEmpty()
                        val titleText = rec.title.ifBlank { rec.trackName }
                        val isOffline = ui.offlineState.books.containsKey(rec.key)
                        val isDl = ui.offlineState.activeDownload?.key == rec.key
                        val progress = if (rec.durationSeconds != null && rec.durationSeconds > 0L) {
                            (rec.posSeconds.toFloat() / rec.durationSeconds.toFloat()).coerceIn(0f, 1f)
                        } else null
                        val pctLabel = progress?.let { "${Math.round(it * 100)}%" }
                        val remainingLabel = rec.durationSeconds?.takeIf { it > rec.posSeconds }
                            ?.let { NaturalSort.formatClock(it - rec.posSeconds) + " left in track" }
                        val lastPlayed = NaturalSort.relativeTime(rec.updatedAt)

                        GdsCard(
                            borderColor = if (isLoadedNow) GdsColors.Accent else GdsColors.Border,
                            containerColor = if (isLoadedNow) GdsColors.ActiveCardBg else GdsColors.Card,
                            modifier = Modifier.clickable {
                                if (isLoadedNow) vm.selectTab(MainTab.PLAYER) else vm.resumeRecent(rec)
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BookCoverArt(
                                    title = titleText,
                                    size = 54.dp,
                                    isActive = isLoadedNow && ui.isPlaying,
                                    coverKey = rec.key,
                                    coverFolderId = rec.folderId,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = titleText,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GdsColors.TextPrimary,
                                    )
                                    val timeMeta = buildString {
                                        append("Track ${rec.trackIndex}/${rec.trackCount}")
                                        append(" · ${NaturalSort.formatClock(rec.posSeconds)}")
                                        if (rec.durationSeconds != null && rec.durationSeconds > 0L) {
                                            append(" / ${NaturalSort.formatClock(rec.durationSeconds)}")
                                        }
                                        if (remainingLabel != null) append(" · $remainingLabel")
                                        if (lastPlayed.isNotBlank()) append(" · $lastPlayed")
                                    }
                                    Text(
                                        text = timeMeta,
                                        fontSize = 12.sp,
                                        color = GdsColors.TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (rec.device.isNotBlank()) DeviceBadge(rec.device)
                                        if (isOffline) OfflineBadge()
                                        if (ui.queuedIds.contains(rec.key)) QueueBadge()
                                        if (kotlin.math.abs(rec.speed - 1.0) >= 0.01) {
                                            StatusBadge(text = "%.2f×".format(Locale.US, rec.speed))
                                        }
                                        if (!isDone && pctLabel != null) {
                                            StatusBadge(
                                                text = pctLabel,
                                                textColor = GdsColors.BlueBadgeText,
                                                bgColor = GdsColors.BlueBadgeBg,
                                                borderColor = GdsColors.BlueBadgeBorder,
                                            )
                                        }
                                        if (isDone) DoneBadge()
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (isDl) vm.cancelOfflineDownload(rec.key)
                                        else if (isOffline) vm.removeOfflineBook(rec.key)
                                        else vm.downloadRecentBook(rec)
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isDl -> Icons.Default.Close
                                            isOffline -> Icons.Default.CheckCircle
                                            else -> Icons.Default.Download
                                        },
                                        contentDescription = when {
                                            isDl -> "Cancel offline download"
                                            isOffline -> "Remove offline download"
                                            else -> "Download offline"
                                        },
                                        tint = if (isOffline) GdsColors.BlueBadgeText else GdsColors.TextMuted,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            if (isLoadedNow) vm.togglePlayPause() else vm.resumeRecent(rec)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(if (isLoadedNow) GdsColors.Accent else GdsColors.CardAlt),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = if (isLoadedNow) "Play or pause $titleText" else "Resume $titleText",
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }

                            if (progress != null) {
                                Spacer(Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                                    color = if (isDone) GdsColors.Green else GdsColors.Accent,
                                    trackColor = GdsColors.CardAlt,
                                )
                            }
                        }
                    }

                    // Compact summary card if Kindle Books or Queue items exist
                    if (ui.readingBooks.isNotEmpty() || ui.readingQueue.isNotEmpty()) {
                        val totalHl = ui.readingBooks.sumOf { maxOf(it.annotationCount, it.highlights.size) }
                        GdsCard(
                            contentPadding = 12.dp,
                            modifier = Modifier.clickable {
                                shelfFilter = if (ui.readingBooks.isNotEmpty()) ContinueShelfFilter.EBOOKS else ContinueShelfFilter.QUEUE
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.MenuBook, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(20.dp))
                                    Column {
                                        Text("Kindle Ebooks & Highlights", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = GdsColors.TextPrimary)
                                        Text(
                                            "${ui.readingBooks.size} synced book(s) · $totalHl highlight(s) · ${ui.readingQueue.size} queued",
                                            fontSize = 11.sp,
                                            color = GdsColors.TextMuted,
                                        )
                                    }
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            ContinueShelfFilter.OFFLINE -> {
                val offlineList = ui.offlineState.books.values.sortedByDescending { it.downloadedAt }
                if (offlineList.isEmpty()) {
                    GdsCard {
                        Text("No offline audiobooks saved yet", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Tap the Download icon on any audiobook in Continue, Library, or the Player to listen without Wi-Fi or cellular data.",
                            fontSize = 13.sp,
                            color = GdsColors.TextMuted,
                        )
                    }
                } else {
                    Text(
                        text = "${offlineList.size} book(s) stored locally · ${NaturalSort.formatBytes(ui.offlineState.totalStorageBytes)} total",
                        fontSize = 12.sp,
                        color = GdsColors.TextMuted,
                    )
                    offlineList.forEach { book ->
                        val isLoadedNow = ui.activeKey == book.key && ui.playlist.isNotEmpty()
                        GdsCard(
                            borderColor = if (isLoadedNow) GdsColors.Accent else GdsColors.Border,
                            modifier = Modifier.clickable {
                                if (isLoadedNow) vm.selectTab(MainTab.PLAYER) else vm.resumeOfflineBook(book)
                            },
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                BookCoverArt(
                                    title = book.title,
                                    size = 50.dp,
                                    isActive = isLoadedNow && ui.isPlaying,
                                    coverKey = book.key,
                                    coverFolderId = book.folderId,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(book.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = GdsColors.TextPrimary)
                                    Text("${book.tracks.size} track(s) · ${NaturalSort.formatBytes(book.totalBytes)}", fontSize = 12.sp, color = GdsColors.TextMuted)
                                    OfflineBadge()
                                }
                                IconButton(onClick = { vm.removeOfflineBook(book.key) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Remove offline", tint = GdsColors.DangerText, modifier = Modifier.size(19.dp))
                                }
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(if (isLoadedNow) GdsColors.Accent else GdsColors.CardAlt)
                                        .clickable { vm.resumeOfflineBook(book) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Play offline", tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            ContinueShelfFilter.EBOOKS -> {
                if (ui.readingBooks.isEmpty()) {
                    GdsCard {
                        Text("No synced Kindle books yet", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Open ebooks in KOReader via GDriveStream on your Kindle and tap Sync / Pull Latest to inspect progress, highlights & notes right here.",
                            fontSize = 13.sp,
                            color = GdsColors.TextMuted,
                        )
                    }
                } else {
                    ui.readingBooks.forEach { book ->
                        val cleanTitle = CoverArtManager.cleanSearchTitle(book.fileName).ifBlank { book.fileName }
                        val pctInt = (book.percentFinished * 100.0).toInt().coerceIn(0, 100)
                        val isDone = book.status == "complete" || book.percentFinished >= 0.98
                        val isQueued = ui.queuedIds.contains(book.fileId)
                        GdsCard(modifier = Modifier.clickable { inspectingBook = book }) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                BookCoverArt(
                                    title = cleanTitle,
                                    size = 52.dp,
                                    coverKey = "ebook_${book.fileId}",
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(cleanTitle, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = GdsColors.TextPrimary)
                                    val meta = buildString {
                                        if (book.ext.isNotBlank()) append("${book.ext.uppercase()} · ")
                                        append("$pctInt%")
                                        if (book.lastPage > 0) append(" · Page ${book.lastPage}")
                                    }
                                    Text(meta, fontSize = 12.sp, color = GdsColors.TextMuted)
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (isDone) DoneBadge()
                                        if (isQueued) QueueBadge()
                                        val hlCount = maxOf(book.annotationCount, book.highlights.size)
                                        if (hlCount > 0) {
                                            StatusBadge(text = "★ $hlCount notes", textColor = GdsColors.BlueBadgeText, bgColor = GdsColors.BlueBadgeBg, borderColor = GdsColors.BlueBadgeBorder)
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = { vm.toggleReadingQueue(book.fileId, cleanTitle, kind = "ebook", ext = book.ext) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isQueued) Icons.Default.CheckCircle else Icons.Default.BookmarkAdd,
                                        contentDescription = "Toggle queue",
                                        tint = if (isQueued) GdsColors.StreakGold else GdsColors.TextMuted,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = "View highlights", tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { book.percentFinished.toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                                color = if (isDone) GdsColors.Green else GdsColors.Accent,
                                trackColor = GdsColors.CardAlt,
                            )
                        }
                    }
                }
            }

            ContinueShelfFilter.QUEUE -> {
                if (ui.readingQueue.isEmpty()) {
                    GdsCard {
                        Text("Reading Queue is empty", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Queue books from Kindle Books or Kindle KOReader to sync your Up Next list across devices.",
                            fontSize = 13.sp,
                            color = GdsColors.TextMuted,
                        )
                    }
                } else {
                    ui.readingQueue.forEach { qItem ->
                        val matchingEbook = ui.readingBooks.firstOrNull { it.fileId == qItem.id }
                        val matchingAudio = ui.recentBooks.firstOrNull { it.key == qItem.id }
                        GdsCard(
                            modifier = Modifier.clickable {
                                if (matchingAudio != null) vm.resumeRecent(matchingAudio)
                                else if (matchingEbook != null) inspectingBook = matchingEbook
                            },
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                BookCoverArt(title = qItem.title.ifBlank { qItem.id }, size = 46.dp, coverKey = qItem.id)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(qItem.title.ifBlank { qItem.id }, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = GdsColors.TextPrimary)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StatusBadge(text = qItem.kind.uppercase(), textColor = GdsColors.BlueBadgeText, bgColor = GdsColors.BlueBadgeBg, borderColor = GdsColors.BlueBadgeBorder)
                                        if (qItem.device.isNotBlank()) DeviceBadge(qItem.device)
                                    }
                                }
                                IconButton(onClick = { vm.toggleReadingQueue(qItem.id, qItem.title, qItem.kind, qItem.ext) }) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove from queue", tint = GdsColors.TextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }

    inspectingBook?.let { book ->
        EbookHighlightsViewerDialog(
            book = book,
            vm = vm,
            onDismiss = { inspectingBook = null },
        )
    }
}

@Composable
private fun EbookHighlightsViewerDialog(
    book: EbookProgressRecord,
    vm: PlayerControllerViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cleanTitle = CoverArtManager.cleanSearchTitle(book.fileName).ifBlank { book.fileName }
    var filterQuery by remember { mutableStateOf("") }
    val filtered = remember(book.highlights, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isBlank()) book.highlights
        else book.highlights.filter {
            it.text.lowercase().contains(q) ||
                it.note.lowercase().contains(q) ||
                it.chapter.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GdsColors.SurfaceElevated,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(cleanTitle, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = GdsColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val pctInt = (book.percentFinished * 100.0).toInt().coerceIn(0, 100)
                Text(
                    text = "Progress: $pctInt% · ${book.highlights.size} highlight(s)",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().height(360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text("Search quotes or notes…", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (filtered.isEmpty()) {
                        Text(
                            text = if (book.highlights.isEmpty()) "No highlights or notes synced for this book yet." else "No highlights match \"$filterQuery\".",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    } else {
                        filtered.forEach { hl ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = GdsColors.CardAlt,
                                border = BorderStroke(1.dp, GdsColors.Border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val loc = buildString {
                                        append(if (hl.page > 0) "Page ${hl.page}" else hl.kind.replaceFirstChar { it.uppercase() })
                                        if (hl.chapter.isNotBlank()) append(" · ${hl.chapter}")
                                    }
                                    Text(loc, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = GdsColors.BlueBadgeText)
                                    if (hl.text.isNotBlank()) {
                                        Text(hl.text, fontSize = 13.sp, color = GdsColors.TextPrimary, lineHeight = 18.sp)
                                    }
                                    if (hl.note.isNotBlank()) {
                                        Text("Note: ${hl.note}", fontSize = 12.sp, color = GdsColors.Accent, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (book.highlights.isNotEmpty()) {
                TextButton(onClick = {
                    val md = vm.buildEbookHighlightsMarkdown(book)
                    val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "$cleanTitle — Highlights")
                        putExtra(android.content.Intent.EXTRA_TEXT, md)
                    }
                    context.startActivity(android.content.Intent.createChooser(sendIntent, "Export Highlights"))
                }) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export .md", color = GdsColors.Accent)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = GdsColors.TextPrimary)
            }
        },
    )
}

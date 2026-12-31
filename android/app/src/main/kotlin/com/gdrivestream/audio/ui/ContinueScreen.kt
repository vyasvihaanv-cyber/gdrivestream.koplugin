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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.NaturalSort

private enum class HomeShelfFilter(val label: String) {
    ALL("All"),
    OFFLINE("Offline"),
}

/**
 * Home / Continue Listening surface featuring Streak stats, a "Jump Back In" Hero card
 * (combining Live on Kindle or top recent audiobook), clean shelf cards, and a Books & Notes shortcut.
 */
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
    var shelfFilter by rememberSaveable { mutableStateOf(HomeShelfFilter.ALL) }

    val app = remember { runCatching { GdsApp.instance }.getOrNull() }
    val coverRevs by (app?.coverArt?.revisions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) }).collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(top = 6.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Daily Listening Goal & Streak compact card
        GdsCard(
            borderColor = if (stats.goalMetToday) GdsColors.GreenBorder else GdsColors.Border,
            contentPadding = 12.dp,
            modifier = Modifier.clickable(onClick = onOpenStats),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.LocalFireDepartment,
                        contentDescription = null,
                        tint = if (stats.currentStreakDays > 0) GdsColors.StreakAmber else GdsColors.TextMuted,
                        modifier = Modifier.size(22.dp),
                    )
                    Column {
                        Text(
                            text = if (stats.currentStreakDays > 0) "${stats.currentStreakDays}-day listening streak" else "Daily Listening Goal",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = GdsColors.TextPrimary,
                        )
                        val goalTxt = if (stats.goalMetToday) {
                            "Goal met! ${stats.todayMinutes}m today · ${ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds)} total"
                        } else {
                            "Today: ${stats.todayMinutes} / ${stats.dailyGoalMinutes} min · ${ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds)} total"
                        }
                        Text(
                            text = goalTxt,
                            fontSize = 11.sp,
                            color = GdsColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "View listening stats",
                    tint = GdsColors.TextMuted,
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { stats.goalProgress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = if (stats.goalMetToday) GdsColors.Green else GdsColors.Accent,
                trackColor = GdsColors.CardAlt,
            )
        }

        // Featured "Jump Back In" Hero Card (Live on Kindle takes priority, otherwise top recent book)
        val kindleLive = ui.kindleLive
        val topRecent = ui.recentBooks.firstOrNull()

        if (kindleLive != null) {
            val heroTitle = kindleLive.title.ifBlank { kindleLive.trackName }
            val coverBytes = remember(kindleLive.key, coverRevs[kindleLive.key]) {
                app?.coverArt?.getCachedCoverBytes(kindleLive.key)
            }
            val ambient = remember(coverBytes, heroTitle) {
                extractAmbientColor(coverBytes, heroTitle)
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = GdsColors.LiveKindleBg,
                border = BorderStroke(1.dp, GdsColors.Accent),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    ambient.copy(alpha = if (GdsColors.isLight) 0.16f else 0.28f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(
                            text = "LIVE ON KINDLE · ${kindleLive.state.uppercase()}",
                            textColor = GdsColors.BlueBadgeText,
                            bgColor = GdsColors.BlueBadgeBg,
                            borderColor = GdsColors.BlueBadgeBorder,
                        )
                        Text(
                            text = NaturalSort.formatClock(kindleLive.posSeconds),
                            color = GdsColors.TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        BookCoverArt(
                            title = heroTitle,
                            size = 76.dp,
                            cornerRadius = 14.dp,
                            fontSize = 24.sp,
                            isActive = true,
                            coverKey = kindleLive.key,
                            coverFolderId = kindleLive.folderId,
                            coverSampleTrack = kindleLive.tracks.firstOrNull(),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = heroTitle,
                                color = GdsColors.TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Track ${kindleLive.trackIndex}/${kindleLive.trackCount} · ${kindleLive.trackName}",
                                color = GdsColors.TextMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            DeviceBadge("kindle")
                        }
                    }
                    Button(
                        onClick = { vm.takeOverFromKindle() },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.TabletAndroid, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Take Over & Listen Here", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }
        } else if (topRecent != null) {
            val isLoadedNow = ui.activeKey == topRecent.key && ui.playlist.isNotEmpty()
            val isOffline = ui.offlineState.books.containsKey(topRecent.key)
            val isDownloading = ui.offlineState.activeDownload?.key == topRecent.key
            val isDone = ui.finishedIds.contains(topRecent.key)
            val heroTitle = topRecent.title.ifBlank { topRecent.trackName }
            val coverBytes = remember(topRecent.key, coverRevs[topRecent.key]) {
                app?.coverArt?.getCachedCoverBytes(topRecent.key)
            }
            val ambient = remember(coverBytes, heroTitle) {
                extractAmbientColor(coverBytes, heroTitle)
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = GdsColors.Card,
                border = BorderStroke(1.dp, if (isLoadedNow) GdsColors.Accent else GdsColors.BorderBright),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (isLoadedNow) vm.openPlayer() else vm.resumeRecent(topRecent)
                    },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    ambient.copy(alpha = if (GdsColors.isLight) 0.16f else 0.28f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(
                            text = if (isLoadedNow && ui.isPlaying) "NOW PLAYING" else "JUMP BACK IN",
                            textColor = GdsColors.BlueBadgeText,
                            bgColor = GdsColors.BlueBadgeBg,
                            borderColor = GdsColors.BlueBadgeBorder,
                        )
                        Text(
                            text = NaturalSort.relativeTime(topRecent.updatedAt),
                            color = GdsColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        BookCoverArt(
                            title = heroTitle,
                            size = 80.dp,
                            cornerRadius = 14.dp,
                            fontSize = 26.sp,
                            isActive = isLoadedNow && ui.isPlaying,
                            coverKey = topRecent.key,
                            coverFolderId = topRecent.folderId,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = heroTitle,
                                color = GdsColors.TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    if (topRecent.trackCount > 1) append("Track ${topRecent.trackIndex}/${topRecent.trackCount} · ")
                                    append(NaturalSort.formatClock(topRecent.posSeconds))
                                    if (topRecent.durationSeconds != null && topRecent.durationSeconds > 0L) {
                                        append(" / ${NaturalSort.formatClock(topRecent.durationSeconds)}")
                                    }
                                },
                                color = GdsColors.TextMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (topRecent.device.isNotBlank()) DeviceBadge(topRecent.device)
                                if (isDone) DoneBadge()
                                if (isOffline) OfflineBadge()
                            }
                        }
                        IconButton(
                            onClick = {
                                if (isDownloading) vm.cancelOfflineDownload(topRecent.key)
                                else if (isOffline) vm.removeOfflineBook(topRecent.key)
                                else vm.downloadRecentBook(topRecent)
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    isDownloading -> Icons.Default.Close
                                    isOffline -> Icons.Default.DownloadDone
                                    else -> Icons.Default.Download
                                },
                                contentDescription = when {
                                    isDownloading -> "Cancel download"
                                    isOffline -> "Remove offline copy"
                                    else -> "Download audiobook"
                                },
                                tint = when {
                                    isDownloading -> GdsColors.DangerText
                                    isOffline -> GdsColors.Green
                                    else -> GdsColors.TextMuted
                                },
                            )
                        }
                    }

                    val heroDur = topRecent.durationSeconds ?: 0L
                    if (heroDur > 0L) {
                        val frac = (topRecent.posSeconds.toFloat() / heroDur.toFloat()).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = ambient,
                                trackColor = GdsColors.CardAlt,
                            )
                            val leftSec = (heroDur - topRecent.posSeconds).coerceAtLeast(0L)
                            Text(
                                text = "${NaturalSort.formatClock(leftSec)} left in track",
                                fontSize = 11.sp,
                                color = GdsColors.TextMuted,
                            )
                        }
                    }

                    Button(
                        onClick = {
                            if (isLoadedNow) vm.openPlayer() else vm.resumeRecent(topRecent)
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isLoadedNow) "Open Player" else "Resume Listening",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }

        // Clean All / Offline Audiobooks Filter Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeShelfFilter.entries.forEach { tab ->
                val count = when (tab) {
                    HomeShelfFilter.ALL -> ui.recentBooks.size
                    HomeShelfFilter.OFFLINE -> ui.offlineState.books.size
                }
                val selected = shelfFilter == tab
                Surface(
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                    border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                    onClick = { shelfFilter = tab },
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${tab.label} ($count)",
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        when (shelfFilter) {
            HomeShelfFilter.ALL -> {
                val shelfList = if (kindleLive == null && ui.recentBooks.size > 1) {
                    ui.recentBooks.drop(1)
                } else if (kindleLive != null) {
                    ui.recentBooks
                } else {
                    emptyList()
                }

                if (ui.recentBooks.isEmpty()) {
                    val provLabel = ui.creds?.providerDisplayName() ?: "cloud"
                    GdsCard(contentPadding = 16.dp) {
                        Text(
                            text = "Start Listening",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = GdsColors.TextPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Pick an audiobook from your $provLabel library, play a local audio file, or link your Kindle via QR.",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { vm.selectTab(MainTab.LIBRARY) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Library", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = onPickLocalAudio,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GdsColors.BorderBright),
                            ) {
                                Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
                                Spacer(Modifier.width(6.dp))
                                Text("Local File", color = GdsColors.TextPrimary, fontSize = 13.sp)
                            }
                        }
                        if (ui.lan == null) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onScanQr,
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GdsColors.Border),
                            ) {
                                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
                                Spacer(Modifier.width(6.dp))
                                Text("Scan Kindle QR Code", color = GdsColors.TextPrimary, fontSize = 13.sp)
                            }
                        }
                    }
                } else if (shelfList.isNotEmpty()) {
                    Text(
                        text = "Recent Audiobooks",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = GdsColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                    )
                    shelfList.forEach { rec ->
                        val isLoadedNow = ui.activeKey == rec.key && ui.playlist.isNotEmpty()
                        val isOffline = ui.offlineState.books.containsKey(rec.key)
                        val isDownloading = ui.offlineState.activeDownload?.key == rec.key
                        val isDone = ui.finishedIds.contains(rec.key)
                        val titleText = rec.title.ifBlank { rec.trackName }

                        GdsCard(
                            contentPadding = 12.dp,
                            borderColor = if (isLoadedNow) GdsColors.Accent else GdsColors.Border,
                            containerColor = if (isLoadedNow) GdsColors.ActiveCardBg else GdsColors.Card,
                            modifier = Modifier.clickable {
                                if (isLoadedNow) vm.openPlayer() else vm.resumeRecent(rec)
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                BookCoverArt(
                                    title = titleText,
                                    size = 54.dp,
                                    cornerRadius = 10.dp,
                                    fontSize = 17.sp,
                                    isActive = isLoadedNow && ui.isPlaying,
                                    coverKey = rec.key,
                                    coverFolderId = rec.folderId,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = titleText,
                                        color = GdsColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildString {
                                            if (rec.trackCount > 1) append("Track ${rec.trackIndex}/${rec.trackCount} · ")
                                            append(NaturalSort.formatClock(rec.posSeconds))
                                            if (rec.durationSeconds != null && rec.durationSeconds > 0L) {
                                                append(" / ${NaturalSort.formatClock(rec.durationSeconds)}")
                                            }
                                            append(" · ${NaturalSort.relativeTime(rec.updatedAt)}")
                                        },
                                        color = GdsColors.TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (rec.device.isNotBlank()) DeviceBadge(rec.device)
                                        if (isDone) DoneBadge()
                                        if (isOffline) OfflineBadge()
                                    }
                                    val dur = rec.durationSeconds ?: 0L
                                    if (dur > 0L) {
                                        LinearProgressIndicator(
                                            progress = { (rec.posSeconds.toFloat() / dur.toFloat()).coerceIn(0f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                            color = GdsColors.Accent,
                                            trackColor = GdsColors.CardAlt,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (isDownloading) vm.cancelOfflineDownload(rec.key)
                                        else if (isOffline) vm.removeOfflineBook(rec.key)
                                        else vm.downloadRecentBook(rec)
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isDownloading -> Icons.Default.Close
                                            isOffline -> Icons.Default.DownloadDone
                                            else -> Icons.Default.Download
                                        },
                                        contentDescription = when {
                                            isDownloading -> "Cancel offline download"
                                            isOffline -> "Remove offline download"
                                            else -> "Save $titleText offline"
                                        },
                                        tint = when {
                                            isDownloading -> GdsColors.DangerText
                                            isOffline -> GdsColors.Green
                                            else -> GdsColors.TextMuted
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HomeShelfFilter.OFFLINE -> {
                val offlineList = ui.offlineState.books.values.sortedByDescending { it.downloadedAt }
                GdsCard(contentPadding = 12.dp) {
                    Text(
                        text = "${offlineList.size} book(s) stored locally · ${NaturalSort.formatBytes(ui.offlineState.totalStorageBytes)} total",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GdsColors.TextMuted,
                    )
                }
                if (offlineList.isEmpty()) {
                    GdsCard(contentPadding = 16.dp) {
                        Text("No offline audiobooks yet", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Tap the download icon on any audiobook or folder to listen without internet.",
                            fontSize = 13.sp,
                            color = GdsColors.TextMuted,
                        )
                    }
                } else {
                    offlineList.forEach { book ->
                        val isLoadedNow = ui.activeKey == book.key && ui.playlist.isNotEmpty()
                        GdsCard(
                            contentPadding = 12.dp,
                            borderColor = if (isLoadedNow) GdsColors.Accent else GdsColors.Border,
                            modifier = Modifier.clickable {
                                if (isLoadedNow) vm.openPlayer() else vm.resumeOfflineBook(book)
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                BookCoverArt(
                                    title = book.title,
                                    size = 52.dp,
                                    cornerRadius = 10.dp,
                                    fontSize = 17.sp,
                                    isActive = isLoadedNow && ui.isPlaying,
                                    coverKey = book.key,
                                    coverFolderId = book.folderId,
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = book.title,
                                        color = GdsColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${book.tracks.size} track(s) · ${NaturalSort.formatBytes(book.totalBytes)}",
                                        fontSize = 12.sp,
                                        color = GdsColors.TextMuted,
                                    )
                                }
                                IconButton(
                                    onClick = { vm.removeOfflineBook(book.key) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Delete offline audiobook",
                                        tint = GdsColors.DangerText,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact shortcut card to the dedicated Books & Notes tab
        if (ui.readingBooks.isNotEmpty() || ui.readingQueue.isNotEmpty()) {
            val totalHl = ui.readingBooks.sumOf { maxOf(it.annotationCount, it.highlights.size) }
            GdsCard(
                contentPadding = 12.dp,
                modifier = Modifier.clickable { vm.selectTab(MainTab.BOOKS) },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            tint = GdsColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "Kindle Books & Highlights",
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = GdsColors.TextPrimary,
                            )
                            Text(
                                text = "${ui.readingBooks.size} synced · $totalHl highlight(s) · ${ui.readingQueue.size} queued",
                                fontSize = 11.sp,
                                color = GdsColors.TextMuted,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Open Books tab",
                        tint = GdsColors.TextMuted,
                    )
                }
            }
        }
    }
}

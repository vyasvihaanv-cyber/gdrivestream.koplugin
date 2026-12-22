package com.gdrivestream.audio.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.NaturalSort
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PlayerScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
) {
    val scroll = rememberScrollState()
    var showBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkLabel by remember { mutableStateOf("") }
    var showSpeedPanel by remember { mutableStateOf(false) }
    var trackMenuIndex by remember { mutableStateOf<Int?>(null) }
    val curSec = ui.positionMs / 1000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val currentTrack = ui.playlist.getOrNull(ui.currentTrackIndex)
        if (currentTrack == null) {
            GdsCard(contentPadding = 20.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(GdsColors.CardAlt)
                            .border(1.dp, GdsColors.Border, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Headphones, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(30.dp))
                    }
                    Text(
                        text = "Nothing Playing Yet",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = GdsColors.TextPrimary,
                    )
                    Text(
                        text = "Resume an audiobook from Continue, offline downloads, or pick a folder from your Cloud Library.",
                        fontSize = 13.sp,
                        color = GdsColors.TextMuted,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { vm.selectTab(MainTab.CONTINUE) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Continue", fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = { vm.selectTab(MainTab.LIBRARY) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Library", fontSize = 13.sp, color = GdsColors.TextPrimary)
                        }
                    }
                }
            }
            return@Column
        }

        val isBookDone = ui.activeKey != null && ui.finishedIds.contains(ui.activeKey)
        val durSec = ui.durationMs / 1000L
        val bookTitle = ui.activeTitle.ifBlank { currentTrack.name }

        // Resolve active chapter index & label
        var activeChapterIndex = -1
        var currentChapterTitle = ""
        if (ui.chapters.isNotEmpty()) {
            var ch = ui.chapters.first()
            var chIdx = 0
            ui.chapters.forEachIndexed { i, c ->
                if (c.startSeconds <= curSec + 0.5) {
                    ch = c
                    chIdx = i
                }
            }
            activeChapterIndex = chIdx
            currentChapterTitle = "Ch ${chIdx + 1}/${ui.chapters.size}: ${ch.title}"
        }

        // Main Hero Player Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = GdsColors.Card,
            border = BorderStroke(1.dp, GdsColors.Border),
        ) {
            Column(
                modifier = Modifier
                    .background(
                        Brush.verticalGradient(
                            listOf(GdsColors.HeroGradientTop, GdsColors.Card)
                        )
                    )
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BookCoverArt(
                    title = bookTitle,
                    size = 104.dp,
                    cornerRadius = 20.dp,
                    fontSize = 30.sp,
                    isActive = ui.isPlaying,
                    coverKey = ui.activeKey,
                    coverFolderId = ui.activeFolderId,
                    coverSampleTrack = currentTrack,
                )

                Spacer(Modifier.height(14.dp))

                Text(
                    text = bookTitle,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 19.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    color = GdsColors.TextPrimary,
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "Track ${ui.currentTrackIndex + 1}/${ui.playlist.size} · ${currentTrack.name}",
                    color = GdsColors.TextMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                if (currentChapterTitle.isNotBlank() || isBookDone || ui.lastSyncAtMillis > 0L) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (currentChapterTitle.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = GdsColors.BlueBadgeBg,
                                border = BorderStroke(1.dp, GdsColors.BlueBadgeBorder),
                                onClick = { vm.selectSubTab(PlayerSubTab.CHAPTERS) },
                            ) {
                                Text(
                                    text = currentChapterTitle,
                                    color = GdsColors.BlueBadgeText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                        }
                        if (isBookDone) {
                            DoneBadge()
                        }
                        if (ui.lastSyncAtMillis > 0L) {
                            val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                            StatusBadge(text = "Synced ${fmt.format(Date(ui.lastSyncAtMillis))}")
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Precision Seek Bar
                var dragging by remember { mutableStateOf(false) }
                var dragPosSec by remember { mutableFloatStateOf(0f) }
                val maxSecFloat = (durSec.takeIf { it > 0L } ?: 100L).toFloat()
                val sliderVal = if (dragging) dragPosSec else curSec.toFloat().coerceIn(0f, maxSecFloat)

                Slider(
                    value = sliderVal,
                    onValueChange = {
                        dragging = true
                        dragPosSec = it
                    },
                    onValueChangeFinished = {
                        val targetMs = (dragPosSec * 1000f).toLong()
                        dragging = false
                        vm.seekToMs(targetMs)
                    },
                    valueRange = 0f..maxSecFloat,
                    colors = SliderDefaults.colors(
                        thumbColor = GdsColors.Accent,
                        activeTrackColor = GdsColors.Accent,
                        inactiveTrackColor = GdsColors.CardAlt,
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val displayedSec = if (dragging) dragPosSec.toLong() else curSec
                    Text(
                        text = NaturalSort.formatClock(displayedSec),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = GdsColors.TextPrimary,
                    )
                    val etaText = if (durSec > 0L) {
                        val rem = ((durSec - displayedSec).coerceAtLeast(0L) / ui.speed).toLong()
                        "-${NaturalSort.formatClock(rem)} left"
                    } else ""
                    Text(etaText, fontSize = 12.sp, color = GdsColors.TextMuted)
                    Text(
                        text = if (durSec > 0L) NaturalSort.formatClock(durSec) else "--:--",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = GdsColors.TextMuted,
                    )
                }

                Spacer(Modifier.height(16.dp))

                // Primary Transport Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = GdsColors.CardAlt,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        onClick = { vm.skipTrack(-1) },
                    ) {
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Previous Track", tint = GdsColors.TextPrimary)
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = GdsColors.CardAlt,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        onClick = { vm.seekRelativeSeconds(-ui.prefs.skipSeconds) },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(Icons.Default.FastRewind, contentDescription = "Skip Back", tint = GdsColors.TextPrimary, modifier = Modifier.size(20.dp))
                            Text("-${ui.prefs.skipSeconds}s", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = GdsColors.TextPrimary)
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = GdsColors.Accent,
                        onClick = { vm.togglePlayPause() },
                    ) {
                        Box(modifier = Modifier.size(66.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (ui.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (ui.isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = GdsColors.CardAlt,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        onClick = { vm.seekRelativeSeconds(ui.prefs.skipSeconds) },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(Icons.Default.FastForward, contentDescription = "Skip Forward", tint = GdsColors.TextPrimary, modifier = Modifier.size(20.dp))
                            Text("+${ui.prefs.skipSeconds}s", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = GdsColors.TextPrimary)
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = GdsColors.CardAlt,
                        border = BorderStroke(1.dp, GdsColors.Border),
                        onClick = { vm.skipTrack(1) },
                    ) {
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Next Track", tint = GdsColors.TextPrimary)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = GdsColors.Border)
                Spacer(Modifier.height(12.dp))

                // Quick Actions Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val speedActive = showSpeedPanel || kotlin.math.abs(ui.speed - 1.0) >= 0.01
                    QuickActionPill(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.Speed,
                        label = "%.2f×".format(Locale.US, ui.speed),
                        isHighlighted = speedActive,
                        highlightBg = GdsColors.AccentSoft,
                        highlightBorder = GdsColors.Accent,
                        highlightText = GdsColors.BlueBadgeText,
                        onClick = { showSpeedPanel = !showSpeedPanel },
                    )
                    QuickActionPill(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.BookmarkAdd,
                        label = "Bookmark",
                        onClick = {
                            bookmarkLabel = ""
                            showBookmarkDialog = true
                        },
                    )
                    val sleepActive = ui.sleepTimer.endOfTrack || ui.sleepTimer.endOfChapter || ui.sleepTimer.minutesRemaining > 0
                    QuickActionPill(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.NightsStay,
                        label = when {
                            ui.sleepTimer.endOfChapter -> "Chapter End"
                            ui.sleepTimer.endOfTrack -> "Track End"
                            ui.sleepTimer.minutesRemaining > 0 -> "${ui.sleepTimer.minutesRemaining}m"
                            else -> "Sleep"
                        },
                        isHighlighted = sleepActive,
                        highlightBg = GdsColors.AccentSoft,
                        highlightBorder = GdsColors.Accent,
                        highlightText = GdsColors.BlueBadgeText,
                        onClick = { vm.cycleSleepTimer() },
                    )
                    QuickActionPill(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.CheckCircle,
                        label = if (isBookDone) "Done ✓" else "Finish",
                        isHighlighted = isBookDone,
                        highlightBg = GdsColors.GreenBg,
                        highlightBorder = GdsColors.GreenBorder,
                        highlightText = GdsColors.GreenText,
                        onClick = { vm.toggleMarkFinished() },
                    )
                }

                // Expandable Precision Speed & Audio FX Drawer
                AnimatedVisibility(visible = showSpeedPanel) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(GdsColors.SurfaceElevated)
                            .border(1.dp, GdsColors.Border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Playback Speed · ${"%.2f×".format(Locale.US, ui.speed)}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = GdsColors.TextPrimary,
                            )
                            TextButton(
                                onClick = { showSpeedPanel = false },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Close", fontSize = 12.sp, color = GdsColors.TextMuted)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            listOf(0.85, 1.0, 1.25, 1.5, 1.75, 2.0).forEach { sp ->
                                val active = kotlin.math.abs(ui.speed - sp) < 0.01
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
                                    onClick = { vm.setSpeed(sp) },
                                ) {
                                    Text(
                                        text = if (sp == 1.0 || sp == 2.0) "${sp.toInt()}×" else "%.2f×".format(Locale.US, sp),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (active) Color.White else GdsColors.TextPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        Slider(
                            value = ui.speed.toFloat().coerceIn(0.5f, 2.0f),
                            onValueChange = { raw ->
                                val snapped = kotlin.math.round(raw * 20.0) / 20.0
                                vm.setSpeed(snapped)
                            },
                            valueRange = 0.5f..2.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = GdsColors.Accent,
                                activeTrackColor = GdsColors.Accent,
                                inactiveTrackColor = GdsColors.Border,
                            ),
                        )
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(color = GdsColors.Border)
                        Spacer(Modifier.height(8.dp))
                        Text("Voice Boost & Silence Skip", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = GdsColors.TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            listOf(0, 3, 6, 9, 12).forEach { db ->
                                val active = ui.prefs.boostDb == db
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
                                    onClick = { vm.setBoostDb(db) },
                                ) {
                                    Text(
                                        text = if (db == 0) "Off" else "+${db}dB",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (active) Color.White else GdsColors.TextPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (ui.prefs.skipSilence) GdsColors.AccentSoft else GdsColors.CardAlt)
                                    .border(
                                        1.dp,
                                        if (ui.prefs.skipSilence) GdsColors.Accent else GdsColors.Border,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { vm.setSkipSilence(!ui.prefs.skipSilence) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Skip Silence", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                                Text(
                                    text = if (ui.prefs.skipSilence) "ON" else "OFF",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (ui.prefs.skipSilence) GdsColors.BlueBadgeText else GdsColors.TextMuted,
                                )
                            }
                            val bookKey = ui.activeKey
                            if (bookKey != null) {
                                Spacer(Modifier.width(8.dp))
                                val isDl = ui.offlineState.activeDownload?.key == bookKey
                                val isOffline = ui.offlineState.books.containsKey(bookKey)
                                OutlinedButton(
                                    onClick = {
                                        if (isDl) vm.cancelOfflineDownload(bookKey)
                                        else if (isOffline) vm.removeOfflineBook(bookKey)
                                        else vm.downloadActiveAudiobook()
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, if (isOffline) GdsColors.BlueBadgeBorder else GdsColors.Border),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = when {
                                            isDl -> "Cancel DL"
                                            isOffline -> "Offline ✓"
                                            else -> "Save Offline"
                                        },
                                        fontSize = 11.sp,
                                        color = if (isOffline) GdsColors.BlueBadgeText else GdsColors.TextPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Segmented Lists Card: Tracks / Chapters / Bookmarks
        GdsCard {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.SurfaceElevated,
                border = BorderStroke(1.dp, GdsColors.Border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val tabs = listOf(
                        PlayerSubTab.TRACKS to "Tracks (${ui.playlist.size})",
                        PlayerSubTab.CHAPTERS to "Chapters (${ui.chapters.size})",
                        PlayerSubTab.BOOKMARKS to "Bookmarks (${ui.bookmarks.size})",
                    )
                    tabs.forEach { (tab, title) ->
                        val selected = ui.subTab == tab
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { vm.selectSubTab(tab) },
                        ) {
                            Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    text = title,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                    color = if (selected) Color.White else GdsColors.TextMuted,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            when (ui.subTab) {
                PlayerSubTab.TRACKS -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ui.playlist.forEachIndexed { idx, track ->
                            val isCurrent = idx == ui.currentTrackIndex
                            val isDone = ui.finishedIds.contains(track.id)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isCurrent) GdsColors.AccentSoft else GdsColors.CardAlt,
                                border = BorderStroke(1.dp, if (isCurrent) GdsColors.Accent else GdsColors.Border),
                                modifier = Modifier.fillMaxWidth().clickable { vm.selectTrack(idx) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isCurrent) GdsColors.Accent else GdsColors.Card),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isCurrent) {
                                            Icon(Icons.Default.GraphicEq, contentDescription = "Playing", tint = Color.White, modifier = Modifier.size(16.dp))
                                        } else {
                                            Text("${idx + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = GdsColors.TextMuted)
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = track.name,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = GdsColors.TextPrimary,
                                        )
                                        if (track.size > 0L) {
                                            Text(NaturalSort.formatBytes(track.size), fontSize = 11.sp, color = GdsColors.TextMuted)
                                        }
                                    }
                                    if (isDone) {
                                        Spacer(Modifier.width(8.dp))
                                        DoneBadge()
                                    } else if (isCurrent) {
                                        Spacer(Modifier.width(8.dp))
                                        StatusBadge(
                                            text = "Now",
                                            textColor = Color.White,
                                            bgColor = GdsColors.Accent,
                                            borderColor = GdsColors.Accent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                PlayerSubTab.CHAPTERS -> {
                    if (ui.chapters.isEmpty()) {
                        Text(
                            text = "No embedded chapters found in this audio file.",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.chapters.forEachIndexed { i, ch ->
                                val isCurChapter = i == activeChapterIndex
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isCurChapter) GdsColors.AccentSoft else GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, if (isCurChapter) GdsColors.Accent else GdsColors.Border),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        vm.seekToMs((ch.startSeconds * 1000.0).toLong())
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(11.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${i + 1}. ${ch.title}",
                                            fontSize = 13.sp,
                                            fontWeight = if (isCurChapter) FontWeight.Bold else FontWeight.Medium,
                                            color = GdsColors.TextPrimary,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                            if (isCurChapter) {
                                                StatusBadge(
                                                    text = "Now",
                                                    textColor = Color.White,
                                                    bgColor = GdsColors.Accent,
                                                    borderColor = GdsColors.Accent,
                                                )
                                            }
                                            StatusBadge(NaturalSort.formatClock(ch.startSeconds.toLong()))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                PlayerSubTab.BOOKMARKS -> {
                    if (ui.bookmarks.isEmpty()) {
                        Text(
                            text = "No bookmarks yet. Tap Bookmark above while listening.",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.bookmarks.asReversed().forEach { bm ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, GdsColors.Border),
                                    modifier = Modifier.fillMaxWidth().clickable { vm.jumpBookmark(bm) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = bm.name.ifBlank { bm.trackName.ifBlank { "Bookmark" } },
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = GdsColors.TextPrimary,
                                            )
                                            val meta = buildString {
                                                if (ui.playlist.size > 1) append("Track ${bm.trackIndex} · ")
                                                append(NaturalSort.formatClock(bm.posSeconds))
                                            }
                                            Text(meta, fontSize = 11.sp, color = GdsColors.TextMuted)
                                        }
                                        IconButton(onClick = { vm.deleteBookmark(bm) }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete Bookmark", tint = GdsColors.DangerText, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }

    trackMenuIndex?.let { menuIdx ->
        val track = ui.playlist.getOrNull(menuIdx)
        if (track != null) {
            AlertDialog(
                onDismissRequest = { trackMenuIndex = null },
                containerColor = GdsColors.Card,
                titleContentColor = GdsColors.TextPrimary,
                title = { Text("Track ${menuIdx + 1}: ${track.name}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                trackMenuIndex = null
                                vm.selectTrack(menuIdx)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Play")
                        }
                        if (menuIdx > 0) {
                            OutlinedButton(
                                onClick = {
                                    trackMenuIndex = null
                                    vm.moveTrack(menuIdx, menuIdx - 1)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Move Up")
                            }
                        }
                        if (menuIdx < ui.playlist.lastIndex) {
                            OutlinedButton(
                                onClick = {
                                    trackMenuIndex = null
                                    vm.moveTrack(menuIdx, menuIdx + 1)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Move Down")
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { trackMenuIndex = null }) {
                        Text("Cancel", color = GdsColors.TextMuted)
                    }
                },
            )
        } else {
            trackMenuIndex = null
        }
    }

    if (showBookmarkDialog) {
        AlertDialog(
            onDismissRequest = { showBookmarkDialog = false },
            containerColor = GdsColors.Card,
            titleContentColor = GdsColors.TextPrimary,
            title = { Text("Add Bookmark at ${NaturalSort.formatClock(curSec)}") },
            text = {
                OutlinedTextField(
                    value = bookmarkLabel,
                    onValueChange = { bookmarkLabel = it },
                    placeholder = { Text("Optional label / note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    showBookmarkDialog = false
                    vm.addBookmark(bookmarkLabel)
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBookmarkDialog = false }) {
                    Text("Cancel", color = GdsColors.TextMuted)
                }
            },
        )
    }
}

@Composable
private fun QuickActionPill(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    isHighlighted: Boolean = false,
    highlightBg: Color = GdsColors.CardAlt,
    highlightBorder: Color = GdsColors.Border,
    highlightText: Color = GdsColors.TextPrimary,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(11.dp),
        color = if (isHighlighted) highlightBg else GdsColors.CardAlt,
        border = BorderStroke(1.dp, if (isHighlighted) highlightBorder else GdsColors.Border),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isHighlighted) highlightText else GdsColors.TextPrimary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isHighlighted) highlightText else GdsColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

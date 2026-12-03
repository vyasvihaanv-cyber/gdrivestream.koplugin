package com.gdrivestream.audio.ui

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
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
    val curSec = ui.positionMs / 1000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val currentTrack = ui.playlist.getOrNull(ui.currentTrackIndex)
        if (currentTrack == null) {
            GdsCard {
                Text(
                    text = "Nothing Playing Yet",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = GdsColors.TextPrimary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Pick an audiobook from Continue (synced with your Kindle) or browse your Google Drive folders in Library.",
                    fontSize = 14.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.selectTab(MainTab.CONTINUE) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Continue")
                    }
                    OutlinedButton(
                        onClick = { vm.selectTab(MainTab.LIBRARY) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Text("Browse Drive", color = GdsColors.TextPrimary)
                    }
                }
            }
            return@Column
        }

        val isBookDone = ui.activeKey != null && ui.finishedIds.contains(ui.activeKey)
        val durSec = ui.durationMs / 1000L

        // Current chapter
        var currentChapterTitle = ""
        if (ui.chapters.isNotEmpty()) {
            var ch = ui.chapters.first()
            var chIdx = 1
            ui.chapters.forEachIndexed { i, c ->
                if (c.startSeconds <= curSec + 0.5) {
                    ch = c
                    chIdx = i + 1
                }
            }
            currentChapterTitle = "Ch $chIdx/${ui.chapters.size}: ${ch.title}"
        }

        GdsCard {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(
                            Brush.linearGradient(listOf(Color(0xFF1E293B), Color(0xFF3B5BDB))),
                            RoundedCornerShape(12.dp),
                        )
                        .border(1.dp, GdsColors.Border, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val initials = (ui.activeTitle.ifBlank { "AB" }).take(2).uppercase(Locale.US)
                    Text(initials, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = ui.activeTitle.ifBlank { currentTrack.name },
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isBookDone) {
                            Spacer(Modifier.width(6.dp))
                            DoneBadge()
                        }
                    }
                    Text(
                        text = "Track ${ui.currentTrackIndex + 1}/${ui.playlist.size}: ${currentTrack.name}",
                        color = GdsColors.TextMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentChapterTitle.isNotBlank()) {
                        Text(
                            text = currentChapterTitle,
                            color = GdsColors.BlueBadgeText,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (ui.lastSyncAtMillis > 0L) {
                        val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
                        Text(
                            text = "Synced ${fmt.format(Date(ui.lastSyncAtMillis))}",
                            color = GdsColors.TextMuted,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Seek bar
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
                    inactiveTrackColor = GdsColors.Border,
                ),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val displayedSec = if (dragging) dragPosSec.toLong() else curSec
                Text(NaturalSort.formatClock(displayedSec), fontSize = 12.sp, color = GdsColors.TextMuted)
                val etaText = if (durSec > 0L) {
                    val rem = ((durSec - displayedSec).coerceAtLeast(0L) / ui.speed).toLong()
                    "-${NaturalSort.formatClock(rem)} left @ ${"%.2f×".format(Locale.US, ui.speed)}"
                } else ""
                Text(etaText, fontSize = 12.sp, color = GdsColors.TextMuted)
                Text(if (durSec > 0L) NaturalSort.formatClock(durSec) else "--:--", fontSize = 12.sp, color = GdsColors.TextMuted)
            }

            Spacer(Modifier.height(12.dp))

            // 5 Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { vm.skipTrack(-1) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Prev Track", tint = GdsColors.TextPrimary)
                }
                OutlinedButton(
                    onClick = { vm.seekRelativeSeconds(-ui.prefs.skipSeconds) },
                    modifier = Modifier.weight(1.1f).height(48.dp),
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Replay30, contentDescription = "Skip Back", tint = GdsColors.TextPrimary, modifier = Modifier.size(18.dp))
                        Text("-${ui.prefs.skipSeconds}s", fontSize = 10.sp, color = GdsColors.TextPrimary)
                    }
                }
                Button(
                    onClick = { vm.togglePlayPause() },
                    modifier = Modifier.weight(1.4f).height(48.dp),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Icon(
                        if (ui.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (ui.isPlaying) "Pause" else "Play",
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (ui.isPlaying) "Pause" else "Play", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { vm.seekRelativeSeconds(ui.prefs.skipSeconds) },
                    modifier = Modifier.weight(1.1f).height(48.dp),
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Forward30, contentDescription = "Skip Forward", tint = GdsColors.TextPrimary, modifier = Modifier.size(18.dp))
                        Text("+${ui.prefs.skipSeconds}s", fontSize = 10.sp, color = GdsColors.TextPrimary)
                    }
                }
                OutlinedButton(
                    onClick = { vm.skipTrack(1) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(0.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Next Track", tint = GdsColors.TextPrimary)
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = GdsColors.Border)
            Spacer(Modifier.height(10.dp))

            // Continuous Speed Slider + Quick Presets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Speed: ${"%.2f×".format(Locale.US, ui.speed)}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1.0, 1.25, 1.5, 1.75).forEach { sp ->
                        val active = kotlin.math.abs(ui.speed - sp) < 0.01
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                            border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
                            onClick = { vm.setSpeed(sp) },
                        ) {
                            Text(
                                text = "%.2f×".format(Locale.US, sp),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else GdsColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
            Slider(
                value = ui.speed.toFloat().coerceIn(0.5f, 2.0f),
                onValueChange = { raw ->
                    val snapped = kotlin.math.round(raw * 20.0) / 20.0 // 0.05 increments
                    vm.setSpeed(snapped)
                },
                valueRange = 0.5f..2.0f,
                colors = SliderDefaults.colors(
                    thumbColor = GdsColors.Accent,
                    activeTrackColor = GdsColors.Accent,
                    inactiveTrackColor = GdsColors.Border,
                ),
            )

            // Secondary actions row
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        bookmarkLabel = ""
                        showBookmarkDialog = true
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(15.dp), tint = GdsColors.TextPrimary)
                    Spacer(Modifier.width(4.dp))
                    Text("Bookmark", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { vm.cycleSleepTimer() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.NightsStay, contentDescription = null, modifier = Modifier.size(15.dp), tint = GdsColors.TextPrimary)
                    Spacer(Modifier.width(4.dp))
                    Text(ui.sleepTimer.label, fontSize = 11.sp, color = GdsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { vm.toggleMarkFinished() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, if (isBookDone) Color(0xFF1E4D2B) else GdsColors.Border),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isBookDone) GdsColors.GreenBg else Color.Transparent,
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp), tint = if (isBookDone) GdsColors.GreenText else GdsColors.TextPrimary)
                    Spacer(Modifier.width(4.dp))
                    Text(if (isBookDone) "Done" else "Mark Done", fontSize = 11.sp, color = if (isBookDone) GdsColors.GreenText else GdsColors.TextPrimary, maxLines = 1)
                }
            }
        }

        // Sub-tabs: Tracks / Chapters / Bookmarks
        GdsCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val tabs = listOf(
                    PlayerSubTab.TRACKS to "Tracks (${ui.playlist.size})",
                    PlayerSubTab.CHAPTERS to "Chapters (${ui.chapters.size})",
                    PlayerSubTab.BOOKMARKS to "Bookmarks (${ui.bookmarks.size})",
                )
                tabs.forEach { (tab, title) ->
                    val selected = ui.subTab == tab
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { vm.selectSubTab(tab) },
                    ) {
                        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = title,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color.White else GdsColors.TextPrimary,
                                maxLines = 1,
                            )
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
                                shape = RoundedCornerShape(10.dp),
                                color = if (isCurrent) Color(0xFF172136) else GdsColors.CardAlt,
                                border = BorderStroke(1.dp, if (isCurrent) GdsColors.Accent else GdsColors.Border),
                                modifier = Modifier.fillMaxWidth().clickable { vm.selectTrack(idx) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${idx + 1}. ${track.name}",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (track.size > 0L) {
                                            Text(NaturalSort.formatBytes(track.size), fontSize = 11.sp, color = GdsColors.TextMuted)
                                        }
                                    }
                                    if (isDone) {
                                        Spacer(Modifier.width(8.dp))
                                        DoneBadge()
                                    }
                                }
                            }
                        }
                    }
                }
                PlayerSubTab.CHAPTERS -> {
                    if (ui.chapters.isEmpty()) {
                        Text(
                            text = "No embedded chapters loaded (available when paired via Kindle Wi-Fi).",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.chapters.forEachIndexed { i, ch ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, GdsColors.Border),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        vm.seekToMs((ch.startSeconds * 1000.0).toLong())
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${i + 1}. ${ch.title}",
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        StatusBadge(NaturalSort.formatClock(ch.startSeconds.toLong()))
                                    }
                                }
                            }
                        }
                    }
                }
                PlayerSubTab.BOOKMARKS -> {
                    if (ui.bookmarks.isEmpty()) {
                        Text(
                            text = "No bookmarks yet. Tap Bookmark while listening.",
                            color = GdsColors.TextMuted,
                            fontSize = 13.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ui.bookmarks.asReversed().forEach { bm ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = GdsColors.CardAlt,
                                    border = BorderStroke(1.dp, GdsColors.Border),
                                    modifier = Modifier.fillMaxWidth().clickable { vm.jumpBookmark(bm) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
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
                                            )
                                            val meta = buildString {
                                                if (ui.playlist.size > 1) append("Track ${bm.trackIndex} · ")
                                                append(NaturalSort.formatClock(bm.posSeconds))
                                            }
                                            Text(meta, fontSize = 11.sp, color = GdsColors.TextMuted)
                                        }
                                        IconButton(onClick = { vm.deleteBookmark(bm) }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete Bookmark", tint = Color(0xFFFCA5A5), modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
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

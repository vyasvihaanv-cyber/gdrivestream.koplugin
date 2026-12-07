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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.NaturalSort
import java.util.Locale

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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = Icons.Default.LocalFireDepartment,
                        contentDescription = null,
                        tint = if (stats.currentStreakDays > 0) Color(0xFFF59E0B) else GdsColors.TextMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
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
            GdsCard(borderColor = GdsColors.Accent, containerColor = Color(0xFF141D2F)) {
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
                    BookCoverArt(title = kl.title.ifBlank { kl.trackName }, size = 54.dp)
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

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Continue Listening",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = GdsColors.TextPrimary,
                )
                if (ui.lastSyncAtMillis > 0L) {
                    Text(
                        text = ui.syncStatusText,
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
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

        if (ui.recentBooks.isEmpty()) {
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
                    text = "Pick an audiobook from your $provLabel library, or link your Kindle to sync playback position automatically.",
                    color = GdsColors.TextMuted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = { vm.selectTab(MainTab.LIBRARY) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Browse ${ui.creds?.providerDisplayName() ?: "Cloud"} Library", fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Link Kindle", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = onPickLocalAudio,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Local File", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                }
            }
        } else {
            ui.recentBooks.forEach { rec ->
                val isDone = ui.finishedIds.contains(rec.key)
                val isLoadedNow = ui.activeKey == rec.key && ui.playlist.isNotEmpty()
                val titleText = rec.title.ifBlank { rec.trackName }
                val progress = if (rec.durationSeconds != null && rec.durationSeconds > 0L) {
                    (rec.posSeconds.toFloat() / rec.durationSeconds.toFloat()).coerceIn(0f, 1f)
                } else null
                val pctLabel = progress?.let { "${Math.round(it * 100)}%" }
                val remainingLabel = rec.durationSeconds?.takeIf { it > rec.posSeconds }
                    ?.let { NaturalSort.formatClock(it - rec.posSeconds) + " left in track" }
                val lastPlayed = NaturalSort.relativeTime(rec.updatedAt)

                GdsCard(
                    borderColor = if (isLoadedNow) GdsColors.Accent else GdsColors.Border,
                    containerColor = if (isLoadedNow) Color(0xFF151E30) else GdsColors.Card,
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
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (isLoadedNow) GdsColors.Accent else GdsColors.CardAlt)
                                .clickable {
                                    if (isLoadedNow) vm.togglePlayPause() else vm.resumeRecent(rec)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Resume",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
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
        }
        Spacer(Modifier.height(6.dp))
    }
}

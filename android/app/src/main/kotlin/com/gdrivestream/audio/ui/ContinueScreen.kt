package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.NaturalSort

@Composable
fun ContinueScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ui.kindleLive?.let { kl ->
            GdsCard(borderColor = GdsColors.Accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DeviceBadge("Playing on Kindle")
                    Text(NaturalSort.formatClock(kl.posSeconds), fontSize = 12.sp, color = GdsColors.TextMuted)
                }
                Spacer(Modifier.height(6.dp))
                Text(kl.title.ifBlank { kl.trackName }, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    text = "Track ${kl.trackIndex}/${kl.trackCount}: ${kl.trackName}",
                    fontSize = 13.sp,
                    color = GdsColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { vm.takeOverFromKindle() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Take Over on Phone")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Continue Listening", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            OutlinedButton(
                onClick = { vm.syncAll(interactive = true) },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Pull Latest", fontSize = 12.sp, color = GdsColors.TextPrimary)
            }
        }

        if (ui.recentBooks.isEmpty()) {
            GdsCard {
                Text(
                    text = "No synced audiobooks yet. Start one from Library or tap Sync after playing on Kindle.",
                    color = GdsColors.TextMuted,
                    fontSize = 13.sp,
                )
            }
        } else {
            ui.recentBooks.forEach { rec ->
                val isDone = ui.finishedIds.contains(rec.key)
                GdsCard(
                    modifier = Modifier.clickable { vm.resumeRecent(rec) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rec.title.ifBlank { rec.trackName },
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Track ${rec.trackIndex}/${rec.trackCount} · ${NaturalSort.formatClock(rec.posSeconds)}",
                                fontSize = 12.sp,
                                color = GdsColors.TextMuted,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (rec.device.isNotBlank()) DeviceBadge(rec.device)
                            if (isDone) DoneBadge()
                        }
                    }
                }
            }
        }
    }
}

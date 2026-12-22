package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsSummary

@Composable
fun ListeningStatsDialog(
    stats: ListeningStatsSummary,
    onSelectGoalMinutes: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GdsColors.Card,
        titleContentColor = GdsColors.TextPrimary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.LocalFireDepartment,
                    contentDescription = "Listening streak",
                    tint = if (stats.currentStreakDays > 0) GdsColors.StreakAmber else GdsColors.TextMuted,
                    modifier = Modifier.size(22.dp),
                )
                Text("Listening Stats & Streaks", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Key Metrics Grid (2x2)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Current Streak",
                        value = "${stats.currentStreakDays}d",
                        accent = if (stats.currentStreakDays > 0) GdsColors.StreakGold else GdsColors.TextPrimary,
                    )
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Best Streak",
                        value = "${stats.longestStreakDays}d",
                        accent = GdsColors.BlueBadgeText,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "All-Time",
                        value = ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds),
                        accent = GdsColors.GreenText,
                    )
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Finished / Marks",
                        value = "${stats.booksFinished} / ${stats.bookmarksCount}",
                        accent = GdsColors.TextPrimary,
                    )
                }

                // Today's Daily Goal Progress
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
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
                        Text("Today's Goal", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = GdsColors.TextPrimary)
                        StatusBadge(
                            text = if (stats.goalMetToday) "Goal Met ★" else "${stats.todayMinutes} / ${stats.dailyGoalMinutes} min",
                            textColor = if (stats.goalMetToday) GdsColors.GreenText else GdsColors.BlueBadgeText,
                            bgColor = if (stats.goalMetToday) GdsColors.GreenBg else GdsColors.BlueBadgeBg,
                            borderColor = if (stats.goalMetToday) GdsColors.GreenBorder else GdsColors.BlueBadgeBorder,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { stats.goalProgress },
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp)),
                        color = if (stats.goalMetToday) GdsColors.Green else GdsColors.Accent,
                        trackColor = GdsColors.CardAlt,
                    )
                }

                // Last 7 Days Activity Bars
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(GdsColors.SurfaceElevated)
                        .border(1.dp, GdsColors.Border, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                ) {
                    Text("Last 7 Days", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = GdsColors.TextPrimary)
                    Spacer(Modifier.height(10.dp))
                    val maxMin = maxOf(stats.dailyGoalMinutes, stats.last7Days.maxOfOrNull { it.minutes } ?: 1, 1)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        stats.last7Days.forEach { day ->
                            val frac = (day.minutes.toFloat() / maxMin.toFloat()).coerceIn(0f, 1f)
                            val barColor = when {
                                day.goalMet -> GdsColors.Green
                                day.seconds > 0L -> GdsColors.Accent
                                else -> GdsColors.CardAlt
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                Text(
                                    text = if (day.minutes > 0) "${day.minutes}m" else "",
                                    fontSize = 9.sp,
                                    color = GdsColors.TextMuted,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    modifier = Modifier
                                        .width(18.dp)
                                        .height(64.dp),
                                    contentAlignment = Alignment.BottomCenter,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(maxOf(6f, 64f * frac).dp)
                                            .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                            .background(barColor),
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = day.dayLabel,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = GdsColors.TextMuted,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                // Daily Goal Picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Daily Target", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextMuted)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(15, 30, 45, 60).forEach { goal ->
                            val selected = stats.dailyGoalMinutes == goal
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                                border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                                onClick = { onSelectGoalMinutes(goal) },
                            ) {
                                Text(
                                    text = "${goal}m",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else GdsColors.TextPrimary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 7.dp).fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = GdsColors.Accent, fontWeight = FontWeight.Bold)
            }
        },
    )
}

@Composable
private fun StatTile(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    accent: Color,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(GdsColors.SurfaceElevated)
            .border(1.dp, GdsColors.Border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(text = value, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = accent)
        Spacer(Modifier.height(2.dp))
        Text(text = label, fontSize = 11.sp, color = GdsColors.TextMuted)
    }
}

package com.gdrivestream.audio.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsSummary

/**
 * Modal dialog displaying daily streak, 7-day listening activity bars,
 * total listening hours, and daily target picker without boxed tile borders.
 */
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
                    contentDescription = null,
                    tint = GdsColors.StreakAmber,
                    modifier = Modifier.size(22.dp),
                )
                Text("Listening Stats", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Current Streak",
                        value = "${stats.currentStreakDays}d",
                        accent = GdsColors.StreakAmber,
                    )
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Best Streak",
                        value = "${stats.longestStreakDays}d",
                        accent = GdsColors.Accent,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "Today",
                        value = "${stats.todayMinutes}m",
                        accent = if (stats.goalMetToday) GdsColors.Green else GdsColors.TextPrimary,
                    )
                    StatTile(
                        modifier = Modifier.weight(1f),
                        label = "All Time",
                        value = ListeningStatsManager.formatHoursAndMinutes(stats.totalSeconds),
                        accent = GdsColors.TextPrimary,
                    )
                }

                // Today's Daily Goal Progress
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(GdsColors.SurfaceElevated)
                        .padding(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Today's Goal", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = GdsColors.TextPrimary)
                        Text(
                            text = if (stats.goalMetToday) "Goal reached" else "${stats.todayMinutes} / ${stats.dailyGoalMinutes} min",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (stats.goalMetToday) GdsColors.GreenText else GdsColors.Accent,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { stats.goalProgress },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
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
                        .padding(12.dp),
                ) {
                    Text("Last 7 Days", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = GdsColors.TextPrimary)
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
                                    style = TextStyle(fontFeatureSettings = "tnum"),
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
                                    fontWeight = FontWeight.Medium,
                                    color = GdsColors.TextMuted,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                // Daily Goal Picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Daily Target", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextMuted)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(15, 30, 45, 60).forEach { goal ->
                            val selected = stats.dailyGoalMinutes == goal
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                                onClick = { onSelectGoalMinutes(goal) },
                            ) {
                                Text(
                                    text = "${goal}m",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.White else GdsColors.TextPrimary,
                                    textAlign = TextAlign.Center,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = GdsColors.Accent, fontWeight = FontWeight.SemiBold)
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
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        Spacer(Modifier.height(2.dp))
        Text(text = label, fontSize = 11.sp, color = GdsColors.TextMuted)
    }
}

package com.gdrivestream.audio.data

import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

data class ListeningStatsState(
    val dailySeconds: Map<String, Long> = emptyMap(),
    val longestStreakDays: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("longest_streak", longestStreakDays)
        put("days", JSONObject().apply {
            for ((day, sec) in dailySeconds) {
                if (sec > 0L) put(day, sec)
            }
        })
    }

    companion object {
        fun fromJson(obj: JSONObject?): ListeningStatsState {
            if (obj == null) return ListeningStatsState()
            val map = linkedMapOf<String, Long>()
            obj.optJSONObject("days")?.let { daysObj ->
                for (k in daysObj.keys()) {
                    val s = daysObj.optLong(k, 0L)
                    if (s > 0L) map[k] = s
                }
            }
            return ListeningStatsState(
                dailySeconds = map,
                longestStreakDays = obj.optInt("longest_streak", 0).coerceAtLeast(0),
            )
        }
    }
}

data class DayListeningStat(
    val dateKey: String,
    val dayLabel: String,
    val seconds: Long,
    val minutes: Int,
    val goalMet: Boolean,
)

data class ListeningStatsSummary(
    val todaySeconds: Long = 0L,
    val todayMinutes: Int = 0,
    val totalSeconds: Long = 0L,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val dailyGoalMinutes: Int = 30,
    val goalProgress: Float = 0f,
    val goalMetToday: Boolean = false,
    val booksFinished: Int = 0,
    val bookmarksCount: Int = 0,
    val last7Days: List<DayListeningStat> = emptyList(),
)

object ListeningStatsManager {
    const val STREAK_MIN_SECONDS = 60L
    private const val MAX_RETAINED_DAYS = 180L
    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun dateKey(date: LocalDate): String = DATE_FMT.format(date)

    fun recordSeconds(
        state: ListeningStatsState,
        deltaSeconds: Long,
        date: LocalDate = LocalDate.now(),
    ): ListeningStatsState {
        if (deltaSeconds <= 0L) return state
        val key = dateKey(date)
        val cutoff = dateKey(date.minusDays(MAX_RETAINED_DAYS))
        val updatedMap = linkedMapOf<String, Long>()
        for ((k, v) in state.dailySeconds) {
            if (k >= cutoff && v > 0L) {
                updatedMap[k] = v
            }
        }
        updatedMap[key] = (updatedMap[key] ?: 0L) + deltaSeconds
        val tempState = state.copy(dailySeconds = updatedMap)
        val streak = computeCurrentStreak(tempState, date)
        return ListeningStatsState(
            dailySeconds = updatedMap,
            longestStreakDays = maxOf(state.longestStreakDays, streak),
        )
    }

    fun computeCurrentStreak(
        state: ListeningStatsState,
        today: LocalDate = LocalDate.now(),
    ): Int {
        val todaySec = state.dailySeconds[dateKey(today)] ?: 0L
        var cursor = if (todaySec >= STREAK_MIN_SECONDS) today else today.minusDays(1L)
        var streak = 0
        while (streak < 3650) {
            val sec = state.dailySeconds[dateKey(cursor)] ?: 0L
            if (sec >= STREAK_MIN_SECONDS) {
                streak++
                cursor = cursor.minusDays(1L)
            } else {
                break
            }
        }
        return streak
    }

    fun computeSummary(
        state: ListeningStatsState,
        dailyGoalMinutes: Int,
        booksFinished: Int,
        bookmarksCount: Int,
        today: LocalDate = LocalDate.now(),
    ): ListeningStatsSummary {
        val safeGoalMin = dailyGoalMinutes.coerceIn(5, 360)
        val goalSec = safeGoalMin * 60L
        val todaySec = state.dailySeconds[dateKey(today)] ?: 0L
        val totalSec = state.dailySeconds.values.sum()
        val curStreak = computeCurrentStreak(state, today)
        val bestStreak = maxOf(state.longestStreakDays, curStreak)

        val days = (6 downTo 0).map { offset ->
            val d = today.minusDays(offset.toLong())
            val key = dateKey(d)
            val sec = state.dailySeconds[key] ?: 0L
            val label = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                .take(3)
            DayListeningStat(
                dateKey = key,
                dayLabel = label,
                seconds = sec,
                minutes = (sec / 60L).toInt(),
                goalMet = sec >= goalSec,
            )
        }

        return ListeningStatsSummary(
            todaySeconds = todaySec,
            todayMinutes = (todaySec / 60L).toInt(),
            totalSeconds = totalSec,
            currentStreakDays = curStreak,
            longestStreakDays = bestStreak,
            dailyGoalMinutes = safeGoalMin,
            goalProgress = (todaySec.toFloat() / goalSec.toFloat()).coerceIn(0f, 1f),
            goalMetToday = todaySec >= goalSec,
            booksFinished = booksFinished,
            bookmarksCount = bookmarksCount,
            last7Days = days,
        )
    }

    fun formatHoursAndMinutes(totalSeconds: Long): String {
        val safe = totalSeconds.coerceAtLeast(0L)
        val totalMin = safe / 60L
        val h = totalMin / 60L
        val m = totalMin % 60L
        return if (h > 0L) "${h}h ${m}m" else "${m}m"
    }
}

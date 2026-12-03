package com.gdrivestream.audio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ListeningStatsManagerTest {
    @Test
    fun recordsDailySecondsAndComputesConsecutiveStreaks() {
        val day1 = LocalDate.of(2026, 12, 1)
        val day2 = LocalDate.of(2026, 12, 2)
        val day3 = LocalDate.of(2026, 12, 3)

        var st = ListeningStatsState()
        st = ListeningStatsManager.recordSeconds(st, 900L, day1) // 15m
        st = ListeningStatsManager.recordSeconds(st, 1200L, day2) // 20m
        st = ListeningStatsManager.recordSeconds(st, 1800L, day3) // 30m

        val summary = ListeningStatsManager.computeSummary(
            state = st,
            dailyGoalMinutes = 30,
            booksFinished = 2,
            bookmarksCount = 5,
            today = day3,
        )

        assertEquals(3, summary.currentStreakDays)
        assertEquals(3, summary.longestStreakDays)
        assertEquals(30, summary.todayMinutes)
        assertTrue(summary.goalMetToday)
        assertEquals(3900L, summary.totalSeconds)
        assertEquals(2, summary.booksFinished)
        assertEquals(5, summary.bookmarksCount)
        assertEquals(7, summary.last7Days.size)
        assertTrue(summary.last7Days.last().goalMet)
    }

    @Test
    fun streakPersistsUntilTodayIsMissedAndResetsAfterGap() {
        val dec1 = LocalDate.of(2026, 12, 1)
        val dec2 = LocalDate.of(2026, 12, 2)
        val dec3 = LocalDate.of(2026, 12, 3)
        val dec4 = LocalDate.of(2026, 12, 4)

        var st = ListeningStatsState()
        st = ListeningStatsManager.recordSeconds(st, 600L, dec1)
        st = ListeningStatsManager.recordSeconds(st, 600L, dec2)

        // Morning of dec3 before listening yet -> yesterday's 2-day streak is still alive!
        val beforeListeningToday = ListeningStatsManager.computeSummary(st, 30, 0, 0, today = dec3)
        assertEquals(2, beforeListeningToday.currentStreakDays)
        assertFalse(beforeListeningToday.goalMetToday)

        // By dec4 after skipping dec3 completely -> active streak resets to 0 while best stays 2
        val afterSkippedDay = ListeningStatsManager.computeSummary(st, 30, 0, 0, today = dec4)
        assertEquals(0, afterSkippedDay.currentStreakDays)
        assertEquals(2, afterSkippedDay.longestStreakDays)
    }

    @Test
    fun jsonRoundTripPreservesStatsState() {
        val day = LocalDate.of(2026, 12, 3)
        val original = ListeningStatsManager.recordSeconds(ListeningStatsState(), 3660L, day)
        val decoded = ListeningStatsState.fromJson(original.toJson())
        assertEquals(original.longestStreakDays, decoded.longestStreakDays)
        assertEquals(3660L, decoded.dailySeconds["2026-12-03"])
        assertEquals("1h 1m", ListeningStatsManager.formatHoursAndMinutes(3660L))
    }
}

package com.gdrivestream.audio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalSortTest {
    @Test
    fun naturalSortingOrdersNumericChunksProperly() {
        val raw = listOf("Track 10.mp3", "Track 2.mp3", "track 1.mp3", "Track 11.mp3")
        val sorted = raw.sortedWith { a, b -> NaturalSort.compare(a, b) }
        assertEquals(listOf("track 1.mp3", "Track 2.mp3", "Track 10.mp3", "Track 11.mp3"), sorted)
    }

    @Test
    fun safeFileIdReplacesDisallowedChars() {
        assertEquals("abc_123-Z", NaturalSort.safeFileId("abc/123-Z"))
        assertEquals("unknown", NaturalSort.safeFileId(""))
    }

    @Test
    fun smartRewindMatchesKindleTiers() {
        assertEquals(0L, NaturalSort.smartRewindSeconds(25L, enabled = true))
        assertEquals(5L, NaturalSort.smartRewindSeconds(45L, enabled = true))
        assertEquals(10L, NaturalSort.smartRewindSeconds(600L, enabled = true))
        assertEquals(20L, NaturalSort.smartRewindSeconds(4000L, enabled = true))
        assertEquals(0L, NaturalSort.smartRewindSeconds(4000L, enabled = false))
    }

    @Test
    fun formatClockFormatsMinutesAndHours() {
        assertEquals("0:05", NaturalSort.formatClock(5L))
        assertEquals("12:34", NaturalSort.formatClock(754L))
        assertEquals("1:01:05", NaturalSort.formatClock(3665L))
        assertTrue(NaturalSort.formatBytes(1536L).contains("KB"))
    }

    @Test
    fun relativeTimeUsesReadableBuckets() {
        val now = 1_000_000_000L
        assertEquals("", NaturalSort.relativeTime(0L, now))
        assertEquals("just now", NaturalSort.relativeTime(now - 10, now))
        assertEquals("5m ago", NaturalSort.relativeTime(now - 5 * 60, now))
        assertEquals("3h ago", NaturalSort.relativeTime(now - 3 * 3600, now))
        assertEquals("2d ago", NaturalSort.relativeTime(now - 2 * 86400, now))
        assertEquals("2w ago", NaturalSort.relativeTime(now - 15 * 86400, now))
        assertEquals("2mo ago", NaturalSort.relativeTime(now - 60 * 86400, now))
        assertEquals("1y ago", NaturalSort.relativeTime(now - 400 * 86400, now))
    }
}

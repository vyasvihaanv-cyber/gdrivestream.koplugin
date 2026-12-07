package com.gdrivestream.audio.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepTimerStateTest {
    @Test
    fun labelsDescribeEachMode() {
        assertEquals("Sleep: Off", SleepTimerState().label)
        assertEquals("Sleep: 15m", SleepTimerState(minutesRemaining = 15).label)
        assertEquals("Sleep: Track End", SleepTimerState(endOfTrack = true).label)
        assertEquals("Sleep: Chapter End", SleepTimerState(endOfChapter = true).label)
    }
}

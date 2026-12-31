package com.gdrivestream.audio.player

import com.gdrivestream.audio.model.ThemeMode
import com.gdrivestream.audio.model.UserPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SleepTimerStateTest {
    @Test
    fun labelsDescribeEachMode() {
        assertEquals("Sleep: Off", SleepTimerState().label)
        assertEquals("Sleep: 15m", SleepTimerState(minutesRemaining = 15).label)
        assertEquals("Sleep: Track End", SleepTimerState(endOfTrack = true).label)
        assertEquals("Sleep: Chapter End", SleepTimerState(endOfChapter = true).label)
    }

    @Test
    fun themeModeResolvesSafely() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromId("system"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromId("dark"))
        assertEquals(ThemeMode.AMOLED, ThemeMode.fromId("amoled"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromId("light"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromId("unknown"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromId(null))
    }

    @Test
    fun userPrefsIncludeThemeAndShakeDefaults() {
        val prefs = UserPrefs()
        assertEquals(ThemeMode.DARK.id, prefs.themeMode)
        assertFalse(prefs.shakeToExtendSleep)
    }
}

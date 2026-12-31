package com.gdrivestream.audio.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SleepTimerState(
    val minutesRemaining: Int = 0,
    val endOfTrack: Boolean = false,
    val endOfChapter: Boolean = false,
) {
    val label: String
        get() = when {
            endOfChapter -> "Sleep: Chapter End"
            endOfTrack -> "Sleep: Track End"
            minutesRemaining > 0 -> "Sleep: ${minutesRemaining}m"
            else -> "Sleep: Off"
        }
}

class SleepTimerManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tickerJob: Job? = null
    private var deadlineMillis: Long? = null
    private var onExpired: (() -> Unit)? = null

    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    fun setOnExpired(callback: () -> Unit) {
        onExpired = callback
    }

    fun cycle(): SleepTimerState {
        val cur = _state.value
        val next = when {
            cur.endOfChapter -> 0
            cur.endOfTrack -> -2 // end of chapter
            cur.minutesRemaining <= 0 -> 15
            cur.minutesRemaining <= 15 -> 30
            cur.minutesRemaining <= 30 -> 45
            cur.minutesRemaining <= 45 -> 60
            else -> -1 // end of track
        }
        cancel()
        when {
            next == -1 -> _state.value = SleepTimerState(minutesRemaining = 0, endOfTrack = true)
            next == -2 -> _state.value = SleepTimerState(minutesRemaining = 0, endOfChapter = true)
            next > 0 -> startDeadline(System.currentTimeMillis() + next * 60_000L, next)
        }
        return _state.value
    }

    private fun startDeadline(endMs: Long, initialMinutes: Int) {
        deadlineMillis = endMs
        _state.value = SleepTimerState(minutesRemaining = initialMinutes, endOfTrack = false, endOfChapter = false)
        tickerJob = scope.launch {
            while (true) {
                delay(5_000L)
                val d = deadlineMillis ?: break
                val remMs = d - System.currentTimeMillis()
                if (remMs <= 0L) {
                    cancel()
                    onExpired?.invoke()
                    break
                }
                val mins = ((remMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                _state.value = SleepTimerState(minutesRemaining = mins, endOfTrack = false, endOfChapter = false)
            }
        }
    }

    fun setMinutes(minutes: Int) {
        cancel()
        val m = minutes.coerceIn(0, 240)
        if (m > 0) {
            startDeadline(System.currentTimeMillis() + m * 60_000L, m)
        }
    }

    fun extendMinutes(addMinutes: Int = 5) {
        val delta = addMinutes.coerceIn(1, 60)
        val curDeadline = deadlineMillis
        if (curDeadline != null && _state.value.minutesRemaining > 0) {
            val newEnd = (curDeadline + delta * 60_000L)
                .coerceAtMost(System.currentTimeMillis() + 240 * 60_000L)
            val mins = (((newEnd - System.currentTimeMillis()) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            tickerJob?.cancel()
            tickerJob = null
            startDeadline(newEnd, mins)
        } else {
            setMinutes(delta)
        }
    }

    fun setEndOfTrack() {
        cancel()
        _state.value = SleepTimerState(minutesRemaining = 0, endOfTrack = true)
    }

    fun setEndOfChapter() {
        cancel()
        _state.value = SleepTimerState(minutesRemaining = 0, endOfChapter = true)
    }

    fun clearEndOfTrack(): Boolean {
        val was = _state.value.endOfTrack
        if (was) {
            _state.value = SleepTimerState()
        }
        return was
    }

    fun clearEndOfChapter(): Boolean {
        val was = _state.value.endOfChapter
        if (was) {
            _state.value = SleepTimerState()
        }
        return was
    }

    fun cancel() {
        tickerJob?.cancel()
        tickerJob = null
        deadlineMillis = null
        _state.value = SleepTimerState()
    }
}

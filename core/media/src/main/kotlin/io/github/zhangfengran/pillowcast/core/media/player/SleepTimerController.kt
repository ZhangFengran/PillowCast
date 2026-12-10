/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.player

import io.github.zhangfengran.pillowcast.core.model.SleepTimerMode
import io.github.zhangfengran.pillowcast.core.model.SleepTimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Manages sleep timer countdowns:
 * - Fixed/custom duration with smooth volume fade-out during the final N seconds (PRD §4.4.3)
 * - Automatically pauses countdown whenever audio playback is paused, and resumes when playing
 * - Shake-to-extend (+10 min) restoring volume immediately
 * - Stop after current episode or after N episodes
 */
class SleepTimerController(
    private val scope: CoroutineScope,
    private val onTimerExpired: () -> Unit,
    private val onVolumeChange: (Float) -> Unit = {},
    private val fadeOutDurationMsProvider: () -> Long = { 30_000L },
    private val tickIntervalMs: Long = 1000L,
) {
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private var timerJob: Job? = null

    @Volatile
    private var isPlaybackActive: Boolean = true

    fun setPlaybackActive(playing: Boolean) {
        isPlaybackActive = playing
        val current = _state.value
        if (current.mode == SleepTimerMode.DURATION) {
            if (!playing && current.isFadingOut) {
                onVolumeChange(1.0f)
            }
            _state.value = current.copy(
                isPaused = !playing,
                isFadingOut = if (!playing) false else current.isFadingOut,
            )
        }
    }

    fun startMinutes(minutes: Int) {
        val clampedMinutes = minutes.coerceAtLeast(1)
        startDurationMs(clampedMinutes * 60_000L)
    }

    fun startDurationMs(durationMs: Long) {
        timerJob?.cancel()
        onVolumeChange(1.0f)
        val total = durationMs.coerceAtLeast(1000L)
        _state.value = SleepTimerState(
            mode = SleepTimerMode.DURATION,
            remainingMs = total,
            totalDurationMs = total,
            isFadingOut = false,
            isPaused = !isPlaybackActive,
        )

        timerJob = scope.launch {
            var remaining = total
            val pollStepMs = minOf(250L, tickIntervalMs)
            while (remaining > 0L) {
                if (!isPlaybackActive) {
                    if (!_state.value.isPaused) {
                        _state.value = _state.value.copy(isPaused = true, isFadingOut = false)
                    }
                    delay(pollStepMs)
                    continue
                }

                val step = minOf(tickIntervalMs, remaining)
                delay(step)
                if (!isPlaybackActive) {
                    // Playback paused during this tick; hold remaining time without decrementing
                    _state.value = _state.value.copy(isPaused = true, isFadingOut = false)
                    continue
                }

                remaining -= step

                val fadeMs = fadeOutDurationMsProvider().coerceAtLeast(0L)
                val fading = fadeMs > 0L && remaining in 1L..fadeMs
                if (fading) {
                    val ratio = (remaining.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
                    val volume = (0.05f + 0.95f * ratio * ratio).coerceIn(0.05f, 1.0f)
                    onVolumeChange(volume)
                }

                _state.value = _state.value.copy(
                    remainingMs = remaining,
                    isFadingOut = fading,
                    isPaused = false,
                )
            }
            _state.value = SleepTimerState()
            onTimerExpired()
            onVolumeChange(1.0f)
        }
    }

    fun startEndOfEpisode() {
        timerJob?.cancel()
        onVolumeChange(1.0f)
        _state.value = SleepTimerState(
            mode = SleepTimerMode.END_OF_EPISODE,
            remainingMs = 0L,
            totalDurationMs = 0L,
            remainingEpisodes = 1,
        )
    }

    fun startAfterEpisodes(episodes: Int) {
        val count = episodes.coerceAtLeast(1)
        if (count == 1) {
            startEndOfEpisode()
            return
        }
        timerJob?.cancel()
        onVolumeChange(1.0f)
        _state.value = SleepTimerState(
            mode = SleepTimerMode.AFTER_N_EPISODES,
            remainingMs = 0L,
            totalDurationMs = 0L,
            remainingEpisodes = count,
        )
    }

    /** Extends an active duration timer by [extraMinutes] (e.g. shake-to-extend +10m). */
    fun extendByMinutes(extraMinutes: Int = 10): Boolean {
        val current = _state.value
        if (current.mode != SleepTimerMode.DURATION) return false
        val newRemaining = current.remainingMs + extraMinutes.coerceAtLeast(1) * 60_000L
        startDurationMs(newRemaining)
        return true
    }

    /** Called by the playback controller when the current episode finishes naturally. */
    fun notifyEpisodeEnded(): Boolean {
        val current = _state.value
        return when (current.mode) {
            SleepTimerMode.END_OF_EPISODE -> {
                _state.value = SleepTimerState()
                onTimerExpired()
                onVolumeChange(1.0f)
                true
            }
            SleepTimerMode.AFTER_N_EPISODES -> {
                val left = current.remainingEpisodes - 1
                if (left <= 0) {
                    _state.value = SleepTimerState()
                    onTimerExpired()
                    onVolumeChange(1.0f)
                    true
                } else {
                    _state.value = current.copy(remainingEpisodes = left)
                    false
                }
            }
            else -> false
        }
    }

    fun cancel() {
        timerJob?.cancel()
        timerJob = null
        onVolumeChange(1.0f)
        _state.value = SleepTimerState()
    }
}

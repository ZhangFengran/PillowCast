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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coordinates smooth perceptual volume fade-out whenever playback is paused or stopped,
 * and gentle volume restoration when playback resumes, avoiding abrupt audio cutoffs
 * during bedtime listening.
 *
 * All callbacks are expected to run on the player's main/application looper (via [scope]).
 */
class PlaybackVolumeFader(
    private val scope: CoroutineScope,
    private val getVolume: () -> Float,
    private val setVolume: (Float) -> Unit,
    private val isPlaying: () -> Boolean,
    private val doPause: () -> Unit,
    private val doStop: () -> Unit,
    private val doPlay: () -> Unit,
    private val fadeOutDurationMs: Long = DEFAULT_FADE_OUT_MS,
    private val fadeInDurationMs: Long = DEFAULT_FADE_IN_MS,
    private val stepIntervalMs: Long = DEFAULT_STEP_INTERVAL_MS,
    private val postPauseRestoreDelayMs: Long = DEFAULT_POST_PAUSE_RESTORE_DELAY_MS,
) {
    private var fadeJob: Job? = null
    private var fadingOut: Boolean = false
    private var pendingTerminalAction: TerminalAction? = null
    private var restoreVolume: Float = 1.0f
    private var pausedAtZeroByFade: Boolean = false

    private enum class TerminalAction {
        PAUSE,
        STOP,
    }

    val isFadingOut: Boolean
        get() = fadingOut

    /**
     * Records an external volume change (e.g. SleepTimer fade-out or user resetting to 1.0f).
     */
    fun onExternalVolumeSet(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        restoreVolume = clamped
        if (!fadingOut) {
            setVolume(clamped)
        }
    }

    fun requestPause() {
        startFadeOut(TerminalAction.PAUSE)
    }

    fun requestStop() {
        startFadeOut(TerminalAction.STOP)
    }

    fun requestPlay() {
        val wasFadingOut = fadingOut
        val wasPausedAtZero = pausedAtZeroByFade
        cancelPendingFade()

        val target = if (restoreVolume <= MIN_AUDIBLE_TARGET) 1.0f else restoreVolume
        restoreVolume = target

        val currentVol = getVolume().coerceIn(0f, 1f)
        val shouldFadeIn = (wasFadingOut || wasPausedAtZero || currentVol < target - SILENCE_THRESHOLD) &&
            fadeInDurationMs > 0L

        if (shouldFadeIn) {
            val startVol = if (wasFadingOut) currentVol else 0f
            setVolume(startVol)
            doPlay()
            fadeJob = scope.launch {
                val steps = (fadeInDurationMs / stepIntervalMs).toInt().coerceAtLeast(1)
                for (step in 1..steps) {
                    delay(stepIntervalMs)
                    val progress = step.toFloat() / steps.toFloat()
                    val vol = startVol + (target - startVol) * progress
                    setVolume(vol.coerceIn(0f, 1f))
                }
                setVolume(target)
                fadeJob = null
            }
        } else {
            if (currentVol != target) {
                setVolume(target)
            }
            doPlay()
        }
    }

    fun cancel() {
        cancelPendingFade()
    }

    private fun startFadeOut(action: TerminalAction) {
        if (fadingOut) {
            // Upgrade PAUSE -> STOP if stop is requested while already fading out; otherwise keep fading smoothly.
            if (action == TerminalAction.STOP) {
                pendingTerminalAction = TerminalAction.STOP
            }
            return
        }

        val currentVol = getVolume().coerceIn(0f, 1f)
        if (!isPlaying() || currentVol <= SILENCE_THRESHOLD || fadeOutDurationMs <= 0L) {
            cancelPendingFade()
            executeTerminalAction(action)
            if (currentVol <= SILENCE_THRESHOLD) {
                pausedAtZeroByFade = true
            }
            return
        }

        cancelPendingFade()
        restoreVolume = currentVol
        fadingOut = true
        pendingTerminalAction = action

        fadeJob = scope.launch {
            val steps = (fadeOutDurationMs / stepIntervalMs).toInt().coerceAtLeast(1)
            for (step in 1..steps) {
                delay(stepIntervalMs)
                val remaining = 1f - (step.toFloat() / steps.toFloat())
                // Perceptual quadratic curve gives a natural, pillow-soft taper to silence
                val nextVol = (currentVol * remaining * remaining).coerceIn(0f, 1f)
                setVolume(nextVol)
            }
            setVolume(0f)

            val terminal = pendingTerminalAction ?: action
            fadingOut = false
            pendingTerminalAction = null
            pausedAtZeroByFade = true
            executeTerminalAction(terminal)

            // Wait briefly for AudioTrack buffers to settle silently before restoring volume
            if (postPauseRestoreDelayMs > 0L) {
                delay(postPauseRestoreDelayMs)
            }
            if (!isPlaying() && !fadingOut) {
                setVolume(restoreVolume.takeIf { it > MIN_AUDIBLE_TARGET } ?: 1.0f)
            }
            fadeJob = null
        }
    }

    private fun executeTerminalAction(action: TerminalAction) {
        when (action) {
            TerminalAction.PAUSE -> doPause()
            TerminalAction.STOP -> doStop()
        }
    }

    private fun cancelPendingFade() {
        fadeJob?.cancel()
        fadeJob = null
        fadingOut = false
        pendingTerminalAction = null
        pausedAtZeroByFade = false
    }

    companion object {
        const val DEFAULT_FADE_OUT_MS = 650L
        const val DEFAULT_FADE_IN_MS = 180L
        const val DEFAULT_STEP_INTERVAL_MS = 25L
        const val DEFAULT_POST_PAUSE_RESTORE_DELAY_MS = 80L
        private const val SILENCE_THRESHOLD = 0.02f
        private const val MIN_AUDIBLE_TARGET = 0.05f
    }
}

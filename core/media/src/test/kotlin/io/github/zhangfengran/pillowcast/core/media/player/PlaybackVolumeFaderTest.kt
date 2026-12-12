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

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackVolumeFaderTest {

    @Test
    fun `requestPause fades volume smoothly to zero before pausing and restores volume afterward`() = runTest {
        var volume = 1.0f
        var playing = true
        var pauseCount = 0
        val recordedVolumes = mutableListOf<Float>()

        val fader = PlaybackVolumeFader(
            scope = this,
            getVolume = { volume },
            setVolume = { v ->
                volume = v
                recordedVolumes += v
            },
            isPlaying = { playing },
            doPause = {
                assertEquals(0f, volume, 0.001f)
                playing = false
                pauseCount++
            },
            doStop = {},
            doPlay = { playing = true },
            fadeOutDurationMs = 500L,
            stepIntervalMs = 50L,
            postPauseRestoreDelayMs = 80L,
        )

        fader.requestPause()
        assertTrue(fader.isFadingOut)
        assertEquals(0, pauseCount)

        // Halfway through fade-out: still playing, volume strictly lower than 1.0f and above 0f
        advanceTimeBy(250L)
        assertEquals(0, pauseCount)
        assertTrue(volume < 0.5f && volume > 0.05f)

        // Complete fade-out
        advanceTimeBy(260L)
        assertEquals(1, pauseCount)
        assertFalse(playing)
        assertFalse(fader.isFadingOut)

        // After settle delay, volume is restored cleanly for future playback
        advanceUntilIdle()
        assertEquals(1.0f, volume, 0.001f)

        // Check fade steps before pause were monotonically decreasing
        val fadePart = recordedVolumes.dropLast(1)
        assertTrue(fadePart.size >= 5)
        for (i in 1 until fadePart.size) {
            assertTrue("Expected non-increasing fade at $i: $fadePart", fadePart[i] <= fadePart[i - 1])
        }
    }

    @Test
    fun `requestStop fades volume smoothly before stopping`() = runTest {
        var volume = 0.8f
        var playing = true
        var stopCount = 0

        val fader = PlaybackVolumeFader(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isPlaying = { playing },
            doPause = {},
            doStop = {
                assertEquals(0f, volume, 0.001f)
                playing = false
                stopCount++
            },
            doPlay = { playing = true },
            fadeOutDurationMs = 400L,
            stepIntervalMs = 50L,
            postPauseRestoreDelayMs = 50L,
        )

        fader.requestStop()
        advanceTimeBy(200L)
        assertEquals(0, stopCount)
        assertTrue(volume in 0.01f..0.4f)

        advanceUntilIdle()
        assertEquals(1, stopCount)
        assertFalse(playing)
        assertEquals(0.8f, volume, 0.001f)
    }

    @Test
    fun `requestPlay during fade-out cancels pause and ramps volume back up`() = runTest {
        var volume = 1.0f
        var playing = true
        var pauseCount = 0
        var playCount = 0

        val fader = PlaybackVolumeFader(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isPlaying = { playing },
            doPause = {
                playing = false
                pauseCount++
            },
            doStop = {},
            doPlay = {
                playing = true
                playCount++
            },
            fadeOutDurationMs = 500L,
            fadeInDurationMs = 150L,
            stepIntervalMs = 50L,
        )

        fader.requestPause()
        advanceTimeBy(250L)
        assertTrue(fader.isFadingOut)
        assertTrue(volume < 0.5f)

        // User changes mind and resumes playback mid-fade
        fader.requestPlay()
        assertFalse(fader.isFadingOut)
        assertEquals(1, playCount)

        advanceUntilIdle()
        assertEquals(0, pauseCount)
        assertTrue(playing)
        assertEquals(1.0f, volume, 0.001f)
    }

    @Test
    fun `requestPause pauses immediately when volume is already silent`() = runTest {
        var volume = 0f
        var playing = true
        var pauseCount = 0

        val fader = PlaybackVolumeFader(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isPlaying = { playing },
            doPause = {
                playing = false
                pauseCount++
            },
            doStop = {},
            doPlay = { playing = true },
        )

        fader.requestPause()
        assertEquals(1, pauseCount)
        assertFalse(fader.isFadingOut)

        // Resuming from silent state restores audible volume
        fader.requestPlay()
        advanceUntilIdle()
        assertTrue(playing)
        assertEquals(1.0f, volume, 0.001f)
    }
}

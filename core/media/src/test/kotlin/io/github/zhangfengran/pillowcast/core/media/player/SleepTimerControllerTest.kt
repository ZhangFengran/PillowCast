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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerControllerTest {

    @Test
    fun `duration countdown fades volume and triggers callback at zero`() = runTest {
        var expired = false
        val volumes = mutableListOf<Float>()
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = { expired = true },
            onVolumeChange = { volumes.add(it) },
            fadeOutDurationMsProvider = { 2000L },
            tickIntervalMs = 1000L,
        )

        controller.startDurationMs(3000L)
        assertTrue(controller.state.value.isActive)
        assertEquals(SleepTimerMode.DURATION, controller.state.value.mode)

        advanceTimeBy(2000L)
        runCurrent()
        assertEquals(1000L, controller.state.value.remainingMs)
        assertTrue(controller.state.value.isFadingOut)
        assertTrue(volumes.last() < 0.9f)
        assertFalse(expired)

        advanceTimeBy(1000L)
        runCurrent()
        assertTrue(expired)
        assertFalse(controller.state.value.isActive)
        assertEquals(1.0f, volumes.last(), 0.001f)
    }

    @Test
    fun `shake extend adds minutes and restores full volume`() = runTest {
        var latestVolume = 1.0f
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = {},
            onVolumeChange = { latestVolume = it },
            fadeOutDurationMsProvider = { 2000L },
            tickIntervalMs = 1000L,
        )

        controller.startDurationMs(3000L)
        advanceTimeBy(2000L)
        runCurrent()
        assertTrue(controller.state.value.isFadingOut)
        assertTrue(latestVolume < 1.0f)

        assertTrue(controller.extendByMinutes(10))
        assertEquals(1.0f, latestVolume, 0.001f)
        assertFalse(controller.state.value.isFadingOut)
        assertTrue(controller.state.value.remainingMs >= 600_000L)
        controller.cancel()
    }

    @Test
    fun `after N episodes stops only when remaining count reaches zero`() = runTest {
        var expired = false
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = { expired = true },
        )

        controller.startAfterEpisodes(3)
        assertEquals(SleepTimerMode.AFTER_N_EPISODES, controller.state.value.mode)
        assertEquals(3, controller.state.value.remainingEpisodes)

        assertFalse(controller.notifyEpisodeEnded())
        assertEquals(2, controller.state.value.remainingEpisodes)
        assertFalse(expired)

        assertFalse(controller.notifyEpisodeEnded())
        assertEquals(1, controller.state.value.remainingEpisodes)
        assertFalse(expired)

        assertTrue(controller.notifyEpisodeEnded())
        assertTrue(expired)
        assertFalse(controller.state.value.isActive)
    }

    @Test
    fun `end of episode mode pauses when episode ends`() = runTest {
        var expired = false
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = { expired = true },
        )

        controller.startEndOfEpisode()
        assertEquals(SleepTimerMode.END_OF_EPISODE, controller.state.value.mode)
        assertFalse(expired)

        assertTrue(controller.notifyEpisodeEnded())
        assertTrue(expired)
        assertFalse(controller.state.value.isActive)
    }

    @Test
    fun `cancel stops active countdown without triggering callback`() = runTest {
        var expired = false
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = { expired = true },
        )

        controller.startDurationMs(5000L)
        advanceTimeBy(1000L)
        controller.cancel()
        advanceTimeBy(10_000L)

        assertFalse(expired)
        assertFalse(controller.state.value.isActive)
    }

    @Test
    fun `countdown pauses when audio pauses and resumes when audio plays`() = runTest {
        var expired = false
        val controller = SleepTimerController(
            scope = this,
            onTimerExpired = { expired = true },
            tickIntervalMs = 1000L,
        )

        controller.setPlaybackActive(true)
        controller.startDurationMs(3000L)
        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(2000L, controller.state.value.remainingMs)
        assertFalse(controller.state.value.isPaused)

        // Pause audio for 10 seconds — remaining time must stay frozen at 2000ms
        controller.setPlaybackActive(false)
        assertTrue(controller.state.value.isPaused)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2000L, controller.state.value.remainingMs)
        assertFalse(expired)

        // Resume audio — remaining 2 seconds finish and trigger expiry
        controller.setPlaybackActive(true)
        assertFalse(controller.state.value.isPaused)
        advanceTimeBy(2500L)
        runCurrent()
        assertTrue(expired)
        assertFalse(controller.state.value.isActive)
    }
}

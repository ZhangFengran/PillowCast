/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.model

enum class PlaybackMode {
    SEQUENTIAL,
    REPEAT_ONE,
    REPEAT_ALL,
    SHUFFLE,
}

enum class SleepTimerMode {
    OFF,
    DURATION,
    END_OF_EPISODE,
    AFTER_N_EPISODES,
}

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val remainingEpisodes: Int = 0,
    val isFadingOut: Boolean = false,
    val isPaused: Boolean = false,
) {
    val isActive: Boolean
        get() = mode != SleepTimerMode.OFF
}

enum class StorageLocation {
    PUBLIC_MUSIC,
    APP_PRIVATE,
}

enum class TrackSortOrder {
    DOWNLOAD_TIME_DESC,
    DOWNLOAD_TIME_ASC,
    AUTHOR_ASC,
    TITLE_ASC,
}

data class AppSettings(
    val storageLocation: StorageLocation = StorageLocation.PUBLIC_MUSIC,
    val defaultSpeed: Float = 1.0f,
    val rewindSeconds: Int = 15,
    val forwardSeconds: Int = 30,
    val pauseOnAudioNoisy: Boolean = true,
    val customParserEndpoint: String = "",
    val trackSortOrder: TrackSortOrder = TrackSortOrder.DOWNLOAD_TIME_DESC,
    val playbackMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    val lastPlayedTrackId: String? = null,
    // M2 settings
    val writeMetadataTags: Boolean = true,
    val wifiOnlyDownload: Boolean = false,
    val maxConcurrentDownloads: Int = 2,
    val sleepFadeOutSeconds: Int = 30,
    val shakeToExtendEnabled: Boolean = true,
    val keepAliveGuideShown: Boolean = false,
    // M3 settings (Online play)
    val wifiOnlyOnlinePlay: Boolean = false,
    val onlineCacheLimitMb: Int = 500,
    val mobileDataOnlineNoticeShown: Boolean = false,
    // M4 settings (Sleep & Library enhancements)
    val clipboardAutoDetectEnabled: Boolean = true,
    val autoCheckCollectionUpdates: Boolean = true,
    val skipSilenceEnabled: Boolean = false,
    val volumeNormalizationEnabled: Boolean = false,
    val rewindOnTimerStopSeconds: Int = 30,
    val nightlyAutoTimerEnabled: Boolean = false,
    val nightlyAutoTimerStartHour: Int = 22,
    val nightlyAutoTimerMinutes: Int = 30,
)

object PlaybackSpeedPresets {
    /** 0.5x to 2.0x in 0.1 steps (16 presets) per PRD §4.4.2. */
    val STEPS: List<Float> = (5..20).map { it / 10f }

    fun clamp(speed: Float): Float {
        val rounded = (speed * 10).toInt() / 10f
        return rounded.coerceIn(0.5f, 2.0f)
    }
}

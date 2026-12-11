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

data class AudioCollection(
    val id: String,
    val name: String,
    val author: String,
    val coverUrl: String? = null,
    val totalEpisodes: Int = 0,
    val downloadedEpisodes: Int = 0,
    val onlineEpisodes: Int = 0,
    val isOnlineOnly: Boolean = false,
    val isSubscribed: Boolean = false,
    val customSpeed: Float? = null,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val lastPlayedTrackId: String? = null,
    val lastPlayedEpisodeNumber: Int? = null,
    val updatedAt: Long = 0L,
)

data class Track(
    val id: String,
    val collectionId: String? = null,
    val episodeNumber: Int? = null,
    val title: String,
    val author: String,
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val localPath: String,
    val fileSizeBytes: Long = 0L,
    val downloadedAt: Long = 0L,
    val isCompleted: Boolean = false,
    val isBackgroundMusicOnly: Boolean = false,
    val isOnlineOnly: Boolean = false,
    val progressMs: Long = 0L,
    val lastPlayedAt: Long = 0L,
)

enum class DownloadStatus {
    QUEUED,
    PARSING,
    DOWNLOADING,
    EXTRACTING,
    COMPLETED,
    FAILED,
    PAUSED,
}

data class DownloadTask(
    val id: Long = 0L,
    val trackId: String,
    val collectionId: String? = null,
    val collectionName: String? = null,
    val episodeNumber: Int? = null,
    val title: String,
    val author: String,
    val coverUrl: String? = null,
    val sourceUrl: String,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,
    val retryCount: Int = 0,
    val errorMessage: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class DouyinAccountProfile(
    val isLoggedIn: Boolean = false,
    val nickname: String = "",
    val avatarUrl: String? = null,
    val savedAtMs: Long = 0L,
)

data class BilibiliAccountProfile(
    val isLoggedIn: Boolean = false,
    val userId: Long = 0L,
    val nickname: String = "",
    val avatarUrl: String? = null,
    val hasRefreshToken: Boolean = false,
    val savedAtMs: Long = 0L,
    val lastRefreshedAtMs: Long = 0L,
    val lastValidatedAtMs: Long = 0L,
)

data class AudioPlaylist(
    val id: Long = 0L,
    val name: String,
    val isFavorites: Boolean = false,
    val trackCount: Int = 0,
    val createdAt: Long = 0L,
)

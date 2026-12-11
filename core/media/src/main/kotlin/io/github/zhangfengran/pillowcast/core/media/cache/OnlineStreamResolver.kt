/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.cache

import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.parser.DouyinParser
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class ResolvedStream(
    val awemeId: String,
    val url: String,
    val isAudioOnly: Boolean,
    val isBackgroundMusicOnly: Boolean,
    val requestHeaders: Map<String, String> = emptyMap(),
    val resolvedAtMs: Long = System.currentTimeMillis(),
)

/**
 * In-memory transient stream URL resolver for online playback (PRD §4.7.2).
 * Never persists CDN URLs to disk/database; automatically re-parses by `awemeId`
 * when a cached URL ages out or fails with HTTP 403/410.
 */
@Singleton
class OnlineStreamResolver @Inject constructor(
    private val parser: DouyinParser,
) {
    private val memoryCache = ConcurrentHashMap<String, ResolvedStream>()

    fun seedFromParsedVideo(video: ParsedVideo): ResolvedStream? {
        val stream = selectBestStream(video) ?: return null
        memoryCache[video.awemeId] = stream
        return stream
    }

    fun invalidate(awemeId: String) {
        memoryCache.remove(awemeId)
    }

    suspend fun resolve(awemeId: String, forceRefresh: Boolean = false): ResolvedStream {
        if (!forceRefresh) {
            val cached = memoryCache[awemeId]
            if (cached != null && (System.currentTimeMillis() - cached.resolvedAtMs) < MAX_URL_AGE_MS) {
                return cached
            }
        }
        val freshVideo = parser.parseVideo(awemeId)
        val freshStream = selectBestStream(freshVideo)
            ?: throw IOException("未能刷新该作品的在线播放地址")
        memoryCache[awemeId] = freshStream
        return freshStream
    }

    private fun selectBestStream(video: ParsedVideo): ResolvedStream? {
        return when {
            !video.audioOnlyUrl.isNullOrBlank() -> ResolvedStream(
                awemeId = video.awemeId,
                url = video.audioOnlyUrl!!,
                isAudioOnly = true,
                isBackgroundMusicOnly = false,
                requestHeaders = video.requestHeaders,
            )
            !video.videoUrl.isNullOrBlank() -> ResolvedStream(
                awemeId = video.awemeId,
                url = video.videoUrl!!,
                isAudioOnly = false,
                isBackgroundMusicOnly = false,
                requestHeaders = video.requestHeaders,
            )
            !video.fallbackMusicUrl.isNullOrBlank() -> ResolvedStream(
                awemeId = video.awemeId,
                url = video.fallbackMusicUrl!!,
                isAudioOnly = true,
                isBackgroundMusicOnly = true,
                requestHeaders = video.requestHeaders,
            )
            else -> null
        }
    }

    companion object {
        // Refresh CDN URL proactively after 90 minutes (Douyin signatures expire after a few hours)
        private const val MAX_URL_AGE_MS = 90L * 60_000L
    }
}

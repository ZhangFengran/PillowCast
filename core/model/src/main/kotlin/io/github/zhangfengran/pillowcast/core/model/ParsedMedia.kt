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

import kotlinx.serialization.Serializable

@Serializable
data class MixSummary(
    val mixId: String,
    val name: String,
    val currentEpisode: Int? = null,
    val totalEpisodes: Int? = null,
    val coverUrl: String? = null,
)

@Serializable
data class ParsedVideo(
    val awemeId: String,
    val title: String,
    val author: String,
    val authorAvatarUrl: String? = null,
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val publishTimeSec: Long = 0L,
    val audioOnlyUrl: String? = null,
    val videoUrl: String? = null,
    val fallbackMusicUrl: String? = null,
    val isNote: Boolean = false,
    val mixInfo: MixSummary? = null,
    val requestHeaders: Map<String, String> = emptyMap(),
) {
    /** Returns true if only background music is available instead of the video's audio track. */
    val isBackgroundMusicOnly: Boolean
        get() = audioOnlyUrl.isNullOrBlank() && videoUrl.isNullOrBlank() && !fallbackMusicUrl.isNullOrBlank()
}

@Serializable
data class ParsedMix(
    val mixId: String,
    val name: String,
    val author: String,
    val coverUrl: String? = null,
    val totalEpisodes: Int = 0,
    val episodes: List<ParsedVideo> = emptyList(),
) {
    /** Rough estimated `.m4a` audio size in bytes (~16 KB/sec for 128 kbps AAC). */
    val estimatedAudioSizeBytes: Long
        get() = episodes.sumOf { ep ->
            val sec = if (ep.durationMs > 0L) ep.durationMs / 1000L else 120L
            sec * 16_000L
        }
}

sealed interface ParseResult {
    data class SingleVideo(val video: ParsedVideo) : ParseResult
    data class Mix(val mix: ParsedMix) : ParseResult
}

sealed interface ParsedLink {
    val rawUrl: String

    data class ShortLink(override val rawUrl: String) : ParsedLink
    data class VideoLink(override val rawUrl: String, val awemeId: String) : ParsedLink
    data class NoteLink(override val rawUrl: String, val awemeId: String) : ParsedLink
    data class CollectionLink(override val rawUrl: String, val mixId: String) : ParsedLink
    data class UserLink(override val rawUrl: String, val secUid: String) : ParsedLink
}

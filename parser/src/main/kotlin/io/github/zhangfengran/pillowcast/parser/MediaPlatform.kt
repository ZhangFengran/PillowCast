/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.parser

enum class MediaPlatform(val displayName: String) {
    DOUYIN("抖音"),
    BILIBILI("哔哩哔哩"),
}

/**
 * Collision-free, URI-safe and filename-safe ID encoding for Bilibili tracks and collections.
 *
 * All generated IDs use only `[A-Za-z0-9_]` so they are safe as:
 * - Room primary keys (`TrackEntity.id`, `CollectionEntity.id`)
 * - Media3 `SimpleCache` keys (`Uri.parse("cache://$id")`)
 * - Temporary download filenames (`${id}_raw_....tmp`)
 */
object BilibiliIds {
    private const val PREFIX = "bili_"
    private const val SEASON_PREFIX = "bili_season_"
    private const val SERIES_PREFIX = "bili_series_"
    private const val PARTS_PREFIX = "bili_parts_"
    private const val UPLOADER_PREFIX = "bili_up_"

    private val BV_TRACK_REGEX = Regex("""^bili_(BV[0-9A-Za-z]{10})(?:_p(\d+))?$""")
    private val AV_TRACK_REGEX = Regex("""^bili_av(\d+)(?:_p(\d+))?$""", RegexOption.IGNORE_CASE)
    private val BARE_BV_REGEX = Regex("""^(BV[0-9A-Za-z]{10})$""")

    private val SEASON_MIX_REGEX = Regex("""^bili_season_(\d+)_(\d+)$""")
    private val SERIES_MIX_REGEX = Regex("""^bili_series_(\d+)_(\d+)$""")
    private val PARTS_MIX_REGEX = Regex("""^bili_parts_(BV[0-9A-Za-z]{10})$""")
    private val UPLOADER_MIX_REGEX = Regex("""^bili_up_(\d+)$""")

    data class TrackKey(
        val bvid: String?,
        val aid: Long?,
        val page: Int,
    )

    sealed interface MixKey {
        data class Season(val mid: Long, val seasonId: Long) : MixKey
        data class Series(val mid: Long, val seriesId: Long) : MixKey
        data class MultiPart(val bvid: String) : MixKey
        data class Uploader(val mid: Long) : MixKey
    }

    fun buildTrackId(bvid: String?, aid: Long?, page: Int = 1): String {
        val safePage = page.coerceAtLeast(1)
        return when {
            !bvid.isNullOrBlank() -> "${PREFIX}${bvid}_p$safePage"
            aid != null && aid > 0L -> "${PREFIX}av${aid}_p$safePage"
            else -> "${PREFIX}unknown_${System.currentTimeMillis()}_p$safePage"
        }
    }

    fun buildSeasonMixId(mid: Long, seasonId: Long): String =
        "${SEASON_PREFIX}${mid.coerceAtLeast(0L)}_$seasonId"

    fun buildSeriesMixId(mid: Long, seriesId: Long): String =
        "${SERIES_PREFIX}${mid.coerceAtLeast(0L)}_$seriesId"

    fun buildMultiPartMixId(bvid: String): String =
        "${PARTS_PREFIX}$bvid"

    fun buildUploaderMixId(mid: Long): String =
        "${UPLOADER_PREFIX}${mid.coerceAtLeast(0L)}"

    fun isBilibiliTrackId(id: String): Boolean = parseTrackId(id) != null

    fun isBilibiliMixId(mixId: String): Boolean = parseMixId(mixId) != null

    fun parseTrackId(id: String): TrackKey? {
        val trimmed = id.trim()
        BV_TRACK_REGEX.matchEntire(trimmed)?.let { m ->
            val bvid = m.groupValues[1]
            val page = m.groupValues.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 } ?: 1
            return TrackKey(bvid = bvid, aid = null, page = page)
        }
        AV_TRACK_REGEX.matchEntire(trimmed)?.let { m ->
            val aid = m.groupValues[1].toLongOrNull() ?: return null
            val page = m.groupValues.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 } ?: 1
            return TrackKey(bvid = null, aid = aid, page = page)
        }
        BARE_BV_REGEX.matchEntire(trimmed)?.let { m ->
            return TrackKey(bvid = m.groupValues[1], aid = null, page = 1)
        }
        return null
    }

    fun parseMixId(mixId: String): MixKey? {
        val trimmed = mixId.trim()
        SEASON_MIX_REGEX.matchEntire(trimmed)?.let { m ->
            val mid = m.groupValues[1].toLongOrNull() ?: return null
            val sid = m.groupValues[2].toLongOrNull() ?: return null
            return MixKey.Season(mid = mid, seasonId = sid)
        }
        SERIES_MIX_REGEX.matchEntire(trimmed)?.let { m ->
            val mid = m.groupValues[1].toLongOrNull() ?: return null
            val sid = m.groupValues[2].toLongOrNull() ?: return null
            return MixKey.Series(mid = mid, seriesId = sid)
        }
        PARTS_MIX_REGEX.matchEntire(trimmed)?.let { m ->
            return MixKey.MultiPart(bvid = m.groupValues[1])
        }
        UPLOADER_MIX_REGEX.matchEntire(trimmed)?.let { m ->
            val mid = m.groupValues[1].toLongOrNull() ?: return null
            return MixKey.Uploader(mid = mid)
        }
        return null
    }
}

object DouyinIds {
    private const val USER_PREFIX = "dy_user_"

    fun buildUserMixId(secUid: String): String = "${USER_PREFIX}${secUid.trim()}"

    fun parseUserSecUid(mixId: String): String? {
        val trimmed = mixId.trim()
        if (!trimmed.startsWith(USER_PREFIX)) return null
        return trimmed.removePrefix(USER_PREFIX).takeIf { it.isNotBlank() }
    }

    fun isUserMixId(mixId: String): Boolean = parseUserSecUid(mixId) != null
}

/**
 * Unified platform helper used across UI, clipboard detection, and URL reconstruction.
 */
object PlatformLinkDetector {

    data class DetectedLink(
        val platform: MediaPlatform,
        val rawUrl: String,
    )

    fun detect(rawText: String): DetectedLink? {
        LinkExtractor.extract(rawText)?.let {
            return DetectedLink(MediaPlatform.DOUYIN, it.rawUrl)
        }
        BilibiliLinkExtractor.extract(rawText)?.let {
            return DetectedLink(MediaPlatform.BILIBILI, it.rawUrl)
        }
        return null
    }

    fun platformForTrackId(trackId: String): MediaPlatform =
        if (BilibiliIds.isBilibiliTrackId(trackId)) MediaPlatform.BILIBILI else MediaPlatform.DOUYIN

    fun platformForMixId(mixId: String): MediaPlatform =
        if (BilibiliIds.isBilibiliMixId(mixId)) MediaPlatform.BILIBILI else MediaPlatform.DOUYIN

    fun defaultAudioTitle(trackId: String): String = when (platformForTrackId(trackId)) {
        MediaPlatform.BILIBILI -> "哔哩哔哩音频"
        MediaPlatform.DOUYIN -> "抖音音频"
    }

    fun buildCanonicalVideoUrl(trackId: String): String {
        val bili = BilibiliIds.parseTrackId(trackId)
        if (bili != null) {
            val base = if (!bili.bvid.isNullOrBlank()) {
                "https://www.bilibili.com/video/${bili.bvid}"
            } else {
                "https://www.bilibili.com/video/av${bili.aid}"
            }
            return if (bili.page > 1) "$base?p=${bili.page}" else base
        }
        return "https://www.douyin.com/video/$trackId"
    }

    fun isCreatorMixId(mixId: String): Boolean =
        BilibiliIds.parseMixId(mixId) is BilibiliIds.MixKey.Uploader || DouyinIds.isUserMixId(mixId)

    fun buildCanonicalCollectionUrl(mixId: String): String {
        return when (val key = BilibiliIds.parseMixId(mixId)) {
            is BilibiliIds.MixKey.Season ->
                "https://space.bilibili.com/${key.mid}/lists/${key.seasonId}?type=season"
            is BilibiliIds.MixKey.Series ->
                "https://space.bilibili.com/${key.mid}/lists/${key.seriesId}?type=series"
            is BilibiliIds.MixKey.MultiPart ->
                "https://www.bilibili.com/video/${key.bvid}"
            is BilibiliIds.MixKey.Uploader ->
                "https://space.bilibili.com/${key.mid}/video"
            null -> {
                val secUid = DouyinIds.parseUserSecUid(mixId)
                if (secUid != null) {
                    "https://www.douyin.com/user/$secUid"
                } else {
                    "https://www.douyin.com/collection/$mixId"
                }
            }
        }
    }
}

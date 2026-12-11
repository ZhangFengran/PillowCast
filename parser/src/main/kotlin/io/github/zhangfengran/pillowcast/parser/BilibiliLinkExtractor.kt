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

import java.net.URI
import java.net.URLDecoder

/** Classified Bilibili link types (mirrors [io.github.zhangfengran.pillowcast.core.model.ParsedLink] for Douyin). */
sealed interface BilibiliLink {
    val rawUrl: String

    /** `b23.tv/xxxx` style short link that must be resolved by following redirects. */
    data class Short(override val rawUrl: String) : BilibiliLink

    /** A single video (稿件). [page] is the 1-based part (分P) number if explicitly specified. */
    data class Video(
        override val rawUrl: String,
        val bvid: String?,
        val aid: Long?,
        val page: Int?,
    ) : BilibiliLink

    /** UGC collection (合集 / ugc_season). */
    data class Season(override val rawUrl: String, val mid: Long, val seasonId: Long) : BilibiliLink

    /** Legacy video series (系列). */
    data class Series(override val rawUrl: String, val mid: Long, val seriesId: Long) : BilibiliLink

    /** UP主 homepage / published videos (`space.bilibili.com/{mid}` or `m.bilibili.com/space/{mid}`). */
    data class Uploader(override val rawUrl: String, val mid: Long) : BilibiliLink

    /** Recognized Bilibili link that this app intentionally does not parse (bangumi, live, ...). */
    data class Unsupported(override val rawUrl: String, val reason: String) : BilibiliLink
}

/**
 * Extracts and classifies Bilibili links from arbitrary share text, e.g.
 * `【睡前故事-哔哩哔哩】 https://b23.tv/AbCdEfG`, desktop/mobile video URLs, space collection
 * URLs, or even a bare `BV` id typed by the user.
 */
object BilibiliLinkExtractor {
    private val URL_REGEX = Regex("""https?://[^\s\u4e00-\u9fff"'<>（）【】]+""")
    private val SHORT_HOSTS = setOf("b23.tv", "bili2233.cn", "bili22.cn", "bili23.cn", "bili33.cn")
    private val BILI_HOST_REGEX = Regex("""(^|\.)bilibili\.com$""", RegexOption.IGNORE_CASE)

    private val BV_REGEX = Regex("""(?<![0-9A-Za-z])(BV[0-9A-Za-z]{10})(?![0-9A-Za-z])""")
    private val BV_PATH_REGEX = Regex("""/video/(BV[0-9A-Za-z]{10})""")
    private val AV_PATH_REGEX = Regex("""/video/av(\d+)""", RegexOption.IGNORE_CASE)
    private val SPACE_MID_REGEX = Regex("""^/(\d+)""")
    private val MOBILE_SPACE_MID_REGEX = Regex("""^/space/(\d+)""")
    private val SPACE_LISTS_REGEX = Regex("""/lists/(\d+)""")
    private val LIST_OR_MEDIALIST_MID_REGEX = Regex("""^/(?:medialist/play|list)/(\d+)""")

    fun extract(rawText: String): BilibiliLink? {
        val candidates = URL_REGEX.findAll(rawText).map { cleanTrailingPunctuation(it.value) }
        for (url in candidates) {
            classifyUrl(url)?.let { return it }
        }
        // Bare BV id typed or pasted by the user (e.g. "BV1xx411c7mD")
        BV_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.let { bvid ->
            return BilibiliLink.Video(
                rawUrl = "https://www.bilibili.com/video/$bvid",
                bvid = bvid,
                aid = null,
                page = null,
            )
        }
        return null
    }

    fun classifyUrl(url: String): BilibiliLink? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null

        if (host in SHORT_HOSTS) return BilibiliLink.Short(url)
        if (!BILI_HOST_REGEX.containsMatchIn(host)) return null

        val path = uri.rawPath.orEmpty()
        val query = parseQuery(uri.rawQuery)

        if (host.startsWith("live.")) {
            return BilibiliLink.Unsupported(url, "暂不支持解析哔哩哔哩直播间链接")
        }

        if (host == "space.bilibili.com") {
            return classifySpaceUrl(url, path, query)
        }

        val page = query["p"]?.toIntOrNull()?.takeIf { it > 0 }

        // Direct web playlist / collection player URLs (e.g. /list/{mid}?sid={season_id}&bvid=...
        // or /medialist/play/{mid}?business=space_season&business_id={season_id}&bvid=...).
        // Check BEFORE `query["bvid"]` so collection URLs carrying an active video's bvid aren't
        // downgraded into a single-video link.
        LIST_OR_MEDIALIST_MID_REGEX.find(path)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { mid ->
            val sid = query["sid"]?.toLongOrNull() ?: query["business_id"]?.toLongOrNull()
            if (sid != null) {
                val isSeries = query["business"].equals("space_series", ignoreCase = true) ||
                    query["type"].equals("series", ignoreCase = true)
                return if (isSeries) {
                    BilibiliLink.Series(url, mid, sid)
                } else {
                    BilibiliLink.Season(url, mid, sid)
                }
            }
        }

        BV_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { bvid ->
            return BilibiliLink.Video(url, bvid = bvid, aid = null, page = page)
        }
        AV_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { aid ->
            return BilibiliLink.Video(url, bvid = null, aid = aid, page = page)
        }
        // Playlist / watch-later / festival pages carry the current video in `?bvid=`
        query["bvid"]?.let { BV_REGEX.find(it)?.groupValues?.getOrNull(1) }?.let { bvid ->
            return BilibiliLink.Video(url, bvid = bvid, aid = null, page = page)
        }

        if (path.startsWith("/medialist/detail/ml") || path.startsWith("/list/ml")) {
            return BilibiliLink.Unsupported(url, "暂不支持直接解析收藏夹，请分享具体视频、合集或 UP 主主页链接")
        }
        MOBILE_SPACE_MID_REGEX.find(path)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { mid ->
            return BilibiliLink.Uploader(url, mid)
        }
        if (path.startsWith("/bangumi/") || path.startsWith("/cheese/")) {
            return BilibiliLink.Unsupported(url, "番剧、影视、课程等版权/付费内容暂不支持解析，请分享 UP 主投稿视频")
        }
        if (path.startsWith("/audio/")) {
            return BilibiliLink.Unsupported(url, "音频区稿件暂不支持解析，请分享视频链接")
        }
        return null
    }

    private fun classifySpaceUrl(url: String, path: String, query: Map<String, String>): BilibiliLink {
        val mid = SPACE_MID_REGEX.find(path)?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?: return BilibiliLink.Unsupported(url, "无法识别该 UP 主空间链接")

        if (path.contains("/channel/collectiondetail")) {
            query["sid"]?.toLongOrNull()?.let { return BilibiliLink.Season(url, mid, it) }
        }
        if (path.contains("/channel/seriesdetail")) {
            query["sid"]?.toLongOrNull()?.let { return BilibiliLink.Series(url, mid, it) }
        }
        SPACE_LISTS_REGEX.find(path)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { listId ->
            return if (query["type"].equals("series", ignoreCase = true)) {
                BilibiliLink.Series(url, mid, listId)
            } else {
                BilibiliLink.Season(url, mid, listId)
            }
        }
        if (path.contains("/favlist")) {
            return BilibiliLink.Unsupported(url, "暂不支持直接解析收藏夹，请分享具体视频、合集或 UP 主主页链接")
        }
        return BilibiliLink.Uploader(url, mid)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = pair.substring(0, idx)
            val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }
                .getOrDefault(pair.substring(idx + 1))
            key to value
        }.toMap()
    }

    private fun cleanTrailingPunctuation(url: String): String =
        url.trimEnd('.', ',', ';', '!', '?', ')', ']', '}', '。', '，', '！', '？')
}

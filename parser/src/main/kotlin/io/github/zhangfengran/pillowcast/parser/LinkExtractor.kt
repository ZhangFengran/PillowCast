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

import io.github.zhangfengran.pillowcast.core.model.ParsedLink
import java.net.URI

object LinkExtractor {
    private val URL_REGEX = Regex("""https?://[^\s\u4e00-\u9fff"'<>（）【】]+""")
    private val SHORT_HOST_REGEX = Regex("""^v\.douyin\.com$""", RegexOption.IGNORE_CASE)
    private val DOUYIN_HOST_REGEX = Regex("""(^|\.)(douyin|iesdouyin)\.com$""", RegexOption.IGNORE_CASE)

    private val VIDEO_PATH_REGEX = Regex("""/(?:share/)?video/(\d+)""")
    private val NOTE_PATH_REGEX = Regex("""/(?:share/)?(?:note|slides)/(\d+)""")
    private val COLLECTION_PATH_REGEX = Regex("""/(?:collection|share/mix/detail)/(\d+)""")
    private val USER_PATH_REGEX = Regex("""/(?:share/)?user/([^/?#]+)""")
    private val MODAL_ID_REGEX = Regex("""(?:^|&)modal_id=(\d+)""")
    private val MIX_QUERY_ID_REGEX = Regex("""(?:^|&)(?:mix_id|collection_id)=(\d+)""")

    /**
     * Extracts the first Douyin URL from arbitrary share text (which may contain emojis,
     * share passcodes, hashtags, and extra descriptions) and classifies it.
     */
    fun extract(rawText: String): ParsedLink? {
        val candidates = URL_REGEX.findAll(rawText).map { cleanTrailingPunctuation(it.value) }
        for (url in candidates) {
            val classified = classifyUrl(url)
            if (classified != null) return classified
        }
        return null
    }

    fun classifyUrl(url: String): ParsedLink? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!DOUYIN_HOST_REGEX.containsMatchIn(host)) return null

        if (SHORT_HOST_REGEX.matches(host)) {
            return ParsedLink.ShortLink(url)
        }

        val path = uri.path.orEmpty()
        val query = uri.rawQuery.orEmpty()

        // Prefer explicit collection paths or mix query parameters over modal_id so desktop URLs
        // like `/collection/{mixId}?modal_id={awemeId}` are recognized as the collection.
        COLLECTION_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { mixId ->
            return ParsedLink.CollectionLink(url, mixId)
        }

        MIX_QUERY_ID_REGEX.find(query)?.groupValues?.getOrNull(1)?.let { mixId ->
            return ParsedLink.CollectionLink(url, mixId)
        }

        MODAL_ID_REGEX.find(query)?.groupValues?.getOrNull(1)?.let { id ->
            return ParsedLink.VideoLink(url, id)
        }

        VIDEO_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
            return ParsedLink.VideoLink(url, id)
        }

        NOTE_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
            return ParsedLink.NoteLink(url, id)
        }

        USER_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { secUid ->
            return ParsedLink.UserLink(url, secUid)
        }

        return null
    }

    private fun cleanTrailingPunctuation(url: String): String =
        url.trimEnd('.', ',', ';', '!', '?', ')', ']', '}', '。', '，', '！', '？')
}

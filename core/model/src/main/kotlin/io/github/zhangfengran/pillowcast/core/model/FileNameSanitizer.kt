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

object FileNameSanitizer {
    private val HASHTAG_REGEX = Regex("""#[^\s#]+""")
    private val ILLEGAL_CHARS_REGEX = Regex("""[\\/:*?"<>|\r\n\t]""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    const val MAX_BASE_NAME_LENGTH = 80

    /**
     * Cleans a filename according to PRD §4.2.5:
     * - Removes `#hashtags`
     * - Removes illegal filesystem characters and newlines
     * - Collapses consecutive spaces and trims leading/trailing dots & whitespace
     * - Truncates to [maxLength] characters
     */
    fun sanitize(raw: String, fallback: String = "未命名音频", maxLength: Int = MAX_BASE_NAME_LENGTH): String {
        val withoutTags = HASHTAG_REGEX.replace(raw, " ")
        val withoutIllegal = ILLEGAL_CHARS_REGEX.replace(withoutTags, " ")
        val normalized = MULTI_SPACE_REGEX.replace(withoutIllegal, " ")
            .trim()
            .trim('.')
            .trim()

        val candidate = if (normalized.isEmpty()) fallback else normalized
        return if (candidate.length <= maxLength) {
            candidate
        } else {
            candidate.take(maxLength).trimEnd('.', ' ')
        }.ifEmpty { fallback }
    }

    fun buildSingleTrackFileName(author: String, title: String, extension: String = "m4a"): String {
        val cleanAuthor = sanitize(author, fallback = "未知作者", maxLength = 24)
        val cleanTitle = sanitize(title, fallback = "未命名音频", maxLength = 52)
        val base = sanitize("$cleanAuthor - $cleanTitle", fallback = cleanTitle, maxLength = MAX_BASE_NAME_LENGTH)
        return "$base.$extension"
    }

    fun buildCollectionTrackFileName(episodeNumber: Int?, title: String, extension: String = "m4a"): String {
        val cleanTitle = sanitize(title, fallback = "未命名音频", maxLength = 70)
        val base = if (episodeNumber != null && episodeNumber > 0) {
            val prefix = episodeNumber.toString().padStart(3, '0')
            sanitize("$prefix - $cleanTitle", fallback = "$prefix - 未命名音频", maxLength = MAX_BASE_NAME_LENGTH)
        } else {
            cleanTitle
        }
        return "$base.$extension"
    }
}

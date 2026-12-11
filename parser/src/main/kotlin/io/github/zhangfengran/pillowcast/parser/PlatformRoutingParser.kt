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

import io.github.zhangfengran.pillowcast.core.model.ParseResult
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo

/**
 * Multi-platform routing parser that dispatches raw share texts, track IDs, and collection IDs
 * transparently between [douyinParser] and [bilibiliParser].
 */
class PlatformRoutingParser(
    private val douyinParser: DouyinParser,
    private val bilibiliParser: DouyinParser,
) : DouyinParser {

    override val name: String = "PlatformRoutingParser"

    override suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParseResult {
        val detected = PlatformLinkDetector.detect(rawInput)
            ?: throw InvalidLinkException()
        return when (detected.platform) {
            MediaPlatform.DOUYIN -> douyinParser.parseInputResult(rawInput, onMixProgress)
            MediaPlatform.BILIBILI -> bilibiliParser.parseInputResult(rawInput, onMixProgress)
        }
    }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        val detected = PlatformLinkDetector.detect(rawInput)
            ?: throw InvalidLinkException()
        return when (detected.platform) {
            MediaPlatform.DOUYIN -> douyinParser.parseInput(rawInput)
            MediaPlatform.BILIBILI -> bilibiliParser.parseInput(rawInput)
        }
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        return if (BilibiliIds.isBilibiliTrackId(awemeId)) {
            bilibiliParser.parseVideo(awemeId, isNote)
        } else {
            douyinParser.parseVideo(awemeId, isNote)
        }
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        return if (BilibiliIds.isBilibiliMixId(mixId)) {
            bilibiliParser.parseMix(mixId, onProgress)
        } else {
            douyinParser.parseMix(mixId, onProgress)
        }
    }
}

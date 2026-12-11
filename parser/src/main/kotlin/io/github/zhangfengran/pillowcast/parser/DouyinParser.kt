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

sealed class ParserException(
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause)

class InvalidLinkException(
    message: String = "未检测到有效的抖音或哔哩哔哩链接，请检查分享文本后重试",
) : ParserException(message)

class VideoUnavailableException(
    message: String = "该作品已被删除、设为私密或暂时无法访问",
) : ParserException(message)

class UnsupportedLinkException(
    message: String,
) : ParserException(message)

class AudioNotFoundException(
    message: String = "未能解析出该作品的音视频地址，请稍后重试",
) : ParserException(message)

class RateLimitedException(
    message: String = "触发频率限制或风控校验，已自动暂停请求，请稍后再试",
) : ParserException(message)

class AuthExpiredException(
    message: String = "抖音登录状态已失效，请在设置中重新扫码登录（或退出登录以匿名模式继续使用）",
) : ParserException(message)

class VerificationRequiredException(
    val verifyUrl: String,
    val mixId: String? = null,
    val authorName: String? = null,
    val coverUrl: String? = null,
    val totalEpisodes: Int? = null,
    val userAgent: String? = null,
    message: String = "抖音要求完成人机验证后继续加载",
) : ParserException(message)

class NetworkParseException(
    message: String = "网络请求失败，请检查网络连接后重试",
    cause: Throwable? = null,
) : ParserException(message, cause)

interface DouyinParser {
    val name: String

    /** Parses raw input (share text or direct URL) into either a single video or a full mix. */
    suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit = { _, _ -> },
    ): ParseResult = ParseResult.SingleVideo(parseInput(rawInput))

    /** Parses a raw user input string (share text or direct URL) into a [ParsedVideo]. */
    suspend fun parseInput(rawInput: String): ParsedVideo

    /** Parses a specific video/note by its numeric [awemeId]. */
    suspend fun parseVideo(awemeId: String, isNote: Boolean = false): ParsedVideo

    /** Fetches all episodes belonging to a Douyin collection (mix) sorted by episode number. */
    suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit = { _, _ -> },
    ): ParsedMix {
        throw UnsupportedLinkException("当前解析器暂不支持合集解析")
    }
}

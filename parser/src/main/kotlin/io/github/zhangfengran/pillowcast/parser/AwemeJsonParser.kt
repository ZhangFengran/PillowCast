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

import io.github.zhangfengran.pillowcast.core.model.MixSummary
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

data class DouyinUserProfile(
    val secUid: String,
    val nickname: String,
    val avatarUrl: String?,
    val awemeCount: Int?,
)

data class MixPagePayload(
    val mixId: String,
    val mixName: String?,
    val author: String?,
    val coverUrl: String?,
    val totalEpisodes: Int?,
    val episodes: List<ParsedVideo>,
    val nextCursor: Long,
    val hasMore: Boolean,
)

/**
 * Shared JSON parser capable of extracting a [ParsedVideo] from various Douyin response schemas:
 * - SSR `window._ROUTER_DATA` (`videoInfoRes.item_list`, `noteInfoRes.item_list`, etc.)
 * - Web API responses (`/aweme/v1/web/aweme/detail/`, `/web/api/v2/aweme/iteminfo/`, etc.)
 */
object AwemeJsonParser {

    private val defaultJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun tryParseFromJsonString(
        rawJson: String,
        fallbackAwemeId: String = "",
        isNoteHint: Boolean = false,
        requestHeaders: Map<String, String> = defaultRequestHeaders(),
    ): ParsedVideo? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson) }.getOrNull() ?: return null
        val item = findAwemeItemRecursive(root) ?: return null
        return runCatching {
            parseAwemeItem(item, fallbackAwemeId, isNoteHint, requestHeaders)
        }.getOrNull()
    }

    fun findAwemeItemRecursive(element: JsonElement, depth: Int = 0): JsonObject? {
        if (depth > 8) return null
        when (element) {
            is JsonObject -> {
                // Direct match: looks like an aweme item itself
                if (looksLikeAwemeItem(element)) {
                    return element
                }
                // Check well-known wrapper keys first
                element["aweme_detail"]?.asObjectOrNull()?.let { detail ->
                    if (looksLikeAwemeItem(detail)) return detail
                }
                for (listKey in listOf("item_list", "aweme_list")) {
                    val list = element[listKey]?.asArrayOrNull()
                    val first = list?.firstOrNull()?.asObjectOrNull()
                    if (first != null && looksLikeAwemeItem(first)) return first
                }
                // Recurse into child objects/arrays
                for ((_, value) in element) {
                    if (value is JsonObject || value is JsonArray) {
                        val found = findAwemeItemRecursive(value, depth + 1)
                        if (found != null) return found
                    }
                }
            }
            is JsonArray -> {
                for (child in element) {
                    if (child is JsonObject || child is JsonArray) {
                        val found = findAwemeItemRecursive(child, depth + 1)
                        if (found != null) return found
                    }
                }
            }
            else -> Unit
        }
        return null
    }

    fun hasFilteredVideoRecursive(element: JsonElement, depth: Int = 0): Boolean {
        if (depth > 6) return false
        when (element) {
            is JsonObject -> {
                val filterList = element["filter_list"]?.asArrayOrNull()
                if (!filterList.isNullOrEmpty()) return true
                for ((_, value) in element) {
                    if (value is JsonObject && hasFilteredVideoRecursive(value, depth + 1)) {
                        return true
                    }
                }
            }
            else -> Unit
        }
        return false
    }

    fun parseAwemeItem(
        item: JsonObject,
        fallbackAwemeId: String = "",
        isNoteHint: Boolean = false,
        requestHeaders: Map<String, String> = defaultRequestHeaders(),
        allowMissingMediaUrl: Boolean = false,
    ): ParsedVideo {
        val awemeId = item.stringField("aweme_id")?.ifBlank { null }
            ?: fallbackAwemeId.ifBlank { "unknown_${System.currentTimeMillis()}" }
        val desc = item.stringField("desc").orEmpty().trim()
        val authorObj = item["author"]?.asObjectOrNull()
        val authorName = authorObj?.stringField("nickname")?.ifBlank { "未知作者" } ?: "未知作者"
        val authorAvatar = authorObj?.get("avatar_thumb")?.asObjectOrNull()?.firstUrl()
            ?: authorObj?.get("avatar_larger")?.asObjectOrNull()?.firstUrl()
        val publishTimeSec = item["create_time"]?.asLongOrNull() ?: 0L

        val videoObj = item["video"]?.asObjectOrNull()
        val musicObj = item["music"]?.asObjectOrNull()
        val images = item["images"]?.asArrayOrNull()
        val isNote = isNoteHint || (!images.isNullOrEmpty() && videoObj == null)

        val coverUrl = videoObj?.get("cover")?.asObjectOrNull()?.firstUrl()
            ?: videoObj?.get("origin_cover")?.asObjectOrNull()?.firstUrl()
            ?: images?.firstOrNull()?.asObjectOrNull()?.firstUrl()
            ?: musicObj?.get("cover_large")?.asObjectOrNull()?.firstUrl()

        val rawDuration = videoObj?.get("duration")?.asLongOrNull()
            ?: item["duration"]?.asLongOrNull()
            ?: musicObj?.get("duration")?.asLongOrNull()?.times(1000L)
            ?: 0L
        val durationMs = if (rawDuration in 1..10_000L) rawDuration * 1000L else rawDuration

        // Priority 1: Audio-only stream if present in DASH / bit_rate_audio
        val audioOnlyUrl = extractAudioOnlyUrl(videoObj)

        // Priority 2: Watermark-free video stream for lossless AAC extraction
        val rawVideoUrl = videoObj?.get("play_addr")?.asObjectOrNull()?.firstUrl()
            ?: videoObj?.get("play_addr_h264")?.asObjectOrNull()?.firstUrl()
            ?: extractBestBitRateUrl(videoObj)
        val videoUrl = rawVideoUrl?.replace("playwm", "play")

        // Priority 3: Fallback background music
        val fallbackMusicUrl = musicObj?.get("play_url")?.asObjectOrNull()?.firstUrl()

        if (!allowMissingMediaUrl && audioOnlyUrl.isNullOrBlank() && videoUrl.isNullOrBlank() && fallbackMusicUrl.isNullOrBlank()) {
            throw AudioNotFoundException()
        }

        val mixInfo = item["mix_info"]?.asObjectOrNull()?.let { mix ->
            val mixId = mix.stringField("mix_id")
            val mixName = mix.stringField("mix_name")
            if (!mixId.isNullOrBlank() && !mixName.isNullOrBlank()) {
                val statis = mix["statis"]?.asObjectOrNull()
                MixSummary(
                    mixId = mixId,
                    name = mixName,
                    currentEpisode = statis?.get("current_episode")?.asIntOrNull(),
                    totalEpisodes = statis?.get("updated_to_episode")?.asIntOrNull(),
                    coverUrl = mix["cover_url"]?.asObjectOrNull()?.firstUrl(),
                )
            } else {
                null
            }
        }

        val title = desc.ifBlank {
            musicObj?.stringField("title")?.takeIf { it.isNotBlank() } ?: "抖音作品 $awemeId"
        }

        return ParsedVideo(
            awemeId = awemeId,
            title = title,
            author = authorName,
            authorAvatarUrl = authorAvatar,
            coverUrl = coverUrl,
            durationMs = durationMs,
            publishTimeSec = publishTimeSec,
            audioOnlyUrl = audioOnlyUrl,
            videoUrl = if (isNote) null else videoUrl,
            fallbackMusicUrl = fallbackMusicUrl,
            isNote = isNote,
            mixInfo = mixInfo,
            requestHeaders = requestHeaders,
        )
    }

    fun defaultRequestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to SharePageDouyinParser.MOBILE_USER_AGENT,
        "Referer" to "https://www.douyin.com/",
    )

    /**
     * Parses a paginated mix API response (`/web/api/v2/mix/item/list/`, `/aweme/v1/web/mix/aweme/`,
     * or custom API wrapper) into a [MixPagePayload].
     */
    fun parseMixPage(
        rawJson: String,
        fallbackMixId: String,
        requestHeaders: Map<String, String> = defaultRequestHeaders(),
    ): MixPagePayload? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        val container = root["data"]?.asObjectOrNull() ?: root

        val awemeArray = findAwemeListRecursive(container)
        val mixObj = findMixInfoRecursive(container)

        if (awemeArray == null && mixObj == null) return null

        val episodes = mutableListOf<ParsedVideo>()
        awemeArray?.forEach { elem ->
            val obj = elem.asObjectOrNull() ?: return@forEach
            runCatching {
                parseAwemeItem(
                    item = obj,
                    fallbackAwemeId = obj.stringField("aweme_id").orEmpty(),
                    isNoteHint = false,
                    requestHeaders = requestHeaders,
                )
            }.getOrNull()?.let { episodes.add(it) }
        }

        val firstMix = episodes.firstOrNull()?.mixInfo
        val mixName = mixObj?.stringField("mix_name")?.ifBlank { null }
            ?: firstMix?.name
        val author = mixObj?.get("author")?.asObjectOrNull()?.stringField("nickname")?.ifBlank { null }
            ?: episodes.firstOrNull()?.author
        val coverUrl = mixObj?.get("cover_url")?.asObjectOrNull()?.firstUrl()
            ?: firstMix?.coverUrl
            ?: episodes.firstOrNull()?.coverUrl
        val statis = mixObj?.get("statis")?.asObjectOrNull()
        val totalEpisodes = statis?.get("updated_to_episode")?.asIntOrNull()
            ?: statis?.get("current_episode")?.asIntOrNull()
            ?: firstMix?.totalEpisodes

        val nextCursor = container["cursor"]?.asLongOrNull()
            ?: container["max_cursor"]?.asLongOrNull()
            ?: 0L
        val hasMorePrim = container["has_more"] as? JsonPrimitive
        val hasMore = when {
            hasMorePrim == null -> false
            hasMorePrim.booleanOrNull != null -> hasMorePrim.booleanOrNull == true
            hasMorePrim.intOrNull != null -> hasMorePrim.intOrNull != 0
            else -> false
        }

        return MixPagePayload(
            mixId = mixObj?.stringField("mix_id")?.ifBlank { null } ?: fallbackMixId,
            mixName = mixName,
            author = author,
            coverUrl = coverUrl,
            totalEpisodes = totalEpisodes,
            episodes = episodes,
            nextCursor = nextCursor,
            hasMore = hasMore && episodes.isNotEmpty(),
        )
    }

    /**
     * Parses `/web/api/v2/user/info/?sec_uid=...` (anonymous Douyin mobile user profile endpoint).
     */
    fun parseUserProfileInfo(rawJson: String, fallbackSecUid: String): DouyinUserProfile? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        val userObj = root["user_info"]?.asObjectOrNull()
            ?: root["user"]?.asObjectOrNull()
            ?: return null
        val nickname = userObj.stringField("nickname")?.trim()?.ifBlank { null } ?: return null
        val avatar = userObj["avatar_larger"]?.asObjectOrNull()?.firstUrl()
            ?: userObj["avatar_medium"]?.asObjectOrNull()?.firstUrl()
            ?: userObj["avatar_thumb"]?.asObjectOrNull()?.firstUrl()
        val awemeCount = userObj["aweme_count"]?.asIntOrNull()
        val secUid = userObj.stringField("sec_uid")?.ifBlank { null } ?: fallbackSecUid
        return DouyinUserProfile(
            secUid = secUid,
            nickname = nickname,
            avatarUrl = avatar,
            awemeCount = awemeCount,
        )
    }

    /**
     * Parses a user's published videos response (`/aweme/v1/web/aweme/post/`, `/web/api/v2/aweme/post/`,
     * or `/aweme/v1/aweme/post/`) into a [MixPagePayload] so creator pages reuse the unified collection UI.
     */
    fun parseUserPostPage(
        rawJson: String,
        mixId: String,
        fallbackAuthor: String? = null,
        fallbackCover: String? = null,
        requestHeaders: Map<String, String> = defaultRequestHeaders(),
    ): MixPagePayload? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        val container = root["data"]?.asObjectOrNull() ?: root
        val awemeArray = findAwemeListRecursive(container) ?: return null

        val episodes = mutableListOf<ParsedVideo>()
        awemeArray.forEach { elem ->
            val obj = elem.asObjectOrNull() ?: return@forEach
            runCatching {
                parseAwemeItem(
                    item = obj,
                    fallbackAwemeId = obj.stringField("aweme_id").orEmpty(),
                    isNoteHint = false,
                    requestHeaders = requestHeaders,
                    allowMissingMediaUrl = true,
                )
            }.getOrNull()?.let { episodes.add(it) }
        }
        if (episodes.isEmpty()) return null

        val resolvedAuthor = fallbackAuthor?.takeIf { it.isNotBlank() }
            ?: episodes.firstOrNull()?.author?.takeIf { it.isNotBlank() && it != "未知作者" }
            ?: "抖音博主"
        val resolvedName = "${resolvedAuthor}的作品"
        val resolvedCover = fallbackCover
            ?: episodes.firstOrNull()?.authorAvatarUrl
            ?: episodes.firstOrNull()?.coverUrl

        val nextCursor = container["max_cursor"]?.asLongOrNull()
            ?: container["cursor"]?.asLongOrNull()
            ?: 0L
        val hasMorePrim = container["has_more"] as? JsonPrimitive
        val hasMore = when {
            hasMorePrim == null -> false
            hasMorePrim.booleanOrNull != null -> hasMorePrim.booleanOrNull == true
            hasMorePrim.intOrNull != null -> hasMorePrim.intOrNull != 0
            else -> false
        }

        return MixPagePayload(
            mixId = mixId,
            mixName = resolvedName,
            author = resolvedAuthor,
            coverUrl = resolvedCover,
            totalEpisodes = null,
            episodes = episodes,
            nextCursor = nextCursor,
            hasMore = hasMore,
        )
    }

    /**
     * Deduplicates by `awemeId` and sorts episodes by episode number ascending (falling back to
     * `publishTimeSec` ascending when episode numbers are missing), per PRD §4.2.2.
     */
    fun buildSortedMix(
        mixId: String,
        name: String?,
        author: String?,
        coverUrl: String?,
        totalEpisodes: Int?,
        rawEpisodes: List<ParsedVideo>,
    ): ParsedMix {
        val unique = linkedMapOf<String, ParsedVideo>()
        for (ep in rawEpisodes) {
            if (ep.awemeId.isNotBlank() && !unique.containsKey(ep.awemeId)) {
                unique[ep.awemeId] = ep
            }
        }
        val sorted = unique.values.sortedWith(
            compareBy<ParsedVideo> { it.mixInfo?.currentEpisode ?: Int.MAX_VALUE }
                .thenBy { if (it.publishTimeSec > 0L) it.publishTimeSec else Long.MAX_VALUE },
        )
        val normalized = sorted.mapIndexed { idx, ep ->
            val currentEp = ep.mixInfo?.currentEpisode ?: (idx + 1)
            val resolvedMixName = name?.ifBlank { null } ?: ep.mixInfo?.name ?: "合集 $mixId"
            ep.copy(
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = resolvedMixName,
                    currentEpisode = currentEp,
                    totalEpisodes = maxOf(totalEpisodes ?: 0, sorted.size),
                    coverUrl = coverUrl ?: ep.mixInfo?.coverUrl ?: ep.coverUrl,
                ),
            )
        }
        return ParsedMix(
            mixId = mixId,
            name = name?.ifBlank { null }
                ?: normalized.firstOrNull()?.mixInfo?.name
                ?: "合集 $mixId",
            author = author?.ifBlank { null }
                ?: normalized.firstOrNull()?.author
                ?: "未知作者",
            coverUrl = coverUrl ?: normalized.firstOrNull()?.coverUrl,
            totalEpisodes = maxOf(totalEpisodes ?: 0, normalized.size),
            episodes = normalized,
        )
    }

    private fun findAwemeListRecursive(element: JsonElement, depth: Int = 0): JsonArray? {
        if (depth > 6) return null
        if (element is JsonObject) {
            for (key in listOf("aweme_list", "item_list", "list")) {
                val arr = element[key]?.asArrayOrNull()
                if (!arr.isNullOrEmpty() && arr.firstOrNull()?.asObjectOrNull()?.let { looksLikeAwemeItem(it) } == true) {
                    return arr
                }
            }
            for ((_, v) in element) {
                if (v is JsonObject) {
                    findAwemeListRecursive(v, depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun findMixInfoRecursive(element: JsonElement, depth: Int = 0): JsonObject? {
        if (depth > 6) return null
        if (element is JsonObject) {
            element["mix_info"]?.asObjectOrNull()?.let { return it }
            if (!element.stringField("mix_id").isNullOrBlank() && !element.stringField("mix_name").isNullOrBlank()) {
                return element
            }
            for ((_, v) in element) {
                if (v is JsonObject) {
                    findMixInfoRecursive(v, depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun looksLikeAwemeItem(obj: JsonObject): Boolean {
        val hasId = !obj.stringField("aweme_id").isNullOrBlank()
        val hasMedia = obj["video"] is JsonObject || obj["music"] is JsonObject || obj["images"] is JsonArray
        return hasId && hasMedia
    }

    private fun extractAudioOnlyUrl(videoObj: JsonObject?): String? {
        if (videoObj == null) return null
        val bitRateAudio = videoObj["bit_rate_audio"]?.asArrayOrNull() ?: return null
        for (entry in bitRateAudio) {
            val obj = entry.asObjectOrNull() ?: continue
            val url = obj["audio_meta"]?.asObjectOrNull()
                ?.get("url_list")?.asObjectOrNull()
                ?.firstUrl()
                ?: obj["play_addr"]?.asObjectOrNull()?.firstUrl()
            if (!url.isNullOrBlank()) return url
        }
        return null
    }

    private fun extractBestBitRateUrl(videoObj: JsonObject?): String? {
        if (videoObj == null) return null
        val bitRates = videoObj["bit_rate"]?.asArrayOrNull() ?: return null
        for (entry in bitRates) {
            val url = entry.asObjectOrNull()?.get("play_addr")?.asObjectOrNull()?.firstUrl()
            if (!url.isNullOrBlank()) return url
        }
        return null
    }
}

internal fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
internal fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
internal fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull
internal fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
internal fun JsonObject.stringField(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.firstUrl(): String? {
    val list = this["url_list"]?.asArrayOrNull()
        ?: return this.stringField("uri")?.takeIf { it.startsWith("http") }
    return list.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }?.takeIf { it.startsWith("http") }
}

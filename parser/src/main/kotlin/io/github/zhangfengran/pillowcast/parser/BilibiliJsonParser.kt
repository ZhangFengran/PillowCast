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
import kotlinx.serialization.json.JsonObject

data class BilibiliPagePart(
    val cid: Long,
    val page: Int,
    val partTitle: String,
    val durationSec: Long,
)

data class BilibiliViewDetail(
    val bvid: String,
    val aid: Long,
    val title: String,
    val author: String,
    val authorMid: Long,
    val authorAvatarUrl: String?,
    val coverUrl: String?,
    val publishTimeSec: Long,
    val durationSec: Long,
    val pages: List<BilibiliPagePart>,
    val ugcSeasonMix: ParsedMix?,
    val ugcSeasonSummary: MixSummary?,
)

data class BilibiliStreamSelection(
    val audioOnlyUrl: String?,
    val videoUrl: String?,
)

data class BilibiliArchiveListPage(
    val listName: String?,
    val coverUrl: String?,
    val totalCount: Int?,
    val episodes: List<ParsedVideo>,
    val hasMore: Boolean,
)

data class BilibiliAuthorCollectionPreview(
    val mixId: String,
    val isSeries: Boolean,
    val listId: Long,
    val mid: Long,
    val name: String,
    val coverUrl: String?,
    val totalCount: Int?,
    val previewBvids: List<String>,
    val previewAids: List<Long>,
)

data class BilibiliUploaderCard(
    val mid: Long,
    val name: String,
    val avatarUrl: String?,
    val archiveCount: Int?,
)

/**
 * JSON parsers for Bilibili Web APIs:
 * - `/x/web-interface/nav` (WBI `img_key` / `sub_key`)
 * - `/x/web-interface/view` (video metadata, multi-part `pages`, and embedded `ugc_season`)
 * - `/x/player/wbi/playurl` (DASH separated audio streams & progressive MP4 `durl` fallback)
 * - `/x/polymer/web-space/seasons_archives_list` & `/x/series/archives` (paginated collections)
 */
object BilibiliJsonParser {

    private val defaultJson = Json { ignoreUnknownKeys = true; isLenient = true }

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val BILIBILI_REFERER = "https://www.bilibili.com/"

    fun defaultRequestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to DESKTOP_USER_AGENT,
        "Referer" to BILIBILI_REFERER,
    )

    fun parseWbiKeysFromNav(rawJson: String): BilibiliWbiSigner.WbiKeys? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        val wbiImg = root["data"]?.asObjectOrNull()?.get("wbi_img")?.asObjectOrNull() ?: return null
        val imgKey = BilibiliWbiSigner.extractKeyFromUrl(wbiImg.stringField("img_url")) ?: return null
        val subKey = BilibiliWbiSigner.extractKeyFromUrl(wbiImg.stringField("sub_url")) ?: return null
        return BilibiliWbiSigner.WbiKeys(imgKey = imgKey, subKey = subKey)
    }

    fun parseBuvidFromSpi(rawJson: String): Pair<String, String?>? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        val data = root["data"]?.asObjectOrNull() ?: return null
        val b3 = data.stringField("b_3")?.takeIf { it.isNotBlank() } ?: return null
        val b4 = data.stringField("b_4")?.takeIf { it.isNotBlank() }
        return b3 to b4
    }

    fun parseViewDetail(rawJson: String): BilibiliViewDetail {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: throw NetworkParseException("哔哩哔哩接口返回数据格式异常")

        val code = root["code"]?.asIntOrNull() ?: -1
        if (code != 0) {
            val msg = root.stringField("message").orEmpty()
            throw mapApiError(code, msg)
        }

        val data = root["data"]?.asObjectOrNull()
            ?: throw VideoUnavailableException("未获取到哔哩哔哩稿件详情")

        return parseViewDataObject(data, fallbackUpData = null)
    }

    /**
     * Parses `window.__INITIAL_STATE__` JSON embedded in `https://www.bilibili.com/video/...` HTML.
     * Returns `(detail, renderedPageNumber)` if `videoData` is present.
     */
    fun parseInitialStateHtmlJson(rawInitialStateJson: String): Pair<BilibiliViewDetail, Int?> {
        val root = runCatching { defaultJson.parseToJsonElement(rawInitialStateJson).asObjectOrNull() }.getOrNull()
            ?: throw NetworkParseException("哔哩哔哩页面状态数据格式异常")

        val errObj = root["error"]?.asObjectOrNull()
        val errCode = errObj?.get("code")?.asIntOrNull()
        if (errCode != null && errCode != 0) {
            throw mapApiError(errCode, errObj.stringField("message").orEmpty())
        }

        val videoData = root["videoData"]?.asObjectOrNull()
            ?: throw VideoUnavailableException("页面未内嵌稿件元数据")
        val upData = root["upData"]?.asObjectOrNull()
        val currentP = root["p"]?.asIntOrNull()
        return parseViewDataObject(videoData, fallbackUpData = upData) to currentP
    }

    private fun parseViewDataObject(
        data: JsonObject,
        fallbackUpData: JsonObject?,
    ): BilibiliViewDetail {
        val redirectUrl = data.stringField("redirect_url").orEmpty()
        if (redirectUrl.contains("/bangumi/") || redirectUrl.contains("/cheese/")) {
            throw UnsupportedLinkException("番剧、影视或付费课程内容暂不支持解析，请分享普通 UP 主投稿视频")
        }

        val bvid = data.stringField("bvid").orEmpty().trim()
        val aid = data["aid"]?.asLongOrNull() ?: 0L
        if (bvid.isBlank() && aid <= 0L) {
            throw VideoUnavailableException("未能识别哔哩哔哩稿件 ID")
        }

        val title = data.stringField("title").orEmpty().trim().ifBlank { "哔哩哔哩视频 ${bvid.ifBlank { "av$aid" }}" }
        val owner = data["owner"]?.asObjectOrNull()
        val author = owner?.stringField("name")?.trim()?.ifBlank { null }
            ?: fallbackUpData?.stringField("name")?.trim()?.ifBlank { null }
            ?: "未知 UP 主"
        val authorMid = owner?.get("mid")?.asLongOrNull()?.takeIf { it > 0L }
            ?: fallbackUpData?.get("mid")?.asLongOrNull()
            ?: 0L
        val authorAvatar = normalizeImageUrl(owner?.stringField("face") ?: fallbackUpData?.stringField("face"))
        val coverUrl = normalizeImageUrl(data.stringField("pic"))
        val publishTimeSec = data["pubdate"]?.asLongOrNull() ?: data["ctime"]?.asLongOrNull() ?: 0L
        val totalDurationSec = data["duration"]?.asLongOrNull() ?: 0L
        val defaultCid = data["cid"]?.asLongOrNull() ?: 0L

        val pagesArr = data["pages"]?.asArrayOrNull()
        val pages = if (!pagesArr.isNullOrEmpty()) {
            pagesArr.mapIndexedNotNull { idx, elem ->
                val obj = elem.asObjectOrNull() ?: return@mapIndexedNotNull null
                val cid = obj["cid"]?.asLongOrNull() ?: return@mapIndexedNotNull null
                val pageNum = obj["page"]?.asIntOrNull() ?: (idx + 1)
                val part = obj.stringField("part").orEmpty().trim()
                val dur = obj["duration"]?.asLongOrNull() ?: totalDurationSec
                BilibiliPagePart(
                    cid = cid,
                    page = pageNum,
                    partTitle = part,
                    durationSec = dur,
                )
            }
        } else if (defaultCid > 0L) {
            listOf(
                BilibiliPagePart(
                    cid = defaultCid,
                    page = 1,
                    partTitle = title,
                    durationSec = totalDurationSec,
                ),
            )
        } else {
            emptyList()
        }

        if (pages.isEmpty()) {
            throw VideoUnavailableException("该哔哩哔哩稿件不包含可播放的视频分P")
        }

        // Parse embedded `ugc_season` if this video belongs to an UP主合集
        var seasonMix: ParsedMix? = null
        var seasonSummary: MixSummary? = null
        data["ugc_season"]?.asObjectOrNull()?.let { seasonObj ->
            val parsedSeason = parseEmbeddedUgcSeason(
                seasonObj = seasonObj,
                fallbackAuthor = author,
                fallbackMid = authorMid,
                currentBvid = bvid,
                currentAid = aid,
            )
            if (parsedSeason != null) {
                seasonMix = parsedSeason.first
                seasonSummary = parsedSeason.second
            }
        }

        return BilibiliViewDetail(
            bvid = bvid,
            aid = aid,
            title = title,
            author = author,
            authorMid = authorMid,
            authorAvatarUrl = authorAvatar,
            coverUrl = coverUrl,
            publishTimeSec = publishTimeSec,
            durationSec = totalDurationSec,
            pages = pages,
            ugcSeasonMix = seasonMix,
            ugcSeasonSummary = seasonSummary,
        )
    }

    private fun parseEmbeddedUgcSeason(
        seasonObj: JsonObject,
        fallbackAuthor: String,
        fallbackMid: Long,
        currentBvid: String,
        currentAid: Long,
    ): Pair<ParsedMix, MixSummary>? {
        val seasonId = seasonObj["id"]?.asLongOrNull() ?: return null
        val seasonTitle = seasonObj.stringField("title")?.trim()?.ifBlank { null } ?: return null
        val seasonMid = seasonObj["mid"]?.asLongOrNull()?.takeIf { it > 0L } ?: fallbackMid
        val seasonCover = normalizeImageUrl(seasonObj.stringField("cover"))
        val mixId = BilibiliIds.buildSeasonMixId(seasonMid, seasonId)

        val episodes = mutableListOf<ParsedVideo>()
        var matchedCurrentEpisode: Int? = null

        val sections = seasonObj["sections"]?.asArrayOrNull()
        sections?.forEach { secElem ->
            val secObj = secElem.asObjectOrNull() ?: return@forEach
            val epArr = secObj["episodes"]?.asArrayOrNull() ?: return@forEach
            epArr.forEach { epElem ->
                val epObj = epElem.asObjectOrNull() ?: return@forEach
                val epBvid = epObj.stringField("bvid").orEmpty().trim()
                val epAid = epObj["aid"]?.asLongOrNull() ?: 0L
                if (epBvid.isBlank() && epAid <= 0L) return@forEach

                val arcObj = epObj["arc"]?.asObjectOrNull()
                val epTitle = epObj.stringField("title")?.trim()?.ifBlank { null }
                    ?: arcObj?.stringField("title")?.trim()?.ifBlank { null }
                    ?: "第 ${episodes.size + 1} 集"
                val epCover = normalizeImageUrl(arcObj?.stringField("pic")) ?: seasonCover
                val epDurationSec = arcObj?.get("duration")?.asLongOrNull()
                    ?: epObj["page"]?.asObjectOrNull()?.get("duration")?.asLongOrNull()
                    ?: 0L
                val epPubTime = arcObj?.get("pubdate")?.asLongOrNull()
                    ?: arcObj?.get("ctime")?.asLongOrNull()
                    ?: 0L

                val epIndex = episodes.size + 1
                if ((currentBvid.isNotBlank() && epBvid == currentBvid) || (currentAid > 0L && epAid == currentAid)) {
                    matchedCurrentEpisode = epIndex
                }

                episodes.add(
                    ParsedVideo(
                        awemeId = BilibiliIds.buildTrackId(epBvid.ifBlank { null }, epAid.takeIf { it > 0L }, page = 1),
                        title = epTitle,
                        author = fallbackAuthor,
                        coverUrl = epCover,
                        durationMs = epDurationSec.coerceAtLeast(0L) * 1000L,
                        publishTimeSec = epPubTime,
                        mixInfo = MixSummary(
                            mixId = mixId,
                            name = seasonTitle,
                            currentEpisode = epIndex,
                            totalEpisodes = 0, // normalized below
                            coverUrl = seasonCover,
                        ),
                        requestHeaders = defaultRequestHeaders(),
                    ),
                )
            }
        }

        if (episodes.isEmpty()) return null
        val total = maxOf(seasonObj["ep_count"]?.asIntOrNull() ?: 0, episodes.size)
        val normalized = episodes.mapIndexed { idx, ep ->
            ep.copy(
                mixInfo = ep.mixInfo?.copy(
                    currentEpisode = idx + 1,
                    totalEpisodes = total,
                ),
            )
        }
        val mix = ParsedMix(
            mixId = mixId,
            name = seasonTitle,
            author = fallbackAuthor,
            coverUrl = seasonCover ?: normalized.firstOrNull()?.coverUrl,
            totalEpisodes = total,
            episodes = normalized,
        )
        val summary = MixSummary(
            mixId = mixId,
            name = seasonTitle,
            currentEpisode = matchedCurrentEpisode,
            totalEpisodes = total,
            coverUrl = seasonCover,
        )
        return mix to summary
    }

    /**
     * Builds a [ParsedMix] representing all parts (`pages`) of a multi-part (`分P`) Bilibili video.
     */
    fun buildMultiPartMix(detail: BilibiliViewDetail): ParsedMix {
        val mixId = BilibiliIds.buildMultiPartMixId(detail.bvid)
        val total = detail.pages.size
        val episodes = detail.pages.mapIndexed { idx, part ->
            val cleanPartTitle = part.partTitle
                .takeIf { it.isNotBlank() && it != detail.title }
                ?: "P${part.page}"
            ParsedVideo(
                awemeId = BilibiliIds.buildTrackId(detail.bvid, detail.aid, part.page),
                title = cleanPartTitle,
                author = detail.author,
                authorAvatarUrl = detail.authorAvatarUrl,
                coverUrl = detail.coverUrl,
                durationMs = part.durationSec.coerceAtLeast(0L) * 1000L,
                publishTimeSec = detail.publishTimeSec,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = detail.title,
                    currentEpisode = idx + 1,
                    totalEpisodes = total,
                    coverUrl = detail.coverUrl,
                ),
                requestHeaders = defaultRequestHeaders(),
            )
        }
        return ParsedMix(
            mixId = mixId,
            name = detail.title,
            author = detail.author,
            coverUrl = detail.coverUrl,
            totalEpisodes = total,
            episodes = episodes,
        )
    }

    /**
     * Parses `/x/player/wbi/playurl` or `/x/player/playurl` JSON and picks the best stream:
     * 1. Highest-bitrate AAC (`mp4a`) audio-only stream from `data.dash.audio` (30280 192K > 30232 132K > 30216 64K)
     * 2. Progressive MP4 video stream from `data.durl` (for legacy videos without DASH)
     */
    fun parsePlayUrl(rawJson: String): BilibiliStreamSelection {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: throw NetworkParseException("哔哩哔哩播放地址返回格式异常")

        val code = root["code"]?.asIntOrNull() ?: 0
        if (code == -352) {
            throw BilibiliWbiRejectedException()
        }
        if (code != 0) {
            throw mapApiError(code, root.stringField("message").orEmpty())
        }

        val data = root["data"]?.asObjectOrNull()
            ?: root["result"]?.asObjectOrNull()
            ?: root.takeIf { it.containsKey("dash") || it.containsKey("durl") }
            ?: throw AudioNotFoundException("未获取到哔哩哔哩音视频流数据")

        // 1. Prefer DASH audio-only AAC stream
        val dashObj = data["dash"]?.asObjectOrNull()
        val audioArr = dashObj?.get("audio")?.asArrayOrNull()
        if (!audioArr.isNullOrEmpty()) {
            data class AudioCandidate(
                val id: Int,
                val bandwidth: Long,
                val isAac: Boolean,
                val url: String,
            )

            val candidates = audioArr.mapNotNull { elem ->
                val obj = elem.asObjectOrNull() ?: return@mapNotNull null
                val url = pickBestCdnUrl(
                    primary = obj.stringField("baseUrl") ?: obj.stringField("base_url"),
                    backups = (obj["backupUrl"] ?: obj["backup_url"])?.asArrayOrNull()
                        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                        .orEmpty(),
                ) ?: return@mapNotNull null

                val codecs = obj.stringField("codecs").orEmpty().lowercase()
                val id = obj["id"]?.asIntOrNull() ?: 0
                val bandwidth = obj["bandwidth"]?.asLongOrNull() ?: 0L
                val isAac = codecs.isBlank() || codecs.startsWith("mp4a") || id in setOf(30280, 30232, 30216)
                AudioCandidate(id = id, bandwidth = bandwidth, isAac = isAac, url = url)
            }

            val bestAudio = candidates
                .sortedWith(
                    compareByDescending<AudioCandidate> { it.isAac }
                        .thenByDescending { it.id == 30280 }
                        .thenByDescending { it.bandwidth },
                )
                .firstOrNull()

            if (bestAudio != null) {
                return BilibiliStreamSelection(audioOnlyUrl = bestAudio.url, videoUrl = null)
            }
        }

        // 2. Fallback: progressive MP4 in `durl`
        val durlArr = data["durl"]?.asArrayOrNull()
        if (!durlArr.isNullOrEmpty()) {
            val firstObj = durlArr.firstOrNull()?.asObjectOrNull()
            val backups = (firstObj?.get("backup_url") ?: firstObj?.get("backupUrl"))?.asArrayOrNull()
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                .orEmpty()
            val durl = pickBestCdnUrl(firstObj?.stringField("url"), backups)
            if (!durl.isNullOrBlank()) {
                return BilibiliStreamSelection(audioOnlyUrl = null, videoUrl = durl)
            }
        }

        throw AudioNotFoundException("该哔哩哔哩稿件未返回可用的音频流（可能为付费/地区受限内容）")
    }

    /**
     * Parses `/x/polymer/web-space/seasons_archives_list` or `/x/series/archives` page JSON.
     */
    fun parseArchivesListPage(
        rawJson: String,
        mixId: String,
        fallbackMixName: String?,
        fallbackAuthor: String,
        episodeOffset: Int,
    ): BilibiliArchiveListPage {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: throw NetworkParseException("哔哩哔哩合集列表返回格式异常")

        val code = root["code"]?.asIntOrNull() ?: -1
        if (code == -352) {
            throw BilibiliWbiRejectedException()
        }
        if (code != 0) {
            throw mapApiError(code, root.stringField("message").orEmpty())
        }

        val data = root["data"]?.asObjectOrNull()
            ?: throw VideoUnavailableException("未获取到哔哩哔哩合集列表")

        val meta = data["meta"]?.asObjectOrNull()
        val listName = meta?.stringField("name")?.trim()?.ifBlank { null } ?: fallbackMixName
        val coverUrl = normalizeImageUrl(meta?.stringField("cover"))
        val pageObj = data["page"]?.asObjectOrNull()
        val total = pageObj?.get("total")?.asIntOrNull()
            ?: meta?.get("total")?.asIntOrNull()
        val pageNum = pageObj?.get("page_num")?.asIntOrNull() ?: pageObj?.get("num")?.asIntOrNull() ?: 1
        val pageSize = pageObj?.get("page_size")?.asIntOrNull() ?: pageObj?.get("size")?.asIntOrNull() ?: 30

        val archives = data["archives"]?.asArrayOrNull()
        val episodes = archives?.mapIndexedNotNull { idx, elem ->
            val obj = elem.asObjectOrNull() ?: return@mapIndexedNotNull null
            val bvid = obj.stringField("bvid").orEmpty().trim()
            val aid = obj["aid"]?.asLongOrNull() ?: 0L
            if (bvid.isBlank() && aid <= 0L) return@mapIndexedNotNull null

            val epNum = episodeOffset + idx + 1
            val epTitle = obj.stringField("title")?.trim()?.ifBlank { null } ?: "第 $epNum 集"
            val epCover = normalizeImageUrl(obj.stringField("pic")) ?: coverUrl
            val durationSec = obj["duration"]?.asLongOrNull() ?: 0L
            val pubTimeSec = obj["pubdate"]?.asLongOrNull() ?: obj["ctime"]?.asLongOrNull() ?: 0L
            val epAuthor = obj["author"]?.asObjectOrNull()?.stringField("name")?.ifBlank { null }
                ?: fallbackAuthor

            ParsedVideo(
                awemeId = BilibiliIds.buildTrackId(bvid.ifBlank { null }, aid.takeIf { it > 0L }, page = 1),
                title = epTitle,
                author = epAuthor,
                coverUrl = epCover,
                durationMs = durationSec.coerceAtLeast(0L) * 1000L,
                publishTimeSec = pubTimeSec,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = listName ?: "哔哩哔哩合集",
                    currentEpisode = epNum,
                    totalEpisodes = total,
                    coverUrl = coverUrl,
                ),
                requestHeaders = defaultRequestHeaders(),
            )
        }.orEmpty()

        val loadedSoFar = episodeOffset + episodes.size
        val hasMore = episodes.isNotEmpty() && (
            (total != null && loadedSoFar < total) ||
                (total == null && episodes.size >= pageSize && pageNum < 50)
            )

        return BilibiliArchiveListPage(
            listName = listName,
            coverUrl = coverUrl,
            totalCount = total,
            episodes = episodes,
            hasMore = hasMore,
        )
    }

    fun parseSeriesMetaName(rawJson: String): Pair<String?, Int?> {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null to null
        val meta = root["data"]?.asObjectOrNull()?.get("meta")?.asObjectOrNull() ?: return null to null
        val name = meta.stringField("name")?.trim()?.ifBlank { null }
        val total = meta["total"]?.asIntOrNull()
        return name to total
    }

    /**
     * Parses `/x/polymer/web-space/seasons_series_list` to discover an UP's collections (`seasons_list`)
     * and video series (`series_list`) when a single video's `/view` payload doesn't embed `ugc_season`
     * (e.g., legacy/custom UP `series` lists).
     */
    fun parseSeasonsSeriesOverview(
        rawJson: String,
        fallbackMid: Long,
    ): List<BilibiliAuthorCollectionPreview> {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return emptyList()
        if ((root["code"]?.asIntOrNull() ?: -1) != 0) return emptyList()
        val itemsLists = root["data"]?.asObjectOrNull()?.get("items_lists")?.asObjectOrNull()
            ?: return emptyList()

        val result = mutableListOf<BilibiliAuthorCollectionPreview>()

        fun parseBucket(arrayKey: String, isSeries: Boolean) {
            itemsLists[arrayKey]?.asArrayOrNull()?.forEach { elem ->
                val obj = elem.asObjectOrNull() ?: return@forEach
                val meta = obj["meta"]?.asObjectOrNull() ?: return@forEach
                val listId = if (isSeries) {
                    meta["series_id"]?.asLongOrNull()
                } else {
                    meta["season_id"]?.asLongOrNull()
                } ?: return@forEach
                val mid = meta["mid"]?.asLongOrNull()?.takeIf { it > 0L } ?: fallbackMid
                val rawName = meta.stringField("title")?.trim()?.ifBlank { null }
                    ?: meta.stringField("name")?.trim()?.ifBlank { null }
                    ?: return@forEach
                val cleanName = rawName.removePrefix("合集·").trim().ifBlank { rawName }
                val cover = normalizeImageUrl(meta.stringField("cover"))
                val total = meta["total"]?.asIntOrNull()

                val previewBvids = mutableListOf<String>()
                val previewAids = mutableListOf<Long>()
                obj["archives"]?.asArrayOrNull()?.forEach { arcElem ->
                    val arc = arcElem.asObjectOrNull() ?: return@forEach
                    arc.stringField("bvid")?.trim()?.takeIf { it.isNotBlank() }?.let { previewBvids.add(it) }
                    arc["aid"]?.asLongOrNull()?.takeIf { it > 0L }?.let { previewAids.add(it) }
                }

                val mixId = if (isSeries) {
                    BilibiliIds.buildSeriesMixId(mid, listId)
                } else {
                    BilibiliIds.buildSeasonMixId(mid, listId)
                }
                result.add(
                    BilibiliAuthorCollectionPreview(
                        mixId = mixId,
                        isSeries = isSeries,
                        listId = listId,
                        mid = mid,
                        name = cleanName,
                        coverUrl = cover,
                        totalCount = total,
                        previewBvids = previewBvids,
                        previewAids = previewAids,
                    ),
                )
            }
        }

        parseBucket("seasons_list", isSeries = false)
        parseBucket("series_list", isSeries = true)
        return result
    }

    /**
     * Parses `/x/web-interface/card?mid={mid}` (anonymous non-WBI profile endpoint).
     */
    fun parseUploaderCard(rawJson: String, fallbackMid: Long): BilibiliUploaderCard? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        if ((root["code"]?.asIntOrNull() ?: -1) != 0) return null
        val data = root["data"]?.asObjectOrNull() ?: return null
        val card = data["card"]?.asObjectOrNull() ?: return null
        val name = card.stringField("name")?.trim()?.ifBlank { null } ?: return null
        val mid = card.stringField("mid")?.toLongOrNull()
            ?: card["mid"]?.asLongOrNull()
            ?: fallbackMid
        val avatar = normalizeImageUrl(card.stringField("face"))
        val archiveCount = data["archive_count"]?.asIntOrNull()
        return BilibiliUploaderCard(
            mid = mid,
            name = name,
            avatarUrl = avatar,
            archiveCount = archiveCount,
        )
    }

    /**
     * Parses `/x/space/wbi/arc/search` (or `/x/space/arc/search`) response containing an UP主's
     * published videos (`data.list.vlist[]`).
     */
    fun parseUploaderSearchPage(
        rawJson: String,
        mixId: String,
        fallbackAuthor: String,
        fallbackCover: String? = null,
        episodeOffset: Int = 0,
    ): BilibiliArchiveListPage {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: throw NetworkParseException("哔哩哔哩 UP 主作品接口返回格式异常")
        val code = root["code"]?.asIntOrNull() ?: -1
        if (code == -352) throw BilibiliWbiRejectedException()
        if (code != 0) {
            throw mapApiError(code, root.stringField("message").orEmpty())
        }

        val data = root["data"]?.asObjectOrNull()
            ?: throw VideoUnavailableException("未获取到 UP 主投稿列表")
        val pageObj = data["page"]?.asObjectOrNull()
        val total = pageObj?.get("count")?.asIntOrNull()
        val pageSize = pageObj?.get("ps")?.asIntOrNull() ?: 30
        val pageNum = pageObj?.get("pn")?.asIntOrNull() ?: 1

        val vlist = data["list"]?.asObjectOrNull()?.get("vlist")?.asArrayOrNull()
        var resolvedAuthor = fallbackAuthor
        val episodes = vlist?.mapIndexedNotNull { idx, elem ->
            val obj = elem.asObjectOrNull() ?: return@mapIndexedNotNull null
            val bvid = obj.stringField("bvid").orEmpty().trim()
            val aid = obj["aid"]?.asLongOrNull() ?: 0L
            if (bvid.isBlank() && aid <= 0L) return@mapIndexedNotNull null

            val epNum = episodeOffset + idx + 1
            val epTitle = obj.stringField("title")?.trim()?.ifBlank { null } ?: "作品 $epNum"
            val epAuthor = obj.stringField("author")?.trim()?.ifBlank { null } ?: resolvedAuthor
            if (epAuthor.isNotBlank() && resolvedAuthor.startsWith("UP 主")) {
                resolvedAuthor = epAuthor
            }
            val epCover = normalizeImageUrl(obj.stringField("pic")) ?: fallbackCover
            val durationSec = parseClockDurationSec(obj.stringField("length"))
            val pubTimeSec = obj["created"]?.asLongOrNull() ?: 0L

            ParsedVideo(
                awemeId = BilibiliIds.buildTrackId(bvid.ifBlank { null }, aid.takeIf { it > 0L }, page = 1),
                title = epTitle,
                author = epAuthor,
                coverUrl = epCover,
                durationMs = durationSec.coerceAtLeast(0L) * 1000L,
                publishTimeSec = pubTimeSec,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = "${epAuthor}的投稿",
                    currentEpisode = epNum,
                    totalEpisodes = total,
                    coverUrl = fallbackCover ?: epCover,
                ),
                requestHeaders = defaultRequestHeaders(),
            )
        }.orEmpty()

        val loadedSoFar = episodeOffset + episodes.size
        val hasMore = episodes.isNotEmpty() && (
            (total != null && loadedSoFar < total) ||
                (total == null && episodes.size >= pageSize && pageNum < 20)
            )

        return BilibiliArchiveListPage(
            listName = if (resolvedAuthor.isNotBlank()) "${resolvedAuthor}的投稿" else null,
            coverUrl = fallbackCover ?: episodes.firstOrNull()?.coverUrl,
            totalCount = total,
            episodes = episodes,
            hasMore = hasMore,
        )
    }

    internal fun parseClockDurationSec(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val parts = raw.trim().split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            1 -> parts[0]
            else -> 0L
        }
    }

    /**
     * Prefers official `upos-*` / `bilivideo.com` CDN endpoints over flaky PCDN / `mcdn.bilivideo.cn`
     * endpoints that frequently throttle or reject third-party HTTP clients.
     */
    internal fun pickBestCdnUrl(primary: String?, backups: List<String>): String? {
        val all = buildList {
            if (!primary.isNullOrBlank()) add(primary.trim())
            backups.forEach { if (it.isNotBlank()) add(it.trim()) }
        }.filter { it.startsWith("http") }

        if (all.isEmpty()) return null
        return all.firstOrNull { url ->
            !url.contains("mcdn.bilivideo", ignoreCase = true) &&
                !url.contains("szbdyd.com", ignoreCase = true) &&
                !Regex(""":\d{4,5}/""").containsMatchIn(url)
        } ?: all.first()
    }

    internal fun normalizeImageUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.ifBlank { null } ?: return null
        return when {
            trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> null
        }
    }

    internal fun extractAssignedJsonFromHtml(html: String, markers: List<String>): String? {
        for (marker in markers) {
            val idx = html.indexOf(marker)
            if (idx >= 0) {
                val jsonStart = html.indexOf('{', idx + marker.length)
                if (jsonStart >= 0) {
                    extractBalancedJsonObject(html, jsonStart)?.let { return it }
                }
            }
        }
        return null
    }

    internal fun extractBalancedJsonObject(text: String, startIndex: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false

        for (i in startIndex until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(startIndex, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun mapApiError(code: Int, message: String): ParserException = when (code) {
        -400 -> InvalidLinkException("哔哩哔哩请求参数无效（$message）")
        -403, 62003, 62012 -> VideoUnavailableException("该哔哩哔哩稿件仅限特定用户访问或无权查看")
        -404, 62002, 62004 -> VideoUnavailableException("该哔哩哔哩稿件已被删除、下架或审核中")
        -412, -509 -> RateLimitedException("触发哔哩哔哩请求频率限制，请稍后再试")
        -10403 -> UnsupportedLinkException("该内容受版权或地区限制，暂不支持解析")
        else -> VideoUnavailableException("哔哩哔哩接口返回错误（code=$code ${message.take(40)}）")
    }
}

internal class BilibiliWbiRejectedException : ParserException("WBI 签名已过期或校验未通过 (-352)")

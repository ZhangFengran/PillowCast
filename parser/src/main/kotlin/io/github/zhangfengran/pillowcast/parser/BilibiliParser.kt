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
import io.github.zhangfengran.pillowcast.core.model.ParseResult
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Native Bilibili parser supporting:
 * - `b23.tv` / `bili2233.cn` short link redirect resolution
 * - SSR HTML direct extraction (`www.bilibili.com/video/...` -> `window.__INITIAL_STATE__` + `window.__playinfo__`)
 *   to obtain metadata + DASH 192kbps AAC stream in a single browser-like navigation without hitting `api.bilibili.com` cold
 * - Full anti-412 browser session initialization (`www.bilibili.com` cookie warm-up, `_uuid`, `b_nut`, `buvid3`/`buvid4`,
 *   `GenWebTicket` HMAC-SHA256 `bili_ticket`, and `dm_*` WebGL fingerprint query parameters)
 * - Multi-part (`分P`) videos, UP主合集 (`ugc_season`), and UP主系列 (`series`)
 */
class BilibiliParser(
    private val httpClient: OkHttpClient,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val webBaseUrl: String? = if (apiBaseUrl == DEFAULT_API_BASE_URL) DEFAULT_WEB_BASE_URL else null,
    private val pageDelayRangeMs: LongRange = 250L..500L,
    private val externalCookieProvider: (() -> String?)? = null,
) : DouyinParser {

    override val name: String = "BilibiliParser"

    private val cookieJar = BilibiliCookieJar()
    private val sessionClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .cookieJar(cookieJar)
            .build()
    }

    private val sessionMutex = Mutex()
    private val wbiMutex = Mutex()

    @Volatile
    private var cachedWbiKeys: BilibiliWbiSigner.WbiKeys? = null

    @Volatile
    private var sessionInitializedAtMs: Long = 0L

    // Short-lived cache of embedded `ugc_season` mixes observed during `view` / SSR calls so tapping
    // "下载整个合集" after parsing a single video resolves immediately without redundant API calls.
    private val recentSeasonMixCache = ConcurrentHashMap<String, Pair<Long, ParsedMix>>()

    override suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParseResult {
        return when (val link = resolveInputLink(rawInput)) {
            is BilibiliLink.Video -> {
                val video = parseVideoByIds(
                    bvid = link.bvid,
                    aid = link.aid,
                    requestedPage = link.page,
                    discoverAuthorCollection = true,
                )
                ParseResult.SingleVideo(video)
            }
            is BilibiliLink.Season -> {
                val mixId = BilibiliIds.buildSeasonMixId(link.mid, link.seasonId)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Series -> {
                val mixId = BilibiliIds.buildSeriesMixId(link.mid, link.seriesId)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Uploader -> {
                val mixId = BilibiliIds.buildUploaderMixId(link.mid)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Unsupported -> throw UnsupportedLinkException(link.reason)
            is BilibiliLink.Short -> throw InvalidLinkException("哔哩哔哩短链接重定向后无法识别稿件或合集 ID")
        }
    }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        return when (val res = parseInputResult(rawInput)) {
            is ParseResult.SingleVideo -> res.video
            is ParseResult.Mix -> {
                val first = res.mix.episodes.firstOrNull()
                    ?: throw VideoUnavailableException("该哔哩哔哩合集中没有可解析的视频")
                if (!first.audioOnlyUrl.isNullOrBlank() || !first.videoUrl.isNullOrBlank()) {
                    first
                } else {
                    parseVideo(first.awemeId)
                }
            }
        }
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        val key = BilibiliIds.parseTrackId(awemeId)
            ?: throw InvalidLinkException("无效的哔哩哔哩音频 ID：$awemeId")
        return parseVideoByIds(bvid = key.bvid, aid = key.aid, requestedPage = key.page)
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix = withContext(Dispatchers.IO) {
        when (val key = BilibiliIds.parseMixId(mixId)) {
            is BilibiliIds.MixKey.MultiPart -> {
                val detail = fetchViewDetailWithFallback(bvid = key.bvid, aid = null)
                val mix = BilibiliJsonParser.buildMultiPartMix(detail)
                onProgress(mix.episodes.size, mix.totalEpisodes)
                mix
            }
            is BilibiliIds.MixKey.Season -> parseSeasonMix(mixId, key.mid, key.seasonId, onProgress)
            is BilibiliIds.MixKey.Series -> parseSeriesMix(mixId, key.mid, key.seriesId, onProgress)
            is BilibiliIds.MixKey.Uploader -> parseUploaderMix(mixId, key.mid, onProgress)
            null -> throw InvalidLinkException("无效的哔哩哔哩合集 ID：$mixId")
        }
    }

    suspend fun resolveInputLink(rawInput: String): BilibiliLink {
        val extracted = BilibiliLinkExtractor.extract(rawInput)
            ?: throw InvalidLinkException("未检测到有效的哔哩哔哩链接")
        return when (extracted) {
            is BilibiliLink.Short -> resolveShortLink(extracted.rawUrl)
            else -> extracted
        }
    }

    internal suspend fun parseVideoByIds(
        bvid: String?,
        aid: Long?,
        requestedPage: Int?,
        discoverAuthorCollection: Boolean = false,
    ): ParsedVideo = withContext(Dispatchers.IO) {
        syncExternalCookies()
        val pageNum = requestedPage ?: 1

        // Strategy 1A: Try SSR webpage (`www.bilibili.com/video/...`) first when available.
        // A single HTML GET yields `Set-Cookie: buvid3` + `window.__INITIAL_STATE__` + `window.__playinfo__`
        // without hitting `api.bilibili.com` cold!
        var ssrDetail: BilibiliViewDetail? = null
        var ssrStream: BilibiliStreamSelection? = null
        if (!webBaseUrl.isNullOrBlank()) {
            val ssrAttempt = runCatching { fetchVideoFromSsrHtml(bvid = bvid, aid = aid, pageNum = pageNum) }
            val pair = ssrAttempt.getOrNull()
            if (pair != null) {
                ssrDetail = pair.first
                ssrStream = pair.second
            } else {
                val err = ssrAttempt.exceptionOrNull()
                if (err is UnsupportedLinkException) throw err
            }
        }

        val detail = ssrDetail ?: run {
            ensureGuestSession(forceRefresh = false)
            fetchViewDetailApi(bvid = bvid, aid = aid)
        }

        detail.ugcSeasonMix?.let { seasonMix ->
            cacheSeasonMix(seasonMix)
        }

        val selectedPart = detail.pages.firstOrNull { it.page == pageNum }
            ?: detail.pages.getOrNull(pageNum - 1)
            ?: throw VideoUnavailableException("未找到第 $pageNum P（该稿件共 ${detail.pages.size} P）")

        val stream = ssrStream ?: run {
            ensureGuestSession(forceRefresh = false)
            fetchPlayStream(bvid = detail.bvid, aid = detail.aid, cid = selectedPart.cid)
        }

        // Fallback collection lookup for UP主 `series` (视频列表/系列) which Bilibili never embeds in `/view`.
        // Only performed on user link parsing (`discoverAuthorCollection = true`), never on stream refreshes.
        val resolvedDetail = if (discoverAuthorCollection && detail.pages.size == 1 && detail.ugcSeasonSummary == null && detail.authorMid > 0L) {
            val discovered = runCatching {
                lookupAuthorCollectionForVideo(
                    mid = detail.authorMid,
                    bvid = detail.bvid,
                    aid = detail.aid,
                )
            }.getOrNull()
            if (discovered != null) detail.copy(ugcSeasonSummary = discovered) else detail
        } else {
            detail
        }

        buildParsedVideo(detail = resolvedDetail, selectedPart = selectedPart, stream = stream)
    }

    private fun lookupAuthorCollectionForVideo(
        mid: Long,
        bvid: String,
        aid: Long,
    ): MixSummary? {
        val base = apiBaseUrl.trimEnd('/')
        val spaceReferer = "https://space.bilibili.com/$mid/lists"
        val overviewBody = fetchApiJson(
            url = "$base/x/polymer/web-space/seasons_series_list?mid=$mid&page_num=1&page_size=20",
            referer = spaceReferer,
            origin = "https://space.bilibili.com",
        )
        val previews = BilibiliJsonParser.parseSeasonsSeriesOverview(overviewBody, fallbackMid = mid)
        if (previews.isEmpty()) return null

        // Fast path: match directly in the preview archives (0 extra network calls)
        for (item in previews) {
            val idxBvid = if (bvid.isNotBlank()) item.previewBvids.indexOf(bvid) else -1
            val idxAid = if (aid > 0L) item.previewAids.indexOf(aid) else -1
            if (idxBvid >= 0 || idxAid >= 0) {
                return MixSummary(
                    mixId = item.mixId,
                    name = item.name,
                    currentEpisode = null,
                    totalEpisodes = item.totalCount,
                    coverUrl = item.coverUrl,
                )
            }
        }

        // Secondary path: UP's `series` preview only includes the latest few videos; scan up to 5 series
        val seriesToScan = previews
            .filter { it.isSeries && (it.totalCount == null || it.totalCount > it.previewAids.size) }
            .take(5)
        for (series in seriesToScan) {
            val seriesBody = runCatching {
                fetchApiJson(
                    url = "$base/x/series/archives?mid=${series.mid}&series_id=${series.listId}&only_normal=true&sort=asc&pn=1&ps=100",
                    referer = "https://space.bilibili.com/${series.mid}/lists/${series.listId}?type=series",
                    origin = "https://space.bilibili.com",
                )
            }.getOrNull() ?: continue
            val page = runCatching {
                BilibiliJsonParser.parseArchivesListPage(
                    rawJson = seriesBody,
                    mixId = series.mixId,
                    fallbackMixName = series.name,
                    fallbackAuthor = "",
                    episodeOffset = 0,
                )
            }.getOrNull() ?: continue
            val targetTrackId = BilibiliIds.buildTrackId(bvid.ifBlank { null }, aid.takeIf { it > 0L }, page = 1)
            val matchedIndex = page.episodes.indexOfFirst { it.awemeId == targetTrackId }
            if (matchedIndex >= 0) {
                return MixSummary(
                    mixId = series.mixId,
                    name = series.name,
                    currentEpisode = matchedIndex + 1,
                    totalEpisodes = page.totalCount ?: series.totalCount ?: page.episodes.size,
                    coverUrl = series.coverUrl ?: page.coverUrl,
                )
            }
        }
        return null
    }

    fun buildParsedVideo(
        detail: BilibiliViewDetail,
        selectedPart: BilibiliPagePart,
        stream: BilibiliStreamSelection,
    ): ParsedVideo {
        val isMultiPart = detail.pages.size > 1
        val displayTitle = if (isMultiPart) {
            val partSuffix = selectedPart.partTitle.takeIf { it.isNotBlank() && it != detail.title }
            if (partSuffix != null) {
                "${detail.title} - P${selectedPart.page} $partSuffix"
            } else {
                "${detail.title} - P${selectedPart.page}"
            }
        } else {
            detail.title
        }

        val mixInfo = when {
            isMultiPart -> MixSummary(
                mixId = BilibiliIds.buildMultiPartMixId(detail.bvid),
                name = detail.title,
                currentEpisode = selectedPart.page,
                totalEpisodes = detail.pages.size,
                coverUrl = detail.coverUrl,
            )
            else -> detail.ugcSeasonSummary
        }

        return ParsedVideo(
            awemeId = BilibiliIds.buildTrackId(detail.bvid, detail.aid, selectedPart.page),
            title = displayTitle,
            author = detail.author,
            authorAvatarUrl = detail.authorAvatarUrl,
            coverUrl = detail.coverUrl,
            durationMs = selectedPart.durationSec.coerceAtLeast(0L) * 1000L,
            publishTimeSec = detail.publishTimeSec,
            audioOnlyUrl = stream.audioOnlyUrl,
            videoUrl = stream.videoUrl,
            mixInfo = mixInfo,
            requestHeaders = BilibiliJsonParser.defaultRequestHeaders(),
        )
    }

    private fun fetchVideoFromSsrHtml(
        bvid: String?,
        aid: Long?,
        pageNum: Int,
    ): Pair<BilibiliViewDetail, BilibiliStreamSelection?>? {
        val base = webBaseUrl?.trimEnd('/') ?: return null
        val videoSegment = when {
            !bvid.isNullOrBlank() -> bvid
            aid != null && aid > 0L -> "av$aid"
            else -> return null
        }
        val pageQuery = if (pageNum > 1) "?p=$pageNum" else ""
        val url = "$base/video/$videoSegment/$pageQuery"

        seedClientTrackingCookiesIfMissing()
        val html = fetchHtmlDocument(url)

        val initialStateJson = BilibiliJsonParser.extractAssignedJsonFromHtml(
            html = html,
            markers = listOf("window.__INITIAL_STATE__=", "window.__INITIAL_STATE__ ="),
        ) ?: return null

        val (detail, renderedPage) = BilibiliJsonParser.parseInitialStateHtmlJson(initialStateJson)
        val pageMatches = renderedPage == null || renderedPage == pageNum

        val playInfoJson = if (pageMatches) {
            BilibiliJsonParser.extractAssignedJsonFromHtml(
                html = html,
                markers = listOf("window.__playinfo__=", "window.__playinfo__ ="),
            )
        } else {
            null
        }
        val stream = playInfoJson?.let { raw ->
            runCatching { BilibiliJsonParser.parsePlayUrl(raw) }.getOrNull()
        }
        return detail to stream
    }

    private suspend fun fetchViewDetailWithFallback(bvid: String?, aid: Long?): BilibiliViewDetail {
        if (!webBaseUrl.isNullOrBlank()) {
            runCatching { fetchVideoFromSsrHtml(bvid = bvid, aid = aid, pageNum = 1)?.first }
                .getOrNull()?.let { return it }
        }
        ensureGuestSession(forceRefresh = false)
        return fetchViewDetailApi(bvid = bvid, aid = aid)
    }

    private suspend fun parseUploaderMix(
        mixId: String,
        mid: Long,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        syncExternalCookies()
        ensureGuestSession(forceRefresh = false)
        val base = apiBaseUrl.trimEnd('/')
        val spaceReferer = "https://space.bilibili.com/$mid/video"
        val isAuthenticated = cookieJar.hasCookie(resolveCookieDomain(), "SESSDATA")

        // Fetch UP主 profile via anonymous non-WBI `/x/web-interface/card`
        val card = runCatching {
            val cardBody = fetchApiJson(
                url = "$base/x/web-interface/card?mid=$mid",
                referer = spaceReferer,
                origin = "https://space.bilibili.com",
            )
            BilibiliJsonParser.parseUploaderCard(cardBody, fallbackMid = mid)
        }.getOrNull()

        var authorName = card?.name ?: "UP 主 $mid"
        var coverUrl = card?.avatarUrl
        var totalCount = card?.archiveCount
        if (totalCount != null && totalCount > 0) {
            onProgress(0, totalCount)
        }

        val allEpisodes = mutableListOf<ParsedVideo>()
        val seenIds = HashSet<String>()
        // Authenticated sessions use a stricter polite pacing (1.2s~2.2s) to keep user's account safe
        val creatorDelayRange = when {
            pageDelayRangeMs.last <= 0L -> 0L..0L
            isAuthenticated -> 1200L..2200L
            else -> 850L..1450L
        }
        var pageNum = 1

        while (pageNum <= MAX_CREATOR_PAGES) {
            if (pageNum > 1 && creatorDelayRange.last > 0L) {
                delay(Random.nextLong(creatorDelayRange.first, creatorDelayRange.last + 1))
            }

            suspend fun fetchSearchPage(): BilibiliArchiveListPage {
                val rawParams = mapOf(
                    "mid" to mid.toString(),
                    "ps" to "30",
                    "tid" to "0",
                    "pn" to pageNum.toString(),
                    "order" to "pubdate",
                    "platform" to "web",
                    "web_location" to "1550101",
                )
                val paramsWithDm = BilibiliTicketSigner.appendDmFingerprintParams(rawParams)
                return executeApiWith412AndWbiRetry { keys ->
                    val query = if (keys != null) {
                        BilibiliWbiSigner.signQuery(paramsWithDm, keys.mixinKey)
                    } else {
                        paramsWithDm.entries.joinToString("&") { "${it.key}=${it.value}" }
                    }
                    val body = fetchApiJson(
                        url = "$base/x/space/wbi/arc/search?$query",
                        referer = spaceReferer,
                        origin = "https://space.bilibili.com",
                    )
                    BilibiliJsonParser.parseUploaderSearchPage(
                        rawJson = body,
                        mixId = mixId,
                        fallbackAuthor = authorName,
                        fallbackCover = coverUrl,
                        episodeOffset = allEpisodes.size,
                    )
                }
            }

            val pageAttempt = runCatching { fetchSearchPage() }
            val page = if (pageAttempt.isSuccess) {
                pageAttempt.getOrThrow()
            } else {
                // On page 1, propagate so WebView fallback can solve WAF; on later pages, cool down
                // and retry once before gracefully returning all pages fetched so far.
                if (allEpisodes.isEmpty()) {
                    throw pageAttempt.exceptionOrNull()!!
                }
                if (creatorDelayRange.last > 0L) {
                    delay(2_500L)
                }
                ensureGuestSession(forceRefresh = true)
                runCatching { fetchSearchPage() }.getOrNull() ?: break
            }

            if (page.totalCount != null) totalCount = page.totalCount
            if (coverUrl == null) coverUrl = page.coverUrl
            page.episodes.firstOrNull()?.author?.takeIf { it.isNotBlank() && !it.startsWith("UP 主") }?.let {
                authorName = it
            }

            var addedInPage = 0
            page.episodes.forEach { ep ->
                if (seenIds.add(ep.awemeId)) {
                    allEpisodes.add(ep)
                    addedInPage++
                }
            }
            onProgress(allEpisodes.size, totalCount)

            if (!page.hasMore || addedInPage == 0) break
            pageNum++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("未获取到该 UP 主的投稿视频列表")
        }

        val resolvedName = "${authorName}的投稿"
        val resolvedCover = coverUrl ?: allEpisodes.first().coverUrl
        val finalTotal = maxOf(totalCount ?: 0, allEpisodes.size)

        val normalized = allEpisodes.mapIndexed { idx, ep ->
            ep.copy(
                author = authorName,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = resolvedName,
                    currentEpisode = idx + 1,
                    totalEpisodes = finalTotal,
                    coverUrl = resolvedCover,
                ),
            )
        }

        return ParsedMix(
            mixId = mixId,
            name = resolvedName,
            author = authorName,
            coverUrl = resolvedCover,
            totalEpisodes = finalTotal,
            episodes = normalized,
        )
    }

    private suspend fun parseSeasonMix(
        mixId: String,
        mid: Long,
        seasonId: Long,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        recentSeasonMixCache[mixId]?.let { (cachedAt, cachedMix) ->
            if (System.currentTimeMillis() - cachedAt < SEASON_CACHE_TTL_MS) {
                onProgress(cachedMix.episodes.size, cachedMix.totalEpisodes)
                return cachedMix
            }
        }

        ensureGuestSession(forceRefresh = false)
        val base = apiBaseUrl.trimEnd('/')
        val spaceReferer = "https://space.bilibili.com/$mid/lists/$seasonId?type=season"
        val allEpisodes = mutableListOf<ParsedVideo>()
        var mixName: String? = null
        var coverUrl: String? = null
        var totalCount: Int? = null
        var pageNum = 1

        while (pageNum <= MAX_PAGES) {
            if (pageNum > 1 && pageDelayRangeMs.last > 0L) {
                delay(Random.nextLong(pageDelayRangeMs.first, pageDelayRangeMs.last + 1))
            }
            val rawParams = mapOf(
                "mid" to mid.toString(),
                "season_id" to seasonId.toString(),
                "sort_reverse" to "false",
                "page_num" to pageNum.toString(),
                "page_size" to "30",
                "web_location" to "333.1387",
            )
            val paramsWithDm = BilibiliTicketSigner.appendDmFingerprintParams(rawParams)

            val page = executeApiWith412AndWbiRetry { keys ->
                val query = if (keys != null) {
                    BilibiliWbiSigner.signQuery(paramsWithDm, keys.mixinKey)
                } else {
                    paramsWithDm.entries.joinToString("&") { "${it.key}=${it.value}" }
                }
                val body = fetchApiJson(
                    url = "$base/x/polymer/web-space/seasons_archives_list?$query",
                    referer = spaceReferer,
                    origin = "https://space.bilibili.com",
                )
                BilibiliJsonParser.parseArchivesListPage(
                    rawJson = body,
                    mixId = mixId,
                    fallbackMixName = mixName,
                    fallbackAuthor = "UP 主 $mid",
                    episodeOffset = allEpisodes.size,
                )
            }

            if (mixName == null) mixName = page.listName
            if (coverUrl == null) coverUrl = page.coverUrl
            if (page.totalCount != null) totalCount = page.totalCount
            allEpisodes.addAll(page.episodes)
            onProgress(allEpisodes.size, totalCount)

            if (!page.hasMore) break
            pageNum++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("未获取到该哔哩哔哩合集的视频列表")
        }

        val firstKey = BilibiliIds.parseTrackId(allEpisodes.first().awemeId)
        val firstDetail = runCatching {
            if (firstKey != null) fetchViewDetailWithFallback(firstKey.bvid, firstKey.aid) else null
        }.getOrNull()

        val embeddedMix = firstDetail?.ugcSeasonMix
        if (embeddedMix != null && embeddedMix.mixId == mixId && embeddedMix.episodes.size >= allEpisodes.size) {
            onProgress(embeddedMix.episodes.size, embeddedMix.totalEpisodes)
            return embeddedMix.also { cacheSeasonMix(it) }
        }

        val resolvedAuthor = firstDetail?.author ?: allEpisodes.first().author
        val resolvedName = mixName ?: embeddedMix?.name ?: "哔哩哔哩合集 $seasonId"
        val resolvedCover = coverUrl ?: embeddedMix?.coverUrl ?: allEpisodes.first().coverUrl
        val finalTotal = maxOf(totalCount ?: 0, allEpisodes.size)

        val normalized = allEpisodes.mapIndexed { idx, ep ->
            ep.copy(
                author = resolvedAuthor,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = resolvedName,
                    currentEpisode = idx + 1,
                    totalEpisodes = finalTotal,
                    coverUrl = resolvedCover,
                ),
            )
        }

        return ParsedMix(
            mixId = mixId,
            name = resolvedName,
            author = resolvedAuthor,
            coverUrl = resolvedCover,
            totalEpisodes = finalTotal,
            episodes = normalized,
        ).also { cacheSeasonMix(it) }
    }

    private suspend fun parseSeriesMix(
        mixId: String,
        mid: Long,
        seriesId: Long,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        ensureGuestSession(forceRefresh = false)
        val base = apiBaseUrl.trimEnd('/')
        val spaceReferer = "https://space.bilibili.com/$mid/lists/$seriesId?type=series"

        var seriesName: String? = null
        var totalCount: Int? = null
        runCatching {
            val metaBody = fetchApiJson(
                url = "$base/x/series/series?series_id=$seriesId",
                referer = spaceReferer,
                origin = "https://space.bilibili.com",
            )
            val (name, total) = BilibiliJsonParser.parseSeriesMetaName(metaBody)
            seriesName = name
            totalCount = total
            if (total != null) onProgress(0, total)
        }

        val allEpisodes = mutableListOf<ParsedVideo>()
        var pageNum = 1

        while (pageNum <= MAX_PAGES) {
            if (pageNum > 1 && pageDelayRangeMs.last > 0L) {
                delay(Random.nextLong(pageDelayRangeMs.first, pageDelayRangeMs.last + 1))
            }
            val url = "$base/x/series/archives?mid=$mid&series_id=$seriesId&only_normal=true&sort=asc&pn=$pageNum&ps=30"
            val page = executeApiWith412AndWbiRetry {
                val body = fetchApiJson(url = url, referer = spaceReferer, origin = "https://space.bilibili.com")
                BilibiliJsonParser.parseArchivesListPage(
                    rawJson = body,
                    mixId = mixId,
                    fallbackMixName = seriesName,
                    fallbackAuthor = "UP 主 $mid",
                    episodeOffset = allEpisodes.size,
                )
            }
            if (seriesName == null) seriesName = page.listName
            if (page.totalCount != null) totalCount = page.totalCount
            allEpisodes.addAll(page.episodes)
            onProgress(allEpisodes.size, totalCount)

            if (!page.hasMore) break
            pageNum++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("未获取到该哔哩哔哩系列的视频列表")
        }

        val firstKey = BilibiliIds.parseTrackId(allEpisodes.first().awemeId)
        val resolvedAuthor = runCatching {
            if (firstKey != null) fetchViewDetailWithFallback(firstKey.bvid, firstKey.aid).author else null
        }.getOrNull() ?: allEpisodes.first().author

        val resolvedName = seriesName ?: "哔哩哔哩系列 $seriesId"
        val resolvedCover = allEpisodes.first().coverUrl
        val finalTotal = maxOf(totalCount ?: 0, allEpisodes.size)

        val normalized = allEpisodes.mapIndexed { idx, ep ->
            ep.copy(
                author = resolvedAuthor,
                mixInfo = MixSummary(
                    mixId = mixId,
                    name = resolvedName,
                    currentEpisode = idx + 1,
                    totalEpisodes = finalTotal,
                    coverUrl = resolvedCover,
                ),
            )
        }

        return ParsedMix(
            mixId = mixId,
            name = resolvedName,
            author = resolvedAuthor,
            coverUrl = resolvedCover,
            totalEpisodes = finalTotal,
            episodes = normalized,
        )
    }

    private suspend fun fetchViewDetailApi(bvid: String?, aid: Long?): BilibiliViewDetail {
        val base = apiBaseUrl.trimEnd('/')
        val rawParams = buildMap {
            if (!bvid.isNullOrBlank()) {
                put("bvid", bvid)
            } else if (aid != null && aid > 0L) {
                put("aid", aid.toString())
            } else {
                throw InvalidLinkException("缺少哔哩哔哩 BV 号或 av 号")
            }
        }
        val videoReferer = if (!bvid.isNullOrBlank()) {
            "https://www.bilibili.com/video/$bvid/"
        } else {
            BilibiliJsonParser.BILIBILI_REFERER
        }

        // First try unsigned `/x/web-interface/view`, falling back to WBI-signed `/x/web-interface/wbi/view` on 412/-352
        val plainQuery = rawParams.entries.joinToString("&") { "${it.key}=${it.value}" }
        val plainAttempt = runCatching {
            val body = fetchApiJson("$base/x/web-interface/view?$plainQuery", referer = videoReferer)
            BilibiliJsonParser.parseViewDetail(body)
        }
        if (plainAttempt.isSuccess) return plainAttempt.getOrThrow()

        val firstErr = plainAttempt.exceptionOrNull()
        if (firstErr is VideoUnavailableException || firstErr is UnsupportedLinkException || firstErr is InvalidLinkException) {
            throw firstErr
        }

        val paramsWithDm = BilibiliTicketSigner.appendDmFingerprintParams(rawParams)
        return executeApiWith412AndWbiRetry { keys ->
            val signedQuery = if (keys != null) {
                BilibiliWbiSigner.signQuery(paramsWithDm, keys.mixinKey)
            } else {
                plainQuery
            }
            val body = fetchApiJson("$base/x/web-interface/wbi/view?$signedQuery", referer = videoReferer)
            BilibiliJsonParser.parseViewDetail(body)
        }
    }

    private suspend fun fetchPlayStream(bvid: String, aid: Long, cid: Long): BilibiliStreamSelection {
        val base = apiBaseUrl.trimEnd('/')
        val videoReferer = if (bvid.isNotBlank()) {
            "https://www.bilibili.com/video/$bvid/"
        } else {
            BilibiliJsonParser.BILIBILI_REFERER
        }
        val rawParams = buildMap {
            if (bvid.isNotBlank()) put("bvid", bvid)
            if (aid > 0L) put("avid", aid.toString())
            put("cid", cid.toString())
            put("qn", "64")
            put("fnval", "16")
            put("fnver", "0")
            put("fourk", "0")
        }
        val paramsWithDm = BilibiliTicketSigner.appendDmFingerprintParams(rawParams)

        val wbiAttempt = runCatching {
            executeApiWith412AndWbiRetry { keys ->
                val query = if (keys != null) {
                    BilibiliWbiSigner.signQuery(paramsWithDm, keys.mixinKey)
                } else {
                    rawParams.entries.joinToString("&") { "${it.key}=${it.value}" }
                }
                val body = fetchApiJson("$base/x/player/wbi/playurl?$query", referer = videoReferer)
                BilibiliJsonParser.parsePlayUrl(body)
            }
        }
        if (wbiAttempt.isSuccess) {
            return wbiAttempt.getOrThrow()
        }

        val fallbackQuery = rawParams.entries.joinToString("&") { "${it.key}=${it.value}" } + "&platform=html5&high_quality=1"
        val fallbackResult = runCatching {
            val body = fetchApiJson("$base/x/player/playurl?$fallbackQuery", referer = videoReferer)
            BilibiliJsonParser.parsePlayUrl(body)
        }
        return fallbackResult.getOrElse {
            throw wbiAttempt.exceptionOrNull() ?: it
        }
    }

    private suspend fun <T> executeApiWith412AndWbiRetry(
        block: suspend (BilibiliWbiSigner.WbiKeys?) -> T,
    ): T {
        val keys = getOrFetchWbiKeys(forceRefresh = false)
        return try {
            block(keys)
        } catch (_: BilibiliWbiRejectedException) {
            val refreshed = getOrFetchWbiKeys(forceRefresh = true)
            block(refreshed)
        } catch (e: BilibiliHttp412Exception) {
            // Re-seed session cookies & bili_ticket once before escalating to WebView fallback
            if (pageDelayRangeMs.last > 0L) delay(500L)
            ensureGuestSession(forceRefresh = true)
            val refreshed = getOrFetchWbiKeys(forceRefresh = true)
            try {
                block(refreshed)
            } catch (e2: BilibiliHttp412Exception) {
                throw RateLimitedException(e2.message)
            }
        }
    }

    private suspend fun getOrFetchWbiKeys(forceRefresh: Boolean): BilibiliWbiSigner.WbiKeys? =
        wbiMutex.withLock {
            val existing = cachedWbiKeys
            if (!forceRefresh && existing != null && (System.currentTimeMillis() - existing.fetchedAtMs) < WBI_TTL_MS) {
                return@withLock existing
            }
            val base = apiBaseUrl.trimEnd('/')
            val fetched = runCatching {
                val navBody = fetchApiJson("$base/x/web-interface/nav")
                BilibiliJsonParser.parseWbiKeysFromNav(navBody)
            }.getOrNull()
            if (fetched != null) {
                cachedWbiKeys = fetched
            }
            fetched ?: existing
        }

    /**
     * Establishes a realistic browser cookie jar (`buvid3`, `buvid4`, `b_nut`, `_uuid`, `bili_ticket`)
     * so `api.bilibili.com` WAF checks do not reject anonymous requests with HTTP 412.
     */
    private suspend fun ensureGuestSession(forceRefresh: Boolean) = sessionMutex.withLock {
        syncExternalCookies()
        val now = System.currentTimeMillis()
        if (!forceRefresh && sessionInitializedAtMs > 0L && (now - sessionInitializedAtMs) < SESSION_TTL_MS) {
            return@withLock
        }

        val domain = resolveCookieDomain()
        seedClientTrackingCookiesIfMissing(domain, forceRefresh)

        // 1. Warm up via main site HTML if configured and `buvid3` wasn't already provided by server/WebView
        val web = webBaseUrl
        if (!web.isNullOrBlank() && (forceRefresh || !cookieJar.hasCookie(domain, "buvid3"))) {
            runCatching { fetchHtmlDocument(web.trimEnd('/') + "/") }
        }

        val base = apiBaseUrl.trimEnd('/')

        // 2. Fetch official `buvid3` & `buvid4` via finger/spi
        val spiPair = runCatching {
            val body = fetchApiJson("$base/x/frontend/finger/spi")
            BilibiliJsonParser.parseBuvidFromSpi(body)
        }.getOrNull()

        if (spiPair != null) {
            cookieJar.putDomainCookie(domain, "buvid3", spiPair.first)
            spiPair.second?.let { b4 -> cookieJar.putDomainCookie(domain, "buvid4", b4) }
        } else if (!cookieJar.hasCookie(domain, "buvid3")) {
            cookieJar.putDomainCookie(domain, "buvid3", BilibiliTicketSigner.generateClientInfocId(now))
        }

        if (!cookieJar.hasCookie(domain, "b_nut")) {
            cookieJar.putDomainCookie(domain, "b_nut", (now / 1000L).toString())
        }

        // 3. Generate `bili_ticket` via HMAC-SHA256 `GenWebTicket` (valid for 3 days)
        if (forceRefresh || !cookieJar.hasCookie(domain, "bili_ticket")) {
            runCatching {
                val ts = System.currentTimeMillis() / 1000L
                val hexSign = BilibiliTicketSigner.computeTicketHexSign(ts)
                val csrf = cookieJar.getCookieValue(domain, "bili_jct").orEmpty()
                val ticketUrl = "$base/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket" +
                    "?key_id=ec02&hexsign=$hexSign&context[ts]=$ts&csrf=$csrf"
                val req = Request.Builder()
                    .url(ticketUrl)
                    .post(FormBody.Builder().build())
                    .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
                    .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
                    .header("Origin", "https://www.bilibili.com")
                    .build()
                sessionClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val parsed = BilibiliTicketSigner.parseGenWebTicketResponse(resp.body.string())
                        if (parsed != null) {
                            cookieJar.putDomainCookie(domain, "bili_ticket", parsed.ticket)
                            if (parsed.wbiKeys != null && cachedWbiKeys == null) {
                                cachedWbiKeys = parsed.wbiKeys
                            }
                        }
                    }
                }
            }
        }

        sessionInitializedAtMs = System.currentTimeMillis()
    }

    private fun syncExternalCookies() {
        val raw = runCatching { externalCookieProvider?.invoke() }.getOrNull()
        val domain = resolveCookieDomain()
        if (raw.isNullOrBlank()) {
            // Ensure logged-out auth cookies are purged from the in-memory jar immediately
            listOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid").forEach {
                cookieJar.removeDomainCookie(domain, it)
            }
            return
        }
        val incomingKeys = HashSet<String>()
        raw.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isNotBlank() && value.isNotBlank()) {
                    incomingKeys.add(name)
                    cookieJar.putDomainCookie(domain, name, value)
                }
            }
        }
        // If user logged out (SESSDATA no longer in external cookies), remove stale auth tokens
        if ("SESSDATA" !in incomingKeys) {
            listOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid").forEach {
                cookieJar.removeDomainCookie(domain, it)
            }
        }
    }

    private fun seedClientTrackingCookiesIfMissing(
        domain: String = resolveCookieDomain(),
        forceRefresh: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        if (forceRefresh || !cookieJar.hasCookie(domain, "_uuid")) {
            cookieJar.putDomainCookie(domain, "_uuid", BilibiliTicketSigner.generateClientInfocId(now))
        }
        if (forceRefresh || !cookieJar.hasCookie(domain, "b_nut")) {
            cookieJar.putDomainCookie(domain, "b_nut", (now / 1000L).toString())
        }
        if (!cookieJar.hasCookie(domain, "CURRENT_FNVAL")) {
            cookieJar.putDomainCookie(domain, "CURRENT_FNVAL", "4048")
        }
    }

    private fun resolveCookieDomain(): String = runCatching {
        val host = URI(apiBaseUrl.trimEnd('/')).host ?: "bilibili.com"
        if (host.endsWith("bilibili.com", ignoreCase = true)) "bilibili.com" else host
    }.getOrDefault("bilibili.com")

    private suspend fun resolveShortLink(shortUrl: String): BilibiliLink = withContext(Dispatchers.IO) {
        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        var currentUrl = shortUrl
        repeat(6) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()

            try {
                noRedirectClient.newCall(request).execute().use { response ->
                    val location = response.header("Location")
                    if (response.isRedirect && !location.isNullOrBlank()) {
                        val nextUrl = response.request.url.resolve(location)?.toString() ?: location
                        BilibiliLinkExtractor.classifyUrl(nextUrl)?.let { classified ->
                            if (classified !is BilibiliLink.Short) {
                                return@withContext classified
                            }
                        }
                        currentUrl = nextUrl
                    } else {
                        val finalUrl = response.request.url.toString()
                        return@withContext BilibiliLinkExtractor.classifyUrl(finalUrl)
                            ?: throw InvalidLinkException("哔哩哔哩短链接跳转地址不受支持：$finalUrl")
                    }
                }
            } catch (e: ParserException) {
                throw e
            } catch (e: IOException) {
                throw NetworkParseException("哔哩哔哩短链接解析失败，请检查网络连接", e)
            }
        }
        throw InvalidLinkException("哔哩哔哩短链接重定向次数过多，无法解析")
    }

    private fun fetchHtmlDocument(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Sec-Ch-Ua", """"Chromium";v="131", "Not_A Brand";v="24"""")
            .header("Sec-Ch-Ua-Mobile", "?0")
            .header("Sec-Ch-Ua-Platform", """"Windows"""")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Upgrade-Insecure-Requests", "1")
            .get()
            .build()

        return executeRequest(request)
    }

    private fun fetchApiJson(
        url: String,
        referer: String = BilibiliJsonParser.BILIBILI_REFERER,
        origin: String = "https://www.bilibili.com",
    ): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", referer)
            .header("Origin", origin)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Sec-Ch-Ua", """"Chromium";v="131", "Not_A Brand";v="24"""")
            .header("Sec-Ch-Ua-Mobile", "?0")
            .header("Sec-Ch-Ua-Platform", """"Windows"""")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-site")
            .get()
            .build()

        return executeRequest(request)
    }

    private fun executeRequest(request: Request): String {
        try {
            sessionClient.newCall(request).execute().use { response ->
                if (response.code == 412) {
                    throw BilibiliHttp412Exception("触发哔哩哔哩风控校验 (HTTP 412)，请稍后再试")
                }
                if (response.code == 429) {
                    throw RateLimitedException("触发哔哩哔哩请求频率限制 (HTTP 429)，请稍后再试")
                }
                if (!response.isSuccessful) {
                    throw NetworkParseException("哔哩哔哩服务器返回异常状态码：HTTP ${response.code}")
                }
                return response.body.string()
            }
        } catch (e: ParserException) {
            throw e
        } catch (e: IOException) {
            throw NetworkParseException("请求哔哩哔哩接口失败，请检查网络", e)
        }
    }

    private fun cacheSeasonMix(mix: ParsedMix) {
        if (recentSeasonMixCache.size > 24) {
            val oldestKey = recentSeasonMixCache.entries.minByOrNull { it.value.first }?.key
            if (oldestKey != null) recentSeasonMixCache.remove(oldestKey)
        }
        recentSeasonMixCache[mix.mixId] = System.currentTimeMillis() to mix
    }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.bilibili.com"
        const val DEFAULT_WEB_BASE_URL = "https://www.bilibili.com"
        private const val SESSION_TTL_MS = 12L * 3600_000L
        private const val WBI_TTL_MS = 6L * 3600_000L
        private const val SEASON_CACHE_TTL_MS = 2L * 60_000L
        private const val MAX_PAGES = 40
        private const val MAX_CREATOR_PAGES = 30
    }
}

internal class BilibiliHttp412Exception(message: String) : ParserException(message)

/**
 * Chains fast OkHttp SSR/API [BilibiliParser] with an optional Android Chromium WebView fallback
 * parser (mirroring [CompositeDouyinParser]) so WAF/JS challenges (HTTP 412) are transparently
 * resolved inside a real browser engine when needed.
 */
class CompositeBilibiliParser(
    private val primaryParser: BilibiliParser,
    private val webViewFallbackParser: DouyinParser? = null,
) : DouyinParser {

    override val name: String = "CompositeBilibiliParser"

    override suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParseResult {
        val link = primaryParser.resolveInputLink(rawInput)
        return when (link) {
            is BilibiliLink.Video -> {
                val trackId = BilibiliIds.buildTrackId(link.bvid, link.aid, link.page ?: 1)
                val primary = runCatching {
                    primaryParser.parseVideoByIds(
                        bvid = link.bvid,
                        aid = link.aid,
                        requestedPage = link.page,
                        discoverAuthorCollection = true,
                    )
                }
                val video = if (primary.isSuccess) {
                    primary.getOrThrow()
                } else {
                    val err = primary.exceptionOrNull()
                    if (err is InvalidLinkException || err is UnsupportedLinkException) throw err
                    if (webViewFallbackParser != null) {
                        webViewFallbackParser.parseVideo(trackId, isNote = false)
                    } else if (err is BilibiliHttp412Exception) {
                        throw RateLimitedException(err.message)
                    } else {
                        throw err ?: VideoUnavailableException("无法解析该哔哩哔哩视频，请稍后重试")
                    }
                }
                ParseResult.SingleVideo(video)
            }
            is BilibiliLink.Season -> {
                val mixId = BilibiliIds.buildSeasonMixId(link.mid, link.seasonId)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Series -> {
                val mixId = BilibiliIds.buildSeriesMixId(link.mid, link.seriesId)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Uploader -> {
                val mixId = BilibiliIds.buildUploaderMixId(link.mid)
                ParseResult.Mix(parseMix(mixId, onMixProgress))
            }
            is BilibiliLink.Unsupported -> throw UnsupportedLinkException(link.reason)
            is BilibiliLink.Short -> throw InvalidLinkException("哔哩哔哩短链接重定向后无法识别稿件或合集 ID")
        }
    }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        return when (val res = parseInputResult(rawInput)) {
            is ParseResult.SingleVideo -> res.video
            is ParseResult.Mix -> {
                val first = res.mix.episodes.firstOrNull()
                    ?: throw VideoUnavailableException("该哔哩哔哩合集中没有可解析的视频")
                if (!first.audioOnlyUrl.isNullOrBlank() || !first.videoUrl.isNullOrBlank()) {
                    first
                } else {
                    parseVideo(first.awemeId)
                }
            }
        }
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        val primary = runCatching { primaryParser.parseVideo(awemeId, isNote) }
        if (primary.isSuccess) return primary.getOrThrow()

        val err = primary.exceptionOrNull()
        if (err is InvalidLinkException || err is UnsupportedLinkException) {
            throw err
        }
        if (webViewFallbackParser != null) {
            return webViewFallbackParser.parseVideo(awemeId, isNote)
        }
        if (err is BilibiliHttp412Exception) {
            throw RateLimitedException(err.message)
        }
        throw err ?: VideoUnavailableException("无法解析该哔哩哔哩视频，请稍后重试")
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val primary = runCatching { primaryParser.parseMix(mixId, onProgress) }
        if (primary.isSuccess) return primary.getOrThrow()

        val err = primary.exceptionOrNull()
        if (err is InvalidLinkException || err is UnsupportedLinkException) {
            throw err
        }
        if (webViewFallbackParser != null) {
            return webViewFallbackParser.parseMix(mixId, onProgress)
        }
        if (err is BilibiliHttp412Exception) {
            throw RateLimitedException(err.message)
        }
        throw err ?: VideoUnavailableException("无法获取哔哩哔哩合集列表，请稍后重试")
    }
}

private class BilibiliCookieJar : CookieJar {
    private val domainCookies = ConcurrentHashMap<String, MutableMap<String, String>>()

    fun putDomainCookie(domain: String, name: String, value: String) {
        val map = domainCookies.computeIfAbsent(domain) { ConcurrentHashMap() }
        map[name] = value
    }

    fun removeDomainCookie(domain: String, name: String) {
        domainCookies[domain]?.remove(name)
    }

    fun hasCookie(domain: String, name: String): Boolean =
        !domainCookies[domain]?.get(name).isNullOrBlank()

    fun getCookieValue(domain: String, name: String): String? =
        domainCookies[domain]?.get(name)

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            if (cookie.expiresAt > now) {
                val cleanDomain = cookie.domain.trimStart('.')
                val map = domainCookies.computeIfAbsent(cleanDomain) { ConcurrentHashMap() }
                map[cookie.name] = cookie.value
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val merged = LinkedHashMap<String, Cookie>()
        for ((domain, entries) in domainCookies) {
            val cleanDomain = domain.trimStart('.')
            if (url.host == cleanDomain || url.host.endsWith(".$cleanDomain")) {
                for ((name, value) in entries) {
                    runCatching {
                        Cookie.Builder()
                            .domain(cleanDomain)
                            .path("/")
                            .name(name)
                            .value(value)
                            .build()
                    }.getOrNull()?.let { merged[name] = it }
                }
            }
        }
        return merged.values.toList()
    }
}

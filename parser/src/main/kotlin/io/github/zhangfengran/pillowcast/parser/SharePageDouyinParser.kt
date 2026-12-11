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
import io.github.zhangfengran.pillowcast.core.model.ParsedLink
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Strategy A (PRD §8.3): Signature-free share page parser (`iesdouyin.com/share/video/{awemeId}`),
 * plus polite direct mix-list attempt (`iesdouyin.com/web/api/v2/mix/item/list/`).
 */
class SharePageDouyinParser(
    private val httpClient: OkHttpClient,
    private val shareBaseUrl: String = "https://www.iesdouyin.com",
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
    private val pageDelayRangeMs: LongRange = 300L..600L,
    private val authCookieProvider: (suspend () -> String?)? = null,
) : DouyinParser {

    override val name: String = "SharePageParser"

    private val authRequestMutex = Mutex()
    private val guestCookieJar = InMemoryCookieJar()
    private val sessionClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .cookieJar(guestCookieJar)
            .build()
    }

    override suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParseResult {
        val resolved = resolveInputLink(rawInput)
        return when (resolved) {
            is ParsedLink.VideoLink -> ParseResult.SingleVideo(parseVideoInternal(resolved.awemeId, isNote = false, discoverAuthorMix = true))
            is ParsedLink.NoteLink -> ParseResult.SingleVideo(parseVideoInternal(resolved.awemeId, isNote = true, discoverAuthorMix = true))
            is ParsedLink.CollectionLink -> ParseResult.Mix(parseMix(resolved.mixId, onMixProgress))
            is ParsedLink.UserLink -> ParseResult.Mix(parseMix(DouyinIds.buildUserMixId(resolved.secUid), onMixProgress))
            is ParsedLink.ShortLink -> throw InvalidLinkException("短链接重定向后仍无法识别作品或合集 ID")
        }
    }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        return when (val result = parseInputResult(rawInput)) {
            is ParseResult.SingleVideo -> result.video
            is ParseResult.Mix -> result.mix.episodes.firstOrNull()
                ?: throw VideoUnavailableException("合集中未找到可解析的视频")
        }
    }

    suspend fun resolveInputLink(rawInput: String): ParsedLink {
        val extracted = LinkExtractor.extract(rawInput) ?: throw InvalidLinkException()
        return when (extracted) {
            is ParsedLink.ShortLink -> resolveShortLink(extracted.rawUrl)
            else -> extracted
        }
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo =
        parseVideoInternal(awemeId = awemeId, isNote = isNote, discoverAuthorMix = false)

    internal suspend fun parseVideoInternal(
        awemeId: String,
        isNote: Boolean,
        discoverAuthorMix: Boolean,
    ): ParsedVideo = withContext(Dispatchers.IO) {
        val pathSegment = if (isNote) "note" else "video"
        val shareUrl = "${shareBaseUrl.trimEnd('/')}/share/$pathSegment/$awemeId/"

        repeat(2) { attempt ->
            val html = fetchText(shareUrl)
            val routerJson = extractRouterDataJson(html)
            if (routerJson != null) {
                val root = runCatching { json.parseToJsonElement(routerJson).jsonObject }.getOrNull()
                if (root != null) {
                    val item = AwemeJsonParser.findAwemeItemRecursive(root)
                    if (item != null) {
                        val parsed = AwemeJsonParser.parseAwemeItem(
                            item = item,
                            fallbackAwemeId = awemeId,
                            isNoteHint = isNote,
                            requestHeaders = AwemeJsonParser.defaultRequestHeaders(),
                        )
                        if (parsed.mixInfo != null || !discoverAuthorMix) {
                            return@withContext parsed
                        }
                        // Best-effort lookup when Douyin's anonymous mobile SSR strips `mix_info`
                        val secUid = item["author"]?.asObjectOrNull()?.stringField("sec_uid")
                        val discoveredMix = if (!secUid.isNullOrBlank()) {
                            runCatching {
                                lookupAuthorMixForAweme(
                                    secUid = secUid,
                                    targetAwemeId = parsed.awemeId,
                                    referer = shareUrl,
                                )
                            }.getOrNull()
                        } else {
                            null
                        }
                        return@withContext if (discoveredMix != null) {
                            parsed.copy(mixInfo = discoveredMix)
                        } else {
                            parsed
                        }
                    }
                    if (AwemeJsonParser.hasFilteredVideoRecursive(root)) {
                        throw VideoUnavailableException("该作品已被作者删除、设为私密或已下架")
                    }
                }
            }
            if (attempt == 1) {
                throw VideoUnavailableException("分享页未返回内嵌视频数据（需动态加载）")
            }
        }
        throw VideoUnavailableException()
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix = withContext(Dispatchers.IO) {
        DouyinIds.parseUserSecUid(mixId)?.let { secUid ->
            return@withContext parseUserPosts(mixId = mixId, secUid = secUid, onProgress = onProgress)
        }
        val base = shareBaseUrl.trimEnd('/')
        val referer = "$base/share/mix/detail/$mixId/"
        val loginCookie = authCookieProvider?.invoke()?.takeIf { it.isNotBlank() }

        // Warm up guest ttwid cookie on mix share page when anonymous
        if (loginCookie == null) {
            runCatching { fetchText(referer) }
        }

        val allEpisodes = mutableListOf<ParsedVideo>()
        var mixName: String? = null
        var author: String? = null
        var coverUrl: String? = null
        var totalEpisodes: Int? = null

        // Fetch mix metadata first so progress indicator can show exact total episode count
        runCatching {
            val detailBody = fetchText(
                url = "$base/aweme/v1/mix/detail/?mix_id=$mixId&aid=1128",
                referer = referer,
                authCookie = loginCookie,
            )
            val detailMeta = AwemeJsonParser.parseMixPage(detailBody, fallbackMixId = mixId)
            if (detailMeta != null) {
                mixName = detailMeta.mixName
                author = detailMeta.author
                coverUrl = detailMeta.coverUrl
                totalEpisodes = detailMeta.totalEpisodes
                onProgress(0, totalEpisodes)
            }
        }

        var cursor = 0L
        var pageIndex = 0
        // Authenticated requests use stricter polite intervals (1~3s) and serial execution (PRD §4.8.2)
        val effectiveDelayRange = if (loginCookie != null && pageDelayRangeMs.last > 0L) {
            1000L..3000L
        } else {
            pageDelayRangeMs
        }

        while (pageIndex < MAX_MIX_PAGES) {
            if (pageIndex > 0 && effectiveDelayRange.last > 0L) {
                delay(Random.nextLong(effectiveDelayRange.first, effectiveDelayRange.last + 1))
            }
            val apiUrl = "$base/aweme/v1/mix/aweme/?mix_id=$mixId&count=20&cursor=$cursor&aid=1128"
            val body = if (loginCookie != null) {
                authRequestMutex.withLock {
                    fetchText(apiUrl, referer = referer, authCookie = loginCookie)
                }
            } else {
                fetchText(apiUrl, referer = referer)
            }
            if (body.isBlank()) {
                break
            }
            if (loginCookie != null && (body.contains("\"status_code\":8") || body.contains("login_expired"))) {
                throw AuthExpiredException()
            }
            val page = AwemeJsonParser.parseMixPage(body, fallbackMixId = mixId) ?: break
            if (mixName == null) mixName = page.mixName
            if (author == null) author = page.author
            if (coverUrl == null) coverUrl = page.coverUrl
            if (page.totalEpisodes != null) totalEpisodes = page.totalEpisodes
            allEpisodes.addAll(page.episodes)
            onProgress(allEpisodes.size, totalEpisodes)

            if (!page.hasMore || page.nextCursor <= cursor) {
                break
            }
            cursor = page.nextCursor
            pageIndex++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("合集直连接口未返回列表，将切换至浏览器拦截模式")
        }

        AwemeJsonParser.buildSortedMix(
            mixId = mixId,
            name = mixName,
            author = author,
            coverUrl = coverUrl,
            totalEpisodes = totalEpisodes,
            rawEpisodes = allEpisodes,
        )
    }

    private suspend fun parseUserPosts(
        mixId: String,
        secUid: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val base = shareBaseUrl.trimEnd('/')
        val referer = "$base/share/user/$secUid"
        val loginCookie = authCookieProvider?.invoke()?.takeIf { it.isNotBlank() }

        if (loginCookie == null) {
            runCatching { fetchText(referer) }
        }

        val profile = runCatching {
            val profileBody = fetchText(
                url = "$base/web/api/v2/user/info/?sec_uid=$secUid",
                referer = referer,
                authCookie = loginCookie,
            )
            AwemeJsonParser.parseUserProfileInfo(profileBody, fallbackSecUid = secUid)
        }.getOrNull()

        var authorName = profile?.nickname
        var coverUrl = profile?.avatarUrl
        val totalEpisodes = profile?.awemeCount
        if (totalEpisodes != null && totalEpisodes > 0) {
            onProgress(0, totalEpisodes)
        }

        val allEpisodes = mutableListOf<ParsedVideo>()
        val seenIds = HashSet<String>()
        var cursor = 0L
        var pageIndex = 0

        while (pageIndex < MAX_CREATOR_PAGES) {
            if (pageIndex > 0 && pageDelayRangeMs.last > 0L) {
                delay(Random.nextLong(pageDelayRangeMs.first, pageDelayRangeMs.last + 1))
            }
            val apiUrl = "$base/aweme/v1/aweme/post/?sec_user_id=$secUid&count=20&max_cursor=$cursor&aid=1128"
            val body = runCatching {
                if (loginCookie != null) {
                    authRequestMutex.withLock { fetchText(apiUrl, referer = referer, authCookie = loginCookie) }
                } else {
                    fetchText(apiUrl, referer = referer)
                }
            }.getOrNull().orEmpty()
            if (body.isBlank()) break

            val page = AwemeJsonParser.parseUserPostPage(
                rawJson = body,
                mixId = mixId,
                fallbackAuthor = authorName,
                fallbackCover = coverUrl,
            ) ?: break
            if (authorName == null) authorName = page.author
            if (coverUrl == null) coverUrl = page.coverUrl

            var added = 0
            page.episodes.forEach { ep ->
                if (seenIds.add(ep.awemeId)) {
                    allEpisodes.add(ep)
                    added++
                }
            }
            onProgress(allEpisodes.size, totalEpisodes)

            if (!page.hasMore || page.nextCursor <= 0L || page.nextCursor == cursor || added == 0) {
                break
            }
            cursor = page.nextCursor
            pageIndex++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("博主作品直连接口需浏览器签名，正在切换至内置浏览器模式")
        }

        val resolvedAuthor = authorName?.ifBlank { null } ?: allEpisodes.first().author
        val resolvedName = "${resolvedAuthor}的作品"
        val resolvedCover = coverUrl ?: allEpisodes.first().coverUrl
        val finalTotal = maxOf(totalEpisodes ?: 0, allEpisodes.size)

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

    private fun lookupAuthorMixForAweme(
        secUid: String,
        targetAwemeId: String,
        referer: String,
    ): MixSummary? {
        val base = shareBaseUrl.trimEnd('/')
        val listBody = fetchText(
            url = "$base/aweme/v1/mix/list/?sec_user_id=$secUid&count=20&cursor=0&aid=1128",
            referer = referer,
        )
        if (listBody.isBlank()) return null
        val root = runCatching { json.parseToJsonElement(listBody).jsonObject }.getOrNull() ?: return null
        val mixInfos = root["mix_infos"]?.asArrayOrNull() ?: return null
        if (mixInfos.isEmpty()) return null

        // Check up to the first 3 public mixes of this author to see if one contains `targetAwemeId`
        for (elem in mixInfos.take(3)) {
            val mixObj = elem.asObjectOrNull() ?: continue
            val mixId = mixObj.stringField("mix_id")?.ifBlank { null } ?: continue
            val mixName = mixObj.stringField("mix_name")?.ifBlank { null } ?: continue
            val coverUrl = mixObj["cover_url"]?.asObjectOrNull()?.firstUrl()
            val statis = mixObj["statis"]?.asObjectOrNull()
            val totalEp = statis?.get("updated_to_episode")?.asIntOrNull()

            val pageBody = runCatching {
                fetchText(
                    url = "$base/aweme/v1/mix/aweme/?mix_id=$mixId&count=20&cursor=0&aid=1128",
                    referer = "$base/share/mix/detail/$mixId/",
                )
            }.getOrNull() ?: continue

            val page = AwemeJsonParser.parseMixPage(pageBody, fallbackMixId = mixId) ?: continue
            val matched = page.episodes.firstOrNull { it.awemeId == targetAwemeId }
            if (matched != null) {
                return MixSummary(
                    mixId = mixId,
                    name = mixName,
                    currentEpisode = matched.mixInfo?.currentEpisode,
                    totalEpisodes = totalEp ?: page.totalEpisodes ?: page.episodes.size,
                    coverUrl = coverUrl ?: page.coverUrl,
                )
            }
        }
        return null
    }

    private suspend fun resolveShortLink(shortUrl: String): ParsedLink = withContext(Dispatchers.IO) {
        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        var currentUrl = shortUrl
        repeat(5) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", MOBILE_USER_AGENT)
                .get()
                .build()

            try {
                noRedirectClient.newCall(request).execute().use { response ->
                    val location = response.header("Location")
                    if (response.isRedirect && !location.isNullOrBlank()) {
                        val nextUrl = response.request.url.resolve(location)?.toString() ?: location
                        LinkExtractor.classifyUrl(nextUrl)?.let { classified ->
                            if (classified !is ParsedLink.ShortLink) {
                                return@withContext classified
                            }
                        }
                        currentUrl = nextUrl
                    } else {
                        val finalUrl = response.request.url.toString()
                        return@withContext LinkExtractor.classifyUrl(finalUrl)
                            ?: throw InvalidLinkException("短链接跳转地址不受支持：$finalUrl")
                    }
                }
            } catch (e: IOException) {
                throw NetworkParseException("短链接解析失败，请检查网络连接", e)
            }
        }

        throw InvalidLinkException("短链接重定向次数过多，无法解析")
    }

    private fun fetchText(url: String, referer: String? = null, authCookie: String? = null): String {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_USER_AGENT)
            .header("Accept", "application/json, text/html, */*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }
        if (!authCookie.isNullOrBlank()) {
            reqBuilder.header("Cookie", authCookie)
        }

        val clientToUse = if (!authCookie.isNullOrBlank()) httpClient else sessionClient
        try {
            clientToUse.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code == 429) {
                    throw RateLimitedException()
                }
                if (response.code == 401 || (response.code == 403 && !authCookie.isNullOrBlank())) {
                    throw AuthExpiredException()
                }
                if (!response.isSuccessful) {
                    throw NetworkParseException("服务器返回异常状态码：HTTP ${response.code}")
                }
                return response.body.string()
            }
        } catch (e: ParserException) {
            throw e
        } catch (e: IOException) {
            throw NetworkParseException("获取分享页失败，请检查网络", e)
        }
    }

    internal fun extractRouterDataJson(html: String): String? {
        val markers = listOf(
            "window._ROUTER_DATA =",
            "window._ROUTER_DATA=",
            "_ROUTER_DATA =",
            "_ROUTER_DATA=",
            "window._SSR_HYDRATED_DATA =",
            "window._SSR_HYDRATED_DATA=",
        )
        for (marker in markers) {
            val markerIdx = html.indexOf(marker)
            if (markerIdx >= 0) {
                val jsonStart = html.indexOf('{', markerIdx + marker.length)
                if (jsonStart >= 0) {
                    extractBalancedJsonObject(html, jsonStart)?.let { return it }
                }
            }
        }
        return null
    }

    private fun extractBalancedJsonObject(text: String, startIndex: Int): String? {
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

    companion object {
        const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
        private const val MAX_MIX_PAGES = 60
        private const val MAX_CREATOR_PAGES = 20
    }
}

private class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableMap<String, Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val hostMap = store.computeIfAbsent(url.host) { ConcurrentHashMap() }
        for (cookie in cookies) {
            hostMap[cookie.name] = cookie
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val matching = mutableListOf<Cookie>()
        for ((domain, cookies) in store) {
            if (url.host == domain || url.host.endsWith(".$domain")) {
                cookies.values.filter { it.expiresAt > now }.forEach { matching.add(it) }
            }
        }
        return matching
    }
}

/**
 * Strategy D (PRD §8.3): Optional self-hosted Douyin_TikTok_Download_API endpoint adapter.
 */
class CustomApiDouyinParser(
    private val httpClient: OkHttpClient,
    private val endpointProvider: suspend () -> String,
    private val pageDelayRangeMs: LongRange = 500L..1000L,
) : DouyinParser {

    override val name: String = "CustomApiParser"

    override suspend fun parseInput(rawInput: String): ParsedVideo = withContext(Dispatchers.IO) {
        val baseUrl = endpointProvider().trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            throw UnsupportedLinkException("未配置自建解析服务地址")
        }
        val link = LinkExtractor.extract(rawInput) ?: throw InvalidLinkException()
        val encoded = URLEncoder.encode(link.rawUrl, "UTF-8")
        val requestUrl = "$baseUrl/api/hybrid/video_data?url=$encoded&minimal=false"

        val body = executeGet(requestUrl)
        AwemeJsonParser.tryParseFromJsonString(body)
            ?: throw VideoUnavailableException("自建服务未返回有效作品数据")
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        val segment = if (isNote) "note" else "video"
        return parseInput("https://www.douyin.com/$segment/$awemeId")
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix = withContext(Dispatchers.IO) {
        val baseUrl = endpointProvider().trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            throw UnsupportedLinkException("未配置自建解析服务地址")
        }
        val allEpisodes = mutableListOf<ParsedVideo>()
        var mixName: String? = null
        var author: String? = null
        var coverUrl: String? = null
        var totalEpisodes: Int? = null
        var cursor = 0L
        var pageIndex = 0

        while (pageIndex < 30) {
            if (pageIndex > 0 && pageDelayRangeMs.last > 0L) {
                delay(Random.nextLong(pageDelayRangeMs.first, pageDelayRangeMs.last + 1))
            }
            val url = "$baseUrl/api/douyin/web/fetch_user_mix_videos?mix_id=$mixId&cursor=$cursor&count=20"
            val body = executeGet(url)
            val page = AwemeJsonParser.parseMixPage(body, fallbackMixId = mixId) ?: break
            if (mixName == null) mixName = page.mixName
            if (author == null) author = page.author
            if (coverUrl == null) coverUrl = page.coverUrl
            if (page.totalEpisodes != null) totalEpisodes = page.totalEpisodes
            allEpisodes.addAll(page.episodes)
            onProgress(allEpisodes.size, totalEpisodes)
            if (!page.hasMore || page.nextCursor <= cursor) break
            cursor = page.nextCursor
            pageIndex++
        }

        if (allEpisodes.isEmpty()) {
            throw VideoUnavailableException("自建服务未返回合集列表")
        }
        AwemeJsonParser.buildSortedMix(mixId, mixName, author, coverUrl, totalEpisodes, allEpisodes)
    }

    private fun executeGet(requestUrl: String): String {
        val request = Request.Builder()
            .url(requestUrl)
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw NetworkParseException("自建解析服务返回 HTTP ${response.code}")
                }
                response.body.string()
            }
        } catch (e: IOException) {
            throw NetworkParseException("无法连接自建解析服务，请检查服务地址与网络", e)
        }
    }
}

/**
 * Chains configured parsing strategies cleanly:
 * 1. Custom API (Strategy D) if user configured one
 * 2. Fast SSR Share Page / Direct Mix API (Strategy A/B)
 * 3. Hidden WebView interception (Strategy C) fallback
 */
class CompositeDouyinParser(
    private val sharePageParser: SharePageDouyinParser,
    private val customApiParser: CustomApiDouyinParser,
    private val customEndpointProvider: suspend () -> String,
    private val webViewFallbackParser: DouyinParser? = null,
) : DouyinParser {

    override val name: String = "CompositeParser"

    override suspend fun parseInputResult(
        rawInput: String,
        onMixProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParseResult {
        val resolved = sharePageParser.resolveInputLink(rawInput)
        return when (resolved) {
            is ParsedLink.VideoLink -> ParseResult.SingleVideo(parseVideoWithOptionalMix(resolved.awemeId, isNote = false, discoverAuthorMix = true))
            is ParsedLink.NoteLink -> ParseResult.SingleVideo(parseVideoWithOptionalMix(resolved.awemeId, isNote = true, discoverAuthorMix = true))
            is ParsedLink.CollectionLink -> ParseResult.Mix(parseMix(resolved.mixId, onMixProgress))
            is ParsedLink.UserLink -> ParseResult.Mix(parseMix(DouyinIds.buildUserMixId(resolved.secUid), onMixProgress))
            is ParsedLink.ShortLink -> throw InvalidLinkException("短链接重定向后仍无法识别作品 ID")
        }
    }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        return when (val result = parseInputResult(rawInput)) {
            is ParseResult.SingleVideo -> result.video
            is ParseResult.Mix -> result.mix.episodes.firstOrNull()
                ?: throw VideoUnavailableException("合集中未找到可解析的视频")
        }
    }

    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo =
        parseVideoWithOptionalMix(awemeId = awemeId, isNote = isNote, discoverAuthorMix = false)

    private suspend fun parseVideoWithOptionalMix(
        awemeId: String,
        isNote: Boolean,
        discoverAuthorMix: Boolean,
    ): ParsedVideo {
        val customEndpoint = customEndpointProvider().trim()
        if (customEndpoint.isNotBlank()) {
            val customResult = runCatching { customApiParser.parseVideo(awemeId, isNote) }
            if (customResult.isSuccess) return customResult.getOrThrow()
        }

        val ssrResult = runCatching {
            sharePageParser.parseVideoInternal(awemeId, isNote, discoverAuthorMix = discoverAuthorMix)
        }
        if (ssrResult.isSuccess) return ssrResult.getOrThrow()

        val firstError = ssrResult.exceptionOrNull()
        if (firstError is InvalidLinkException || firstError is UnsupportedLinkException) {
            throw firstError
        }

        if (webViewFallbackParser != null) {
            return webViewFallbackParser.parseVideo(awemeId, isNote)
        }
        throw firstError ?: VideoUnavailableException()
    }

    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val customEndpoint = customEndpointProvider().trim()
        if (customEndpoint.isNotBlank()) {
            val customResult = runCatching { customApiParser.parseMix(mixId, onProgress) }
            if (customResult.isSuccess) return customResult.getOrThrow()
        }

        val directResult = runCatching { sharePageParser.parseMix(mixId, onProgress) }
        if (directResult.isSuccess) return directResult.getOrThrow()

        if (webViewFallbackParser != null) {
            return webViewFallbackParser.parseMix(mixId, onProgress)
        }
        throw directResult.exceptionOrNull() ?: VideoUnavailableException("无法获取合集列表，请稍后重试")
    }
}

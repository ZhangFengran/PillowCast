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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.model.MixSummary
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Hidden Android Chromium WebView fallback parser for Bilibili (mirrors [WebViewDouyinParser]).
 *
 * When Bilibili's WAF challenges raw HTTP requests with `HTTP 412 Precondition Failed`
 * (`ExClimbWuzhi` / `buvid_fp` / WebGL `dm_*` JS verification), loading the page inside an
 * offscreen WebView allows Chromium to execute Bilibili's first-party JS challenge natively,
 * extract `window.__INITIAL_STATE__` + `window.__playinfo__` (or intercept signed API responses),
 * and persist genuine Chromium fingerprint cookies into [CookieManager] for subsequent OkHttp calls.
 */
@Singleton
class WebViewBilibiliParser @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient,
) : DouyinParser {

    override val name: String = "WebViewBilibiliParser"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val helperParser by lazy { BilibiliParser(httpClient) }

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        return when (val link = helperParser.resolveInputLink(rawInput)) {
            is BilibiliLink.Video -> {
                val trackId = BilibiliIds.buildTrackId(link.bvid, link.aid, link.page ?: 1)
                parseVideo(trackId)
            }
            is BilibiliLink.Season -> {
                val mix = parseMix(BilibiliIds.buildSeasonMixId(link.mid, link.seasonId))
                val first = mix.episodes.firstOrNull() ?: throw VideoUnavailableException("合集中未找到视频")
                parseVideo(first.awemeId)
            }
            is BilibiliLink.Series -> {
                val mix = parseMix(BilibiliIds.buildSeriesMixId(link.mid, link.seriesId))
                val first = mix.episodes.firstOrNull() ?: throw VideoUnavailableException("系列中未找到视频")
                parseVideo(first.awemeId)
            }
            is BilibiliLink.Uploader -> {
                val mix = parseMix(BilibiliIds.buildUploaderMixId(link.mid))
                val first = mix.episodes.firstOrNull() ?: throw VideoUnavailableException("该 UP 主暂无投稿视频")
                parseVideo(first.awemeId)
            }
            is BilibiliLink.Unsupported -> throw UnsupportedLinkException(link.reason)
            is BilibiliLink.Short -> throw InvalidLinkException("短链接无法识别")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        val key = BilibiliIds.parseTrackId(awemeId)
            ?: throw InvalidLinkException("无效的哔哩哔哩音频 ID：$awemeId")
        val requestedPage = key.page.coerceAtLeast(1)
        val segment = if (!key.bvid.isNullOrBlank()) key.bvid else "av${key.aid}"
        val pageQuery = if (requestedPage > 1) "?p=$requestedPage" else ""
        val targetUrl = "https://www.bilibili.com/video/$segment/$pageQuery"

        val resultDeferred = CompletableDeferred<ParsedVideo>()
        val latestDetail = AtomicReference<BilibiliViewDetail?>(null)
        val latestStream = AtomicReference<BilibiliStreamSelection?>(null)
        var webView: WebView? = null

        Log.d(TAG, "Starting Bilibili WebView fallback for id=$awemeId url=$targetUrl")

        fun tryCompleteIfReady() {
            if (resultDeferred.isCompleted) return
            val detail = latestDetail.get() ?: return
            val stream = latestStream.get() ?: return
            val part = detail.pages.firstOrNull { it.page == requestedPage }
                ?: detail.pages.getOrNull(requestedPage - 1)
                ?: detail.pages.firstOrNull()
                ?: return
            val video = helperParser.buildParsedVideo(detail, part, stream)
            resultDeferred.complete(video)
        }

        try {
            withContext(Dispatchers.Main) {
                val wv = createConfiguredWebView()
                webView = wv

                val bridge = object {
                    @JavascriptInterface
                    fun onLog(msg: String) {
                        Log.d(TAG, "[JS Video] $msg")
                    }

                    @JavascriptInterface
                    fun onInitialState(jsonStr: String) {
                        if (jsonStr.isBlank() || resultDeferred.isCompleted) return
                        runCatching {
                            val (detail, _) = BilibiliJsonParser.parseInitialStateHtmlJson(jsonStr)
                            latestDetail.set(detail)
                            tryCompleteIfReady()
                        }.onFailure { err ->
                            if (err is VideoUnavailableException || err is UnsupportedLinkException) {
                                if (!resultDeferred.isCompleted) resultDeferred.completeExceptionally(err)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onViewApiJson(jsonStr: String) {
                        if (jsonStr.isBlank() || resultDeferred.isCompleted) return
                        runCatching {
                            val detail = BilibiliJsonParser.parseViewDetail(jsonStr)
                            latestDetail.set(detail)
                            tryCompleteIfReady()
                        }.onFailure { err ->
                            if (err is VideoUnavailableException || err is UnsupportedLinkException) {
                                if (!resultDeferred.isCompleted) resultDeferred.completeExceptionally(err)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onPlayInfoJson(jsonStr: String) {
                        if (jsonStr.isBlank() || resultDeferred.isCompleted) return
                        runCatching {
                            val stream = BilibiliJsonParser.parsePlayUrl(jsonStr)
                            latestStream.set(stream)
                            tryCompleteIfReady()
                        }
                    }
                }

                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(VIDEO_HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        CookieManager.getInstance().flush()
                        view?.evaluateJavascript(VIDEO_HOOK_SCRIPT, null)
                        val probe = buildVideoProbeScript(requestedPage)
                        listOf(300L, 1500L, 3500L, 6500L, 10500L).forEach { delayMs ->
                            mainHandler.postDelayed({
                                if (!resultDeferred.isCompleted) {
                                    view?.evaluateJavascript(probe, null)
                                }
                            }, delayMs)
                        }
                    }
                }

                wv.loadUrl(targetUrl)
            }

            return withTimeoutOrNull(TIMEOUT_MS) {
                resultDeferred.await()
            } ?: throw VideoUnavailableException(
                "哔哩哔哩页面加载超时（可能触发了人机验证或网络受限），请稍后重试",
            )
        } finally {
            destroyWebViewSafely(webView)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        return when (val key = BilibiliIds.parseMixId(mixId)) {
            is BilibiliIds.MixKey.MultiPart -> parseMultiPartMixInWebView(key.bvid, onProgress)
            is BilibiliIds.MixKey.Season -> parseSpaceListInWebView(
                mixId = mixId,
                mid = key.mid,
                listId = key.seasonId,
                isSeries = false,
                onProgress = onProgress,
            )
            is BilibiliIds.MixKey.Series -> parseSpaceListInWebView(
                mixId = mixId,
                mid = key.mid,
                listId = key.seriesId,
                isSeries = true,
                onProgress = onProgress,
            )
            is BilibiliIds.MixKey.Uploader -> parseUploaderInWebView(
                mixId = mixId,
                mid = key.mid,
                onProgress = onProgress,
            )
            null -> throw InvalidLinkException("无效的哔哩哔哩合集 ID：$mixId")
        }
    }

    private suspend fun parseMultiPartMixInWebView(
        bvid: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val targetUrl = "https://www.bilibili.com/video/$bvid/"
        val detailDeferred = CompletableDeferred<BilibiliViewDetail>()
        var webView: WebView? = null

        try {
            withContext(Dispatchers.Main) {
                val wv = createConfiguredWebView()
                webView = wv

                val bridge = object {
                    @JavascriptInterface
                    fun onLog(msg: String) {
                        Log.d(TAG, "[JS MultiPart] $msg")
                    }

                    @JavascriptInterface
                    fun onInitialState(jsonStr: String) {
                        if (jsonStr.isBlank() || detailDeferred.isCompleted) return
                        runCatching {
                            val (detail, _) = BilibiliJsonParser.parseInitialStateHtmlJson(jsonStr)
                            detailDeferred.complete(detail)
                        }
                    }

                    @JavascriptInterface
                    fun onViewApiJson(jsonStr: String) {
                        if (jsonStr.isBlank() || detailDeferred.isCompleted) return
                        runCatching {
                            detailDeferred.complete(BilibiliJsonParser.parseViewDetail(jsonStr))
                        }
                    }

                    @JavascriptInterface
                    fun onPlayInfoJson(jsonStr: String) = Unit
                }

                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        CookieManager.getInstance().flush()
                        val probe = buildVideoProbeScript(1)
                        listOf(300L, 1500L, 3500L, 6500L).forEach { delayMs ->
                            mainHandler.postDelayed({
                                if (!detailDeferred.isCompleted) {
                                    view?.evaluateJavascript(probe, null)
                                }
                            }, delayMs)
                        }
                    }
                }
                wv.loadUrl(targetUrl)
            }

            val detail = withTimeoutOrNull(TIMEOUT_MS) { detailDeferred.await() }
                ?: throw VideoUnavailableException("多P视频目录加载超时，请稍后重试")
            val mix = BilibiliJsonParser.buildMultiPartMix(detail)
            onProgress(mix.episodes.size, mix.totalEpisodes)
            return mix
        } finally {
            destroyWebViewSafely(webView)
        }
    }

    private suspend fun parseSpaceListInWebView(
        mixId: String,
        mid: Long,
        listId: Long,
        isSeries: Boolean,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val typeParam = if (isSeries) "series" else "season"
        val targetUrl = "https://space.bilibili.com/$mid/lists/$listId?type=$typeParam"
        val firstPageDeferred = CompletableDeferred<BilibiliArchiveListPage>()
        var nextPageDeferred: CompletableDeferred<BilibiliArchiveListPage?>? = null
        val viewDetailDeferred = CompletableDeferred<BilibiliViewDetail?>()
        var webView: WebView? = null

        try {
            withContext(Dispatchers.Main) {
                val wv = createConfiguredWebView()
                webView = wv

                val bridge = object {
                    @JavascriptInterface
                    fun onLog(msg: String) {
                        Log.d(TAG, "[JS Mix] $msg")
                    }

                    @JavascriptInterface
                    fun onListApiPayload(body: String) {
                        if (body.isBlank() || body.length < 30) return
                        runCatching {
                            val page = BilibiliJsonParser.parseArchivesListPage(
                                rawJson = body,
                                mixId = mixId,
                                fallbackMixName = null,
                                fallbackAuthor = "UP 主 $mid",
                                episodeOffset = 0,
                            )
                            if (page.episodes.isNotEmpty()) {
                                if (!firstPageDeferred.isCompleted) {
                                    firstPageDeferred.complete(page)
                                } else {
                                    nextPageDeferred?.let { if (!it.isCompleted) it.complete(page) }
                                }
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onViewDetailPayload(body: String) {
                        if (viewDetailDeferred.isCompleted) return
                        val parsed = runCatching { BilibiliJsonParser.parseViewDetail(body) }.getOrNull()
                        viewDetailDeferred.complete(parsed)
                    }

                    @JavascriptInterface
                    fun onListError(err: String) {
                        Log.d(TAG, "[JS Mix Error] $err")
                        nextPageDeferred?.let { if (!it.isCompleted) it.complete(null) }
                    }
                }

                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(MIX_HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        CookieManager.getInstance().flush()
                        view?.evaluateJavascript(MIX_HOOK_SCRIPT, null)
                        // Backup: if the page's early XHR fired before onPageStarted hook attached,
                        // proactively fetch page 1 from inside Chromium's authenticated origin after 2.5s.
                        mainHandler.postDelayed({
                            if (!firstPageDeferred.isCompleted) {
                                if (isSeries) {
                                    val apiUrl = "https://api.bilibili.com/x/series/archives?mid=$mid&series_id=$listId&only_normal=true&sort=asc&pn=1&ps=30"
                                    view?.evaluateJavascript(buildInPageFetchScript(apiUrl, "onListApiPayload"), null)
                                } else {
                                    view?.evaluateJavascript(buildInPageSignedSeasonFetchScript(mid, listId), null)
                                }
                            }
                        }, 2500L)
                    }
                }
                wv.loadUrl(targetUrl)
            }

            val firstPage = withTimeoutOrNull(TIMEOUT_MS) { firstPageDeferred.await() }
                ?: throw VideoUnavailableException("哔哩哔哩合集页面加载超时，请稍后重试")

            val allEpisodes = mutableListOf<ParsedVideo>()
            allEpisodes.addAll(firstPage.episodes)
            onProgress(allEpisodes.size, firstPage.totalCount)

            // Fetch `view` detail of the first episode inside WebView:
            // - For `ugc_season`, `view` returns ALL episodes across ALL sections in 1 call + UP主 nickname!
            // - For `series`, `view` gives the UP主 nickname.
            val firstKey = BilibiliIds.parseTrackId(firstPage.episodes.first().awemeId)
            val firstBvid = firstKey?.bvid
            var firstDetail: BilibiliViewDetail? = null
            if (!firstBvid.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    val viewUrl = "https://api.bilibili.com/x/web-interface/view?bvid=$firstBvid"
                    webView?.evaluateJavascript(buildInPageFetchScript(viewUrl, "onViewDetailPayload"), null)
                }
                firstDetail = withTimeoutOrNull(8_000L) { viewDetailDeferred.await() }
            }

            if (!isSeries) {
                val fullSeason = firstDetail?.ugcSeasonMix
                if (fullSeason != null && fullSeason.episodes.size >= allEpisodes.size) {
                    val remapped = fullSeason.copy(mixId = mixId)
                    onProgress(remapped.episodes.size, remapped.totalEpisodes)
                    return remapped
                }
            } else {
                var pageNum = 2
                var hasMore = firstPage.hasMore
                while (hasMore && pageNum <= 30) {
                    delay(Random.nextLong(600L, 1100L))
                    val pending = CompletableDeferred<BilibiliArchiveListPage?>()
                    nextPageDeferred = pending
                    val nextUrl = "https://api.bilibili.com/x/series/archives?mid=$mid&series_id=$listId&only_normal=true&sort=asc&pn=$pageNum&ps=30"
                    withContext(Dispatchers.Main) {
                        webView?.evaluateJavascript(buildInPageFetchScript(nextUrl, "onListApiPayload"), null)
                    }
                    val nextPage = withTimeoutOrNull(10_000L) { pending.await() } ?: break
                    allEpisodes.addAll(nextPage.episodes)
                    val loaded = allEpisodes.size
                    val total = nextPage.totalCount ?: firstPage.totalCount
                    onProgress(loaded, total)
                    hasMore = nextPage.episodes.isNotEmpty() && (total == null || loaded < total)
                    pageNum++
                }
            }

            val resolvedAuthor = firstDetail?.author ?: "UP 主 $mid"
            val resolvedName = firstPage.listName ?: firstDetail?.ugcSeasonMix?.name ?: "哔哩哔哩合集 $listId"
            val resolvedCover = firstPage.coverUrl ?: firstDetail?.coverUrl ?: allEpisodes.first().coverUrl
            val finalTotal = maxOf(firstPage.totalCount ?: 0, allEpisodes.size)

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
        } finally {
            destroyWebViewSafely(webView)
        }
    }

    private suspend fun parseUploaderInWebView(
        mixId: String,
        mid: Long,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        // Use mobile space page with genuine Android Chromium WebView UA so Sec-Ch-Ua-Platform matches
        // and Bilibili's WAF does not reject mismatched desktop UA / Android client hints.
        val targetUrl = "https://m.bilibili.com/space/$mid"
        val firstPageDeferred = CompletableDeferred<BilibiliArchiveListPage>()
        var nextPageDeferred: CompletableDeferred<BilibiliArchiveListPage?>? = null
        val cardDeferred = CompletableDeferred<BilibiliUploaderCard?>()
        var webView: WebView? = null

        try {
            withContext(Dispatchers.Main) {
                val wv = createConfiguredWebView(useNativeMobileUa = true)
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(412, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(915, View.MeasureSpec.EXACTLY),
                )
                wv.layout(0, 0, 412, 915)
                webView = wv

                val bridge = object {
                    @JavascriptInterface
                    fun onLog(msg: String) {
                        Log.d(TAG, "[JS Uploader] $msg")
                    }

                    @JavascriptInterface
                    fun onUploaderSearchPayload(body: String) {
                        if (body.isBlank() || body.length < 30) return
                        runCatching {
                            val page = BilibiliJsonParser.parseUploaderSearchPage(
                                rawJson = body,
                                mixId = mixId,
                                fallbackAuthor = "UP 主 $mid",
                                episodeOffset = 0,
                            )
                            if (page.episodes.isNotEmpty()) {
                                if (!firstPageDeferred.isCompleted) {
                                    firstPageDeferred.complete(page)
                                } else {
                                    nextPageDeferred?.let { if (!it.isCompleted) it.complete(page) }
                                }
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onUploaderCardPayload(body: String) {
                        if (cardDeferred.isCompleted) return
                        cardDeferred.complete(BilibiliJsonParser.parseUploaderCard(body, fallbackMid = mid))
                    }

                    @JavascriptInterface
                    fun onListError(err: String) {
                        Log.d(TAG, "[JS Uploader Error] $err")
                        nextPageDeferred?.let { if (!it.isCompleted) it.complete(null) }
                    }
                }

                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(UPLOADER_HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        CookieManager.getInstance().flush()
                        view?.evaluateJavascript(UPLOADER_HOOK_SCRIPT, null)
                        val cardUrl = "https://api.bilibili.com/x/web-interface/card?mid=$mid"
                        view?.evaluateJavascript(buildInPageFetchScript(cardUrl, "onUploaderCardPayload"), null)
                        // Probe multiple times in case Vue/SPA renders lazily on mobile network
                        listOf(2500L, 5000L, 8500L, 12500L).forEach { delayMs ->
                            mainHandler.postDelayed({
                                if (!firstPageDeferred.isCompleted) {
                                    view?.evaluateJavascript(buildUploaderDomScrapeScript(), null)
                                }
                            }, delayMs)
                        }
                    }
                }
                wv.loadUrl(targetUrl)
            }

            val firstPage = withTimeoutOrNull(TIMEOUT_MS) { firstPageDeferred.await() }
                ?: throw VideoUnavailableException("UP 主投稿页面加载超时，请稍后重试")

            val card = withTimeoutOrNull(3_000L) { cardDeferred.await() }
            val allEpisodes = mutableListOf<ParsedVideo>()
            val seenIds = HashSet<String>()
            firstPage.episodes.forEach { if (seenIds.add(it.awemeId)) allEpisodes.add(it) }
            var totalCount = firstPage.totalCount ?: card?.archiveCount
            onProgress(allEpisodes.size, totalCount)

            var hasMore = firstPage.hasMore || (totalCount != null && allEpisodes.size < totalCount)
            var pageNum = 2
            while (hasMore && pageNum <= 25) {
                delay(Random.nextLong(1100L, 1700L))
                val pending = CompletableDeferred<BilibiliArchiveListPage?>()
                nextPageDeferred = pending
                val targetPage = pageNum
                withContext(Dispatchers.Main) {
                    webView?.evaluateJavascript(buildClickNextPageScript(targetPage), null)
                }
                val nextPage = withTimeoutOrNull(9_000L) { pending.await() } ?: break
                var added = 0
                nextPage.episodes.forEach { if (seenIds.add(it.awemeId)) { allEpisodes.add(it); added++ } }
                if (nextPage.totalCount != null) totalCount = nextPage.totalCount
                onProgress(allEpisodes.size, totalCount)
                hasMore = added > 0 && (nextPage.hasMore || (totalCount != null && allEpisodes.size < totalCount))
                pageNum++
            }

            val resolvedAuthor = card?.name
                ?: allEpisodes.firstOrNull()?.author?.takeIf { !it.startsWith("UP 主") }
                ?: "UP 主 $mid"
            val resolvedName = "${resolvedAuthor}的投稿"
            val resolvedCover = card?.avatarUrl ?: firstPage.coverUrl ?: allEpisodes.firstOrNull()?.coverUrl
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
        } finally {
            destroyWebViewSafely(webView)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(useNativeMobileUa: Boolean = false): WebView {
        val wv = WebView(context)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            if (!useNativeMobileUa) {
                userAgentString = BilibiliJsonParser.DESKTOP_USER_AGENT
            }
            mediaPlaybackRequiresUserGesture = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        return wv
    }

    private suspend fun destroyWebViewSafely(webView: WebView?) {
        withContext(Dispatchers.Main) {
            runCatching { CookieManager.getInstance().flush() }
            webView?.let { wv ->
                wv.stopLoading()
                wv.removeJavascriptInterface(BRIDGE_NAME)
                wv.webViewClient = WebViewClient()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
        }
    }

    private fun buildInPageSignedSeasonFetchScript(mid: Long, seasonId: Long): String = """
        (function() {
          try {
            // Look for first BV link already rendered in DOM -> view API returns full ugc_season without WBI!
            var links = document.querySelectorAll('a[href*="/video/BV"]');
            if (links && links.length > 0) {
              var href = links[0].getAttribute('href') || '';
              var m = href.match(/(BV[0-9A-Za-z]{10})/);
              if (m && m[1]) {
                fetch('https://api.bilibili.com/x/web-interface/view?bvid=' + m[1], { credentials: 'include' })
                  .then(function(r) { return r.json(); })
                  .then(function(j) {
                    if (j && j.data && j.data.ugc_season) {
                      var s = j.data.ugc_season;
                      var eps = [];
                      (s.sections || []).forEach(function(sec) {
                        (sec.episodes || []).forEach(function(ep) {
                          eps.push({
                            aid: ep.aid,
                            bvid: ep.bvid,
                            title: ep.title,
                            pic: (ep.arc && ep.arc.pic) ? ep.arc.pic : s.cover,
                            duration: (ep.arc && ep.arc.duration) ? ep.arc.duration : 0,
                            pubdate: (ep.arc && ep.arc.pubdate) ? ep.arc.pubdate : 0
                          });
                        });
                      });
                      var synth = JSON.stringify({
                        code: 0,
                        data: {
                          meta: { season_id: s.id, name: s.title, cover: s.cover, total: eps.length },
                          page: { page_num: 1, page_size: eps.length, total: eps.length },
                          archives: eps
                        }
                      });
                      window.$BRIDGE_NAME.onListApiPayload(synth);
                    }
                  }).catch(function(){});
              }
            }
          } catch (e) {}
        })();
    """.trimIndent()

    private fun buildVideoProbeScript(requestedPage: Int): String = """
        (function() {
          try {
            var st = window.__INITIAL_STATE__;
            if (st && st.videoData && (st.videoData.bvid || st.videoData.aid)) {
              window.$BRIDGE_NAME.onInitialState(JSON.stringify(st));
              var pi = window.__playinfo__;
              var currentP = st.p || 1;
              if (pi && (pi.data || pi.dash || pi.result) && currentP === $requestedPage) {
                window.$BRIDGE_NAME.onPlayInfoJson(JSON.stringify(pi));
                return;
              }
              if (!window.__pcPlayFetching) {
                window.__pcPlayFetching = true;
                var vd = st.videoData;
                var pages = vd.pages || [];
                var target = null;
                for (var i = 0; i < pages.length; i++) {
                  if (pages[i].page === $requestedPage) { target = pages[i]; break; }
                }
                if (!target && pages.length > 0) target = pages[Math.min($requestedPage - 1, pages.length - 1)];
                var cid = (target && target.cid) ? target.cid : vd.cid;
                if (cid) {
                  var q = vd.bvid ? ('bvid=' + vd.bvid) : ('avid=' + vd.aid);
                  var u = 'https://api.bilibili.com/x/player/playurl?' + q + '&cid=' + cid + '&qn=64&fnval=16&fourk=0';
                  fetch(u, { credentials: 'include' })
                    .then(function(r) { return r.text(); })
                    .then(function(t) { window.$BRIDGE_NAME.onPlayInfoJson(t); })
                    .catch(function(e) { window.__pcPlayFetching = false; });
                }
              }
            }
          } catch (e) {
            try { window.$BRIDGE_NAME.onLog('probe err: ' + e); } catch(_) {}
          }
        })();
    """.trimIndent()

    private fun buildInPageFetchScript(url: String, callbackMethod: String): String {
        val escaped = url.replace("'", "\\'")
        return """
            (function() {
              fetch('$escaped', { credentials: 'include' })
                .then(function(r) { return r.text(); })
                .then(function(t) { window.$BRIDGE_NAME.$callbackMethod(t); })
                .catch(function(e) { if (window.$BRIDGE_NAME.onListError) window.$BRIDGE_NAME.onListError(String(e)); });
            })();
        """.trimIndent()
    }

    companion object {
        private const val TAG = "PillowCastBiliWV"
        private const val BRIDGE_NAME = "PillowCastBiliBridge"
        private const val TIMEOUT_MS = 18_000L

        private val VIDEO_HOOK_SCRIPT = """
            (function() {
              if (window.__pcBiliVideoHooked) return;
              window.__pcBiliVideoHooked = true;
              function inspect(url, txt) {
                try {
                  if (!txt || txt.length < 30) return;
                  var u = String(url || '');
                  if (u.indexOf('/playurl') >= 0) {
                    window.$BRIDGE_NAME.onPlayInfoJson(txt);
                  } else if (u.indexOf('/web-interface/view') >= 0 || u.indexOf('/web-interface/wbi/view') >= 0) {
                    window.$BRIDGE_NAME.onViewApiJson(txt);
                  }
                } catch (e) {}
              }
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(m, u) { this.__pcUrl = u; return origOpen.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function() {
                this.addEventListener('load', function() {
                  try {
                    var t = (this.responseType === '' || this.responseType === 'text') ? this.responseText :
                            (this.responseType === 'json' && this.response ? JSON.stringify(this.response) : '');
                    inspect(this.__pcUrl || this.responseURL, t);
                  } catch (e) {}
                });
                return origSend.apply(this, arguments);
              };
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function(input) {
                  var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try { resp.clone().text().then(function(t) { inspect(resp.url || u, t); }).catch(function(){}); } catch(e) {}
                    return resp;
                  });
                };
              }
            })();
        """.trimIndent()

        private fun buildUploaderDomScrapeScript(): String = """
            (function() {
              try {
                var anchors = document.querySelectorAll('a[href*="/video/BV"]');
                var seen = {};
                var vlist = [];
                for (var i = 0; i < anchors.length; i++) {
                  var a = anchors[i];
                  var href = a.getAttribute('href') || '';
                  var m = href.match(/(BV[0-9A-Za-z]{10})/);
                  if (!m || seen[m[1]]) continue;
                  var title = (a.getAttribute('title') || a.textContent || '').trim();
                  if (!title || title.length < 2) continue;
                  seen[m[1]] = true;
                  vlist.push({ bvid: m[1], aid: 0, title: title, pic: '', length: '00:00', created: 0 });
                }
                if (vlist.length > 0) {
                  var synth = JSON.stringify({
                    code: 0,
                    data: {
                      page: { pn: 1, ps: vlist.length, count: vlist.length },
                      list: { vlist: vlist }
                    }
                  });
                  window.$BRIDGE_NAME.onUploaderSearchPayload(synth);
                }
              } catch (e) {}
            })();
        """.trimIndent()

        private fun buildClickNextPageScript(targetPage: Int): String = """
            (function() {
              try {
                window.scrollTo(0, document.body.scrollHeight);
                var candidates = document.querySelectorAll('button, a, li');
                var nextBtn = null;
                var pageNumBtn = null;
                for (var i = 0; i < candidates.length; i++) {
                  var el = candidates[i];
                  var txt = (el.textContent || '').replace(/\s+/g, '').trim();
                  var cls = String(el.className || '');
                  var isDisabled = !!el.disabled || el.getAttribute('aria-disabled') === 'true' ||
                    cls.indexOf('disabled') >= 0;
                  if (isDisabled) continue;
                  if (txt === '下一页' || txt.indexOf('加载更多') >= 0 || cls.indexOf('be-pager-next') >= 0) {
                    nextBtn = el;
                  } else if (txt === '$targetPage' && (cls.indexOf('vui_pagenation') >= 0 || cls.indexOf('be-pager-item') >= 0 || el.tagName === 'BUTTON')) {
                    pageNumBtn = el;
                  }
                }
                var target = nextBtn || pageNumBtn;
                if (target) {
                  if (target.scrollIntoView) target.scrollIntoView({ block: 'center' });
                  target.click();
                  return;
                }
                window.$BRIDGE_NAME.onListError('no_next_btn_' + $targetPage);
              } catch (e) {
                window.$BRIDGE_NAME.onListError(String(e));
              }
            })();
        """.trimIndent()

        private val UPLOADER_HOOK_SCRIPT = """
            (function() {
              if (window.__pcBiliUpHooked) return;
              window.__pcBiliUpHooked = true;
              function inspect(url, txt) {
                try {
                  if (!txt || txt.length < 30) return;
                  var u = String(url || '');
                  if (u.indexOf('/arc/search') >= 0) {
                    window.$BRIDGE_NAME.onUploaderSearchPayload(txt);
                  }
                } catch (e) {}
              }
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(m, u) { this.__pcUrl = u; return origOpen.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function() {
                this.addEventListener('load', function() {
                  try {
                    var t = (this.responseType === '' || this.responseType === 'text') ? this.responseText :
                            (this.responseType === 'json' && this.response ? JSON.stringify(this.response) : '');
                    inspect(this.__pcUrl || this.responseURL, t);
                  } catch (e) {}
                });
                return origSend.apply(this, arguments);
              };
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function(input) {
                  var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try { resp.clone().text().then(function(t) { inspect(resp.url || u, t); }).catch(function(){}); } catch(e) {}
                    return resp;
                  });
                };
              }
            })();
        """.trimIndent()

        private val MIX_HOOK_SCRIPT = """
            (function() {
              if (window.__pcBiliMixHooked) return;
              window.__pcBiliMixHooked = true;
              function inspect(url, txt) {
                try {
                  if (!txt || txt.length < 30) return;
                  var u = String(url || '');
                  if (u.indexOf('seasons_archives_list') >= 0 || u.indexOf('series/archives') >= 0) {
                    window.$BRIDGE_NAME.onListApiPayload(txt);
                  }
                } catch (e) {}
              }
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(m, u) { this.__pcUrl = u; return origOpen.apply(this, arguments); };
              XMLHttpRequest.prototype.send = function() {
                this.addEventListener('load', function() {
                  try {
                    var t = (this.responseType === '' || this.responseType === 'text') ? this.responseText :
                            (this.responseType === 'json' && this.response ? JSON.stringify(this.response) : '');
                    inspect(this.__pcUrl || this.responseURL, t);
                  } catch (e) {}
                });
                return origSend.apply(this, arguments);
              };
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function(input) {
                  var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try { resp.clone().text().then(function(t) { inspect(resp.url || u, t); }).catch(function(){}); } catch(e) {}
                    return resp;
                  });
                };
              }
            })();
        """.trimIndent()
    }
}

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
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.model.ParsedLink
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Strategy C (PRD §8.3): Hidden Android WebView response interceptor.
 *
 * Modern `iesdouyin.com` share pages load video metadata asynchronously via client-side
 * JS (`bdms` signed XHR/fetch) rather than embedding `videoInfoRes` in static SSR HTML.
 * This parser loads the share page inside an offscreen WebView, injects a lightweight
 * XHR/fetch observer into the main HTML document before page scripts execute, and captures
 * the video JSON (or DOM/media fallback) as soon as Douyin's own page loads it.
 */
@Singleton
class WebViewDouyinParser @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient,
) : DouyinParser {

    override val name: String = "WebViewInterceptorParser"

    private val mainHandler = Handler(Looper.getMainLooper())

    override suspend fun parseInput(rawInput: String): ParsedVideo {
        val shareParser = SharePageDouyinParser(httpClient)
        val resolved = shareParser.resolveInputLink(rawInput)
        return when (resolved) {
            is ParsedLink.VideoLink -> parseVideo(resolved.awemeId, isNote = false)
            is ParsedLink.NoteLink -> parseVideo(resolved.awemeId, isNote = true)
            else -> throw InvalidLinkException()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun parseVideo(awemeId: String, isNote: Boolean): ParsedVideo {
        val segment = if (isNote) "note" else "video"
        val targetUrl = "https://www.iesdouyin.com/share/$segment/$awemeId/"
        val resultDeferred = CompletableDeferred<ParsedVideo>()
        val capturedMediaUrl = AtomicReference<String?>(null)
        var webView: WebView? = null

        Log.d(TAG, "Starting WebView parse for awemeId=$awemeId isNote=$isNote")

        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context)
                webView = wv

                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(wv, true)

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = SharePageDouyinParser.MOBILE_USER_AGENT
                    mediaPlaybackRequiresUserGesture = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                }

                val bridge = CaptureBridge(
                    awemeId = awemeId,
                    isNote = isNote,
                    capturedMediaUrl = capturedMediaUrl,
                    onVideoCaptured = { parsed ->
                        Log.d(TAG, "Captured ParsedVideo: id=${parsed.awemeId}, title=${parsed.title.take(30)}, hasVideo=${!parsed.videoUrl.isNullOrBlank()}, hasAudio=${!parsed.audioOnlyUrl.isNullOrBlank()}")
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.complete(parsed)
                        }
                    },
                    onUnavailable = { message ->
                        Log.d(TAG, "Video unavailable: $message")
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.completeExceptionally(VideoUnavailableException(message))
                        }
                    },
                )
                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val req = request ?: return null
                        val url = req.url.toString()

                        // Record direct media stream URLs observed by Chromium as a fallback
                        if (isMediaStreamUrl(url)) {
                            Log.d(TAG, "Observed media stream URL: ${url.take(120)}")
                            capturedMediaUrl.compareAndSet(null, url)
                        }

                        if (url.contains("/aweme/") || url.contains("/web/api/") || url.contains("reflow")) {
                            Log.d(TAG, "Observed API request: ${req.method} ${url.take(140)}")
                        }

                        // Inject XHR/fetch capture hook into the main HTML document before any page script runs
                        if (req.isForMainFrame && isDouyinShareDocument(url)) {
                            Log.d(TAG, "Intercepting main HTML to inject hook: $url")
                            return fetchAndInjectHookHtml(url)
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        Log.d(TAG, "onPageFinished: $url")
                        listOf(1500L, 3500L, 6500L, 10000L).forEach { delayMs ->
                            mainHandler.postDelayed({
                                if (!resultDeferred.isCompleted) {
                                    view?.evaluateJavascript(DOM_PROBE_SCRIPT, null)
                                }
                            }, delayMs)
                        }
                    }
                }

                wv.loadUrl(targetUrl)
            }

            return withTimeoutOrNull(TIMEOUT_MS) {
                resultDeferred.await()
            } ?: run {
                // Final check: if Chromium saw a direct media stream URL even without JSON metadata
                val fallbackMedia = capturedMediaUrl.get()
                if (!fallbackMedia.isNullOrBlank()) {
                    Log.d(TAG, "Using observed media stream fallback URL")
                    return ParsedVideo(
                        awemeId = awemeId,
                        title = "抖音作品 $awemeId",
                        author = "抖音作者",
                        videoUrl = fallbackMedia.replace("playwm", "play"),
                        isNote = isNote,
                        requestHeaders = buildHeaders(),
                    )
                }
                throw VideoUnavailableException(
                    "页面加载超时，抖音可能触发了人机验证或作品暂不可访问，请稍后重试或检查网络",
                )
            }
        } finally {
            withContext(Dispatchers.Main) {
                webView?.let { wv ->
                    wv.stopLoading()
                    wv.removeJavascriptInterface(BRIDGE_NAME)
                    wv.webViewClient = WebViewClient()
                    wv.loadUrl("about:blank")
                    wv.destroy()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun parseMix(
        mixId: String,
        onProgress: (loadedCount: Int, totalCount: Int?) -> Unit,
    ): ParsedMix {
        val targetUrl = "https://www.iesdouyin.com/share/mix/detail/$mixId/"
        val firstPageDeferred = CompletableDeferred<Pair<String, MixPagePayload>>()
        var nextPageDeferred: CompletableDeferred<MixPagePayload?>? = null
        var webView: WebView? = null

        Log.d(TAG, "Starting WebView mix parse for mixId=$mixId")

        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context)
                webView = wv

                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(wv, true)

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = SharePageDouyinParser.MOBILE_USER_AGENT
                    mediaPlaybackRequiresUserGesture = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                }

                val bridge = object {
                    @JavascriptInterface
                    fun onLog(message: String) {
                        Log.d(TAG, "[JS Mix] $message")
                    }

                    @JavascriptInterface
                    fun onApiPayload(url: String, body: String) {
                        if (body.isBlank() || body.length < 40) return
                        if (!url.contains("mix", ignoreCase = true) && !body.contains("mix_info")) return
                        val page = AwemeJsonParser.parseMixPage(
                            rawJson = body,
                            fallbackMixId = mixId,
                            requestHeaders = buildHeaders(),
                        ) ?: return
                        if (page.episodes.isEmpty()) return

                        if (!firstPageDeferred.isCompleted) {
                            firstPageDeferred.complete(url to page)
                        } else {
                            nextPageDeferred?.let { def ->
                                if (!def.isCompleted) def.complete(page)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onMixPageError(err: String) {
                        Log.d(TAG, "[JS Mix Error] $err")
                        nextPageDeferred?.let { def ->
                            if (!def.isCompleted) def.complete(null)
                        }
                    }
                }

                wv.addJavascriptInterface(bridge, BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val req = request ?: return null
                        val url = req.url.toString()
                        if (req.isForMainFrame && isDouyinShareDocument(url)) {
                            return fetchAndInjectHookHtml(url)
                        }
                        return null
                    }
                }

                wv.loadUrl(targetUrl)
            }

            val (apiUrlTemplate, firstPage) = withTimeoutOrNull(TIMEOUT_MS) {
                firstPageDeferred.await()
            } ?: throw VideoUnavailableException(
                "合集页面加载超时，抖音可能触发了验证或合集暂不可访问，请稍后重试",
            )

            val allEpisodes = mutableListOf<ParsedVideo>()
            var mixName = firstPage.mixName
            var author = firstPage.author
            var coverUrl = firstPage.coverUrl
            var totalEpisodes = firstPage.totalEpisodes
            allEpisodes.addAll(firstPage.episodes)
            onProgress(allEpisodes.size, totalEpisodes)

            var hasMore = firstPage.hasMore
            var cursor = firstPage.nextCursor
            var pageCount = 1

            while (hasMore && cursor > 0L && pageCount < 30) {
                // Polite random interval 1~2s between paginated mix requests (PRD §9.4)
                delay(Random.nextLong(1000L, 2001L))
                val nextUrl = buildNextMixCursorUrl(apiUrlTemplate, mixId, cursor)
                val pending = CompletableDeferred<MixPagePayload?>()
                nextPageDeferred = pending

                withContext(Dispatchers.Main) {
                    val escapedUrl = nextUrl.replace("'", "\\'")
                    webView?.evaluateJavascript(
                        """
                        (function() {
                          fetch('$escapedUrl', { credentials: 'include' })
                            .then(function(r) { return r.text(); })
                            .then(function(t) { window.$BRIDGE_NAME.onApiPayload('$escapedUrl', t); })
                            .catch(function(e) { window.$BRIDGE_NAME.onMixPageError(String(e)); });
                        })();
                        """.trimIndent(),
                        null,
                    )
                }

                val nextPage = withTimeoutOrNull(12_000L) { pending.await() } ?: break
                if (mixName == null) mixName = nextPage.mixName
                if (author == null) author = nextPage.author
                if (coverUrl == null) coverUrl = nextPage.coverUrl
                if (nextPage.totalEpisodes != null) totalEpisodes = nextPage.totalEpisodes
                allEpisodes.addAll(nextPage.episodes)
                onProgress(allEpisodes.size, totalEpisodes)

                if (!nextPage.hasMore || nextPage.nextCursor <= cursor) {
                    break
                }
                cursor = nextPage.nextCursor
                hasMore = nextPage.hasMore
                pageCount++
            }

            return AwemeJsonParser.buildSortedMix(
                mixId = mixId,
                name = mixName,
                author = author,
                coverUrl = coverUrl,
                totalEpisodes = totalEpisodes,
                rawEpisodes = allEpisodes,
            )
        } finally {
            withContext(Dispatchers.Main) {
                webView?.let { wv ->
                    wv.stopLoading()
                    wv.removeJavascriptInterface(BRIDGE_NAME)
                    wv.webViewClient = WebViewClient()
                    wv.loadUrl("about:blank")
                    wv.destroy()
                }
            }
        }
    }

    private fun buildNextMixCursorUrl(template: String, mixId: String, cursor: Long): String {
        val base = if (template.startsWith("http")) {
            template
        } else {
            "https://www.iesdouyin.com/aweme/v1/mix/aweme/?mix_id=$mixId&count=20&cursor=$cursor&aid=1128"
        }
        val withoutSig = base
            .replace(Regex("([?&])(X-Bogus|a_bogus|_signature)=[^&]*"), "$1")
            .replace("?&", "?")
            .replace("&&", "&")
            .trimEnd('&')
        return if (withoutSig.contains("cursor=")) {
            withoutSig.replace(Regex("cursor=\\d+"), "cursor=$cursor")
        } else {
            val sep = if (withoutSig.contains("?")) "&" else "?"
            "$withoutSig${sep}cursor=$cursor"
        }
    }

    private fun isDouyinShareDocument(url: String): Boolean {
        val lower = url.lowercase()
        return (lower.contains("iesdouyin.com/share/") || lower.contains("m.douyin.com/share/")) &&
            !lower.endsWith(".js") && !lower.endsWith(".css")
    }

    private fun isMediaStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("douyinvod.com") ||
            lower.contains("snssdk.com/aweme/v1/play") ||
            lower.contains("zjcdn.com") && lower.contains("mime_type=video") ||
            lower.contains(".mp4?") ||
            lower.endsWith(".mp4")
    }

    private fun fetchAndInjectHookHtml(url: String): WebResourceResponse? {
        return runCatching {
            val cookieManager = CookieManager.getInstance()
            val existingCookies = cookieManager.getCookie(url)
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", SharePageDouyinParser.MOBILE_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
            if (!existingCookies.isNullOrBlank()) {
                reqBuilder.header("Cookie", existingCookies)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.d(TAG, "fetchAndInjectHookHtml HTTP ${response.code}")
                    return@runCatching null
                }
                response.headers("Set-Cookie").forEach { cookie ->
                    cookieManager.setCookie(url, cookie)
                }
                cookieManager.flush()
                val html = response.body.string()
                val injected = injectScriptIntoHead(html, HOOK_SCRIPT)
                WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    response.code,
                    "OK",
                    mapOf("Content-Type" to "text/html; charset=utf-8"),
                    ByteArrayInputStream(injected.toByteArray(StandardCharsets.UTF_8)),
                )
            }
        }.onFailure {
            Log.e(TAG, "fetchAndInjectHookHtml failed: ${it.message}")
        }.getOrNull()
    }

    private fun injectScriptIntoHead(html: String, script: String): String {
        val scriptTag = """<script nonce="argus-csp-token">$script</script>"""
        val headRegex = Regex("""<head[^>]*>""", RegexOption.IGNORE_CASE)
        val match = headRegex.find(html)
        return if (match != null) {
            val insertPos = match.range.last + 1
            html.substring(0, insertPos) + scriptTag + html.substring(insertPos)
        } else {
            scriptTag + html
        }
    }

    private fun buildHeaders(): Map<String, String> {
        val cookies = runCatching {
            CookieManager.getInstance().getCookie("https://www.iesdouyin.com")
        }.getOrNull()
        return buildMap {
            put("User-Agent", SharePageDouyinParser.MOBILE_USER_AGENT)
            put("Referer", "https://www.iesdouyin.com/")
            if (!cookies.isNullOrBlank()) {
                put("Cookie", cookies)
            }
        }
    }

    private inner class CaptureBridge(
        private val awemeId: String,
        private val isNote: Boolean,
        private val capturedMediaUrl: AtomicReference<String?>,
        private val onVideoCaptured: (ParsedVideo) -> Unit,
        private val onUnavailable: (String) -> Unit,
    ) {
        @JavascriptInterface
        fun onLog(message: String) {
            Log.d(TAG, "[JS] $message")
        }

        @JavascriptInterface
        fun onApiPayload(url: String, body: String) {
            Log.d(TAG, "[JS API] url=${url.take(120)} len=${body.length} snippet=${body.take(120)}")
            if (body.isBlank() || body.length < 40) return
            val headers = buildHeaders()
            val parsed = AwemeJsonParser.tryParseFromJsonString(
                rawJson = body,
                fallbackAwemeId = awemeId,
                isNoteHint = isNote,
                requestHeaders = headers,
            )
            if (parsed != null) {
                // Ignore unrelated recommendation items (e.g. /web/api/v2/aweme/post/)
                if (awemeId.isBlank() || parsed.awemeId == awemeId) {
                    onVideoCaptured(parsed)
                } else {
                    Log.d(TAG, "Ignoring non-matching awemeId=${parsed.awemeId} (expected=$awemeId)")
                }
                return
            }
            if (body.contains("\"filter_list\"") && body.contains("status_deleted")) {
                onUnavailable("该作品已被作者删除或下架")
            }
        }

        @JavascriptInterface
        fun onDomVideoFound(
            videoSrc: String,
            title: String,
            author: String,
            coverUrl: String,
            durationSec: Double,
        ) {
            val rawSrc = videoSrc.trim().ifBlank { capturedMediaUrl.get().orEmpty() }
            Log.d(TAG, "[JS DOM] src=${rawSrc.take(120)} title=${title.take(40)} author=$author dur=$durationSec")
            val cleanUrl = rawSrc.replace("playwm", "play")
            if (!cleanUrl.startsWith("http")) return
            val parsed = ParsedVideo(
                awemeId = awemeId,
                title = title.trim().ifBlank { "抖音作品 $awemeId" },
                author = author.trim().ifBlank { "未知作者" },
                coverUrl = coverUrl.trim().takeIf { it.startsWith("http") },
                durationMs = if (durationSec > 0 && durationSec.isFinite()) (durationSec * 1000).toLong() else 0L,
                videoUrl = cleanUrl,
                isNote = isNote,
                requestHeaders = buildHeaders(),
            )
            onVideoCaptured(parsed)
        }
    }

    companion object {
        private const val TAG = "PillowCastWV"
        private const val BRIDGE_NAME = "PillowCastBridge"
        private const val TIMEOUT_MS = 18_000L

        private val HOOK_SCRIPT = """
            (function() {
              if (window.__pillowCastHooked) return;
              window.__pillowCastHooked = true;
              try { window.$BRIDGE_NAME.onLog('Hook installed'); } catch(e) {}
              function forward(url, text) {
                try {
                  if (!text || text.length < 20) return;
                  var u = String(url || '');
                  if (u.indexOf('/aweme/') >= 0 || u.indexOf('/web/api/') >= 0 || u.indexOf('reflow') >= 0 ||
                      text.indexOf('play_addr') >= 0 || text.indexOf('item_list') >= 0 ||
                      text.indexOf('aweme_detail') >= 0 || text.indexOf('play_url') >= 0 || text.indexOf('filter_list') >= 0) {
                    window.$BRIDGE_NAME.onApiPayload(u, text);
                  }
                } catch (e) {}
              }
              var origOpen = XMLHttpRequest.prototype.open;
              var origSend = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.open = function(method, url) {
                this.__pcUrl = url;
                return origOpen.apply(this, arguments);
              };
              XMLHttpRequest.prototype.send = function() {
                this.addEventListener('load', function() {
                  try {
                    var txt = '';
                    if (this.responseType === '' || this.responseType === 'text') {
                      txt = this.responseText;
                    } else if (this.responseType === 'json' && this.response) {
                      txt = JSON.stringify(this.response);
                    }
                    forward(this.__pcUrl || this.responseURL, txt);
                  } catch (e) {}
                });
                return origSend.apply(this, arguments);
              };
              var origFetch = window.fetch;
              if (origFetch) {
                window.fetch = function(input, init) {
                  var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                  return origFetch.apply(this, arguments).then(function(resp) {
                    try {
                      resp.clone().text().then(function(txt) { forward(resp.url || url, txt); }).catch(function(){});
                    } catch (e) {}
                    return resp;
                  });
                };
              }
            })();
        """.trimIndent()

        private val DOM_PROBE_SCRIPT = """
            (function() {
              try {
                var v = document.querySelector('video');
                var src = '';
                if (v) {
                  src = v.currentSrc || v.src || '';
                  if (!src) {
                    var s = v.querySelector('source');
                    if (s) src = s.src || '';
                  }
                }
                var titleEl = document.querySelector('[class*="desc"], [class*="title"], h1');
                var authorEl = document.querySelector('[class*="author"], [class*="nickname"], [class*="name"]');
                var title = (titleEl && titleEl.innerText) ? titleEl.innerText : (document.title || '');
                var author = (authorEl && authorEl.innerText) ? authorEl.innerText.replace(/^@/, '') : '';
                var poster = (v && v.poster) ? v.poster : '';
                var dur = (v && isFinite(v.duration)) ? v.duration : 0;
                window.$BRIDGE_NAME.onLog('DOM probe: hasVideo=' + (!!v) + ' src=' + src.slice(0, 80) + ' title=' + title.slice(0, 40));
                if (window._ROUTER_DATA) {
                  var raw = JSON.stringify(window._ROUTER_DATA);
                  if (raw.indexOf('play_addr') >= 0 || raw.indexOf('item_list') >= 0) {
                    window.$BRIDGE_NAME.onApiPayload(location.href, raw);
                    return;
                  }
                }
                window.$BRIDGE_NAME.onDomVideoFound(src, title, author, poster, dur);
              } catch (e) {
                try { window.$BRIDGE_NAME.onLog('DOM probe err: ' + e); } catch(_) {}
              }
            })();
        """.trimIndent()
    }
}

/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.parse

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.MixSummary
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.parser.AwemeJsonParser
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import io.github.zhangfengran.pillowcast.ui.common.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParseResultBottomSheet(
    state: ParseSheetUiState,
    isFromShare: Boolean,
    showMobileDataWarning: Boolean = false,
    onConfirmMobileData: () -> Unit = {},
    onDismissMobileData: () -> Unit = {},
    onDismiss: () -> Unit,
    onRetry: (String) -> Unit,
    onDownloadSingle: (ParsedVideo, String) -> Unit,
    onPlayOnlineSingle: (ParsedVideo) -> Unit,
    onLoadMixForVideo: (ParsedVideo, String) -> Unit,
    onEnqueueMix: (ParsedMix, List<ParsedVideo>) -> Unit,
    onPlayOnlineMix: (ParsedMix) -> Unit,
    onVerifiedMixCaptured: (String, ParsedMix) -> Unit = { _, _ -> },
    onPlayNow: (Track) -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (state) {
                is ParseSheetUiState.Idle -> Unit

                is ParseSheetUiState.Parsing -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(state.statusText, style = MaterialTheme.typography.titleSmall)
                    }
                }

                is ParseSheetUiState.ParsedSingle -> {
                    VideoPreviewCard(video = state.video)

                    if (state.video.isBackgroundMusicOnly) {
                        InfoBanner(text = "此作品为图文或无独立视频轨，将下载其背景音乐。")
                    }

                    state.video.mixInfo?.let { mix ->
                        val isMultiPart = mix.mixId.startsWith("bili_parts_")
                        val epInfo = buildString {
                            if (isMultiPart) {
                                append("该视频为多P稿件《${mix.name}》")
                                if (mix.currentEpisode != null) append(" 第 ${mix.currentEpisode} P")
                                if (mix.totalEpisodes != null) append(" / 共 ${mix.totalEpisodes} P")
                            } else {
                                append("该视频属于合集《${mix.name}》")
                                if (mix.currentEpisode != null) append(" 第 ${mix.currentEpisode} 集")
                                if (mix.totalEpisodes != null) append(" / 共 ${mix.totalEpisodes} 集")
                            }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.FolderCopy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = epInfo,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    if (state.video.mixInfo != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onLoadMixForVideo(state.video, state.rawInput) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.FolderCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("下载整个合集 / 选择集数")
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { onPlayOnlineSingle(state.video) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("在线听")
                                }
                                FilledTonalButton(
                                    onClick = { onDownloadSingle(state.video, state.rawInput) },
                                    modifier = Modifier.weight(1.2f),
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (state.alreadyDownloaded) "本集已在资料库" else "仅下载本集")
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { onPlayOnlineSingle(state.video) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("在线听")
                            }
                            Button(
                                onClick = { onDownloadSingle(state.video, state.rawInput) },
                                modifier = Modifier.weight(1.3f),
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (state.alreadyDownloaded) "已在资料库中" else "下载音频")
                            }
                        }
                    }
                }

                is ParseSheetUiState.ParsedCollection -> {
                    MixPickerContent(
                        mix = state.mix,
                        downloadedIds = state.downloadedIds,
                        originVideo = state.originVideo,
                        isFromShare = isFromShare,
                        onDownloadSingleOrigin = { origin ->
                            onDownloadSingle(origin, state.rawInput)
                        },
                        onPlayOnlineMix = { onPlayOnlineMix(state.mix) },
                        onEnqueueSelected = { selected ->
                            onEnqueueMix(state.mix, selected)
                        },
                        onDismiss = onDismiss,
                    )
                }

                is ParseSheetUiState.Downloading -> {
                    VideoPreviewCard(video = state.video)
                    val statusLabel = when (state.status) {
                        DownloadStatus.DOWNLOADING -> "正在下载媒体流…"
                        DownloadStatus.EXTRACTING -> "正在无损抽取音轨 (.m4a)…"
                        else -> "正在处理…"
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(statusLabel, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${(state.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                }

                is ParseSheetUiState.CompletedSingle -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                if (state.alreadyExisted) "该音频已在资料库中" else "音频已保存到资料库",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                state.track.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text(if (isFromShare) "返回继续刷" else "完成")
                        }
                        Button(
                            onClick = {
                                onPlayNow(state.track)
                                onDismiss()
                            },
                            modifier = Modifier.weight(1.4f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("立即播放")
                        }
                    }
                }

                is ParseSheetUiState.BatchEnqueued -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                if (state.enqueuedCount > 0) {
                                    "已加入后台下载队列（${state.enqueuedCount} 集）"
                                } else {
                                    "所选集数均已下载或正在队列中"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                buildString {
                                    append("合集《${state.collectionName}》")
                                    if (state.skippedCount > 0) append(" · 已跳过 ${state.skippedCount} 集重复项")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text(if (isFromShare) "返回继续刷" else "知道了")
                        }
                        if (!isFromShare && state.enqueuedCount > 0) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    onOpenDownloads()
                                },
                                modifier = Modifier.weight(1.3f),
                            ) {
                                Text("查看下载队列")
                            }
                        }
                    }
                }

                is ParseSheetUiState.VerificationRequired -> {
                    VerificationRequiredDialog(
                        state = state,
                        onDismiss = onDismiss,
                        onMixCaptured = { mix -> onVerifiedMixCaptured(state.rawInput, mix) },
                        onFallbackRetry = { onRetry(state.rawInput) },
                    )
                    // Keep lightweight fallback content in the underlying sheet
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "需要完成平台人机验证",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                            Button(onClick = { onRetry(state.rawInput) }, modifier = Modifier.weight(1.3f)) {
                                Text("已完成验证，继续")
                            }
                        }
                    }
                }

                is ParseSheetUiState.Error -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text("关闭")
                        }
                        Button(onClick = { onRetry(state.rawInput) }, modifier = Modifier.weight(1f)) {
                            Text("重试")
                        }
                    }
                }
            }
        }
    }

    if (showMobileDataWarning) {
        AlertDialog(
            onDismissRequest = onDismissMobileData,
            title = { Text("移动网络流量提醒") },
            text = {
                Text("当前正在使用移动数据网络。多数抖音作品没有独立音频流，在线听可能会拉取完整视频数据（哔哩哔哩作品将优先使用独立音频流）。你也可以在设置中开启「仅 Wi-Fi 在线听」。")
            },
            confirmButton = {
                TextButton(onClick = onConfirmMobileData) { Text("继续在线听") }
            },
            dismissButton = {
                TextButton(onClick = onDismissMobileData) { Text("取消") }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun VerificationRequiredDialog(
    state: ParseSheetUiState.VerificationRequired,
    onDismiss: () -> Unit,
    onMixCaptured: (ParsedMix) -> Unit,
    onFallbackRetry: () -> Unit,
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val capturedMap = remember(state.verifyUrl) { linkedMapOf<String, ParsedVideo>() }
    var capturedCount by remember(state.verifyUrl) { mutableStateOf(0) }
    var detectedAuthor by remember(state.verifyUrl) { mutableStateOf(state.authorName) }
    var detectedCover by remember(state.verifyUrl) { mutableStateOf(state.coverUrl) }
    var pageHint by remember(state.verifyUrl) { mutableStateOf("正在加载验证页面，请完成滑块验证…") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var submitted by remember(state.verifyUrl) { mutableStateOf(false) }

    // Periodically re-check DOM/SSR while user is verifying or scrolling so the captured count updates live
    LaunchedEffect(state.verifyUrl) {
        while (!submitted) {
            kotlinx.coroutines.delay(2_000L)
            webViewRef?.evaluateJavascript(VERIFY_DOM_SCRAPE_SCRIPT, null)
        }
    }

    val resolvedMixId = state.mixId ?: "dy_verified_${System.currentTimeMillis()}"

    fun ingestPayload(sourceUrl: String, body: String, isDomFallback: Boolean) {
        if (body.isBlank() || body.length < 30) return
        val rawPage = AwemeJsonParser.parseUserPostPage(
            rawJson = body,
            mixId = resolvedMixId,
            fallbackAuthor = detectedAuthor,
            fallbackCover = detectedCover,
        ) ?: return
        val episodes = if (isDomFallback) {
            rawPage.episodes.map { it.copy(videoUrl = null, audioOnlyUrl = null, fallbackMusicUrl = null) }
        } else {
            rawPage.episodes
        }
        if (episodes.isEmpty()) return

        var added = 0
        synchronized(capturedMap) {
            episodes.forEach { ep ->
                val existing = capturedMap[ep.awemeId]
                // Prefer real XHR payload (which has real duration/stream URL) over DOM fallback stub
                if (existing == null || (!isDomFallback && existing.videoUrl.isNullOrBlank())) {
                    capturedMap[ep.awemeId] = ep
                    if (existing == null) added++
                }
            }
        }
        val newTotal = synchronized(capturedMap) { capturedMap.size }
        mainHandler.post {
            if (detectedAuthor.isNullOrBlank() && !rawPage.author.isNullOrBlank() && rawPage.author != "抖音博主") {
                detectedAuthor = rawPage.author
            }
            if (detectedCover.isNullOrBlank() && !rawPage.coverUrl.isNullOrBlank()) {
                detectedCover = rawPage.coverUrl
            }
            capturedCount = newTotal
            if (newTotal > 0) {
                pageHint = "已识别到 $newTotal 个作品（向下滑动可继续加载更多），点下方按钮直接导入"
            }
        }
    }

    fun buildAndSubmitCapturedMix(): Boolean {
        val list = synchronized(capturedMap) { capturedMap.values.toList() }
        if (list.isEmpty()) return false
        val author = detectedAuthor?.ifBlank { null }
            ?: list.firstOrNull()?.author?.takeIf { it.isNotBlank() && it != "未知作者" }
            ?: "抖音博主"
        val mixName = "${author}的作品"
        val cover = detectedCover ?: list.firstOrNull()?.coverUrl
        val total = maxOf(state.totalEpisodes ?: 0, list.size)
        val normalized = list.mapIndexed { idx, ep ->
            ep.copy(
                author = author,
                mixInfo = MixSummary(
                    mixId = resolvedMixId,
                    name = mixName,
                    currentEpisode = idx + 1,
                    totalEpisodes = total,
                    coverUrl = cover,
                ),
            )
        }
        submitted = true
        runCatching { CookieManager.getInstance().flush() }
        onMixCaptured(
            ParsedMix(
                mixId = resolvedMixId,
                name = mixName,
                author = author,
                coverUrl = cover,
                totalEpisodes = total,
                episodes = normalized,
            ),
        )
        return true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (!detectedAuthor.isNullOrBlank()) {
                        "验证并导入「${detectedAuthor}」作品"
                    } else {
                        "完成验证并导入作品"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = pageHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (capturedCount > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                )

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(440.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                loadsImagesAutomatically = true
                                blockNetworkImage = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                if (!state.userAgent.isNullOrBlank()) {
                                    userAgentString = state.userAgent
                                }
                            }

                            val bridge = object {
                                @JavascriptInterface
                                fun onApiPayload(url: String, body: String) {
                                    val lower = url.lowercase()
                                    if (lower.contains("aweme/post") || body.contains("\"aweme_list\"") || body.contains("\"item_list\"")) {
                                        ingestPayload(url, body, isDomFallback = false)
                                    }
                                }

                                @JavascriptInterface
                                fun onDomPayload(body: String) {
                                    ingestPayload("/verify/dom_fallback", body, isDomFallback = true)
                                }
                            }
                            addJavascriptInterface(bridge, VERIFY_BRIDGE_NAME)

                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    view?.evaluateJavascript(VERIFY_HOOK_SCRIPT, null)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    CookieManager.getInstance().flush()
                                    view?.evaluateJavascript(VERIFY_HOOK_SCRIPT, null)
                                    val title = view?.title.orEmpty()
                                    if (capturedCount == 0) {
                                        if (title.contains("验证") || title.contains("Captcha", ignoreCase = true)) {
                                            pageHint = "请完成滑块验证，待下方出现博主作品后即可直接导入"
                                        } else {
                                            pageHint = "页面已加载，正在识别作品列表（可下滑加载更多）…"
                                        }
                                    }
                                    // Probe DOM + _ROUTER_DATA after SPA renders
                                    listOf(1200L, 3200L, 6000L).forEach { delayMs ->
                                        mainHandler.postDelayed({
                                            if (!submitted) {
                                                view?.evaluateJavascript(VERIFY_DOM_SCRAPE_SCRIPT, null)
                                            }
                                        }, delayMs)
                                    }
                                }
                            }
                            loadUrl(state.verifyUrl)
                        }
                    },
                    onRelease = { wv ->
                        runCatching { CookieManager.getInstance().flush() }
                        wv.stopLoading()
                        wv.removeJavascriptInterface(VERIFY_BRIDGE_NAME)
                        wv.loadUrl("about:blank")
                        wv.destroy()
                        webViewRef = null
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            if (submitted) return@Button
                            // Trigger one last live DOM/SSR scrape on the visible WebView, then import directly!
                            val wv = webViewRef
                            if (wv != null) {
                                wv.evaluateJavascript(VERIFY_DOM_SCRAPE_SCRIPT) {
                                    mainHandler.postDelayed({
                                        if (!submitted) {
                                            val ok = buildAndSubmitCapturedMix()
                                            if (!ok) {
                                                pageHint = "尚未识别到作品，请确认已滑完验证且页面已显示作品后再点一次"
                                                // If page left captcha and user explicitly retries, allow fallback retry
                                                val title = wv.title.orEmpty()
                                                if (!title.contains("验证") && !title.contains("Captcha", ignoreCase = true)) {
                                                    runCatching { CookieManager.getInstance().flush() }
                                                    onFallbackRetry()
                                                }
                                            }
                                        }
                                    }, 250L)
                                }
                            } else if (!buildAndSubmitCapturedMix()) {
                                onFallbackRetry()
                            }
                        },
                        modifier = Modifier.weight(1.6f),
                    ) {
                        Text(
                            if (capturedCount > 0) {
                                "导入已识别的 $capturedCount 个作品"
                            } else {
                                "导入当前页面作品"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private const val VERIFY_BRIDGE_NAME = "PillowCastVerifyBridge"

private val VERIFY_HOOK_SCRIPT = """
    (function() {
      if (window.__pcVerifyHooked) return;
      window.__pcVerifyHooked = true;
      function send(url, txt) {
        try {
          if (!txt || txt.length < 30) return;
          var u = String(url || '');
          if (u.indexOf('aweme/post') >= 0 || u.indexOf('/aweme/') >= 0 || u.indexOf('/web/api/') >= 0 ||
              txt.indexOf('"aweme_list"') >= 0 || txt.indexOf('"item_list"') >= 0) {
            window.$VERIFY_BRIDGE_NAME.onApiPayload(u, txt);
          }
        } catch(e) {}
      }
      var origOpen = XMLHttpRequest.prototype.open;
      var origSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.open = function(m, u) { this.__pcU = u; return origOpen.apply(this, arguments); };
      XMLHttpRequest.prototype.send = function() {
        this.addEventListener('load', function() {
          try {
            var t = (this.responseType === '' || this.responseType === 'text') ? this.responseText :
                    (this.responseType === 'json' && this.response ? JSON.stringify(this.response) : '');
            send(this.__pcU || this.responseURL, t);
          } catch(e) {}
        });
        return origSend.apply(this, arguments);
      };
      var origFetch = window.fetch;
      if (origFetch) {
        window.fetch = function(input) {
          var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
          return origFetch.apply(this, arguments).then(function(resp) {
            try { resp.clone().text().then(function(t) { send(resp.url || u, t); }).catch(function(){}); } catch(e) {}
            return resp;
          });
        };
      }
    })();
""".trimIndent()

private val VERIFY_DOM_SCRAPE_SCRIPT = """
    (function() {
      try {
        // 1) Check embedded SSR states (`window._ROUTER_DATA`, `#RENDER_DATA`) first
        if (window._ROUTER_DATA) {
          var raw = JSON.stringify(window._ROUTER_DATA);
          if (raw.indexOf('"aweme_list"') >= 0 || raw.indexOf('"item_list"') >= 0) {
            window.$VERIFY_BRIDGE_NAME.onApiPayload('/verify/router_data', raw);
          }
        }
        var renderEl = document.getElementById('RENDER_DATA');
        if (renderEl && renderEl.textContent) {
          try {
            var decoded = decodeURIComponent(renderEl.textContent);
            if (decoded.indexOf('"aweme_list"') >= 0 || decoded.indexOf('"item_list"') >= 0) {
              window.$VERIFY_BRIDGE_NAME.onApiPayload('/verify/render_data', decoded);
            }
          } catch(e) {}
        }
        // 2) Scrape rendered video cards from DOM (`a[href*="/video/"]`, `[data-aweme-id]`, etc.)
        var seen = {};
        var list = [];
        function addItem(id, title, cover) {
          if (!id || seen[id]) return;
          seen[id] = true;
          list.push({
            aweme_id: id,
            desc: (title || '').replace(/\s+/g, ' ').trim() || ('抖音作品 ' + id),
            create_time: 0,
            author: { nickname: '' },
            video: {
              duration: 0,
              cover: cover ? { url_list: [cover] } : null,
              play_addr: { url_list: ['https://www.douyin.com/video/' + id] }
            }
          });
        }
        var links = document.querySelectorAll('a[href*="/video/"], a[href*="/note/"], [data-aweme-id], [data-e2e*="user-post-item"]');
        for (var i = 0; i < links.length; i++) {
          var el = links[i];
          var id = el.getAttribute('data-aweme-id') || '';
          if (!id) {
            var href = el.getAttribute('href') || (el.querySelector('a') ? (el.querySelector('a').getAttribute('href') || '') : '');
            var m = href.match(/\/(?:share\/)?(?:video|note)\/(\d{15,22})/);
            if (m) id = m[1];
          }
          if (!id) continue;
          var img = el.querySelector('img');
          var alt = img ? (img.getAttribute('alt') || '') : '';
          var cover = img ? (img.getAttribute('src') || img.getAttribute('data-src') || '') : '';
          var txt = alt || el.getAttribute('title') || el.innerText || '';
          addItem(id, txt, cover);
        }
        // 3) Fallback: inspect inline script tags for `"aweme_id":"7..."` entries if DOM cards use click handlers instead of <a href>
        if (list.length === 0) {
          var scripts = document.querySelectorAll('script');
          var idRegex = /"aweme_id"\s*:\s*"(\d{15,22})"/g;
          for (var s = 0; s < scripts.length; s++) {
            var stxt = scripts[s].textContent || '';
            if (stxt.indexOf('aweme_id') < 0) continue;
            var match;
            while ((match = idRegex.exec(stxt)) !== null) {
              addItem(match[1], '', '');
              if (list.length >= 60) break;
            }
            if (list.length >= 60) break;
          }
        }
        if (list.length > 0) {
          var synth = JSON.stringify({ status_code: 0, has_more: 0, max_cursor: 0, aweme_list: list });
          window.$VERIFY_BRIDGE_NAME.onDomPayload(synth);
        }
      } catch (e) {}
    })();
""".trimIndent()

@Composable
private fun MixPickerContent(
    mix: ParsedMix,
    downloadedIds: Set<String>,
    originVideo: ParsedVideo?,
    isFromShare: Boolean,
    onDownloadSingleOrigin: (ParsedVideo) -> Unit,
    onPlayOnlineMix: () -> Unit,
    onEnqueueSelected: (List<ParsedVideo>) -> Unit,
    onDismiss: () -> Unit,
) {
    var showEpisodeSelector by remember { mutableStateOf(false) }
    var selectedIds by remember(mix.mixId) {
        mutableStateOf(
            mix.episodes.filter { it.awemeId !in downloadedIds }.map { it.awemeId }.toSet(),
        )
    }
    var rangeFrom by remember { mutableStateOf("1") }
    var rangeTo by remember(mix.episodes.size) { mutableStateOf(mix.episodes.size.toString()) }

    val remainingEpisodes = mix.episodes.filter { it.awemeId !in downloadedIds }

    // Mix Header
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (!mix.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = mix.coverUrl,
                    contentDescription = mix.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Icon(Icons.Rounded.FolderCopy, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = mix.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val isCreator = PlatformLinkDetector.isCreatorMixId(mix.mixId)
            val unitLabel = if (isCreator) "个作品" else "集"
            val countText = if (isCreator && mix.totalEpisodes > mix.episodes.size) {
                "已加载 ${mix.episodes.size} / 共 ${mix.totalEpisodes} $unitLabel"
            } else {
                "共 ${mix.episodes.size} $unitLabel"
            }
            Text(
                text = "${mix.author} · $countText · 预估约 ${Formatters.formatFileSize(mix.estimatedAudioSizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isCreator && mix.totalEpisodes > mix.episodes.size) {
                Text(
                    text = "注：匿名访问博主主页受平台接口限制，当前仅拉取最新 ${mix.episodes.size} 个作品；如需完整系列建议直接分享合集链接。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (downloadedIds.any { id -> mix.episodes.any { it.awemeId == id } }) {
                val doneCount = mix.episodes.count { it.awemeId in downloadedIds }
                Text(
                    text = "已下载 $doneCount $unitLabel，剩余 ${remainingEpisodes.size} $unitLabel 未下载",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }

    if (!showEpisodeSelector) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onEnqueueSelected(remainingEpisodes.ifEmpty { mix.episodes }) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (remainingEpisodes.size == mix.episodes.size) {
                        "下载整个合集（共 ${mix.episodes.size} 集）"
                    } else {
                        "下载剩余 ${remainingEpisodes.size} 集（自动跳过已下载）"
                    },
                )
            }
            FilledTonalButton(
                onClick = onPlayOnlineMix,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("不下载 · 在线连播（边听边缓存并记进度）")
            }
            FilledTonalButton(
                onClick = { showEpisodeSelector = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Checklist, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("选择集数下载（支持全选 / 反选 / 范围）")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(if (isFromShare) "返回" else "取消")
                }
                if (originVideo != null) {
                    OutlinedButton(
                        onClick = { onDownloadSingleOrigin(originVideo) },
                        modifier = Modifier.weight(1.2f),
                    ) {
                        Text("仅下载本集")
                    }
                }
            }
        }
    } else {
        // Episode picker toolbar: 全选 / 反选 / 范围选择
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        selectedIds = mix.episodes.map { it.awemeId }.toSet()
                    },
                ) { Text("全选") }
                TextButton(
                    onClick = {
                        val all = mix.episodes.map { it.awemeId }.toSet()
                        selectedIds = all - selectedIds
                    },
                ) { Text("反选") }
            }
            Text(
                "已选 ${selectedIds.size} 集",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // Range selection row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = rangeFrom,
                onValueChange = { rangeFrom = it.filter(Char::isDigit).take(4) },
                label = { Text("起始集") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Text("至")
            OutlinedTextField(
                value = rangeTo,
                onValueChange = { rangeTo = it.filter(Char::isDigit).take(4) },
                label = { Text("结束集") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = {
                    val start = (rangeFrom.toIntOrNull() ?: 1).coerceIn(1, mix.episodes.size)
                    val end = (rangeTo.toIntOrNull() ?: mix.episodes.size).coerceIn(start, mix.episodes.size)
                    selectedIds = mix.episodes.subList(start - 1, end).map { it.awemeId }.toSet()
                },
            ) {
                Text("应用范围")
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(mix.episodes, key = { _, ep -> ep.awemeId }) { idx, ep ->
                val isDownloaded = ep.awemeId in downloadedIds
                val checked = ep.awemeId in selectedIds
                val epNum = ep.mixInfo?.currentEpisode ?: (idx + 1)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            selectedIds = if (checked) selectedIds - ep.awemeId else selectedIds + ep.awemeId
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = {
                            selectedIds = if (it) selectedIds + ep.awemeId else selectedIds - ep.awemeId
                        },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "第 $epNum 集 · ${ep.title}",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ep.durationMs > 0L) {
                                Text(
                                    Formatters.formatDuration(ep.durationMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isDownloaded) {
                                Text(
                                    "已下载",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = { showEpisodeSelector = false },
                modifier = Modifier.weight(1f),
            ) {
                Text("返回")
            }
            Button(
                enabled = selectedIds.isNotEmpty(),
                onClick = {
                    val chosen = mix.episodes.filter { it.awemeId in selectedIds }
                    onEnqueueSelected(chosen)
                },
                modifier = Modifier.weight(1.5f),
            ) {
                Text("下载所选 (${selectedIds.size} 集)")
            }
        }
    }
}

@Composable
private fun VideoPreviewCard(video: ParsedVideo) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (!video.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = video.coverUrl,
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = video.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(video.author)
                    if (video.durationMs > 0L) {
                        append(" · ")
                        append(Formatters.formatDuration(video.durationMs))
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InfoBanner(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

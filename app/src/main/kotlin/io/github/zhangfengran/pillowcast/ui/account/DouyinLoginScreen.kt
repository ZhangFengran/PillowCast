/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.account

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.zhangfengran.pillowcast.parser.DouyinAuthValidator
import kotlinx.coroutines.delay

private const val DOUYIN_QR_LOGIN_URL = "https://www.douyin.com/"
private const val DESKTOP_LOGIN_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/**
 * Optional Douyin QR-only login flow (PRD §4.8.3):
 * 1. Mandatory risk acknowledgement & explicit consent (recommends alt account).
 * 2. Visible WebView loading Douyin web login page for QR scan; automatically extracts
 *    cookies on login, encrypts via Android Keystore, and immediately closes WebView.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DouyinLoginScreen(
    onBack: () -> Unit,
    viewModel: DouyinAccountViewModel = hiltViewModel(),
) {
    var consented by rememberSaveable { mutableStateOf(false) }
    var showWebView by rememberSaveable { mutableStateOf(false) }
    var capturedOnce by remember { mutableStateOf(false) }
    val isChecking by viewModel.isChecking.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(if (showWebView) "抖音扫码登录" else "登录风险提示", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
            actions = {
                if (showWebView && !capturedOnce) {
                    TextButton(
                        onClick = {
                            val merged = collectDouyinCookies()
                            if (DouyinAuthValidator.hasAuthToken(merged)) {
                                capturedOnce = true
                                viewModel.saveCapturedCookie(merged, onSuccess = onBack)
                            }
                        },
                    ) {
                        Text("检测登录态")
                    }
                }
            },
        )

        if (!showWebView) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(26.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "登录前请务必阅读",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = "登录完全可选，不登录同样可以正常解析、下载和在线听单视频与大部分公开合集。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "1. 用途说明：登录仅用于提高合集完整列表获取成功率，以及后续 App 内搜索。\n" +
                                "2. 风控风险：频繁批量请求可能触发验证码、临时限制或账号风控，强烈建议使用小号登录。\n" +
                                "3. 隐私与安全：仅支持扫码登录（绝不要求输入密码）；Cookie 仅通过 Android Keystore 加密保存在本机，不上传、不写日志、不包含在导出数据中，随时可一键清除。\n" +
                                "4. 请求保护：单视频解析不会携带登录态；登录态请求强制串行并随机间隔 1～3 秒，遇风控自动停止。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { consented = !consented }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = consented, onCheckedChange = { consented = it })
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "我已知晓登录用途及账号风控风险，同意仅在本机加密保存 Cookie。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                Button(
                    onClick = { showWebView = true },
                    enabled = consented,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("同意并前往扫码登录")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "代码 GPL-3.0 开源可审查 · Android Keystore AES-256 加密",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            // QR Login WebView phase
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "请在下方页面点「登录」切至扫码登录（可截屏后用抖音 App 扫一扫相册，或用另一台手机扫码）。登录成功后会自动加密保存并关闭页面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            // Poll CookieManager while visible to detect QR login completion
            LaunchedEffect(showWebView, capturedOnce) {
                while (showWebView && !capturedOnce) {
                    delay(1200L)
                    val merged = collectDouyinCookies()
                    if (DouyinAuthValidator.hasAuthToken(merged)) {
                        capturedOnce = true
                        viewModel.saveCapturedCookie(merged, onSuccess = onBack)
                    }
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                if (isChecking) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("检测到登录成功，正在加密保存 Cookie…")
                    }
                } else {
                    DouyinQrWebView(
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DouyinQrWebView(modifier: Modifier = Modifier) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = DESKTOP_LOGIN_UA
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    builtInZoomControls = true
                    displayZoomControls = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }
                }
                loadUrl(DOUYIN_QR_LOGIN_URL)
                webViewRef = this
            }
        },
    )
}

private fun collectDouyinCookies(): String {
    val cm = CookieManager.getInstance()
    val map = linkedMapOf<String, String>()
    listOf("https://www.douyin.com", "https://www.iesdouyin.com", "https://sso.douyin.com").forEach { domain ->
        cm.getCookie(domain).orEmpty().split(";").forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                map[trimmed.substring(0, eq)] = trimmed.substring(eq + 1)
            }
        }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

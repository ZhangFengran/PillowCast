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

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.datastore.SecureBilibiliCookieStorage
import io.github.zhangfengran.pillowcast.core.media.auth.BilibiliSessionKeepAliveManager
import io.github.zhangfengran.pillowcast.core.model.BilibiliAccountProfile
import io.github.zhangfengran.pillowcast.parser.BilibiliAuthManager
import io.github.zhangfengran.pillowcast.parser.BilibiliQrPollState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class BilibiliLoginUiState(
    val qrUrl: String? = null,
    val qrBitmap: Bitmap? = null,
    val isLoadingQr: Boolean = false,
    val qrStatusText: String = "正在生成 B 站登录二维码…",
    val statusMessage: String? = null,
    val isBusy: Boolean = false,
)

@HiltViewModel
class BilibiliAccountViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val cookieStorage: SecureBilibiliCookieStorage,
    private val authManager: BilibiliAuthManager,
    private val keepAliveManager: BilibiliSessionKeepAliveManager,
) : ViewModel() {

    val profile: StateFlow<BilibiliAccountProfile> = cookieStorage.profile

    private val _uiState = MutableStateFlow(BilibiliLoginUiState())
    val uiState: StateFlow<BilibiliLoginUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null

    fun startQrLogin() {
        if (profile.value.isLoggedIn) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingQr = true, qrStatusText = "正在获取 B 站登录二维码…", statusMessage = null) }
            val qr = runCatching { authManager.generateQrCode() }.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        isLoadingQr = false,
                        qrStatusText = err.message ?: "获取二维码失败，请点击刷新重试",
                    )
                }
                return@launch
            }
            val bmp = withContext(Dispatchers.Default) { generateQrBitmap(qr.url, 560) }
            _uiState.update {
                it.copy(
                    qrUrl = qr.url,
                    qrBitmap = bmp,
                    isLoadingQr = false,
                    qrStatusText = "请使用手机 B 站扫码（或点下方打开 B 站授权 / 保存二维码后相册扫码）",
                )
            }

            while (isActive && !profile.value.isLoggedIn) {
                delay(2_000L)
                when (val poll = authManager.pollQrCode(qr.qrcodeKey)) {
                    is BilibiliQrPollState.WaitingForScan -> Unit
                    is BilibiliQrPollState.ScannedWaitingConfirm -> {
                        _uiState.update { it.copy(qrStatusText = "已扫码，请在 B 站 App 中点击「确认登录」…") }
                    }
                    is BilibiliQrPollState.Expired -> {
                        _uiState.update { it.copy(qrStatusText = "二维码已过期，正在自动刷新…") }
                        startQrLogin()
                        return@launch
                    }
                    is BilibiliQrPollState.Success -> {
                        completeLogin(
                            cookieHeader = poll.cookieHeader,
                            refreshToken = poll.refreshToken,
                        )
                        return@launch
                    }
                    is BilibiliQrPollState.Error -> {
                        _uiState.update { it.copy(qrStatusText = poll.message) }
                    }
                }
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    fun onWebViewLoginCookiesCaptured(cookieHeader: String, refreshToken: String) {
        if (!BilibiliAuthManager.hasAuthCookies(cookieHeader) || profile.value.isLoggedIn) return
        stopPolling()
        viewModelScope.launch {
            completeLogin(cookieHeader = cookieHeader, refreshToken = refreshToken)
        }
    }

    private suspend fun completeLogin(cookieHeader: String, refreshToken: String) {
        _uiState.update { it.copy(isBusy = true, statusMessage = "正在校验 B 站账号信息…") }
        val validated = authManager.validateSession(cookieHeader)
        if (!validated.isLoggedIn) {
            _uiState.update { it.copy(isBusy = false, statusMessage = "登录凭证校验未通过，请重试") }
            return
        }
        cookieStorage.saveSession(
            cookieHeader = cookieHeader,
            refreshToken = refreshToken,
            userId = validated.userId,
            nickname = validated.nickname,
            avatarUrl = validated.avatarUrl,
        )
        keepAliveManager.syncToWebViewCookieManager(cookieHeader)
        keepAliveManager.syncPeriodicKeepAlive(enabled = true)
        _uiState.update {
            it.copy(
                isBusy = false,
                statusMessage = "已成功登录「${validated.nickname}」，自动保活续期已开启",
            )
        }
    }

    fun saveQrToGallery() {
        val bmp = _uiState.value.qrBitmap ?: return
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "pillowcast_bili_qr_${System.currentTimeMillis()}.png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PillowCast")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@runCatching false
                    resolver.openOutputStream(uri)?.use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }
                    true
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(
                    statusMessage = if (saved) {
                        "二维码已保存到相册（Pictures/PillowCast），请打开 B 站「扫一扫 → 相册」识别"
                    } else {
                        "保存二维码失败，可直接使用下方「本机网页登录」"
                    },
                )
            }
        }
    }

    fun checkAndRefreshSession() {
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = "正在检测 B 站登录态并尝试续期…") }
            val report = keepAliveManager.ensureSessionFresh(forceCheck = true)
            _uiState.update { it.copy(isBusy = false, statusMessage = report.message) }
        }
    }

    fun logout() {
        stopPolling()
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            keepAliveManager.syncPeriodicKeepAlive(enabled = false)
            cookieStorage.clearSession()
            keepAliveManager.clearWebViewBilibiliAuthCookies()
            _uiState.update {
                BilibiliLoginUiState(
                    statusMessage = "已退出 B 站登录并彻底清除本地加密凭证",
                )
            }
            startQrLogin()
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopPolling()
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }.getOrNull()
}

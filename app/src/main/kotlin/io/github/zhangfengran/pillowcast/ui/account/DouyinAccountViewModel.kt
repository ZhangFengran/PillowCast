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

import android.webkit.CookieManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.datastore.SecureCookieStorage
import io.github.zhangfengran.pillowcast.core.model.DouyinAccountProfile
import io.github.zhangfengran.pillowcast.parser.CookieValidationResult
import io.github.zhangfengran.pillowcast.parser.DouyinAuthValidator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DouyinAccountViewModel @Inject constructor(
    private val secureCookieStorage: SecureCookieStorage,
    private val authValidator: DouyinAuthValidator,
) : ViewModel() {

    val profile: StateFlow<DouyinAccountProfile> = secureCookieStorage.profile

    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun saveCapturedCookie(cookieHeader: String, onSuccess: () -> Unit) {
        viewModelScope.launch {
            _isChecking.value = true
            _statusMessage.value = "正在加密保存登录态并获取昵称…"
            val validation = authValidator.validate(cookieHeader)
            val nickname = (validation as? CookieValidationResult.Valid)?.nickname ?: "抖音用户"
            val avatar = (validation as? CookieValidationResult.Valid)?.avatarUrl
            secureCookieStorage.saveSession(
                cookieHeader = cookieHeader,
                nickname = nickname,
                avatarUrl = avatar,
            )
            _isChecking.value = false
            _statusMessage.value = "登录成功（$nickname），Cookie 已通过 Android Keystore 加密保存在本机"
            onSuccess()
        }
    }

    fun validateCurrentCookie() {
        viewModelScope.launch {
            _isChecking.value = true
            _statusMessage.value = "正在检测 Cookie 有效性…"
            val cookie = secureCookieStorage.getCookieHeader()
            if (cookie.isNullOrBlank()) {
                _isChecking.value = false
                _statusMessage.value = "当前未登录"
                return@launch
            }
            when (val result = authValidator.validate(cookie)) {
                is CookieValidationResult.Valid -> {
                    secureCookieStorage.updateProfile(result.nickname, result.avatarUrl)
                    _statusMessage.value = "Cookie 有效（当前账号：${result.nickname}）"
                }
                is CookieValidationResult.Expired -> {
                    _statusMessage.value = result.reason
                }
                is CookieValidationResult.Error -> {
                    _statusMessage.value = result.message
                }
            }
            _isChecking.value = false
        }
    }

    fun logout() {
        viewModelScope.launch {
            secureCookieStorage.clearSession()
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
            }
            _statusMessage.value = "已退出登录并彻底清除本机加密 Cookie"
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}

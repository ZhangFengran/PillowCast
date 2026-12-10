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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

sealed interface CookieValidationResult {
    data class Valid(val nickname: String, val avatarUrl: String?) : CookieValidationResult
    data class Expired(val reason: String = "登录 Cookie 已失效，请重新扫码登录") : CookieValidationResult
    data class Error(val message: String) : CookieValidationResult
}

/**
 * Verifies whether a stored Douyin login cookie is still valid and fetches basic profile
 * display info (nickname/avatar). Never logs or caches cookies.
 */
class DouyinAuthValidator(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    suspend fun validate(cookieHeader: String): CookieValidationResult = withContext(Dispatchers.IO) {
        if (cookieHeader.isBlank() || !hasAuthToken(cookieHeader)) {
            return@withContext CookieValidationResult.Expired("未检测到有效登录凭证")
        }

        val request = Request.Builder()
            .url("https://www.douyin.com/aweme/v1/web/user/profile/self/?device_platform=webapp&aid=6383")
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Referer", "https://www.douyin.com/")
            .header("Cookie", cookieHeader)
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    return@withContext CookieValidationResult.Expired()
                }
                if (!response.isSuccessful) {
                    return@withContext CookieValidationResult.Error("检测失败：HTTP ${response.code}")
                }
                val body = response.body.string()
                val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                    ?: return@withContext CookieValidationResult.Expired("返回格式异常，登录态可能已失效")

                val userObj = root["user"]?.asObjectOrNull()
                    ?: root["data"]?.asObjectOrNull()?.get("user")?.asObjectOrNull()
                val nickname = userObj?.stringField("nickname").orEmpty().trim()
                val avatar = userObj?.get("avatar_thumb")?.asObjectOrNull()?.firstUrl()
                    ?: userObj?.get("avatar_medium")?.asObjectOrNull()?.firstUrl()

                if (nickname.isNotBlank()) {
                    CookieValidationResult.Valid(nickname = nickname, avatarUrl = avatar)
                } else {
                    // Fallback check via passport account info
                    validateViaPassport(cookieHeader)
                }
            }
        } catch (e: IOException) {
            CookieValidationResult.Error("网络连接失败，请稍后重试")
        }
    }

    private fun validateViaPassport(cookieHeader: String): CookieValidationResult {
        val req = Request.Builder()
            .url("https://sso.douyin.com/passport/web/account/info/")
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Referer", "https://www.douyin.com/")
            .header("Cookie", cookieHeader)
            .get()
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching CookieValidationResult.Expired()
                val root = json.parseToJsonElement(resp.body.string()).jsonObject
                val data = root["data"]?.asObjectOrNull()
                val name = data?.stringField("screen_name")?.ifBlank { null }
                    ?: data?.stringField("name")?.ifBlank { null }
                val avatar = data?.stringField("avatar_url")
                if (!name.isNullOrBlank()) {
                    CookieValidationResult.Valid(nickname = name, avatarUrl = avatar)
                } else {
                    CookieValidationResult.Expired()
                }
            }
        }.getOrElse {
            CookieValidationResult.Expired()
        }
    }

    companion object {
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun hasAuthToken(cookieHeader: String): Boolean {
            val lower = cookieHeader.lowercase()
            return lower.contains("sessionid=") ||
                lower.contains("sessionid_ss=") ||
                lower.contains("sid_tt=")
        }
    }
}

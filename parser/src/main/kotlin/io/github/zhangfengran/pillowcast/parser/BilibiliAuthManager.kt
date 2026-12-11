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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

data class BilibiliQrCode(
    val url: String,
    val qrcodeKey: String,
)

sealed interface BilibiliQrPollState {
    data object WaitingForScan : BilibiliQrPollState
    data object ScannedWaitingConfirm : BilibiliQrPollState
    data object Expired : BilibiliQrPollState
    data class Success(
        val cookieHeader: String,
        val refreshToken: String,
    ) : BilibiliQrPollState

    data class Error(val message: String) : BilibiliQrPollState
}

data class BilibiliValidatedProfile(
    val isLoggedIn: Boolean,
    val userId: Long = 0L,
    val nickname: String = "",
    val avatarUrl: String? = null,
)

sealed interface BilibiliRefreshOutcome {
    data object StillValid : BilibiliRefreshOutcome
    data class Refreshed(
        val cookieHeader: String,
        val refreshToken: String,
    ) : BilibiliRefreshOutcome

    data object MissingRefreshToken : BilibiliRefreshOutcome
    data object SessionExpired : BilibiliRefreshOutcome
    data class TransientError(val message: String) : BilibiliRefreshOutcome
}

/**
 * Handles official Bilibili Web QR login, session validation, and long-lived cookie auto-refresh
 * (RSA-OAEP `correspondPath` + `cookie/refresh` + `confirm/refresh`) so users stay logged in
 * across months without frequent re-authentication.
 *
 * Security: cookies and `refresh_token` are never logged or transmitted to any third-party host.
 */
class BilibiliAuthManager(
    private val httpClient: OkHttpClient,
    private val passportBaseUrl: String = DEFAULT_PASSPORT_BASE_URL,
    private val apiBaseUrl: String = BilibiliParser.DEFAULT_API_BASE_URL,
    private val webBaseUrl: String = BilibiliParser.DEFAULT_WEB_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun generateQrCode(): BilibiliQrCode = withContext(Dispatchers.IO) {
        val url = "${passportBaseUrl.trimEnd('/')}/x/passport-login/web/qrcode/generate"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", "https://passport.bilibili.com/login")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw NetworkParseException("获取 B 站登录二维码失败（HTTP ${resp.code}）")
            }
            val body = resp.body.string()
            val root = json.parseToJsonElement(body).asObjectOrNull()
                ?: throw NetworkParseException("二维码接口返回异常")
            val code = root["code"]?.asIntOrNull() ?: -1
            if (code != 0) {
                throw NetworkParseException("获取二维码失败：${root.stringField("message") ?: "code=$code"}")
            }
            val data = root["data"]?.asObjectOrNull()
                ?: throw NetworkParseException("二维码数据为空")
            val qrUrl = data.stringField("url")?.trim().orEmpty()
            val key = data.stringField("qrcode_key")?.trim().orEmpty()
            if (qrUrl.isBlank() || key.isBlank()) {
                throw NetworkParseException("二维码参数缺失")
            }
            BilibiliQrCode(url = qrUrl, qrcodeKey = key)
        }
    }

    suspend fun pollQrCode(qrcodeKey: String): BilibiliQrPollState = withContext(Dispatchers.IO) {
        val url = "${passportBaseUrl.trimEnd('/')}/x/passport-login/web/qrcode/poll?qrcode_key=$qrcodeKey"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", "https://passport.bilibili.com/login")
            .get()
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use BilibiliQrPollState.Error("轮询登录状态失败（HTTP ${resp.code}）")
                }
                val setCookies = resp.headers("Set-Cookie")
                val body = resp.body.string()
                val root = json.parseToJsonElement(body).asObjectOrNull()
                    ?: return@use BilibiliQrPollState.Error("登录状态返回格式异常")
                val data = root["data"]?.asObjectOrNull()
                    ?: return@use BilibiliQrPollState.Error("登录状态数据为空")
                val statusCode = data["code"]?.asIntOrNull() ?: -1
                when (statusCode) {
                    0 -> {
                        val refreshToken = data.stringField("refresh_token").orEmpty().trim()
                        val merged = mergeSetCookies("", setCookies)
                        val fromUrl = extractCookiesFromRedirectUrl(data.stringField("url"))
                        val finalCookie = mergeCookieHeaders(fromUrl, merged)
                        if (!hasAuthCookies(finalCookie)) {
                            BilibiliQrPollState.Error("登录成功但未收到有效登录凭证，请重试")
                        } else {
                            BilibiliQrPollState.Success(
                                cookieHeader = finalCookie,
                                refreshToken = refreshToken,
                            )
                        }
                    }
                    86101 -> BilibiliQrPollState.WaitingForScan
                    86090 -> BilibiliQrPollState.ScannedWaitingConfirm
                    86038 -> BilibiliQrPollState.Expired
                    else -> BilibiliQrPollState.Error(data.stringField("message") ?: "扫码状态异常（$statusCode）")
                }
            }
        }.getOrElse { err ->
            BilibiliQrPollState.Error("网络异常：${err.message ?: "请检查网络"}")
        }
    }

    suspend fun validateSession(cookieHeader: String): BilibiliValidatedProfile = withContext(Dispatchers.IO) {
        if (!hasAuthCookies(cookieHeader)) {
            return@withContext BilibiliValidatedProfile(isLoggedIn = false)
        }
        val url = "${apiBaseUrl.trimEnd('/')}/x/web-interface/nav"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
            .header("Cookie", cookieHeader)
            .get()
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use BilibiliValidatedProfile(isLoggedIn = false)
                val body = resp.body.string()
                val root = json.parseToJsonElement(body).asObjectOrNull()
                    ?: return@use BilibiliValidatedProfile(isLoggedIn = false)
                val data = root["data"]?.asObjectOrNull()
                    ?: return@use BilibiliValidatedProfile(isLoggedIn = false)
                val isLogin = data["isLogin"]?.asBooleanOrNull() ?: false
                if (!isLogin) {
                    BilibiliValidatedProfile(isLoggedIn = false)
                } else {
                    BilibiliValidatedProfile(
                        isLoggedIn = true,
                        userId = data["mid"]?.asLongOrNull() ?: 0L,
                        nickname = data.stringField("uname")?.trim().orEmpty().ifBlank { "B站用户" },
                        avatarUrl = BilibiliJsonParser.normalizeImageUrl(data.stringField("face")),
                    )
                }
            }
        }.getOrDefault(BilibiliValidatedProfile(isLoggedIn = false))
    }

    /**
     * Checks Bilibili's official `/cookie/info` endpoint to keep the session warm and rotates
     * `SESSDATA` + `refresh_token` automatically whenever Bilibili requests a refresh.
     */
    suspend fun checkAndRefreshCookie(
        cookieHeader: String,
        refreshToken: String?,
    ): BilibiliRefreshOutcome = withContext(Dispatchers.IO) {
        if (!hasAuthCookies(cookieHeader)) {
            return@withContext BilibiliRefreshOutcome.SessionExpired
        }
        val csrf = extractCookieValue(cookieHeader, "bili_jct").orEmpty()
        val infoUrl = "${passportBaseUrl.trimEnd('/')}/x/passport-login/web/cookie/info" +
            if (csrf.isNotBlank()) "?csrf=$csrf" else ""

        val infoReq = Request.Builder()
            .url(infoUrl)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
            .header("Cookie", cookieHeader)
            .get()
            .build()

        val (needsRefresh, timestamp) = runCatching {
            httpClient.newCall(infoReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext BilibiliRefreshOutcome.TransientError("HTTP ${resp.code}")
                }
                val root = json.parseToJsonElement(resp.body.string()).asObjectOrNull()
                    ?: return@withContext BilibiliRefreshOutcome.TransientError("响应格式异常")
                val code = root["code"]?.asIntOrNull() ?: -1
                if (code == -101) {
                    return@withContext BilibiliRefreshOutcome.SessionExpired
                }
                if (code != 0) {
                    return@withContext BilibiliRefreshOutcome.TransientError("code=$code")
                }
                val data = root["data"]?.asObjectOrNull()
                    ?: return@withContext BilibiliRefreshOutcome.StillValid
                val refresh = data["refresh"]?.asBooleanOrNull() ?: false
                val ts = data["timestamp"]?.asLongOrNull() ?: System.currentTimeMillis()
                refresh to ts
            }
        }.getOrElse { err ->
            return@withContext BilibiliRefreshOutcome.TransientError(err.message ?: "网络异常")
        }

        if (!needsRefresh) {
            return@withContext BilibiliRefreshOutcome.StillValid
        }

        val currentRefreshToken = refreshToken?.trim().orEmpty()
        if (currentRefreshToken.isBlank() || csrf.isBlank()) {
            return@withContext BilibiliRefreshOutcome.MissingRefreshToken
        }

        // Step 2: Compute RSA-OAEP correspondPath and fetch `refresh_csrf`
        val correspondPath = runCatching { computeCorrespondPath(timestamp) }.getOrElse { err ->
            return@withContext BilibiliRefreshOutcome.TransientError("加密计算失败：${err.message}")
        }
        val correspondUrl = "${webBaseUrl.trimEnd('/')}/correspond/1/$correspondPath"
        val correspondReq = Request.Builder()
            .url(correspondUrl)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
            .header("Cookie", cookieHeader)
            .get()
            .build()

        val refreshCsrf = runCatching {
            httpClient.newCall(correspondReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                extractRefreshCsrfFromHtml(resp.body.string())
            }
        }.getOrNull()
            ?: return@withContext BilibiliRefreshOutcome.TransientError("未能获取 refresh_csrf")

        // Step 3: POST /x/passport-login/web/cookie/refresh
        val refreshUrl = "${passportBaseUrl.trimEnd('/')}/x/passport-login/web/cookie/refresh"
        val refreshForm = FormBody.Builder()
            .add("csrf", csrf)
            .add("refresh_csrf", refreshCsrf)
            .add("source", "main_web")
            .add("refresh_token", currentRefreshToken)
            .build()
        val refreshReq = Request.Builder()
            .url(refreshUrl)
            .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
            .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
            .header("Cookie", cookieHeader)
            .post(refreshForm)
            .build()

        val (newCookieHeader, newRefreshToken) = runCatching {
            httpClient.newCall(refreshReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext BilibiliRefreshOutcome.TransientError("续期请求 HTTP ${resp.code}")
                }
                val setCookies = resp.headers("Set-Cookie")
                val root = json.parseToJsonElement(resp.body.string()).asObjectOrNull()
                    ?: return@withContext BilibiliRefreshOutcome.TransientError("续期响应格式异常")
                val code = root["code"]?.asIntOrNull() ?: -1
                if (code == -101) {
                    return@withContext BilibiliRefreshOutcome.SessionExpired
                }
                if (code != 0) {
                    return@withContext BilibiliRefreshOutcome.TransientError("续期失败 code=$code")
                }
                val nextToken = root["data"]?.asObjectOrNull()?.stringField("refresh_token")?.trim().orEmpty()
                val updatedCookies = mergeSetCookies(cookieHeader, setCookies)
                updatedCookies to nextToken.ifBlank { currentRefreshToken }
            }
        }.getOrElse { err ->
            return@withContext BilibiliRefreshOutcome.TransientError(err.message ?: "续期网络异常")
        }

        // Step 4: Confirm refresh with the NEW csrf and OLD refresh_token
        val newCsrf = extractCookieValue(newCookieHeader, "bili_jct").orEmpty().ifBlank { csrf }
        runCatching {
            val confirmUrl = "${passportBaseUrl.trimEnd('/')}/x/passport-login/web/confirm/refresh"
            val confirmForm = FormBody.Builder()
                .add("csrf", newCsrf)
                .add("refresh_token", currentRefreshToken)
                .build()
            val confirmReq = Request.Builder()
                .url(confirmUrl)
                .header("User-Agent", BilibiliJsonParser.DESKTOP_USER_AGENT)
                .header("Referer", BilibiliJsonParser.BILIBILI_REFERER)
                .header("Cookie", newCookieHeader)
                .post(confirmForm)
                .build()
            httpClient.newCall(confirmReq).execute().close()
        }

        BilibiliRefreshOutcome.Refreshed(
            cookieHeader = newCookieHeader,
            refreshToken = newRefreshToken,
        )
    }

    companion object {
        const val DEFAULT_PASSPORT_BASE_URL = "https://passport.bilibili.com"

        /**
         * Official Bilibili Web Cookie Refresh RSA-1024 public key (X.509 SPKI).
         * Used exclusively to encrypt `"refresh_<timestamp>"` for `/correspond/1/<hex>`.
         */
        private const val REAL_BILIBILI_RSA_KEY_B64 =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDLgd2OAkcGVtoE3ThUREbio0Eg" +
                "Uc/prcajMKXvkCKFCWhJYJcLkcM2DKKcSeFpD/j6Boy538YXnR6VhcuUJOhH2x71" +
                "nzPjfdTcqMz7djHum0qSZA0AyCBDABUqCrfNgCiJ00Ra7GmRj+YCK1NJEuewlb40" +
                "JNrRuoEUXpabUzGB8QIDAQAB"

        private val REFRESH_CSRF_REGEX = Regex("""<div\s+id=["']1-name["'][^>]*>([^<]+)</div>""", RegexOption.IGNORE_CASE)

        fun hasAuthCookies(cookieHeader: String?): Boolean {
            if (cookieHeader.isNullOrBlank()) return false
            val sessdata = extractCookieValue(cookieHeader, "SESSDATA")
            return !sessdata.isNullOrBlank()
        }

        fun extractCookieValue(cookieHeader: String, name: String): String? {
            cookieHeader.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0 && trimmed.substring(0, eq).trim().equals(name, ignoreCase = false)) {
                    return trimmed.substring(eq + 1).trim().takeIf { it.isNotBlank() }
                }
            }
            return null
        }

        fun mergeSetCookies(existingHeader: String, setCookies: List<String>): String {
            val map = linkedMapOf<String, String>()
            parseIntoMap(existingHeader, map)
            setCookies.forEach { raw ->
                val pair = raw.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq).trim()
                    val v = pair.substring(eq + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) {
                        map[k] = v
                    }
                }
            }
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun mergeCookieHeaders(baseHeader: String, overrideHeader: String): String {
            val map = linkedMapOf<String, String>()
            parseIntoMap(baseHeader, map)
            parseIntoMap(overrideHeader, map)
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        internal fun extractCookiesFromRedirectUrl(url: String?): String {
            if (url.isNullOrBlank()) return ""
            val query = url.substringAfter('?', "")
            if (query.isBlank()) return ""
            val wanted = setOf("DedeUserID", "DedeUserID__ckMd5", "SESSDATA", "bili_jct", "sid")
            val map = linkedMapOf<String, String>()
            query.split('&').forEach { kv ->
                val eq = kv.indexOf('=')
                if (eq > 0) {
                    val k = kv.substring(0, eq)
                    if (k in wanted) {
                        val v = runCatching { java.net.URLDecoder.decode(kv.substring(eq + 1), "UTF-8") }
                            .getOrDefault(kv.substring(eq + 1))
                        if (v.isNotBlank()) map[k] = v
                    }
                }
            }
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        internal fun extractRefreshCsrfFromHtml(html: String): String? =
            REFRESH_CSRF_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }

        /**
         * Encrypts `"refresh_$timestampMs"` with Bilibili's official RSA-OAEP (SHA-256) public key
         * and returns lowercase hex string used for `/correspond/1/{correspondPath}`.
         */
        internal fun computeCorrespondPath(timestampMs: Long, publicKeyPemBase64: String = REAL_BILIBILI_RSA_KEY_B64): String {
            val keyBytes = Base64.getDecoder().decode(publicKeyPemBase64)
            val keySpec = X509EncodedKeySpec(keyBytes)
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(keySpec)
            val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
            val oaepParams = OAEPParameterSpec(
                "SHA-256",
                "MGF1",
                MGF1ParameterSpec.SHA256,
                PSource.PSpecified.DEFAULT,
            )
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepParams)
            val encrypted = cipher.doFinal("refresh_$timestampMs".toByteArray(Charsets.UTF_8))
            return encrypted.joinToString("") { "%02x".format(it) }
        }

        private fun parseIntoMap(header: String, target: MutableMap<String, String>) {
            header.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val k = trimmed.substring(0, eq).trim()
                    val v = trimmed.substring(eq + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) {
                        target[k] = v
                    }
                }
            }
        }
    }
}

internal fun JsonElement.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

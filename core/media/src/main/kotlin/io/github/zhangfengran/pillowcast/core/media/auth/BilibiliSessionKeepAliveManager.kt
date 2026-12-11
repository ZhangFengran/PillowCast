/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.auth

import android.content.Context
import android.webkit.CookieManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.zhangfengran.pillowcast.core.datastore.SecureBilibiliCookieStorage
import io.github.zhangfengran.pillowcast.parser.BilibiliAuthManager
import io.github.zhangfengran.pillowcast.parser.BilibiliRefreshOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class KeepAliveCheckReport(
    val isLoggedIn: Boolean,
    val refreshed: Boolean,
    val message: String,
)

/**
 * Keeps the user's optional Bilibili login session alive across months by:
 * 1. Syncing encrypted Keystore cookies into Android WebView's [CookieManager] on startup/login/refresh
 * 2. Running a periodic 24-hour WorkManager task (`BilibiliSessionKeepAliveWorker`) that checks
 *    `/x/passport-login/web/cookie/info` and automatically executes official RSA-OAEP cookie rotation
 *    whenever Bilibili requests a refresh.
 */
@Singleton
class BilibiliSessionKeepAliveManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val cookieStorage: SecureBilibiliCookieStorage,
    private val authManager: BilibiliAuthManager,
) {
    /**
     * Checks session health and refreshes cookies when Bilibili requests rotation.
     * When [forceCheck] is false, skips network calls if validated within the last 12 hours.
     */
    suspend fun ensureSessionFresh(forceCheck: Boolean = false): KeepAliveCheckReport {
        val session = cookieStorage.getSession()
            ?: return KeepAliveCheckReport(isLoggedIn = false, refreshed = false, message = "未登录 B 站账号")

        // Always keep WebView CookieManager aligned with Keystore cookies
        syncToWebViewCookieManager(session.cookieHeader)

        val now = System.currentTimeMillis()
        if (!forceCheck && session.lastValidatedAtMs > 0L && (now - session.lastValidatedAtMs) < MIN_CHECK_INTERVAL_MS) {
            return KeepAliveCheckReport(isLoggedIn = true, refreshed = false, message = "登录态近期已校验有效")
        }

        return when (val outcome = authManager.checkAndRefreshCookie(session.cookieHeader, session.refreshToken)) {
            is BilibiliRefreshOutcome.StillValid -> {
                val nav = authManager.validateSession(session.cookieHeader)
                if (nav.isLoggedIn) {
                    cookieStorage.markValidated(nav.nickname, nav.avatarUrl, nav.userId)
                    KeepAliveCheckReport(isLoggedIn = true, refreshed = false, message = "登录态有效，已自动保活")
                } else {
                    KeepAliveCheckReport(isLoggedIn = false, refreshed = false, message = "B 站登录态已失效，请重新登录")
                }
            }

            is BilibiliRefreshOutcome.Refreshed -> {
                cookieStorage.updateTokens(outcome.cookieHeader, outcome.refreshToken)
                syncToWebViewCookieManager(outcome.cookieHeader)
                KeepAliveCheckReport(isLoggedIn = true, refreshed = true, message = "已自动续期 B 站登录凭证")
            }

            is BilibiliRefreshOutcome.MissingRefreshToken -> {
                val nav = authManager.validateSession(session.cookieHeader)
                if (nav.isLoggedIn) {
                    cookieStorage.markValidated(nav.nickname, nav.avatarUrl, nav.userId)
                    KeepAliveCheckReport(
                        isLoggedIn = true,
                        refreshed = false,
                        message = "当前登录态仍有效（建议改用扫码登录以获得长期自动续期凭证）",
                    )
                } else {
                    KeepAliveCheckReport(isLoggedIn = false, refreshed = false, message = "B 站登录态已过期，请重新扫码登录")
                }
            }

            is BilibiliRefreshOutcome.SessionExpired -> {
                KeepAliveCheckReport(isLoggedIn = false, refreshed = false, message = "B 站登录态已过期，请重新登录")
            }

            is BilibiliRefreshOutcome.TransientError -> {
                // Never clear valid local session on temporary network errors
                KeepAliveCheckReport(
                    isLoggedIn = true,
                    refreshed = false,
                    message = "暂时无法连接 B 站检查续期（${outcome.message}），本地登录态已保留",
                )
            }
        }
    }

    fun syncPeriodicKeepAlive(enabled: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<BilibiliSessionKeepAliveWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    suspend fun syncToWebViewCookieManager(cookieHeader: String) = withContext(Dispatchers.Main) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cookieHeader.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank()) {
                        cm.setCookie(
                            "https://.bilibili.com",
                            "$name=$value; Domain=.bilibili.com; Path=/; Secure",
                        )
                    }
                }
            }
            cm.flush()
        }
    }

    suspend fun clearWebViewBilibiliAuthCookies() = withContext(Dispatchers.Main) {
        runCatching {
            val cm = CookieManager.getInstance()
            val authKeys = listOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid")
            authKeys.forEach { key ->
                cm.setCookie(
                    "https://.bilibili.com",
                    "$key=; Domain=.bilibili.com; Path=/; Max-Age=0",
                )
            }
            cm.flush()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "pillowcast_bilibili_session_keepalive"
        private const val MIN_CHECK_INTERVAL_MS = 12L * 3600_000L
    }
}

class BilibiliSessionKeepAliveWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface KeepAliveEntryPoint {
        fun bilibiliSessionKeepAliveManager(): BilibiliSessionKeepAliveManager
    }

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            KeepAliveEntryPoint::class.java,
        )
        return runCatching {
            entryPoint.bilibiliSessionKeepAliveManager().ensureSessionFresh(forceCheck = true)
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }
}

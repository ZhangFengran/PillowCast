/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.update

import io.github.zhangfengran.pillowcast.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Singleton

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val changelog: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: AppReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class NoReleasePublished(val releasesPageUrl: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

@Singleton
class AppUpdateChecker @Inject constructor(
    private val okHttpClient: OkHttpClient,
) {
    suspend fun checkLatestRelease(
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val apiOutcome = fetchViaGitHubApi(currentVersion)
        if (apiOutcome != null) {
            return@withContext apiOutcome
        }

        // Fallback to GitHub Web `/releases/latest` 302 redirect (not subject to GitHub REST API
        // 60 req/hr unauthenticated IP rate limit, eliminating HTTP 403 on shared/proxy IPs).
        fetchViaGitHubWeb(currentVersion)
    }

    /**
     * Queries `api.github.com` for rich release notes + assets.
     * Returns `null` on rate-limit (403/429) or transient HTTP errors so the caller seamlessly
     * falls back to [fetchViaGitHubWeb].
     */
    private fun fetchViaGitHubApi(currentVersion: String): UpdateCheckResult? {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "PillowCast/$currentVersion")
            .get()
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    404 -> UpdateCheckResult.NoReleasePublished(RELEASES_PAGE_URL)
                    in 200..299 -> {
                        val release = parseReleaseJson(response.body.string()) ?: return@use null
                        toComparisonResult(release, currentVersion)
                    }
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun fetchViaGitHubWeb(currentVersion: String): UpdateCheckResult {
        val noRedirectClient = okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val latestReq = Request.Builder()
            .url(LATEST_RELEASE_WEB_URL)
            .header("User-Agent", "PillowCast/$currentVersion")
            .get()
            .build()

        return runCatching {
            val tagName = noRedirectClient.newCall(latestReq).execute().use { response ->
                when (response.code) {
                    in 300..399 -> {
                        val location = response.header("Location").orEmpty()
                        extractTagFromReleaseUrl(location)
                            ?: return UpdateCheckResult.NoReleasePublished(RELEASES_PAGE_URL)
                    }
                    404 -> return UpdateCheckResult.NoReleasePublished(RELEASES_PAGE_URL)
                    in 200..299 -> {
                        val finalUrl = response.request.url.toString()
                        extractTagFromReleaseUrl(finalUrl)
                            ?: return UpdateCheckResult.Error("未能识别最新版本号，请前往 GitHub Releases 查看")
                    }
                    else -> return UpdateCheckResult.Error(
                        "检查更新失败（HTTP ${response.code}），请稍后重试",
                    )
                }
            }

            val apkUrl = fetchPreferredApkFromExpandedAssets(tagName, currentVersion)
            val release = AppReleaseInfo(
                tagName = tagName,
                versionName = normalizeVersion(tagName),
                releaseName = "PillowCast $tagName",
                changelog = "已通过 GitHub 页面检测到最新版本 $tagName，点击「前往下载」即可获取正式版 APK。",
                htmlUrl = "$RELEASES_PAGE_URL/tag/$tagName",
                apkDownloadUrl = apkUrl,
            )
            toComparisonResult(release, currentVersion)
        }.getOrElse { err ->
            UpdateCheckResult.Error("无法连接 GitHub：${err.message ?: "请检查网络后重试"}")
        }
    }

    private fun fetchPreferredApkFromExpandedAssets(tagName: String, currentVersion: String): String? {
        val req = Request.Builder()
            .url("$RELEASES_PAGE_URL/expanded_assets/$tagName")
            .header("User-Agent", "PillowCast/$currentVersion")
            .get()
            .build()
        return runCatching {
            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@use null
                extractPreferredApkFromExpandedHtml(response.body.string())
            }
        }.getOrNull()
    }

    private fun toComparisonResult(release: AppReleaseInfo, currentVersion: String): UpdateCheckResult =
        if (isNewerVersion(release.versionName, currentVersion)) {
            UpdateCheckResult.UpdateAvailable(release)
        } else {
            UpdateCheckResult.UpToDate(currentVersion)
        }

    companion object {
        const val REPO_URL = "https://github.com/ZhangFengran/PillowCast"
        const val RELEASES_PAGE_URL = "$REPO_URL/releases"
        private const val LATEST_RELEASE_WEB_URL = "$RELEASES_PAGE_URL/latest"
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/ZhangFengran/PillowCast/releases/latest"
        private val EXPANDED_APK_HREF_REGEX =
            Regex("""href="(/[^"]+/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)

        internal fun parseReleaseJson(rawJson: String): AppReleaseInfo? = runCatching {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (tag.isEmpty()) return null
            val version = normalizeVersion(tag)
            val name = root["name"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { tag }
            val body = root["body"]?.jsonPrimitive?.content?.trim().orEmpty()
            val htmlUrl = root["html_url"]?.jsonPrimitive?.content?.trim().orEmpty()
                .ifBlank { RELEASES_PAGE_URL }

            val apkAssets = root["assets"]?.jsonArray
                ?.mapNotNull { element ->
                    val obj = element.jsonObject
                    val assetName = obj["name"]?.jsonPrimitive?.content.orEmpty()
                    val downloadUrl = obj["browser_download_url"]?.jsonPrimitive?.content.orEmpty()
                    if (assetName.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                        assetName to downloadUrl
                    } else {
                        null
                    }
                }
                .orEmpty()

            AppReleaseInfo(
                tagName = tag,
                versionName = version,
                releaseName = name,
                changelog = body,
                htmlUrl = htmlUrl,
                apkDownloadUrl = pickPreferredApkUrl(apkAssets),
            )
        }.getOrNull()

        internal fun extractTagFromReleaseUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val marker = "/releases/tag/"
            val idx = url.indexOf(marker)
            if (idx < 0) return null
            val rawTag = url.substring(idx + marker.length)
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore('/')
                .trim()
            if (rawTag.isBlank()) return null
            return runCatching { URLDecoder.decode(rawTag, "UTF-8") }.getOrDefault(rawTag)
        }

        internal fun extractPreferredApkFromExpandedHtml(html: String): String? {
            val candidates = EXPANDED_APK_HREF_REGEX.findAll(html).map { match ->
                val relative = match.groupValues[1]
                val fileName = relative.substringAfterLast('/')
                fileName to "https://github.com$relative"
            }.toList()
            return pickPreferredApkUrl(candidates)
        }

        /**
         * Selects the signed release APK over debug or unsigned variants regardless of asset order.
         */
        internal fun pickPreferredApkUrl(apkAssets: List<Pair<String, String>>): String? {
            if (apkAssets.isEmpty()) return null
            return apkAssets.firstOrNull { (name, _) ->
                val lower = name.lowercase()
                lower.contains("release") && !lower.contains("unsigned") && !lower.contains("debug")
            }?.second
                ?: apkAssets.firstOrNull { (name, _) ->
                    val lower = name.lowercase()
                    !lower.contains("debug") && !lower.contains("unsigned")
                }?.second
                ?: apkAssets.firstOrNull { (name, _) ->
                    !name.lowercase().contains("debug")
                }?.second
                ?: apkAssets.first().second
        }

        internal fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

        /**
         * Returns true when [candidateVersion] is strictly greater than [currentVersion]
         * using dot-separated numeric SemVer comparison.
         */
        internal fun isNewerVersion(candidateVersion: String, currentVersion: String): Boolean {
            val candidateParts = normalizeVersion(candidateVersion)
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
            val currentParts = normalizeVersion(currentVersion)
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(candidateParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val c = candidateParts.getOrElse(i) { 0 }
                val cur = currentParts.getOrElse(i) { 0 }
                if (c != cur) return c > cur
            }
            return false
        }
    }
}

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
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "PillowCast/$currentVersion")
            .get()
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    404 -> return@withContext UpdateCheckResult.NoReleasePublished(RELEASES_PAGE_URL)
                    !in 200..299 -> return@withContext UpdateCheckResult.Error(
                        "检查更新失败（HTTP ${response.code}），请稍后重试",
                    )
                }
                val body = response.body.string()
                val release = parseReleaseJson(body)
                    ?: return@withContext UpdateCheckResult.Error("版本信息解析失败")

                if (isNewerVersion(release.versionName, currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(release)
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            }
        }.getOrElse { err ->
            UpdateCheckResult.Error("无法连接 GitHub：${err.message ?: "请检查网络后重试"}")
        }
    }

    companion object {
        const val REPO_URL = "https://github.com/ZhangFengran/PillowCast"
        const val RELEASES_PAGE_URL = "$REPO_URL/releases"
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/ZhangFengran/PillowCast/releases/latest"

        internal fun parseReleaseJson(rawJson: String): AppReleaseInfo? = runCatching {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (tag.isEmpty()) return null
            val version = normalizeVersion(tag)
            val name = root["name"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { tag }
            val body = root["body"]?.jsonPrimitive?.content?.trim().orEmpty()
            val htmlUrl = root["html_url"]?.jsonPrimitive?.content?.trim().orEmpty()
                .ifBlank { RELEASES_PAGE_URL }

            val apkUrl = root["assets"]?.jsonArray
                ?.mapNotNull { it.jsonObject }
                ?.firstOrNull { asset ->
                    val assetName = asset["name"]?.jsonPrimitive?.content.orEmpty()
                    assetName.endsWith(".apk", ignoreCase = true)
                }
                ?.get("browser_download_url")?.jsonPrimitive?.content

            AppReleaseInfo(
                tagName = tag,
                versionName = version,
                releaseName = name,
                changelog = body,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
            )
        }.getOrNull()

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

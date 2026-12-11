/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.cache

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.parser.BilibiliIds
import io.github.zhangfengran.pillowcast.parser.SharePageDouyinParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages Media3 [SimpleCache] for stream-while-caching online playback (PRD §4.7.3):
 * - LRU eviction with configurable limit (default 500 MB)
 * - Consistent anti-hotlink headers (`User-Agent`, `Referer`)
 * - Background pre-caching for the next episode in a collection
 * - Zero-redownload export from cache when user taps "Save to local"
 */
@OptIn(UnstableApi::class)
@Singleton
class OnlineAudioCacheManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
) {
    private val cacheLock = Any()

    @Volatile
    private var cacheInstance: SimpleCache? = null

    private val cacheDir: File
        get() = File(context.cacheDir, "pillowcast_stream_cache")

    fun getCache(): SimpleCache {
        cacheInstance?.let { return it }
        synchronized(cacheLock) {
            cacheInstance?.let { return it }
            val limitMb = runCatching {
                runBlocking { settingsRepository.settings.first().onlineCacheLimitMb }
            }.getOrDefault(500)
            val maxBytes = limitMb.coerceIn(100, 4096).toLong() * 1024L * 1024L
            cacheDir.mkdirs()
            val evictor = LeastRecentlyUsedCacheEvictor(maxBytes)
            val dbProvider = StandaloneDatabaseProvider(context)
            return SimpleCache(cacheDir, evictor, dbProvider).also {
                cacheInstance = it
            }
        }
    }

    fun buildPlaybackDataSourceFactory(): DataSource.Factory {
        val rawHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        val platformAwareHttpFactory = ResolvingDataSource.Factory(rawHttpFactory) { dataSpec ->
            val headers = defaultHeadersForStream(
                cacheKey = dataSpec.key.orEmpty(),
                streamUrl = dataSpec.uri.toString(),
            )
            dataSpec.withAdditionalHeaders(headers)
        }
        val upstreamFactory = DefaultDataSource.Factory(context, platformAwareHttpFactory)
        return CacheDataSource.Factory()
            .setCache(getCache())
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        runCatching { getCache().cacheSpace }.getOrDefault(0L)
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        runCatching {
            val cache = getCache()
            val keys = cache.keys.toList()
            keys.forEach { key ->
                runCatching { cache.removeResource(key) }
            }
        }
    }

    /**
     * Pre-caches the initial [maxBytes] (default 6 MB, ~2–5 minutes of audio/video) of the next
     * episode so sequential online playback transitions in < 1s (PRD §4.7.4).
     */
    suspend fun precacheTrack(
        cacheKey: String,
        streamUrl: String,
        requestHeaders: Map<String, String> = emptyMap(),
        maxBytes: Long = 6L * 1024L * 1024L,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val cache = getCache()
            val cachedAlready = cache.getCachedBytes(cacheKey, 0L, maxBytes)
            if (cachedAlready >= maxBytes / 2L) return@runCatching

            val headers = requestHeaders.ifEmpty { defaultHeadersForStream(cacheKey, streamUrl) }
            val httpFactory = OkHttpDataSource.Factory(okHttpClient)
                .setDefaultRequestProperties(headers)
            val cacheDataSource = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(httpFactory)
                .createDataSource()

            val spec = DataSpec.Builder()
                .setUri(Uri.parse(streamUrl))
                .setKey(cacheKey)
                .setPosition(0L)
                .setLength(maxBytes)
                .build()

            val writer = CacheWriter(cacheDataSource, spec, ByteArray(16 * 1024), null)
            writer.cache()
        }
    }

    /**
     * If the full media stream for [cacheKey] is already cached in [SimpleCache], copies it to
     * [destFile] so "Save to local" avoids re-downloading from the network (PRD §4.7.3).
     */
    suspend fun exportCompleteCacheIfAvailable(cacheKey: String, destFile: File): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val cache = getCache()
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                if (contentLength <= 0L || contentLength == C.LENGTH_UNSET.toLong()) {
                    return@runCatching false
                }
                val cachedBytes = cache.getCachedBytes(cacheKey, 0L, contentLength)
                if (cachedBytes < contentLength) {
                    return@runCatching false
                }

                // Read purely from cache without upstream network access
                val cacheOnlyDataSource = CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(null)
                    .setCacheWriteDataSinkFactory(null)
                    .createDataSource()

                val spec = DataSpec.Builder()
                    .setUri(Uri.parse("cache://$cacheKey"))
                    .setKey(cacheKey)
                    .setPosition(0L)
                    .setLength(contentLength)
                    .build()

                destFile.parentFile?.mkdirs()
                cacheOnlyDataSource.open(spec)
                try {
                    destFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = cacheOnlyDataSource.read(buf, 0, buf.size)
                            if (read == C.RESULT_END_OF_INPUT || read <= 0) break
                            out.write(buf, 0, read)
                        }
                    }
                } finally {
                    cacheOnlyDataSource.close()
                }
                destFile.length() == contentLength
            }.getOrDefault(false)
        }

    private fun defaultHeadersForStream(cacheKey: String, streamUrl: String): Map<String, String> {
        val lowerUrl = streamUrl.lowercase()
        val isBilibili = BilibiliIds.isBilibiliTrackId(cacheKey) ||
            lowerUrl.contains("bilivideo.") ||
            lowerUrl.contains("bilibili.com") ||
            lowerUrl.contains("hdslb.com") ||
            lowerUrl.contains("akamaized.net")
        return if (isBilibili) {
            mapOf(
                "User-Agent" to BILIBILI_STREAM_UA,
                "Referer" to "https://www.bilibili.com/",
            )
        } else {
            mapOf(
                "User-Agent" to SharePageDouyinParser.MOBILE_USER_AGENT,
                "Referer" to "https://www.douyin.com/",
            )
        }
    }

    companion object {
        private const val BILIBILI_STREAM_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}

/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.DownloadTaskDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.DownloadTaskEntity
import io.github.zhangfengran.pillowcast.core.database.entity.TrackEntity
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineAudioCacheManager
import io.github.zhangfengran.pillowcast.core.media.extractor.AudioExtractor
import io.github.zhangfengran.pillowcast.core.media.storage.AudioStorageManager
import io.github.zhangfengran.pillowcast.core.media.tagger.AudioMetadataTags
import io.github.zhangfengran.pillowcast.core.media.tagger.M4aMetadataTagger
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.FileNameSanitizer
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

sealed interface DownloadOutcome {
    data class Success(val track: Track, val alreadyExisted: Boolean = false) : DownloadOutcome
    data class Failure(val message: String, val cause: Throwable? = null) : DownloadOutcome
}

@Singleton
class TrackDownloadManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient,
    private val audioExtractor: AudioExtractor,
    private val metadataTagger: M4aMetadataTagger,
    private val storageManager: AudioStorageManager,
    private val onlineCacheManager: OnlineAudioCacheManager,
    private val trackDao: TrackDao,
    private val collectionDao: CollectionDao,
    private val downloadTaskDao: DownloadTaskDao,
    private val settingsRepository: SettingsRepository,
) {
    /**
     * Downloads a single [ParsedVideo] immediately (creates its own task record) or
     * executes under an existing [existingTaskId] managed by [DownloadQueueManager].
     */
    suspend fun downloadSingleVideo(
        video: ParsedVideo,
        sourceUrl: String = "",
        collectionId: String? = null,
        collectionName: String? = null,
        episodeNumber: Int? = video.mixInfo?.currentEpisode,
        totalEpisodes: Int? = video.mixInfo?.totalEpisodes,
        existingTaskId: Long? = null,
        onProgress: (status: DownloadStatus, progress: Float) -> Unit = { _, _ -> },
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        val existing = trackDao.getTrackById(video.awemeId)
        if (existing != null && !existing.track.isOnlineOnly) {
            if (existingTaskId != null) {
                downloadTaskDao.updateState(existingTaskId, DownloadStatus.COMPLETED.name, 1f, null)
            }
            return@withContext DownloadOutcome.Success(existing.toDomain(), alreadyExisted = true)
        }

        val settings = settingsRepository.settings.first()
        val taskId = existingTaskId ?: downloadTaskDao.insert(
            DownloadTaskEntity(
                trackId = video.awemeId,
                collectionId = collectionId,
                collectionName = collectionName,
                episodeNumber = episodeNumber,
                title = video.title,
                author = video.author,
                coverUrl = video.coverUrl,
                sourceUrl = sourceUrl.ifBlank { PlatformLinkDetector.buildCanonicalVideoUrl(video.awemeId) },
                status = DownloadStatus.DOWNLOADING.name,
                progress = 0f,
            ),
        )

        val tempDir = File(context.cacheDir, "pillowcast_downloads").apply { mkdirs() }
        val tempDownloadFile = File(tempDir, "${video.awemeId}_raw_${System.currentTimeMillis()}.tmp")
        val tempAudioFile = File(tempDir, "${video.awemeId}_audio_${System.currentTimeMillis()}.m4a")

        try {
            val finalAudioFile: File
            val extension: String
            val mimeType: String
            var actualDurationMs = video.durationMs
            val isBgmOnly: Boolean

            when {
                !video.audioOnlyUrl.isNullOrBlank() -> {
                    // Reuse complete SimpleCache entry when converting an online-listened audio stream (e.g. Bilibili DASH) to local
                    val reusedCache = onlineCacheManager.exportCompleteCacheIfAvailable(video.awemeId, tempDownloadFile)
                    if (reusedCache) {
                        updateTask(taskId, DownloadStatus.DOWNLOADING, 0.80f, onProgress)
                    } else {
                        downloadToFile(
                            url = video.audioOnlyUrl!!,
                            headers = video.requestHeaders,
                            dest = tempDownloadFile,
                        ) { p ->
                            updateTask(taskId, DownloadStatus.DOWNLOADING, p * 0.80f, onProgress)
                        }
                    }
                    if (metadataTagger.isFragmentedMp4(tempDownloadFile)) {
                        // Remux DASH fragmented `.m4s` into a standard non-fragmented `.m4a` container losslessly
                        updateTask(taskId, DownloadStatus.EXTRACTING, 0.82f, onProgress)
                        val remuxed = runCatching {
                            audioExtractor.extractToM4a(
                                inputVideoFile = tempDownloadFile,
                                outputM4aFile = tempAudioFile,
                            ) { p ->
                                updateTask(taskId, DownloadStatus.EXTRACTING, 0.82f + p * 0.12f, onProgress)
                            }
                        }.getOrNull()
                        if (remuxed != null) {
                            if (actualDurationMs <= 0L && remuxed.durationMs > 0L) {
                                actualDurationMs = remuxed.durationMs
                            }
                            finalAudioFile = remuxed.outputFile
                        } else {
                            tempDownloadFile.copyTo(tempAudioFile, overwrite = true)
                            finalAudioFile = tempAudioFile
                        }
                    } else {
                        tempDownloadFile.copyTo(tempAudioFile, overwrite = true)
                        finalAudioFile = tempAudioFile
                    }
                    extension = "m4a"
                    mimeType = "audio/mp4"
                    isBgmOnly = false
                }

                !video.videoUrl.isNullOrBlank() -> {
                    // Reuse complete SimpleCache entry when converting an online-listened track to local (PRD §4.7.3)
                    val reusedCache = onlineCacheManager.exportCompleteCacheIfAvailable(video.awemeId, tempDownloadFile)
                    if (reusedCache) {
                        updateTask(taskId, DownloadStatus.DOWNLOADING, 0.72f, onProgress)
                    } else {
                        downloadToFile(
                            url = video.videoUrl!!,
                            headers = video.requestHeaders,
                            dest = tempDownloadFile,
                        ) { p ->
                            updateTask(taskId, DownloadStatus.DOWNLOADING, p * 0.72f, onProgress)
                        }
                    }
                    updateTask(taskId, DownloadStatus.EXTRACTING, 0.75f, onProgress)
                    val extracted = audioExtractor.extractToM4a(
                        inputVideoFile = tempDownloadFile,
                        outputM4aFile = tempAudioFile,
                    ) { p ->
                        updateTask(taskId, DownloadStatus.EXTRACTING, 0.75f + p * 0.18f, onProgress)
                    }
                    if (actualDurationMs <= 0L && extracted.durationMs > 0L) {
                        actualDurationMs = extracted.durationMs
                    }
                    finalAudioFile = extracted.outputFile
                    extension = "m4a"
                    mimeType = "audio/mp4"
                    isBgmOnly = false
                }

                !video.fallbackMusicUrl.isNullOrBlank() -> {
                    val isMp3 = video.fallbackMusicUrl!!.contains(".mp3", ignoreCase = true)
                    extension = if (isMp3) "mp3" else "m4a"
                    mimeType = if (isMp3) "audio/mpeg" else "audio/mp4"
                    val fallbackFile = File(tempDir, "${video.awemeId}_bgm_${System.currentTimeMillis()}.$extension")
                    downloadToFile(
                        url = video.fallbackMusicUrl!!,
                        headers = video.requestHeaders,
                        dest = fallbackFile,
                    ) { p ->
                        updateTask(taskId, DownloadStatus.DOWNLOADING, p * 0.92f, onProgress)
                    }
                    finalAudioFile = fallbackFile
                    isBgmOnly = true
                }

                else -> throw IOException("没有可用的音频或视频下载地址")
            }

            val cleanTitle = FileNameSanitizer.sanitize(
                video.title,
                fallback = PlatformLinkDetector.defaultAudioTitle(video.awemeId),
            )
            val resolvedCollectionName = collectionName?.takeIf { it.isNotBlank() }
                ?: collectionId?.let { collectionDao.getById(it)?.name }

            // Fetch cover art bytes once for metadata embedding & optional collection cover
            val coverBytes = if (settings.writeMetadataTags && extension == "m4a" && !video.coverUrl.isNullOrBlank()) {
                fetchBytesOptional(video.coverUrl!!)
            } else {
                null
            }

            // Write M4A metadata tags (PRD §4.2.5)
            if (settings.writeMetadataTags && extension == "m4a") {
                metadataTagger.writeTags(
                    m4aFile = finalAudioFile,
                    tags = AudioMetadataTags(
                        title = cleanTitle,
                        artist = video.author,
                        album = resolvedCollectionName,
                        trackNumber = episodeNumber,
                        totalTracks = totalEpisodes,
                        coverBytes = coverBytes,
                    ),
                )
            }

            val subFolder = if (!resolvedCollectionName.isNullOrBlank()) {
                FileNameSanitizer.sanitize(resolvedCollectionName, fallback = AudioStorageManager.DEFAULT_SUBFOLDER, maxLength = 50)
            } else {
                AudioStorageManager.DEFAULT_SUBFOLDER
            }

            val fileName = if (collectionId != null) {
                FileNameSanitizer.buildCollectionTrackFileName(
                    episodeNumber = episodeNumber,
                    title = video.title,
                    extension = extension,
                )
            } else {
                FileNameSanitizer.buildSingleTrackFileName(
                    author = video.author,
                    title = video.title,
                    extension = extension,
                )
            }

            val stored = storageManager.saveAudioFile(
                sourceFile = finalAudioFile,
                fileName = fileName,
                subFolder = subFolder,
                mimeType = mimeType,
                storageLocation = settings.storageLocation,
            )

            if (finalAudioFile != tempAudioFile && finalAudioFile.exists()) {
                finalAudioFile.delete()
            }

            val existingTrack = trackDao.getTrackById(video.awemeId)?.track
            val entity = TrackEntity(
                id = video.awemeId,
                collectionId = collectionId ?: existingTrack?.collectionId,
                episodeNumber = episodeNumber ?: existingTrack?.episodeNumber,
                title = cleanTitle,
                author = video.author,
                coverUrl = video.coverUrl ?: existingTrack?.coverUrl,
                durationMs = if (actualDurationMs > 0L) actualDurationMs else (existingTrack?.durationMs ?: 0L),
                localPath = stored.uriOrPath,
                fileSizeBytes = stored.fileSizeBytes,
                downloadedAt = System.currentTimeMillis(),
                isCompleted = existingTrack?.isCompleted ?: false,
                isBackgroundMusicOnly = isBgmOnly,
                isOnlineOnly = false,
            )
            trackDao.upsert(entity)
            downloadTaskDao.updateState(taskId, DownloadStatus.COMPLETED.name, 1f, null)
            onProgress(DownloadStatus.COMPLETED, 1f)

            val saved = trackDao.getTrackById(video.awemeId)!!.toDomain()
            DownloadOutcome.Success(saved, alreadyExisted = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "下载失败"
            if (existingTaskId == null) {
                downloadTaskDao.updateState(taskId, DownloadStatus.FAILED.name, 0f, msg)
            }
            onProgress(DownloadStatus.FAILED, 0f)
            DownloadOutcome.Failure(msg, e)
        } finally {
            if (tempDownloadFile.exists()) tempDownloadFile.delete()
            if (tempAudioFile.exists()) tempAudioFile.delete()
        }
    }

    suspend fun fetchBytesOptional(url: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body.bytes()
                if (bytes.size <= 2 * 1024 * 1024) bytes else null
            }
        }.getOrNull()
    }

    private suspend fun updateTask(
        taskId: Long,
        status: DownloadStatus,
        progress: Float,
        onProgress: (DownloadStatus, Float) -> Unit,
    ) {
        val clamped = progress.coerceIn(0f, 1f)
        downloadTaskDao.updateState(taskId, status.name, clamped)
        onProgress(status, clamped)
    }

    private suspend fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: suspend (Float) -> Unit,
    ) {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        httpClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("下载媒体失败：HTTP ${response.code}")
            }
            val body = response.body
            val totalBytes = body.contentLength()
            var copiedBytes = 0L
            var lastReported = 0f

            dest.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        copiedBytes += read
                        if (totalBytes > 0) {
                            val progress = (copiedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            if (progress - lastReported >= 0.04f) {
                                lastReported = progress
                                onProgress(progress)
                            }
                        }
                    }
                }
            }
            onProgress(1f)
        }
    }
}

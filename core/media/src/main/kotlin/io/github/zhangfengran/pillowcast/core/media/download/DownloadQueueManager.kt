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
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.DownloadTaskDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.DownloadTaskEntity
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.storage.AudioStorageManager
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.FileNameSanitizer
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.parser.DouyinParser
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

data class QueueSummary(
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val completedInBatch: Int = 0,
    val currentTitle: String = "",
)

/**
 * Persistent background download queue manager (PRD §4.2.3):
 * - Configurable max concurrency (default 2)
 * - Automatic retry (up to 3 times with exponential backoff)
 * - Wi-Fi only constraint enforcement
 * - Pause / Resume / Retry / Cancel per task or globally
 * - Runs inside [DownloadForegroundService] so downloads survive screen-off / backgrounding
 */
@Singleton
class DownloadQueueManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val trackDownloadManager: TrackDownloadManager,
    private val storageManager: AudioStorageManager,
    private val parser: DouyinParser,
    private val trackDao: TrackDao,
    private val collectionDao: CollectionDao,
    private val downloadTaskDao: DownloadTaskDao,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduleMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val parsedVideoCache = ConcurrentHashMap<String, ParsedVideo>()

    private val _summary = MutableStateFlow(QueueSummary())
    val summary: StateFlow<QueueSummary> = _summary.asStateFlow()

    @Volatile
    private var batchCompletedCounter = 0

    suspend fun enqueueMixEpisodes(
        mix: ParsedMix,
        selectedEpisodes: List<ParsedVideo>,
    ): Int {
        if (selectedEpisodes.isEmpty()) return 0

        val existingCollection = collectionDao.getById(mix.mixId)
        val collectionEntity = CollectionEntity(
            id = mix.mixId,
            name = mix.name,
            author = mix.author,
            coverUrl = mix.coverUrl ?: existingCollection?.coverUrl,
            totalEpisodes = maxOf(mix.totalEpisodes, selectedEpisodes.size, existingCollection?.totalEpisodes ?: 0),
            isSubscribed = existingCollection?.isSubscribed ?: false,
            customSpeed = existingCollection?.customSpeed,
            skipIntroSec = existingCollection?.skipIntroSec ?: 0,
            skipOutroSec = existingCollection?.skipOutroSec ?: 0,
            lastPlayedTrackId = existingCollection?.lastPlayedTrackId,
            updatedAt = System.currentTimeMillis(),
        )
        collectionDao.upsert(collectionEntity)

        // Best-effort save collection cover.jpg in background
        val coverUrl = collectionEntity.coverUrl
        if (!coverUrl.isNullOrBlank()) {
            scope.launch {
                val settings = settingsRepository.settings.first()
                val bytes = trackDownloadManager.fetchBytesOptional(coverUrl)
                if (bytes != null) {
                    val folder = FileNameSanitizer.sanitize(mix.name, fallback = AudioStorageManager.DEFAULT_SUBFOLDER, maxLength = 50)
                    storageManager.saveCollectionCover(bytes, folder, settings.storageLocation)
                }
            }
        }

        val alreadyDownloadedIds = trackDao.getAllDownloadedTrackIds().toHashSet()
        val tasksToInsert = mutableListOf<DownloadTaskEntity>()
        val now = System.currentTimeMillis()

        selectedEpisodes.forEachIndexed { idx, ep ->
            if (ep.awemeId in alreadyDownloadedIds) return@forEachIndexed
            if (downloadTaskDao.hasActiveTaskForTrack(ep.awemeId)) return@forEachIndexed

            parsedVideoCache[ep.awemeId] = ep
            tasksToInsert.add(
                DownloadTaskEntity(
                    trackId = ep.awemeId,
                    collectionId = mix.mixId,
                    collectionName = mix.name,
                    episodeNumber = ep.mixInfo?.currentEpisode ?: (idx + 1),
                    title = ep.title,
                    author = ep.author,
                    coverUrl = ep.coverUrl ?: mix.coverUrl,
                    sourceUrl = PlatformLinkDetector.buildCanonicalVideoUrl(ep.awemeId),
                    status = DownloadStatus.QUEUED.name,
                    progress = 0f,
                    createdAt = now + idx,
                    updatedAt = now + idx,
                ),
            )
        }

        if (tasksToInsert.isNotEmpty()) {
            downloadTaskDao.insertAll(tasksToInsert)
            startQueueService()
            scheduleNext()
        }
        return tasksToInsert.size
    }

    suspend fun enqueueSingleVideo(
        video: ParsedVideo,
        sourceUrl: String = "",
        collectionId: String? = null,
        collectionName: String? = null,
        episodeNumber: Int? = null,
    ): Boolean {
        if (trackDao.existsDownloaded(video.awemeId)) return false
        if (downloadTaskDao.hasActiveTaskForTrack(video.awemeId)) return false

        parsedVideoCache[video.awemeId] = video
        downloadTaskDao.insert(
            DownloadTaskEntity(
                trackId = video.awemeId,
                collectionId = collectionId,
                collectionName = collectionName,
                episodeNumber = episodeNumber ?: video.mixInfo?.currentEpisode,
                title = video.title,
                author = video.author,
                coverUrl = video.coverUrl,
                sourceUrl = sourceUrl.ifBlank { PlatformLinkDetector.buildCanonicalVideoUrl(video.awemeId) },
                status = DownloadStatus.QUEUED.name,
                progress = 0f,
            ),
        )
        startQueueService()
        scheduleNext()
        return true
    }

    fun pauseTask(taskId: Long) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            downloadTaskDao.updateState(taskId, DownloadStatus.PAUSED.name, 0f, null)
            scheduleNext()
        }
    }

    fun resumeTask(taskId: Long) {
        scope.launch {
            downloadTaskDao.updateState(taskId, DownloadStatus.QUEUED.name, 0f, null)
            startQueueService()
            scheduleNext()
        }
    }

    fun retryTask(taskId: Long) {
        scope.launch {
            downloadTaskDao.updateStateAndRetry(taskId, DownloadStatus.QUEUED.name, 0f, 0, null)
            startQueueService()
            scheduleNext()
        }
    }

    fun cancelTask(taskId: Long) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            downloadTaskDao.deleteById(taskId)
            scheduleNext()
        }
    }

    fun pauseAll() {
        scope.launch {
            activeJobs.values.forEach { it.cancel() }
            activeJobs.clear()
            downloadTaskDao.pauseAllActive()
            refreshSummary()
        }
    }

    fun resumeAll() {
        scope.launch {
            downloadTaskDao.resumeAllPaused()
            startQueueService()
            scheduleNext()
        }
    }

    fun retryAllFailed() {
        scope.launch {
            downloadTaskDao.retryAllFailed()
            startQueueService()
            scheduleNext()
        }
    }

    fun clearCompleted() {
        scope.launch {
            downloadTaskDao.clearCompleted()
        }
    }

    internal fun onServiceStarted() {
        scope.launch {
            downloadTaskDao.resetInProgressToQueued()
            scheduleNext()
        }
    }

    private fun startQueueService() {
        runCatching {
            val intent = Intent(context, DownloadForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private suspend fun scheduleNext() = scheduleMutex.withLock {
        val settings = settingsRepository.settings.first()
        val maxConcurrency = settings.maxConcurrentDownloads.coerceIn(1, 3)

        val queuedTasks = downloadTaskDao.getByStatuses(listOf(DownloadStatus.QUEUED.name))
        if (queuedTasks.isEmpty()) {
            refreshSummary()
            return@withLock
        }

        if (settings.wifiOnlyDownload && !isOnWifi()) {
            queuedTasks.forEach { task ->
                downloadTaskDao.updateState(task.id, DownloadStatus.PAUSED.name, task.progress, "等待 Wi-Fi 连接")
            }
            refreshSummary()
            return@withLock
        }

        val availableSlots = (maxConcurrency - activeJobs.size).coerceAtLeast(0)
        queuedTasks.take(availableSlots).forEach { task ->
            if (!activeJobs.containsKey(task.id)) {
                val job = scope.launch {
                    runTaskWithRetries(task)
                }
                activeJobs[task.id] = job
            }
        }
        refreshSummary()
    }

    private suspend fun runTaskWithRetries(initialTask: DownloadTaskEntity) {
        val taskId = initialTask.id
        var attempt = initialTask.retryCount

        try {
            while (attempt <= MAX_RETRIES) {
                val current = downloadTaskDao.getById(taskId) ?: return
                if (current.status == DownloadStatus.PAUSED.name) return

                // Polite spacing in batch downloads to respect platform rate limits (PRD §9.4)
                if (activeJobs.size > 1 || attempt > 0) {
                    delay(Random.nextLong(800L, 1600L))
                }

                // Resolve fresh ParsedVideo if not cached or if retrying after failure (e.g. expired CDN URL)
                val cached = if (attempt == 0) parsedVideoCache[current.trackId] else null
                val video = if (cached != null && (!cached.videoUrl.isNullOrBlank() || !cached.audioOnlyUrl.isNullOrBlank() || !cached.fallbackMusicUrl.isNullOrBlank())) {
                    cached
                } else {
                    downloadTaskDao.updateState(taskId, DownloadStatus.PARSING.name, 0.05f, null)
                    runCatching { parser.parseVideo(current.trackId) }.getOrElse { err ->
                        attempt++
                        if (attempt > MAX_RETRIES) {
                            downloadTaskDao.updateStateAndRetry(
                                taskId,
                                DownloadStatus.FAILED.name,
                                0f,
                                attempt,
                                err.message ?: "解析失败",
                            )
                            return
                        }
                        downloadTaskDao.updateStateAndRetry(
                            taskId,
                            DownloadStatus.QUEUED.name,
                            0f,
                            attempt,
                            "第 $attempt 次重试：${err.message ?: "解析失败"}",
                        )
                        delay(backoffMs(attempt))
                        continue
                    }
                }

                val totalEpisodes = current.collectionId?.let { collectionDao.getById(it)?.totalEpisodes }
                    ?: video.mixInfo?.totalEpisodes

                when (
                    val outcome = trackDownloadManager.downloadSingleVideo(
                        video = video,
                        sourceUrl = current.sourceUrl,
                        collectionId = current.collectionId,
                        collectionName = current.collectionName,
                        episodeNumber = current.episodeNumber ?: video.mixInfo?.currentEpisode,
                        totalEpisodes = totalEpisodes,
                        existingTaskId = taskId,
                    )
                ) {
                    is DownloadOutcome.Success -> {
                        parsedVideoCache.remove(current.trackId)
                        batchCompletedCounter++
                        return
                    }

                    is DownloadOutcome.Failure -> {
                        attempt++
                        if (attempt > MAX_RETRIES) {
                            downloadTaskDao.updateStateAndRetry(
                                taskId,
                                DownloadStatus.FAILED.name,
                                0f,
                                attempt,
                                outcome.message,
                            )
                            return
                        }
                        downloadTaskDao.updateStateAndRetry(
                            taskId,
                            DownloadStatus.QUEUED.name,
                            0f,
                            attempt,
                            "第 $attempt 次自动重试…",
                        )
                        delay(backoffMs(attempt))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            activeJobs.remove(taskId)
            scheduleNext()
        }
    }

    private suspend fun refreshSummary() {
        val pending = downloadTaskDao.getByStatuses(
            listOf(
                DownloadStatus.QUEUED.name,
                DownloadStatus.PARSING.name,
                DownloadStatus.DOWNLOADING.name,
                DownloadStatus.EXTRACTING.name,
            ),
        )
        val active = pending.count { it.status != DownloadStatus.QUEUED.name }
        val queued = pending.count { it.status == DownloadStatus.QUEUED.name }
        val currentTitle = pending.firstOrNull { it.status != DownloadStatus.QUEUED.name }?.title
            ?: pending.firstOrNull()?.title
            ?: ""

        _summary.value = QueueSummary(
            activeCount = active,
            queuedCount = queued,
            completedInBatch = batchCompletedCounter,
            currentTitle = currentTitle,
        )
        if (pending.isEmpty()) {
            batchCompletedCounter = 0
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun backoffMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 6_000L
        else -> 15_000L
    }

    companion object {
        private const val MAX_RETRIES = 3
    }
}

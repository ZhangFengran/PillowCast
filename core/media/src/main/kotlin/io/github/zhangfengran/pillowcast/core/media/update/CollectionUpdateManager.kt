/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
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
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.media.download.DownloadQueueManager
import io.github.zhangfengran.pillowcast.parser.DouyinParser
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class CollectionUpdateResult(
    val collectionName: String,
    val newEpisodeCount: Int,
    val totalEpisodes: Int,
    val errorMessage: String? = null,
)

@Singleton
class CollectionUpdateManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val collectionDao: CollectionDao,
    private val trackDao: TrackDao,
    private val parser: DouyinParser,
    private val downloadQueueManager: DownloadQueueManager,
) {
    /**
     * Checks a single collection for newly published episodes and automatically enqueues
     * only the new episodes (PRD §4.2.4).
     */
    suspend fun checkCollectionForUpdates(collectionId: String): CollectionUpdateResult {
        val col = collectionDao.getById(collectionId)
            ?: return CollectionUpdateResult("", 0, 0, "未找到该合集")

        return runCatching {
            val mix = parser.parseMix(collectionId)
            val existingIds = trackDao.getTrackIdsByCollection(collectionId).toHashSet()
            val newEpisodes = mix.episodes.filter { it.awemeId !in existingIds }

            collectionDao.upsert(
                col.copy(
                    name = mix.name.ifBlank { col.name },
                    coverUrl = mix.coverUrl ?: col.coverUrl,
                    totalEpisodes = maxOf(mix.totalEpisodes, mix.episodes.size, col.totalEpisodes),
                    updatedAt = System.currentTimeMillis(),
                ),
            )

            val enqueued = if (newEpisodes.isNotEmpty()) {
                downloadQueueManager.enqueueMixEpisodes(mix, newEpisodes)
            } else {
                0
            }

            CollectionUpdateResult(
                collectionName = mix.name.ifBlank { col.name },
                newEpisodeCount = enqueued,
                totalEpisodes = maxOf(mix.totalEpisodes, mix.episodes.size),
            )
        }.getOrElse { err ->
            CollectionUpdateResult(
                collectionName = col.name,
                newEpisodeCount = 0,
                totalEpisodes = col.totalEpisodes,
                errorMessage = err.message ?: "检查更新失败，请稍后重试",
            )
        }
    }

    suspend fun checkAllSubscribedCollections(): List<CollectionUpdateResult> {
        val subscribed = collectionDao.getSubscribedCollections()
        if (subscribed.isEmpty()) return emptyList()
        val results = mutableListOf<CollectionUpdateResult>()
        subscribed.forEachIndexed { idx, col ->
            if (idx > 0) delay(2_000L)
            val res = checkCollectionForUpdates(col.id)
            results.add(res)
            if (res.newEpisodeCount > 0) {
                sendUpdateNotification(res.collectionName, res.newEpisodeCount)
            }
        }
        return results
    }

    fun syncPeriodicUpdateSchedule(enabled: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<CollectionUpdateWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private fun sendUpdateNotification(collectionName: String, newCount: Int) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "合集追更提醒",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "已订阅合集发现新集数时发出提醒"
                }
                nm.createNotificationChannel(channel)
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pi = launchIntent?.let {
                PendingIntent.getActivity(context, 30, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("合集《$collectionName》有更新")
                .setContentText("发现 $newCount 集新内容，已自动加入后台下载队列")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(collectionName.hashCode(), notification)
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "pillowcast_daily_collection_update"
        private const val CHANNEL_ID = "pillowcast_collection_updates"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CollectionUpdateWorkerEntryPoint {
    fun collectionUpdateManager(): CollectionUpdateManager
}

class CollectionUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            CollectionUpdateWorkerEntryPoint::class.java,
        )
        return runCatching {
            entryPoint.collectionUpdateManager().checkAllSubscribedCollections()
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }
}

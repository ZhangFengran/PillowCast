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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service keeping batch collection downloads alive when the user switches apps
 * or locks the screen (PRD §4.2.3 & §4.2.6).
 */
@AndroidEntryPoint
class DownloadForegroundService : Service() {

    @Inject
    lateinit var queueManager: DownloadQueueManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationManager: NotificationManager? = null
    private var hadWork = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()

        val initialNotification = buildProgressNotification("正在准备下载队列…", 0, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_PROGRESS,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID_PROGRESS, initialNotification)
        }

        scope.launch {
            queueManager.summary.collect { summary ->
                val remaining = summary.activeCount + summary.queuedCount
                if (remaining > 0) {
                    hadWork = true
                    val title = if (summary.currentTitle.isNotBlank()) {
                        "正在下载：${summary.currentTitle}"
                    } else {
                        "正在后台下载音频"
                    }
                    notificationManager?.notify(
                        NOTIFICATION_ID_PROGRESS,
                        buildProgressNotification(title, summary.completedInBatch, summary.completedInBatch + remaining),
                    )
                } else if (hadWork) {
                    hadWork = false
                    if (summary.completedInBatch > 0) {
                        notificationManager?.notify(
                            NOTIFICATION_ID_COMPLETE,
                            buildCompletedNotification(summary.completedInBatch),
                        )
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        queueManager.onServiceStarted()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "音频下载进度",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "后台下载抖音音频与合集队列通知"
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(title: String, completed: Int, total: Int): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 10, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("枕边声 · 音频下载")
            .setContentText(if (total > 0) "$title ($completed/$total)" else title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total.coerceAtLeast(1), completed.coerceAtLeast(0), total <= 0)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun buildCompletedNotification(completedCount: Int): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 11, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("枕边声 · 下载完成")
            .setContentText("已完成 $completedCount 个音频并归档至资料库")
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "pillowcast_downloads"
        private const val NOTIFICATION_ID_PROGRESS = 2001
        private const val NOTIFICATION_ID_COMPLETE = 2002
    }
}

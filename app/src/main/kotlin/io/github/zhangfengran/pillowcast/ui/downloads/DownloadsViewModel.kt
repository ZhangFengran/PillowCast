/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.database.dao.DownloadTaskDao
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.media.download.DownloadQueueManager
import io.github.zhangfengran.pillowcast.core.model.DownloadTask
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    downloadTaskDao: DownloadTaskDao,
    private val queueManager: DownloadQueueManager,
) : ViewModel() {

    val tasks: StateFlow<List<DownloadTask>> = downloadTaskDao.observeAll()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    fun pauseTask(taskId: Long) = queueManager.pauseTask(taskId)
    fun resumeTask(taskId: Long) = queueManager.resumeTask(taskId)
    fun retryTask(taskId: Long) = queueManager.retryTask(taskId)
    fun cancelTask(taskId: Long) = queueManager.cancelTask(taskId)
    fun pauseAll() = queueManager.pauseAll()
    fun resumeAll() = queueManager.resumeAll()
    fun retryAllFailed() = queueManager.retryAllFailed()
    fun clearCompleted() = queueManager.clearCompleted()
}

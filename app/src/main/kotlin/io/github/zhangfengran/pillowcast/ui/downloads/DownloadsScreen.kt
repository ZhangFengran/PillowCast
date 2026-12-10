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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.DownloadTask

private enum class DownloadFilter(val label: String) {
    ALL("全部"),
    ACTIVE("进行中"),
    QUEUED("等待/暂停"),
    COMPLETED("已完成"),
    FAILED("失败"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.ALL) }

    val activeTasks = tasks.filter {
        it.status in setOf(DownloadStatus.PARSING, DownloadStatus.DOWNLOADING, DownloadStatus.EXTRACTING)
    }
    val queuedOrPaused = tasks.filter { it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED) }
    val completedTasks = tasks.filter { it.status == DownloadStatus.COMPLETED }
    val failedTasks = tasks.filter { it.status == DownloadStatus.FAILED }

    val filtered = when (filter) {
        DownloadFilter.ALL -> tasks
        DownloadFilter.ACTIVE -> activeTasks
        DownloadFilter.QUEUED -> queuedOrPaused
        DownloadFilter.COMPLETED -> completedTasks
        DownloadFilter.FAILED -> failedTasks
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("下载队列", fontWeight = FontWeight.Bold) },
            actions = {
                if (activeTasks.isNotEmpty() || tasks.any { it.status == DownloadStatus.QUEUED }) {
                    TextButton(onClick = viewModel::pauseAll) { Text("全部暂停") }
                } else if (tasks.any { it.status == DownloadStatus.PAUSED }) {
                    TextButton(onClick = viewModel::resumeAll) { Text("全部继续") }
                }
                if (failedTasks.isNotEmpty()) {
                    TextButton(onClick = viewModel::retryAllFailed) { Text("重试失败") }
                }
                if (completedTasks.isNotEmpty()) {
                    TextButton(onClick = viewModel::clearCompleted) { Text("清已完成") }
                }
            },
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(DownloadFilter.entries) { item ->
                val count = when (item) {
                    DownloadFilter.ALL -> tasks.size
                    DownloadFilter.ACTIVE -> activeTasks.size
                    DownloadFilter.QUEUED -> queuedOrPaused.size
                    DownloadFilter.COMPLETED -> completedTasks.size
                    DownloadFilter.FAILED -> failedTasks.size
                }
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text("${item.label} ($count)") },
                )
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Rounded.DownloadDone,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    )
                    Text("当前分类暂无任务", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "合集批量下载与单集下载队列会在这里展示进度，切后台或锁屏也不会中断。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }) { task ->
                    DownloadTaskCard(
                        task = task,
                        onPause = { viewModel.pauseTask(task.id) },
                        onResume = { viewModel.resumeTask(task.id) },
                        onRetry = { viewModel.retryTask(task.id) },
                        onCancel = { viewModel.cancelTask(task.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val statusText = when (task.status) {
        DownloadStatus.QUEUED -> "等待中"
        DownloadStatus.PARSING -> "解析地址中…"
        DownloadStatus.DOWNLOADING -> "下载中 ${(task.progress * 100).toInt()}%"
        DownloadStatus.EXTRACTING -> "抽取音轨 ${(task.progress * 100).toInt()}%"
        DownloadStatus.COMPLETED -> "已完成"
        DownloadStatus.FAILED -> "失败（已重试 ${task.retryCount} 次）"
        DownloadStatus.PAUSED -> "已暂停"
    }
    val statusColor = when (task.status) {
        DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.tertiary
        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
        DownloadStatus.PAUSED -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val displayTitle = if (task.episodeNumber != null && task.collectionId != null) {
                        "第 ${task.episodeNumber} 集 · ${task.title}"
                    } else {
                        task.title
                    }
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = buildString {
                        if (!task.collectionName.isNullOrBlank()) {
                            append("《${task.collectionName}》 · ")
                        } else {
                            append("${task.author} · ")
                        }
                        append(statusText)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (task.status) {
                    DownloadStatus.QUEUED, DownloadStatus.PARSING, DownloadStatus.DOWNLOADING, DownloadStatus.EXTRACTING -> {
                        IconButton(onClick = onPause) {
                            Icon(Icons.Rounded.Pause, contentDescription = "暂停", modifier = Modifier.size(20.dp))
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        IconButton(onClick = onResume) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "继续", modifier = Modifier.size(20.dp))
                        }
                    }
                    DownloadStatus.FAILED -> {
                        IconButton(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "重试", modifier = Modifier.size(20.dp))
                        }
                    }
                    DownloadStatus.COMPLETED -> Unit
                }

                IconButton(onClick = onCancel) {
                    Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(18.dp))
                }
            }

            if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.EXTRACTING || task.status == DownloadStatus.PARSING) {
                LinearProgressIndicator(
                    progress = { task.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }

            if (!task.errorMessage.isNullOrBlank()) {
                Text(
                    text = task.errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

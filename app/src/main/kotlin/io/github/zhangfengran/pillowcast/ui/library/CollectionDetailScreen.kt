/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.zhangfengran.pillowcast.core.model.PlaybackSpeedPresets
import io.github.zhangfengran.pillowcast.ui.common.Formatters

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CollectionDetailScreen(
    collectionId: String,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onDownloadRemaining: (mixId: String, mixName: String) -> Unit,
    viewModel: CollectionDetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(collectionId) {
        viewModel.load(collectionId)
    }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val collection = state.collection
    var showDeleteCollectionDialog by remember { mutableStateOf(false) }
    var showDeleteTracksDialog by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showSkipIntroOutroDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                if (state.isSelectionMode) {
                    Text("已选择 ${state.selectedTrackIds.size} 集")
                } else {
                    Text(
                        collection?.name ?: "合集详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            navigationIcon = {
                if (state.isSelectionMode) {
                    IconButton(onClick = viewModel::clearSelection) {
                        Icon(Icons.Rounded.Close, contentDescription = "取消选择")
                    }
                } else {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                }
            },
            actions = {
                if (state.isSelectionMode) {
                    IconButton(onClick = { showDeleteTracksDialog = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除选中", tint = MaterialTheme.colorScheme.error)
                    }
                } else if (collection != null) {
                    IconButton(onClick = { showDeleteCollectionDialog = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除合集")
                    }
                }
            },
        )

        if (collection == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("合集不存在或已删除", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (!collection.coverUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = collection.coverUrl,
                                        contentDescription = collection.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.matchParentSize(),
                                    )
                                } else {
                                    Icon(Icons.Rounded.FolderCopy, contentDescription = null, modifier = Modifier.size(36.dp))
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = collection.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = collection.author,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = buildString {
                                        append("已下载 ${collection.downloadedEpisodes} / 共 ${collection.totalEpisodes} 集")
                                        if (collection.lastPlayedEpisodeNumber != null) {
                                            append(" · 听到第 ${collection.lastPlayedEpisodeNumber} 集")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }

                        // Primary CTA: 继续播放
                        Button(
                            onClick = {
                                viewModel.continuePlayback()
                                onOpenPlayer()
                            },
                            enabled = state.tracks.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (collection.lastPlayedEpisodeNumber != null) {
                                    "继续播放（第 ${collection.lastPlayedEpisodeNumber} 集）"
                                } else {
                                    "开始连续播放"
                                },
                            )
                        }

                        // Secondary actions: 下载剩余 / 检查更新 / 订阅追更 / 专属倍速 / 跳过片头片尾
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = collection.isSubscribed,
                                onClick = viewModel::toggleSubscription,
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (collection.isSubscribed) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsNone,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                label = { Text(if (collection.isSubscribed) "已订阅追更" else "订阅追更") },
                            )
                            FilterChip(
                                selected = false,
                                enabled = !state.isCheckingUpdates,
                                onClick = viewModel::checkForUpdates,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text(if (state.isCheckingUpdates) "检查中…" else "检查更新") },
                            )
                            FilterChip(
                                selected = false,
                                onClick = { onDownloadRemaining(collection.id, collection.name) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("选集/下载剩余") },
                            )
                            FilterChip(
                                selected = collection.customSpeed != null,
                                onClick = { showSpeedSheet = true },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = {
                                    Text(collection.customSpeed?.let { "倍速 ${Formatters.formatSpeed(it)}" } ?: "独立倍速")
                                },
                            )
                            FilterChip(
                                selected = collection.skipIntroSec > 0 || collection.skipOutroSec > 0,
                                onClick = { showSkipIntroOutroDialog = true },
                                leadingIcon = {
                                    Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = {
                                    Text(
                                        if (collection.skipIntroSec > 0 || collection.skipOutroSec > 0) {
                                            "跳片头${collection.skipIntroSec}s/尾${collection.skipOutroSec}s"
                                        } else {
                                            "跳过片头/尾"
                                        },
                                    )
                                },
                            )
                        }

                        if (!state.updateStatusMessage.isNullOrBlank()) {
                            Text(
                                text = state.updateStatusMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                }
            }

            if (state.tracks.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "暂无已下载的集数，请前往「下载」查看进度或点击「下载剩余集数」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(state.tracks, key = { it.id }) { track ->
                    val isCurrent = track.id == state.playingTrackId
                    TrackRowItem(
                        track = track,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && state.isPlaying,
                        isSelectionMode = state.isSelectionMode,
                        isSelected = track.id in state.selectedTrackIds,
                        showEpisodePrefix = true,
                        onClick = {
                            if (state.isSelectionMode) {
                                viewModel.toggleSelection(track.id)
                            } else {
                                viewModel.playEpisode(track)
                                onOpenPlayer()
                            }
                        },
                        onLongClick = { viewModel.toggleSelection(track.id) },
                    )
                }
            }
        }
    }

    if (showSpeedSheet && collection != null) {
        ModalBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("合集独立倍速", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(
                        onClick = {
                            viewModel.setCollectionSpeed(null)
                            showSpeedSheet = false
                        },
                    ) {
                        Text("恢复跟随全局")
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlaybackSpeedPresets.STEPS.chunked(4).forEach { rowSteps ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowSteps.forEach { step ->
                                val selected = collection.customSpeed != null && kotlin.math.abs(collection.customSpeed!! - step) < 0.01f
                                Surface(
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            viewModel.setCollectionSpeed(step)
                                            showSpeedSheet = false
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            text = Formatters.formatSpeed(step),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSkipIntroOutroDialog && collection != null) {
        var introDraft by remember(collection.skipIntroSec) { mutableStateOf(collection.skipIntroSec.toString()) }
        var outroDraft by remember(collection.skipOutroSec) { mutableStateOf(collection.skipOutroSec.toString()) }
        AlertDialog(
            onDismissRequest = { showSkipIntroOutroDialog = false },
            title = { Text("跳过片头 / 片尾") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "为该合集每集自动跳过固定口播片头与结尾（设为 0 表示不跳过）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = introDraft,
                        onValueChange = { introDraft = it.filter(Char::isDigit).take(3) },
                        label = { Text("跳过片头（秒，0～180）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = outroDraft,
                        onValueChange = { outroDraft = it.filter(Char::isDigit).take(3) },
                        label = { Text("跳过片尾（秒，0～180）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setSkipIntroOutro(
                            skipIntroSec = introDraft.toIntOrNull() ?: 0,
                            skipOutroSec = outroDraft.toIntOrNull() ?: 0,
                        )
                        showSkipIntroOutroDialog = false
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSkipIntroOutroDialog = false }) { Text("取消") }
            },
        )
    }

    if (showDeleteCollectionDialog && collection != null) {
        AlertDialog(
            onDismissRequest = { showDeleteCollectionDialog = false },
            title = { Text("删除合集《${collection.name}》？") },
            text = { Text("将同时删除该合集下已下载的 ${state.tracks.size} 个本地音频文件，操作无法撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteCollectionDialog = false
                        viewModel.deleteCollection(onBack)
                    },
                ) {
                    Text("删除合集", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteCollectionDialog = false }) { Text("取消") }
            },
        )
    }

    if (showDeleteTracksDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteTracksDialog = false },
            title = { Text("删除选中的集数？") },
            text = { Text("将同时删除这 ${state.selectedTrackIds.size} 个音频的本地文件。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteSelectedTracks()
                        showDeleteTracksDialog = false
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteTracksDialog = false }) { Text("取消") }
            },
        )
    }
}

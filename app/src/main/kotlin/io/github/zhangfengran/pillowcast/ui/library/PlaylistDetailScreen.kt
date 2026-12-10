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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.database.dao.PlaylistDao
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.core.model.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PlaylistDetailUiState(
    val playlist: PlaylistEntity? = null,
    val tracks: List<Track> = emptyList(),
    val playingTrackId: String? = null,
    val isPlaying: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlaylistDetailViewModel @Inject constructor(
    private val playlistDao: PlaylistDao,
    private val playbackController: PlaybackController,
) : ViewModel() {

    private val playlistIdFlow = MutableStateFlow<Long?>(null)
    private val playlistMeta = MutableStateFlow<PlaylistEntity?>(null)

    val uiState: StateFlow<PlaylistDetailUiState> = playlistIdFlow.flatMapLatest { pid ->
        if (pid == null) {
            flowOf(PlaylistDetailUiState())
        } else {
            combine(
                playlistMeta,
                playlistDao.observeTracksInPlaylist(pid),
                playbackController.uiState,
            ) { meta, tracks, playback ->
                PlaylistDetailUiState(
                    playlist = meta,
                    tracks = tracks.map { it.toDomain() },
                    playingTrackId = playback.currentTrack?.id,
                    isPlaying = playback.isPlaying,
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PlaylistDetailUiState(),
    )

    fun load(playlistId: Long) {
        if (playlistIdFlow.value != playlistId) {
            playlistIdFlow.value = playlistId
            viewModelScope.launch {
                playlistMeta.value = playlistDao.getById(playlistId)
            }
        }
    }

    fun playAll() {
        val tracks = uiState.value.tracks
        if (tracks.isNotEmpty()) {
            playbackController.playTrack(tracks.first(), tracks)
        }
    }

    fun playTrack(track: Track) {
        playbackController.playTrack(track, uiState.value.tracks)
    }

    fun removeTrack(trackId: String) {
        val pid = playlistIdFlow.value ?: return
        viewModelScope.launch {
            playlistDao.removeItem(pid, trackId)
        }
    }

    fun deletePlaylist(onDeleted: () -> Unit) {
        val pid = playlistIdFlow.value ?: return
        viewModelScope.launch {
            playlistDao.deleteCustomPlaylist(pid)
            onDeleted()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: Long,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(playlistId) { viewModel.load(playlistId) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showDeleteDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(state.playlist?.name ?: "播放列表", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
            actions = {
                if (state.playlist != null && !state.playlist!!.isFavorites) {
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除歌单")
                    }
                }
            },
        )

        if (state.tracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "播放列表还是空的。\n可以在播放页点击红心收藏，或在资料库长按多选加入歌单。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Button(
                        onClick = {
                            viewModel.playAll()
                            onOpenPlayer()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Text("播放全部（共 ${state.tracks.size} 首）")
                    }
                }
                items(state.tracks, key = { it.id }) { track ->
                    val isCurrent = track.id == state.playingTrackId
                    TrackRowItem(
                        track = track,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && state.isPlaying,
                        isSelectionMode = false,
                        isSelected = false,
                        onClick = {
                            viewModel.playTrack(track)
                            onOpenPlayer()
                        },
                        onLongClick = { viewModel.removeTrack(track.id) },
                    )
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("删除歌单「${state.playlist?.name}」？") },
            text = { Text("仅删除此自定义歌单，不会删除本地音频文件。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.deletePlaylist(onBack)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("取消") }
            },
        )
    }
}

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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.core.media.storage.AudioStorageManager
import io.github.zhangfengran.pillowcast.core.media.update.CollectionUpdateManager
import io.github.zhangfengran.pillowcast.core.model.AudioCollection
import io.github.zhangfengran.pillowcast.core.model.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CollectionDetailUiState(
    val collection: AudioCollection? = null,
    val tracks: List<Track> = emptyList(),
    val selectedTrackIds: Set<String> = emptySet(),
    val playingTrackId: String? = null,
    val isPlaying: Boolean = false,
    val isCheckingUpdates: Boolean = false,
    val updateStatusMessage: String? = null,
) {
    val isSelectionMode: Boolean get() = selectedTrackIds.isNotEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CollectionDetailViewModel @Inject constructor(
    private val collectionDao: CollectionDao,
    private val trackDao: TrackDao,
    private val storageManager: AudioStorageManager,
    private val playbackController: PlaybackController,
    private val collectionUpdateManager: CollectionUpdateManager,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val collectionIdFlow = MutableStateFlow<String?>(null)
    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val isCheckingUpdates = MutableStateFlow(false)
    private val updateStatusMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<CollectionDetailUiState> = collectionIdFlow.flatMapLatest { cid ->
        if (cid == null) {
            flowOf(CollectionDetailUiState())
        } else {
            combine(
                collectionDao.observeByIdWithTracks(cid),
                trackDao.observeTracksByCollection(cid),
                selectedIds,
                playbackController.uiState,
                combine(isCheckingUpdates, updateStatusMessage) { c, m -> c to m },
            ) { colWithTracks, trackEntities, selected, playback, (checking, msg) ->
                CollectionDetailUiState(
                    collection = colWithTracks?.toDomain(),
                    tracks = trackEntities.map { it.toDomain() },
                    selectedTrackIds = selected,
                    playingTrackId = playback.currentTrack?.id,
                    isPlaying = playback.isPlaying,
                    isCheckingUpdates = checking,
                    updateStatusMessage = msg,
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = CollectionDetailUiState(),
    )

    fun load(collectionId: String) {
        if (collectionIdFlow.value != collectionId) {
            selectedIds.value = emptySet()
            updateStatusMessage.value = null
            collectionIdFlow.value = collectionId
        }
    }

    fun continuePlayback() {
        val state = uiState.value
        val tracks = state.tracks
        if (tracks.isEmpty()) return
        val lastId = state.collection?.lastPlayedTrackId
        val target = tracks.firstOrNull { it.id == lastId }
            ?: tracks.firstOrNull { !it.isCompleted }
            ?: tracks.first()
        playbackController.playTrack(target, tracks)
    }

    fun playEpisode(track: Track) {
        playbackController.playTrack(track, uiState.value.tracks)
    }

    fun toggleSubscription() {
        val col = uiState.value.collection ?: return
        val newSubscribed = !col.isSubscribed
        viewModelScope.launch {
            collectionDao.updateSubscribed(col.id, newSubscribed)
            val autoEnabled = settingsRepository.settings.first().autoCheckCollectionUpdates
            if (newSubscribed && autoEnabled) {
                collectionUpdateManager.syncPeriodicUpdateSchedule(true)
            }
            updateStatusMessage.value = if (newSubscribed) "已订阅该合集，将每日自动检查新集数" else "已取消订阅"
        }
    }

    fun checkForUpdates() {
        val cid = collectionIdFlow.value ?: return
        if (isCheckingUpdates.value) return
        viewModelScope.launch {
            isCheckingUpdates.value = true
            updateStatusMessage.value = "正在检查合集更新…"
            val res = collectionUpdateManager.checkCollectionForUpdates(cid)
            isCheckingUpdates.value = false
            updateStatusMessage.value = when {
                res.errorMessage != null -> res.errorMessage
                res.newEpisodeCount > 0 -> "发现 ${res.newEpisodeCount} 集更新，已自动加入后台下载队列"
                else -> "已是最新（共 ${res.totalEpisodes} 集），暂无新增内容"
            }
        }
    }

    fun setSkipIntroOutro(skipIntroSec: Int, skipOutroSec: Int) {
        val cid = collectionIdFlow.value ?: return
        val intro = skipIntroSec.coerceIn(0, 180)
        val outro = skipOutroSec.coerceIn(0, 180)
        viewModelScope.launch {
            collectionDao.updateSkipIntroOutro(cid, intro, outro)
            playbackController.refreshActiveCollectionSkipRules(cid, intro, outro)
        }
    }

    fun setCollectionSpeed(speed: Float?) {
        val cid = collectionIdFlow.value ?: return
        viewModelScope.launch {
            collectionDao.updateCustomSpeed(cid, speed)
            if (speed != null && playbackController.uiState.value.currentTrack?.collectionId == cid) {
                playbackController.setPlaybackSpeed(speed)
            }
        }
    }

    fun toggleSelection(trackId: String) {
        selectedIds.update { current ->
            if (trackId in current) current - trackId else current + trackId
        }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun deleteSelectedTracks() {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        val targets = uiState.value.tracks.filter { it.id in ids }
        viewModelScope.launch {
            targets.forEach { storageManager.deleteAudioFile(it.localPath) }
            trackDao.deleteByIds(ids)
            selectedIds.value = emptySet()
        }
    }

    fun deleteCollection(onDeleted: () -> Unit) {
        val cid = collectionIdFlow.value ?: return
        viewModelScope.launch {
            val entities = trackDao.getTrackEntitiesByCollection(cid)
            entities.forEach { storageManager.deleteAudioFile(it.localPath) }
            trackDao.deleteByCollectionId(cid)
            collectionDao.deleteById(cid)
            onDeleted()
        }
    }
}

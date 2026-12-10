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
import io.github.zhangfengran.pillowcast.core.database.dao.PlaylistDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistItemEntity
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.core.media.storage.AudioStorageManager
import io.github.zhangfengran.pillowcast.core.model.AudioCollection
import io.github.zhangfengran.pillowcast.core.model.AudioPlaylist
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.core.model.TrackSortOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibraryUiState(
    val collections: List<AudioCollection> = emptyList(),
    val standaloneTracks: List<Track> = emptyList(),
    val playlists: List<AudioPlaylist> = emptyList(),
    val searchQuery: String = "",
    val sortOrder: TrackSortOrder = TrackSortOrder.DOWNLOAD_TIME_DESC,
    val selectedTrackIds: Set<String> = emptySet(),
    val playingTrackId: String? = null,
    val isPlaying: Boolean = false,
) {
    val isSelectionMode: Boolean get() = selectedTrackIds.isNotEmpty()
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val trackDao: TrackDao,
    private val collectionDao: CollectionDao,
    private val playlistDao: PlaylistDao,
    private val settingsRepository: SettingsRepository,
    private val storageManager: AudioStorageManager,
    private val playbackController: PlaybackController,
) : ViewModel() {

    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val searchQuery = MutableStateFlow("")

    init {
        viewModelScope.launch {
            if (playlistDao.getFavoritesPlaylist() == null) {
                playlistDao.insertPlaylist(PlaylistEntity(name = "我的收藏", isFavorites = true))
            }
        }
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        collectionDao.observeAllWithTracks(),
        trackDao.observeStandaloneTracks(),
        playlistDao.observeAllWithItems(),
        settingsRepository.settings,
        combine(selectedIds, searchQuery, playbackController.uiState) { sel, q, p -> Triple(sel, q, p) },
    ) { rawCollections, rawTracks, rawPlaylists, settings, (selected, query, playback) ->
        val q = query.trim().lowercase()
        val collections = rawCollections
            .map { it.toDomain() }
            .filter { col ->
                q.isEmpty() || col.name.lowercase().contains(q) || col.author.lowercase().contains(q)
            }

        val domainTracks = rawTracks
            .map { it.toDomain() }
            .filter { tr ->
                q.isEmpty() || tr.title.lowercase().contains(q) || tr.author.lowercase().contains(q)
            }
        val sorted = when (settings.trackSortOrder) {
            TrackSortOrder.DOWNLOAD_TIME_DESC -> domainTracks.sortedByDescending { it.downloadedAt }
            TrackSortOrder.DOWNLOAD_TIME_ASC -> domainTracks.sortedBy { it.downloadedAt }
            TrackSortOrder.AUTHOR_ASC -> domainTracks.sortedWith(
                compareBy<Track> { it.author.lowercase() }.thenByDescending { it.downloadedAt },
            )
            TrackSortOrder.TITLE_ASC -> domainTracks.sortedBy { it.title.lowercase() }
        }

        val playlists = rawPlaylists
            .map { it.toDomain() }
            .filter { pl -> q.isEmpty() || pl.name.lowercase().contains(q) }

        LibraryUiState(
            collections = collections,
            standaloneTracks = sorted,
            playlists = playlists,
            searchQuery = query,
            sortOrder = settings.trackSortOrder,
            selectedTrackIds = selected,
            playingTrackId = playback.currentTrack?.id,
            isPlaying = playback.isPlaying,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LibraryUiState(),
    )

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setSortOrder(order: TrackSortOrder) {
        viewModelScope.launch { settingsRepository.setTrackSortOrder(order) }
    }

    fun playTrack(track: Track) {
        playbackController.playTrack(track, uiState.value.standaloneTracks)
    }

    fun toggleSelection(trackId: String) {
        selectedIds.update { current ->
            if (trackId in current) current - trackId else current + trackId
        }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun createPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            playlistDao.insertPlaylist(PlaylistEntity(name = clean, isFavorites = false))
        }
    }

    fun addSelectedToPlaylist(playlistId: Long) {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEachIndexed { idx, tid ->
                playlistDao.insertItem(PlaylistItemEntity(playlistId = playlistId, trackId = tid, position = idx))
            }
            selectedIds.value = emptySet()
        }
    }

    fun moveSelectedToCollection(collectionId: String) {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            trackDao.moveTracksToCollection(ids, collectionId)
            selectedIds.value = emptySet()
        }
    }

    fun createCustomCollectionAndMoveSelected(groupName: String) {
        val clean = groupName.trim()
        val ids = selectedIds.value.toList()
        if (clean.isEmpty() || ids.isEmpty()) return
        val firstTrack = uiState.value.standaloneTracks.firstOrNull { it.id in ids }
        viewModelScope.launch {
            val newId = "custom_${System.currentTimeMillis()}"
            collectionDao.upsert(
                CollectionEntity(
                    id = newId,
                    name = clean,
                    author = firstTrack?.author ?: "自定义分组",
                    coverUrl = firstTrack?.coverUrl,
                    totalEpisodes = ids.size,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            trackDao.moveTracksToCollection(ids, newId)
            selectedIds.value = emptySet()
        }
    }

    fun deleteSelectedTracks() {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        val targets = uiState.value.standaloneTracks.filter { it.id in ids }
        viewModelScope.launch {
            targets.forEach { track ->
                if (track.localPath.isNotBlank()) {
                    storageManager.deleteAudioFile(track.localPath)
                }
            }
            trackDao.deleteByIds(ids)
            selectedIds.value = emptySet()
        }
    }
}

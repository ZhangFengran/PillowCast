/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.database.dao.PlaylistDao
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistItemEntity
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackUiState
import io.github.zhangfengran.pillowcast.core.model.AppSettings
import io.github.zhangfengran.pillowcast.core.model.Track
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val playbackController: PlaybackController,
    private val playlistDao: PlaylistDao,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    val playbackState: StateFlow<PlaybackUiState> = playbackController.uiState

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings(),
    )

    val isCurrentFavorite: StateFlow<Boolean> = playbackState
        .map { it.currentTrack?.id }
        .flatMapLatest { trackId ->
            if (trackId == null) {
                flowOf(false)
            } else {
                playlistDao.observeAllWithItems().flatMapLatest { lists ->
                    val favId = lists.firstOrNull { it.playlist.isFavorites }?.playlist?.id
                    if (favId == null) flowOf(false) else playlistDao.observeIsInPlaylist(favId, trackId)
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = false,
        )

    fun toggleFavoriteCurrentTrack() {
        val trackId = playbackState.value.currentTrack?.id ?: return
        viewModelScope.launch {
            val favId = playlistDao.getFavoritesPlaylist()?.id
                ?: playlistDao.insertPlaylist(PlaylistEntity(name = "我的收藏", isFavorites = true))
            if (playlistDao.isInPlaylist(favId, trackId)) {
                playlistDao.removeItem(favId, trackId)
            } else {
                playlistDao.insertItem(PlaylistItemEntity(playlistId = favId, trackId = trackId))
            }
        }
    }

    fun togglePlayPause() = playbackController.togglePlayPause()
    fun seekTo(positionMs: Long) = playbackController.seekTo(positionMs)
    fun rewind() = playbackController.rewind(settings.value.rewindSeconds)
    fun fastForward() = playbackController.fastForward(settings.value.forwardSeconds)
    fun skipToNext() = playbackController.skipToNext()
    fun skipToPrevious() = playbackController.skipToPrevious()
    fun setSpeed(speed: Float) = playbackController.setPlaybackSpeed(speed)
    fun cyclePlaybackMode() = playbackController.cyclePlaybackMode()
    fun setSleepTimerMinutes(minutes: Int) = playbackController.setSleepTimerMinutes(minutes)
    fun setSleepTimerEndOfEpisode() = playbackController.setSleepTimerEndOfEpisode()
    fun setSleepTimerAfterEpisodes(count: Int) = playbackController.setSleepTimerAfterEpisodes(count)
    fun extendSleepTimer(minutes: Int = 10) = playbackController.extendSleepTimer(minutes)
    fun cancelSleepTimer() = playbackController.cancelSleepTimer()
    fun saveCurrentOnlineTrackToLocal() = playbackController.saveCurrentOnlineTrackToLocal()
    fun playFromQueue(track: Track) = playbackController.playTrack(track, playbackState.value.queue)
}

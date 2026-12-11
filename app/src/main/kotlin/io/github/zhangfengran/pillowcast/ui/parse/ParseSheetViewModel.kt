/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.parse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.download.DownloadOutcome
import io.github.zhangfengran.pillowcast.core.media.download.DownloadQueueManager
import io.github.zhangfengran.pillowcast.core.media.download.TrackDownloadManager
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.ParseResult
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.parser.DouyinParser
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import io.github.zhangfengran.pillowcast.parser.VerificationRequiredException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ParseSheetUiState {
    data object Idle : ParseSheetUiState
    data class Parsing(
        val rawInput: String,
        val statusText: String = "正在解析链接…",
    ) : ParseSheetUiState

    data class ParsedSingle(
        val rawInput: String,
        val video: ParsedVideo,
        val alreadyDownloaded: Boolean,
    ) : ParseSheetUiState

    data class ParsedCollection(
        val rawInput: String,
        val mix: ParsedMix,
        val downloadedIds: Set<String>,
        val originVideo: ParsedVideo? = null,
    ) : ParseSheetUiState

    data class Downloading(
        val video: ParsedVideo,
        val status: DownloadStatus,
        val progress: Float,
    ) : ParseSheetUiState

    data class CompletedSingle(
        val track: Track,
        val alreadyExisted: Boolean,
    ) : ParseSheetUiState

    data class BatchEnqueued(
        val collectionName: String,
        val enqueuedCount: Int,
        val skippedCount: Int,
    ) : ParseSheetUiState

    data class VerificationRequired(
        val rawInput: String,
        val verifyUrl: String,
        val mixId: String?,
        val authorName: String?,
        val coverUrl: String?,
        val totalEpisodes: Int?,
        val userAgent: String?,
        val message: String,
    ) : ParseSheetUiState

    data class Error(
        val rawInput: String,
        val message: String,
    ) : ParseSheetUiState
}

@HiltViewModel
class ParseSheetViewModel @Inject constructor(
    private val parser: DouyinParser,
    private val downloadManager: TrackDownloadManager,
    private val downloadQueueManager: DownloadQueueManager,
    private val trackDao: TrackDao,
    private val settingsRepository: SettingsRepository,
    private val playbackController: PlaybackController,
) : ViewModel() {

    private val _state = MutableStateFlow<ParseSheetUiState>(ParseSheetUiState.Idle)
    val state: StateFlow<ParseSheetUiState> = _state.asStateFlow()

    private val _showMobileDataWarning = MutableStateFlow(false)
    val showMobileDataWarning: StateFlow<Boolean> = _showMobileDataWarning.asStateFlow()

    private var pendingOnlineAction: (() -> Unit)? = null

    fun parse(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            _state.value = ParseSheetUiState.Error(rawInput, "请先粘贴抖音或哔哩哔哩链接 / 分享文本")
            return
        }
        val platformHint = PlatformLinkDetector.detect(trimmed)?.platform?.displayName
        val initialStatus = if (platformHint != null) "正在解析${platformHint}链接…" else "正在解析链接…"
        viewModelScope.launch {
            _state.value = ParseSheetUiState.Parsing(trimmed, initialStatus)
            runCatching {
                val result = parser.parseInputResult(trimmed) { loaded, total ->
                    val label = if (total != null && total > 0) {
                        "正在拉取合集列表（已获取 $loaded / $total 集）…"
                    } else {
                        "正在拉取合集列表（已获取 $loaded 集）…"
                    }
                    _state.value = ParseSheetUiState.Parsing(trimmed, label)
                }
                when (result) {
                    is ParseResult.SingleVideo -> {
                        val exists = trackDao.existsDownloaded(result.video.awemeId)
                        _state.value = ParseSheetUiState.ParsedSingle(trimmed, result.video, exists)
                    }
                    is ParseResult.Mix -> {
                        val downloadedIds = trackDao.getAllDownloadedTrackIds().toSet()
                        _state.value = ParseSheetUiState.ParsedCollection(
                            rawInput = trimmed,
                            mix = result.mix,
                            downloadedIds = downloadedIds,
                        )
                    }
                }
            }.onFailure { err ->
                _state.value = if (err is VerificationRequiredException) {
                    ParseSheetUiState.VerificationRequired(
                        rawInput = trimmed,
                        verifyUrl = err.verifyUrl,
                        mixId = err.mixId,
                        authorName = err.authorName,
                        coverUrl = err.coverUrl,
                        totalEpisodes = err.totalEpisodes,
                        userAgent = err.userAgent,
                        message = err.message,
                    )
                } else {
                    ParseSheetUiState.Error(
                        rawInput = trimmed,
                        message = err.message ?: "解析失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun loadMixForVideo(video: ParsedVideo, rawInput: String) {
        val mixId = video.mixInfo?.mixId ?: return
        viewModelScope.launch {
            _state.value = ParseSheetUiState.Parsing(rawInput, "正在拉取合集《${video.mixInfo?.name}》全部集数…")
            runCatching {
                val mix = parser.parseMix(mixId) { loaded, total ->
                    val label = if (total != null && total > 0) {
                        "正在拉取合集列表（已获取 $loaded / $total 集）…"
                    } else {
                        "正在拉取合集列表（已获取 $loaded 集）…"
                    }
                    _state.value = ParseSheetUiState.Parsing(rawInput, label)
                }
                val downloadedIds = trackDao.getAllDownloadedTrackIds().toSet()
                _state.value = ParseSheetUiState.ParsedCollection(
                    rawInput = rawInput,
                    mix = mix,
                    downloadedIds = downloadedIds,
                    originVideo = video,
                )
            }.onFailure { err ->
                _state.value = ParseSheetUiState.Error(
                    rawInput = rawInput,
                    message = err.message ?: "获取合集列表失败，请稍后重试",
                )
            }
        }
    }

    fun loadMixById(mixId: String, mixName: String = "") {
        val canonicalUrl = PlatformLinkDetector.buildCanonicalCollectionUrl(mixId)
        viewModelScope.launch {
            val hint = if (mixName.isNotBlank()) "正在拉取合集《$mixName》集数列表…" else "正在拉取合集列表…"
            _state.value = ParseSheetUiState.Parsing(canonicalUrl, hint)
            runCatching {
                val mix = parser.parseMix(mixId) { loaded, total ->
                    val label = if (total != null && total > 0) {
                        "正在拉取合集列表（已获取 $loaded / $total 集）…"
                    } else {
                        "正在拉取合集列表（已获取 $loaded 集）…"
                    }
                    _state.value = ParseSheetUiState.Parsing(canonicalUrl, label)
                }
                val downloadedIds = trackDao.getAllDownloadedTrackIds().toSet()
                _state.value = ParseSheetUiState.ParsedCollection(
                    rawInput = canonicalUrl,
                    mix = mix,
                    downloadedIds = downloadedIds,
                )
            }.onFailure { err ->
                _state.value = if (err is VerificationRequiredException) {
                    ParseSheetUiState.VerificationRequired(
                        rawInput = canonicalUrl,
                        verifyUrl = err.verifyUrl,
                        mixId = err.mixId,
                        authorName = err.authorName,
                        coverUrl = err.coverUrl,
                        totalEpisodes = err.totalEpisodes,
                        userAgent = err.userAgent,
                        message = err.message,
                    )
                } else {
                    ParseSheetUiState.Error(
                        rawInput = canonicalUrl,
                        message = err.message ?: "拉取合集列表失败",
                    )
                }
            }
        }
    }

    fun onVerifiedMixCaptured(rawInput: String, mix: ParsedMix) {
        viewModelScope.launch {
            val downloadedIds = trackDao.getAllDownloadedTrackIds().toSet()
            _state.value = ParseSheetUiState.ParsedCollection(
                rawInput = rawInput,
                mix = mix,
                downloadedIds = downloadedIds,
            )
        }
    }

    fun startSingleDownload(video: ParsedVideo, sourceUrl: String) {
        viewModelScope.launch {
            _state.value = ParseSheetUiState.Downloading(video, DownloadStatus.DOWNLOADING, 0f)
            when (
                val outcome = downloadManager.downloadSingleVideo(
                    video = video,
                    sourceUrl = sourceUrl,
                    onProgress = { status, progress ->
                        _state.value = ParseSheetUiState.Downloading(video, status, progress)
                    },
                )
            ) {
                is DownloadOutcome.Success -> {
                    _state.value = ParseSheetUiState.CompletedSingle(
                        track = outcome.track,
                        alreadyExisted = outcome.alreadyExisted,
                    )
                }

                is DownloadOutcome.Failure -> {
                    _state.value = ParseSheetUiState.Error(sourceUrl, outcome.message)
                }
            }
        }
    }

    fun enqueueMixEpisodes(mix: ParsedMix, selectedEpisodes: List<ParsedVideo>) {
        viewModelScope.launch {
            val enqueued = downloadQueueManager.enqueueMixEpisodes(mix, selectedEpisodes)
            val skipped = (selectedEpisodes.size - enqueued).coerceAtLeast(0)
            _state.value = ParseSheetUiState.BatchEnqueued(
                collectionName = mix.name,
                enqueuedCount = enqueued,
                skippedCount = skipped,
            )
        }
    }

    fun playOnlineSingle(video: ParsedVideo, onStarted: () -> Unit) {
        requestOnlinePlayback {
            playbackController.playOnlineVideo(video)
            reset()
            onStarted()
        }
    }

    fun playOnlineMix(mix: ParsedMix, onStarted: () -> Unit) {
        requestOnlinePlayback {
            playbackController.playOnlineMix(mix)
            reset()
            onStarted()
        }
    }

    private fun requestOnlinePlayback(action: () -> Unit) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            if (playbackController.isOnMeteredMobileNetwork() && !settings.mobileDataOnlineNoticeShown && !settings.wifiOnlyOnlinePlay) {
                pendingOnlineAction = action
                _showMobileDataWarning.value = true
            } else {
                action()
            }
        }
    }

    fun confirmMobileDataOnlinePlay() {
        viewModelScope.launch {
            settingsRepository.markMobileDataOnlineNoticeShown()
            _showMobileDataWarning.value = false
            pendingOnlineAction?.invoke()
            pendingOnlineAction = null
        }
    }

    fun dismissMobileDataWarning() {
        _showMobileDataWarning.value = false
        pendingOnlineAction = null
    }

    fun playTrack(track: Track) {
        playbackController.playTrack(track)
    }

    fun reset() {
        _state.value = ParseSheetUiState.Idle
    }
}

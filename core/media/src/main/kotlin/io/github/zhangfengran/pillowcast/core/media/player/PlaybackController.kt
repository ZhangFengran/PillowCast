/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.player

import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.PlaybackProgressDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaybackProgressEntity
import io.github.zhangfengran.pillowcast.core.database.entity.TrackEntity
import io.github.zhangfengran.pillowcast.core.database.entity.toDomain
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineAudioCacheManager
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineStreamResolver
import io.github.zhangfengran.pillowcast.core.media.download.DownloadQueueManager
import io.github.zhangfengran.pillowcast.core.model.FileNameSanitizer
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import io.github.zhangfengran.pillowcast.core.model.PlaybackMode
import io.github.zhangfengran.pillowcast.core.model.PlaybackSpeedPresets
import io.github.zhangfengran.pillowcast.core.model.SleepTimerMode
import io.github.zhangfengran.pillowcast.core.model.SleepTimerState
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

data class PlaybackUiState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val playbackMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val shakeExtendedNotice: String? = null,
    val isRefreshingStream: Boolean = false,
    val statusNotice: String? = null,
)

@Singleton
class PlaybackController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val collectionDao: CollectionDao,
    private val progressDao: PlaybackProgressDao,
    private val settingsRepository: SettingsRepository,
    private val onlineStreamResolver: OnlineStreamResolver,
    private val onlineCacheManager: OnlineAudioCacheManager,
    private val downloadQueueManager: DownloadQueueManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    private var controller: MediaController? = null
    private var progressPollingJob: Job? = null
    private var precacheJob: Job? = null
    private var currentQueue: List<Track> = emptyList()
    private var sessionRestored = false
    private var streamRefreshAttempts = 0

    @Volatile
    private var fadeOutDurationMs: Long = 30_000L

    @Volatile
    private var shakeToExtendEnabled: Boolean = true

    @Volatile
    private var rewindOnTimerStopMs: Long = 30_000L

    @Volatile
    private var nightlyAutoTimerEnabled: Boolean = false

    @Volatile
    private var nightlyAutoTimerStartHour: Int = 22

    @Volatile
    private var nightlyAutoTimerMinutes: Int = 30

    @Volatile
    private var activeSkipIntroMs: Long = 0L

    @Volatile
    private var activeSkipOutroMs: Long = 0L

    private var outroSkippedForTrackId: String? = null

    private val sleepTimerController: SleepTimerController = SleepTimerController(
        scope = scope,
        onTimerExpired = {
            val player = controller
            val currentPos = player?.currentPosition ?: _uiState.value.positionMs
            player?.pause()
            shakeDetector.stop()
            val rewoundPos = if (rewindOnTimerStopMs > 0L) {
                (currentPos - rewindOnTimerStopMs).coerceAtLeast(0L)
            } else {
                currentPos.coerceAtLeast(0L)
            }
            if (rewoundPos != currentPos) {
                player?.seekTo(rewoundPos)
                _uiState.update { it.copy(positionMs = rewoundPos) }
            }
            persistCurrentProgress(explicitPosMs = rewoundPos)
        },
        onVolumeChange = { vol ->
            controller?.volume = vol.coerceIn(0f, 1f)
        },
        fadeOutDurationMsProvider = { fadeOutDurationMs },
    )

    private val shakeDetector: ShakeDetector = ShakeDetector(context) {
        if (shakeToExtendEnabled && sleepTimerController.extendByMinutes(10)) {
            showTransientNotice("已摇一摇延长 10 分钟", isShake = true)
        }
    }

    init {
        scope.launch {
            sleepTimerController.state.collect { timerState ->
                _uiState.update { it.copy(sleepTimer = timerState) }
                if (timerState.mode == SleepTimerMode.DURATION && shakeToExtendEnabled) {
                    shakeDetector.start()
                } else {
                    shakeDetector.stop()
                }
            }
        }
        scope.launch {
            settingsRepository.settings.collect { settings ->
                fadeOutDurationMs = settings.sleepFadeOutSeconds * 1000L
                shakeToExtendEnabled = settings.shakeToExtendEnabled
                rewindOnTimerStopMs = settings.rewindOnTimerStopSeconds * 1000L
                nightlyAutoTimerEnabled = settings.nightlyAutoTimerEnabled
                nightlyAutoTimerStartHour = settings.nightlyAutoTimerStartHour
                nightlyAutoTimerMinutes = settings.nightlyAutoTimerMinutes
                if (!shakeToExtendEnabled) {
                    shakeDetector.stop()
                } else if (_uiState.value.sleepTimer.mode == SleepTimerMode.DURATION) {
                    shakeDetector.start()
                }
                if (_uiState.value.currentTrack == null) {
                    _uiState.update {
                        it.copy(
                            playbackSpeed = settings.defaultSpeed,
                            playbackMode = settings.playbackMode,
                        )
                    }
                }
            }
        }
        // Keep in-memory currentTrack & queue synced when an online-only track finishes downloading to local
        scope.launch {
            trackDao.observeAllTracks().collect { allTracks ->
                val current = _uiState.value.currentTrack ?: return@collect
                val byId = allTracks.associateBy { it.track.id }
                val updatedCurrent = byId[current.id]?.toDomain()
                var queueChanged = false
                val updatedQueue = currentQueue.map { item ->
                    val latest = byId[item.id]?.toDomain()
                    if (latest != null && (latest.isOnlineOnly != item.isOnlineOnly || latest.localPath != item.localPath || latest.collectionId != item.collectionId)) {
                        queueChanged = true
                        latest
                    } else {
                        item
                    }
                }
                val currentChanged = updatedCurrent != null && (
                    updatedCurrent.isOnlineOnly != current.isOnlineOnly ||
                        updatedCurrent.localPath != current.localPath ||
                        updatedCurrent.collectionId != current.collectionId
                    )
                if (queueChanged || currentChanged) {
                    currentQueue = updatedQueue
                    _uiState.update { state ->
                        state.copy(
                            currentTrack = if (currentChanged) updatedCurrent else state.currentTrack,
                            queue = updatedQueue,
                        )
                    }
                }
            }
        }
    }

    fun isOnMeteredMobileNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return !isWifi && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun ensureConnected(): MediaController {
        controller?.let { if (it.isConnected) return it }
        val token = SessionToken(context, ComponentName(context, PillowCastPlaybackService::class.java))
        val built = MediaController.Builder(context, token).buildAsync().await()
        built.addListener(playerListener)
        controller = built

        val settings = settingsRepository.settings.first()
        built.playbackParameters = PlaybackParameters(_uiState.value.playbackSpeed, 1.0f)
        applyPlaybackMode(built, settings.playbackMode)
        startProgressPolling()
        return built
    }

    /** Restores last played track and position after process restart (PRD §4.4.6). */
    fun restoreLastSessionIfNeeded() {
        if (sessionRestored) return
        sessionRestored = true
        scope.launch {
            val settings = settingsRepository.settings.first()
            val lastId = settings.lastPlayedTrackId ?: return@launch
            val track = trackDao.getTrackById(lastId)?.toDomain() ?: return@launch
            val queue = if (track.collectionId != null) {
                trackDao.observeTracksByCollection(track.collectionId!!).first().map { it.toDomain() }
            } else {
                trackDao.observeStandaloneTracks().first().map { it.toDomain() }
            }.ifEmpty { listOf(track) }

            val colSpeed = track.collectionId?.let { collectionDao.getById(it)?.customSpeed }
            val resolvedSpeed = PlaybackSpeedPresets.clamp(colSpeed ?: settings.defaultSpeed)

            currentQueue = queue
            val savedPos = progressDao.getByTrackId(track.id)?.positionMs ?: track.progressMs
            _uiState.update {
                it.copy(
                    currentTrack = track,
                    queue = queue,
                    positionMs = savedPos,
                    durationMs = track.durationMs,
                    playbackSpeed = resolvedSpeed,
                )
            }
        }
    }

    /**
     * Streams a parsed single video directly without saving a local audio file (PRD §4.7).
     * Creates an online track record in Room (storing only `awemeId`, never CDN URL) for progress memory.
     */
    fun playOnlineVideo(video: ParsedVideo) {
        scope.launch {
            val existing = trackDao.getTrackById(video.awemeId)?.toDomain()
            if (existing != null && !existing.isOnlineOnly) {
                playTrack(existing, listOf(existing))
                return@launch
            }
            if (!checkOnlineNetworkAllowed()) return@launch

            onlineStreamResolver.seedFromParsedVideo(video)
            val entity = TrackEntity(
                id = video.awemeId,
                collectionId = existing?.collectionId,
                episodeNumber = video.mixInfo?.currentEpisode,
                title = FileNameSanitizer.sanitize(
                    video.title,
                    fallback = PlatformLinkDetector.defaultAudioTitle(video.awemeId),
                ),
                author = video.author,
                coverUrl = video.coverUrl,
                durationMs = video.durationMs,
                localPath = "",
                fileSizeBytes = 0L,
                downloadedAt = System.currentTimeMillis(),
                isCompleted = existing?.isCompleted ?: false,
                isBackgroundMusicOnly = video.isBackgroundMusicOnly,
                isOnlineOnly = true,
            )
            trackDao.upsert(entity)
            val saved = trackDao.getTrackById(video.awemeId)?.toDomain() ?: return@launch
            playTrack(saved, listOf(saved))
        }
    }

    /**
     * Streams a parsed mix online and registers an "online" collection in the library (PRD §4.7.3).
     * Already-downloaded episodes stay local while undownloaded episodes stream & cache on demand.
     */
    fun playOnlineMix(mix: ParsedMix, startIndex: Int = 0) {
        scope.launch {
            if (!checkOnlineNetworkAllowed()) return@launch
            val existingCol = collectionDao.getById(mix.mixId)
            collectionDao.upsert(
                CollectionEntity(
                    id = mix.mixId,
                    name = mix.name,
                    author = mix.author,
                    coverUrl = mix.coverUrl ?: existingCol?.coverUrl,
                    totalEpisodes = maxOf(mix.totalEpisodes, mix.episodes.size, existingCol?.totalEpisodes ?: 0),
                    isSubscribed = existingCol?.isSubscribed ?: false,
                    customSpeed = existingCol?.customSpeed,
                    skipIntroSec = existingCol?.skipIntroSec ?: 0,
                    skipOutroSec = existingCol?.skipOutroSec ?: 0,
                    lastPlayedTrackId = existingCol?.lastPlayedTrackId,
                    updatedAt = System.currentTimeMillis(),
                ),
            )

            val now = System.currentTimeMillis()
            val entities = mix.episodes.mapIndexed { idx, ep ->
                onlineStreamResolver.seedFromParsedVideo(ep)
                TrackEntity(
                    id = ep.awemeId,
                    collectionId = mix.mixId,
                    episodeNumber = ep.mixInfo?.currentEpisode ?: (idx + 1),
                    title = FileNameSanitizer.sanitize(ep.title, fallback = "第 ${idx + 1} 集"),
                    author = ep.author,
                    coverUrl = ep.coverUrl ?: mix.coverUrl,
                    durationMs = ep.durationMs,
                    localPath = "",
                    fileSizeBytes = 0L,
                    downloadedAt = now + idx,
                    isCompleted = false,
                    isBackgroundMusicOnly = ep.isBackgroundMusicOnly,
                    isOnlineOnly = true,
                )
            }
            // Insert online episodes without overwriting any already-downloaded local files
            trackDao.insertAllIgnore(entities)

            val queue = trackDao.observeTracksByCollection(mix.mixId).first().map { it.toDomain() }
            if (queue.isEmpty()) return@launch
            val target = queue.getOrElse(startIndex.coerceIn(0, queue.lastIndex)) { queue.first() }
            playTrack(target, queue)
        }
    }

    fun playTrack(track: Track, queue: List<Track> = listOf(track)) {
        scope.launch {
            if (track.isOnlineOnly && !checkOnlineNetworkAllowed()) return@launch

            val targetQueue = if (queue.any { it.id == track.id }) queue else listOf(track)
            currentQueue = targetQueue
            streamRefreshAttempts = 0

            val savedPos = if (track.isCompleted) {
                0L
            } else {
                progressDao.getByTrackId(track.id)?.positionMs ?: track.progressMs
            }

            startTrackPlayback(
                track = track,
                queue = targetQueue,
                resumePositionMs = savedPos.coerceAtLeast(0L),
                forceRefreshUrl = false,
            )
        }
    }

    private suspend fun startTrackPlayback(
        track: Track,
        queue: List<Track>,
        resumePositionMs: Long,
        forceRefreshUrl: Boolean,
    ) {
        val player = ensureConnected()
        val settings = settingsRepository.settings.first()
        val colEntity = track.collectionId?.let { collectionDao.getById(it) }
        val effectiveSpeed = PlaybackSpeedPresets.clamp(colEntity?.customSpeed ?: settings.defaultSpeed)
        activeSkipIntroMs = (colEntity?.skipIntroSec ?: 0).coerceAtLeast(0) * 1000L
        activeSkipOutroMs = (colEntity?.skipOutroSec ?: 0).coerceAtLeast(0) * 1000L
        outroSkippedForTrackId = null

        val effectiveResumePos = if (activeSkipIntroMs > 0L && resumePositionMs < activeSkipIntroMs) {
            activeSkipIntroMs
        } else {
            resumePositionMs
        }

        val activeIndex = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        val mediaItems: List<MediaItem>

        if (track.isOnlineOnly) {
            _uiState.update {
                it.copy(
                    currentTrack = track,
                    queue = queue,
                    isRefreshingStream = true,
                    statusNotice = if (forceRefreshUrl) "播放地址已过期，正在自动刷新…" else null,
                )
            }
            val resolved = runCatching {
                onlineStreamResolver.resolve(track.id, forceRefresh = forceRefreshUrl)
            }.getOrElse { err ->
                _uiState.update { it.copy(isRefreshingStream = false) }
                showTransientNotice(err.message ?: "在线地址解析失败，请检查网络")
                return
            }
            _uiState.update { it.copy(isRefreshingStream = false, statusNotice = null) }

            mediaItems = listOf(track.toOnlineMediaItem(resolved.url))
            player.volume = 1.0f
            player.setMediaItems(mediaItems, 0, effectiveResumePos)
            schedulePrecacheNextEpisode(queue, activeIndex)
        } else {
            val allLocal = queue.none { it.isOnlineOnly }
            if (allLocal) {
                mediaItems = queue.map { it.toLocalMediaItem() }
                player.volume = 1.0f
                player.setMediaItems(mediaItems, activeIndex, effectiveResumePos)
            } else {
                mediaItems = listOf(track.toLocalMediaItem())
                player.volume = 1.0f
                player.setMediaItems(mediaItems, 0, effectiveResumePos)
                schedulePrecacheNextEpisode(queue, activeIndex)
            }
        }

        player.playbackParameters = PlaybackParameters(effectiveSpeed, 1.0f)
        applyPlaybackMode(player, _uiState.value.playbackMode)
        player.prepare()
        player.play()
        maybeTriggerNightlyAutoTimer()

        settingsRepository.setLastPlayedTrackId(track.id)
        track.collectionId?.let { collectionDao.updateLastPlayedTrack(it, track.id) }

        _uiState.update {
            it.copy(
                currentTrack = track,
                queue = queue,
                isPlaying = true,
                positionMs = effectiveResumePos,
                durationMs = track.durationMs,
                playbackSpeed = effectiveSpeed,
            )
        }
    }

    /**
     * Converts the current online-only track into a permanent local `.m4a` file,
     * reusing the SimpleCache data if fully cached (PRD §4.7.3).
     */
    fun saveCurrentOnlineTrackToLocal() {
        val track = _uiState.value.currentTrack ?: return
        if (!track.isOnlineOnly) {
            showTransientNotice("该音频已保存在本地")
            return
        }
        scope.launch {
            val colName = track.collectionId?.let { collectionDao.getById(it)?.name }
            val resolved = runCatching { onlineStreamResolver.resolve(track.id) }.getOrNull()
            val video = ParsedVideo(
                awemeId = track.id,
                title = track.title,
                author = track.author,
                coverUrl = track.coverUrl,
                durationMs = track.durationMs,
                audioOnlyUrl = if (resolved?.isAudioOnly == true && !resolved.isBackgroundMusicOnly) resolved.url else null,
                videoUrl = if (resolved?.isAudioOnly == false) resolved.url else null,
                fallbackMusicUrl = if (resolved?.isBackgroundMusicOnly == true) resolved.url else null,
                requestHeaders = resolved?.requestHeaders.orEmpty(),
            )
            val queued = downloadQueueManager.enqueueSingleVideo(
                video = video,
                collectionId = track.collectionId,
                collectionName = colName,
                episodeNumber = track.episodeNumber,
            )
            if (queued) {
                showTransientNotice("已加入转存任务（优先复用播放缓存）")
            } else {
                showTransientNotice("该音频正在下载队列中或已保存")
            }
        }
    }

    fun togglePlayPause() {
        scope.launch {
            val player = ensureConnected()
            if (player.mediaItemCount == 0) {
                val track = _uiState.value.currentTrack ?: return@launch
                playTrack(track, _uiState.value.queue.ifEmpty { listOf(track) })
                return@launch
            }
            if (player.isPlaying) {
                player.pause()
                persistCurrentProgress()
            } else {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                player.volume = 1.0f
                player.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        scope.launch {
            val player = ensureConnected()
            val target = positionMs.coerceAtLeast(0L)
            player.seekTo(target)
            _uiState.update { it.copy(positionMs = target) }
            persistCurrentProgress(explicitPosMs = target)
        }
    }

    fun rewind(seconds: Int) {
        val target = (_uiState.value.positionMs - seconds * 1000L).coerceAtLeast(0L)
        seekTo(target)
    }

    fun fastForward(seconds: Int) {
        val duration = _uiState.value.durationMs
        val raw = _uiState.value.positionMs + seconds * 1000L
        val target = if (duration > 0L) raw.coerceAtMost(duration) else raw
        seekTo(target)
    }

    fun skipToNext() {
        scope.launch {
            persistCurrentProgress()
            val current = _uiState.value.currentTrack ?: return@launch
            val queue = currentQueue
            val idx = queue.indexOfFirst { it.id == current.id }
            val player = ensureConnected()

            // If mixed/online queue is played one item at a time, advance manually via currentQueue
            if (player.mediaItemCount <= 1 && queue.size > 1 && idx >= 0) {
                val nextIdx = computeNextIndex(idx, queue.size, _uiState.value.playbackMode)
                if (nextIdx != null) {
                    playTrack(queue[nextIdx], queue)
                }
                return@launch
            }

            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.play()
            }
        }
    }

    fun skipToPrevious() {
        scope.launch {
            persistCurrentProgress()
            val player = ensureConnected()
            if (player.currentPosition > 5_000L) {
                player.seekTo(0L)
                return@launch
            }
            val current = _uiState.value.currentTrack ?: return@launch
            val queue = currentQueue
            val idx = queue.indexOfFirst { it.id == current.id }
            if (player.mediaItemCount <= 1 && queue.size > 1 && idx > 0) {
                playTrack(queue[idx - 1], queue)
                return@launch
            }
            if (player.hasPreviousMediaItem()) {
                player.seekToPreviousMediaItem()
                player.play()
            } else {
                player.seekTo(0L)
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = PlaybackSpeedPresets.clamp(speed)
        _uiState.update { it.copy(playbackSpeed = clamped) }
        controller?.playbackParameters = PlaybackParameters(clamped, 1.0f)
        val activeCollectionId = _uiState.value.currentTrack?.collectionId
        scope.launch {
            if (activeCollectionId != null) {
                collectionDao.updateCustomSpeed(activeCollectionId, clamped)
            } else {
                settingsRepository.setDefaultSpeed(clamped)
            }
        }
    }

    fun cyclePlaybackMode() {
        val modes = PlaybackMode.entries
        val next = modes[(modes.indexOf(_uiState.value.playbackMode) + 1) % modes.size]
        setPlaybackMode(next)
    }

    fun setPlaybackMode(mode: PlaybackMode) {
        _uiState.update { it.copy(playbackMode = mode) }
        controller?.let { applyPlaybackMode(it, mode) }
        scope.launch {
            settingsRepository.setPlaybackMode(mode)
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerController.setPlaybackActive(_uiState.value.isPlaying)
        sleepTimerController.startMinutes(minutes)
    }
    fun setSleepTimerEndOfEpisode() = sleepTimerController.startEndOfEpisode()
    fun setSleepTimerAfterEpisodes(count: Int) = sleepTimerController.startAfterEpisodes(count)
    fun extendSleepTimer(minutes: Int = 10) = sleepTimerController.extendByMinutes(minutes)
    fun cancelSleepTimer() = sleepTimerController.cancel()

    fun refreshActiveCollectionSkipRules(collectionId: String, skipIntroSec: Int, skipOutroSec: Int) {
        if (_uiState.value.currentTrack?.collectionId == collectionId) {
            activeSkipIntroMs = skipIntroSec.coerceAtLeast(0) * 1000L
            activeSkipOutroMs = skipOutroSec.coerceAtLeast(0) * 1000L
        }
    }

    private fun maybeTriggerNightlyAutoTimer() {
        if (!nightlyAutoTimerEnabled || sleepTimerController.state.value.isActive) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val inNightWindow = if (nightlyAutoTimerStartHour >= 12) {
            hour >= nightlyAutoTimerStartHour || hour < 6
        } else {
            hour in nightlyAutoTimerStartHour until 6
        }
        if (inNightWindow) {
            sleepTimerController.setPlaybackActive(true)
            sleepTimerController.startMinutes(nightlyAutoTimerMinutes)
            showTransientNotice("已自动开启每晚 $nightlyAutoTimerMinutes 分钟助眠定时")
        }
    }

    private suspend fun checkOnlineNetworkAllowed(): Boolean {
        val settings = settingsRepository.settings.first()
        if (settings.wifiOnlyOnlinePlay && isOnMeteredMobileNetwork()) {
            showTransientNotice("已开启「仅 Wi-Fi 在线听」，当前处于移动网络")
            return false
        }
        return true
    }

    private fun schedulePrecacheNextEpisode(queue: List<Track>, currentIndex: Int) {
        precacheJob?.cancel()
        val nextTrack = queue.getOrNull(currentIndex + 1) ?: return
        if (!nextTrack.isOnlineOnly) return
        precacheJob = scope.launch(Dispatchers.IO) {
            delay(2_500L)
            runCatching {
                val stream = onlineStreamResolver.resolve(nextTrack.id)
                onlineCacheManager.precacheTrack(nextTrack.id, stream.url, stream.requestHeaders)
            }
        }
    }

    private fun computeNextIndex(currentIndex: Int, size: Int, mode: PlaybackMode): Int? = when (mode) {
        PlaybackMode.SEQUENTIAL -> (currentIndex + 1).takeIf { it < size }
        PlaybackMode.REPEAT_ONE -> currentIndex
        PlaybackMode.REPEAT_ALL -> (currentIndex + 1) % size
        PlaybackMode.SHUFFLE -> if (size <= 1) 0 else ((0 until size) - currentIndex).random()
    }

    private fun showTransientNotice(message: String, isShake: Boolean = false) {
        _uiState.update {
            if (isShake) it.copy(shakeExtendedNotice = message) else it.copy(statusNotice = message)
        }
        scope.launch {
            delay(3_500L)
            _uiState.update {
                if (isShake) it.copy(shakeExtendedNotice = null) else it.copy(statusNotice = null)
            }
        }
    }

    private fun applyPlaybackMode(player: Player, mode: PlaybackMode) {
        when (mode) {
            PlaybackMode.SEQUENTIAL -> {
                player.repeatMode = Player.REPEAT_MODE_OFF
                player.shuffleModeEnabled = false
            }
            PlaybackMode.REPEAT_ONE -> {
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.shuffleModeEnabled = false
            }
            PlaybackMode.REPEAT_ALL -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = false
            }
            PlaybackMode.SHUFFLE -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = true
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            sleepTimerController.setPlaybackActive(isPlaying)
            if (isPlaying) {
                streamRefreshAttempts = 0
            } else {
                persistCurrentProgress()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val current = _uiState.value.currentTrack ?: return
            if (!current.isOnlineOnly) {
                showTransientNotice("音频播放失败：${error.errorCodeName}")
                return
            }

            // Automatic silent CDN URL refresh on 403/expiration (PRD §4.7.2 & §4.7.4)
            if (streamRefreshAttempts < 2 && isNetworkAvailable()) {
                streamRefreshAttempts++
                val resumePos = _uiState.value.positionMs.coerceAtLeast(0L)
                onlineStreamResolver.invalidate(current.id)
                scope.launch {
                    startTrackPlayback(
                        track = current,
                        queue = currentQueue.ifEmpty { listOf(current) },
                        resumePositionMs = resumePos,
                        forceRefreshUrl = true,
                    )
                }
            } else {
                showTransientNotice(
                    if (!isNetworkAvailable()) "网络已断开，恢复网络后点击播放继续" else "在线播放出错，请重试或下载到本地",
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val previousTrack = _uiState.value.currentTrack
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                if (previousTrack != null) {
                    scope.launch { trackDao.setCompleted(previousTrack.id, true) }
                }
                if (sleepTimerController.notifyEpisodeEnded()) {
                    return
                }
            }
            val newId = mediaItem?.mediaId ?: return
            val matched = currentQueue.firstOrNull { it.id == newId }
            _uiState.update {
                it.copy(
                    currentTrack = matched ?: it.currentTrack,
                    positionMs = controller?.currentPosition ?: 0L,
                    durationMs = controller?.duration?.takeIf { d -> d > 0 } ?: (matched?.durationMs ?: 0L),
                )
            }
            scope.launch {
                settingsRepository.setLastPlayedTrackId(newId)
                matched?.collectionId?.let { collectionDao.updateLastPlayedTrack(it, newId) }
                outroSkippedForTrackId = null
                val saved = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                    progressDao.getByTrackId(newId)?.positionMs ?: 0L
                } else {
                    0L
                }
                val startPos = if (saved > 0L && matched?.isCompleted != true) {
                    maxOf(saved, activeSkipIntroMs)
                } else {
                    activeSkipIntroMs
                }
                if (startPos > 0L) {
                    controller?.seekTo(startPos)
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = controller ?: return
            val dur = player.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
            _uiState.update { it.copy(durationMs = dur) }
            if (playbackState == Player.STATE_ENDED) {
                val current = _uiState.value.currentTrack
                if (current != null) {
                    scope.launch {
                        trackDao.setCompleted(current.id, true)
                        progressDao.upsert(PlaybackProgressEntity(current.id, 0L, System.currentTimeMillis()))
                    }
                }
                if (sleepTimerController.notifyEpisodeEnded()) {
                    return
                }
                // Auto-advance for single-item online/mixed queue playback
                if (current != null && player.mediaItemCount <= 1 && currentQueue.size > 1) {
                    val idx = currentQueue.indexOfFirst { it.id == current.id }
                    val nextIdx = if (idx >= 0) computeNextIndex(idx, currentQueue.size, _uiState.value.playbackMode) else null
                    if (nextIdx != null) {
                        playTrack(currentQueue[nextIdx], currentQueue)
                    }
                }
            }
        }
    }

    private fun startProgressPolling() {
        if (progressPollingJob?.isActive == true) return
        progressPollingJob = scope.launch {
            var tickCount = 0
            while (isActive) {
                val player = controller
                if (player != null && player.isConnected) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
                    _uiState.update {
                        it.copy(
                            positionMs = pos,
                            durationMs = dur,
                            isPlaying = player.isPlaying,
                        )
                    }
                    if (player.isPlaying) {
                        // Collection skip-outro check (PRD §4.4.5)
                        val currentTrack = _uiState.value.currentTrack
                        if (
                            currentTrack != null &&
                            activeSkipOutroMs > 0L &&
                            dur > activeSkipIntroMs + activeSkipOutroMs + 5_000L &&
                            pos >= dur - activeSkipOutroMs &&
                            outroSkippedForTrackId != currentTrack.id
                        ) {
                            outroSkippedForTrackId = currentTrack.id
                            scope.launch { trackDao.setCompleted(currentTrack.id, true) }
                            if (!sleepTimerController.notifyEpisodeEnded()) {
                                skipToNext()
                            }
                        }

                        tickCount++
                        if (tickCount % 6 == 0) {
                            persistCurrentProgress(explicitPosMs = pos, explicitDurationMs = dur)
                        }
                    }
                }
                delay(500L)
            }
        }
    }

    private fun persistCurrentProgress(
        explicitPosMs: Long? = null,
        explicitDurationMs: Long? = null,
    ) {
        val track = _uiState.value.currentTrack ?: return
        val pos = explicitPosMs ?: controller?.currentPosition ?: _uiState.value.positionMs
        val dur = explicitDurationMs ?: controller?.duration?.takeIf { it > 0L } ?: _uiState.value.durationMs
        scope.launch {
            progressDao.upsert(
                PlaybackProgressEntity(
                    trackId = track.id,
                    positionMs = pos.coerceAtLeast(0L),
                    lastPlayedAt = System.currentTimeMillis(),
                ),
            )
            if (dur > 0L && pos >= (dur * 0.98f).toLong()) {
                trackDao.setCompleted(track.id, true)
            }
        }
    }

    private fun Track.toLocalMediaItem(): MediaItem {
        val uri = if (localPath.startsWith("content://") || localPath.startsWith("http")) {
            Uri.parse(localPath)
        } else {
            Uri.fromFile(File(localPath))
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .setMediaMetadata(buildMetadata())
            .build()
    }

    private fun Track.toOnlineMediaItem(streamUrl: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setUri(Uri.parse(streamUrl))
            .setCustomCacheKey(id)
            .setMediaMetadata(buildMetadata())
            .build()

    private fun Track.buildMetadata(): MediaMetadata =
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(author)
            .setArtworkUri(coverUrl?.let { Uri.parse(it) })
            .build()
}

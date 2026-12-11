/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.datastore.SecureBilibiliCookieStorage
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.backup.LibraryBackupManager
import io.github.zhangfengran.pillowcast.core.media.backup.StorageStats
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineAudioCacheManager
import io.github.zhangfengran.pillowcast.core.media.update.CollectionUpdateManager
import io.github.zhangfengran.pillowcast.core.model.AppSettings
import io.github.zhangfengran.pillowcast.core.model.BilibiliAccountProfile
import io.github.zhangfengran.pillowcast.core.model.StorageLocation
import io.github.zhangfengran.pillowcast.update.AppUpdateChecker
import io.github.zhangfengran.pillowcast.update.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val bilibiliCookieStorage: SecureBilibiliCookieStorage,
    private val onlineCacheManager: OnlineAudioCacheManager,
    private val libraryBackupManager: LibraryBackupManager,
    private val collectionUpdateManager: CollectionUpdateManager,
    private val appUpdateChecker: AppUpdateChecker,
) : ViewModel() {

    val bilibiliProfile: StateFlow<BilibiliAccountProfile> = bilibiliCookieStorage.profile

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings(),
    )

    private val _storageStats = MutableStateFlow(StorageStats())
    val storageStats: StateFlow<StorageStats> = _storageStats.asStateFlow()

    private val _backupMessage = MutableStateFlow<String?>(null)
    val backupMessage: StateFlow<String?> = _backupMessage.asStateFlow()

    private val _checkingAppUpdate = MutableStateFlow(false)
    val checkingAppUpdate: StateFlow<Boolean> = _checkingAppUpdate.asStateFlow()

    private val _updateCheckResult = MutableStateFlow<UpdateCheckResult?>(null)
    val updateCheckResult: StateFlow<UpdateCheckResult?> = _updateCheckResult.asStateFlow()

    init {
        refreshStorageStats()
    }

    fun checkForAppUpdates() {
        if (_checkingAppUpdate.value) return
        viewModelScope.launch {
            _checkingAppUpdate.value = true
            _updateCheckResult.value = appUpdateChecker.checkLatestRelease()
            _checkingAppUpdate.value = false
        }
    }

    fun dismissUpdateDialog() {
        _updateCheckResult.value = null
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            _storageStats.value = libraryBackupManager.getStorageStats()
        }
    }

    fun clearOnlineCache() {
        viewModelScope.launch {
            onlineCacheManager.clearCache()
            refreshStorageStats()
        }
    }

    fun exportLibraryToUri(uri: Uri) {
        viewModelScope.launch {
            _backupMessage.value = "正在导出资料库…"
            runCatching {
                val jsonText = libraryBackupManager.exportToJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonText.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入目标文件")
                }
            }.onSuccess {
                _backupMessage.value = "资料库 JSON 导出成功（不含任何 Cookie 或隐私凭证）"
            }.onFailure { err ->
                _backupMessage.value = "导出失败：${err.message}"
            }
        }
    }

    fun importLibraryFromUri(uri: Uri) {
        viewModelScope.launch {
            _backupMessage.value = "正在导入资料库…"
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("无法读取备份文件")
                }
                libraryBackupManager.importFromJson(raw)
            }.onSuccess { summary ->
                refreshStorageStats()
                _backupMessage.value = "导入成功：${summary.collectionsImported} 个合集、${summary.tracksImported} 条音频、${summary.progressImported} 条进度、${summary.playlistsImported} 个歌单"
            }.onFailure { err ->
                _backupMessage.value = "导入失败：${err.message ?: "JSON 格式无效"}"
            }
        }
    }

    fun setStorageLocation(location: StorageLocation) {
        viewModelScope.launch { settingsRepository.setStorageLocation(location) }
    }

    fun setDefaultSpeed(speed: Float) {
        viewModelScope.launch { settingsRepository.setDefaultSpeed(speed) }
    }

    fun setRewindSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setRewindSeconds(seconds) }
    }

    fun setForwardSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setForwardSeconds(seconds) }
    }

    fun setPauseOnAudioNoisy(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setPauseOnAudioNoisy(enabled) }
    }

    fun setCustomParserEndpoint(endpoint: String) {
        viewModelScope.launch { settingsRepository.setCustomParserEndpoint(endpoint) }
    }

    fun setWriteMetadataTags(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWriteMetadataTags(enabled) }
    }

    fun setWifiOnlyDownload(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWifiOnlyDownload(enabled) }
    }

    fun setMaxConcurrentDownloads(count: Int) {
        viewModelScope.launch { settingsRepository.setMaxConcurrentDownloads(count) }
    }

    fun setSleepFadeOutSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setSleepFadeOutSeconds(seconds) }
    }

    fun setShakeToExtendEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setShakeToExtendEnabled(enabled) }
    }

    fun markKeepAliveGuideShown() {
        viewModelScope.launch { settingsRepository.markKeepAliveGuideShown() }
    }

    fun setWifiOnlyOnlinePlay(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWifiOnlyOnlinePlay(enabled) }
    }

    fun setOnlineCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { settingsRepository.setOnlineCacheLimitMb(limitMb) }
    }

    fun setClipboardAutoDetectEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setClipboardAutoDetectEnabled(enabled) }
    }

    fun setAutoCheckCollectionUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoCheckCollectionUpdates(enabled)
            collectionUpdateManager.syncPeriodicUpdateSchedule(enabled)
        }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSkipSilenceEnabled(enabled) }
    }

    fun setVolumeNormalizationEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setVolumeNormalizationEnabled(enabled) }
    }

    fun setRewindOnTimerStopSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setRewindOnTimerStopSeconds(seconds) }
    }

    fun setNightlyAutoTimer(enabled: Boolean, startHour: Int? = null, minutes: Int? = null) {
        viewModelScope.launch { settingsRepository.setNightlyAutoTimer(enabled, startHour, minutes) }
    }
}

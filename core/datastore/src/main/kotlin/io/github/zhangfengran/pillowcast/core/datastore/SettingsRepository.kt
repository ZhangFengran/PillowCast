/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.model.AppSettings
import io.github.zhangfengran.pillowcast.core.model.PlaybackMode
import io.github.zhangfengran.pillowcast.core.model.PlaybackSpeedPresets
import io.github.zhangfengran.pillowcast.core.model.StorageLocation
import io.github.zhangfengran.pillowcast.core.model.TrackSortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "pillowcast_settings")

@Singleton
class SettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private object Keys {
        val STORAGE_LOCATION = stringPreferencesKey("storage_location")
        val DEFAULT_SPEED = floatPreferencesKey("default_speed")
        val REWIND_SECONDS = intPreferencesKey("rewind_seconds")
        val FORWARD_SECONDS = intPreferencesKey("forward_seconds")
        val PAUSE_ON_AUDIO_NOISY = booleanPreferencesKey("pause_on_audio_noisy")
        val CUSTOM_PARSER_ENDPOINT = stringPreferencesKey("custom_parser_endpoint")
        val TRACK_SORT_ORDER = stringPreferencesKey("track_sort_order")
        val PLAYBACK_MODE = stringPreferencesKey("playback_mode")
        val LAST_PLAYED_TRACK_ID = stringPreferencesKey("last_played_track_id")
        val WRITE_METADATA_TAGS = booleanPreferencesKey("write_metadata_tags")
        val WIFI_ONLY_DOWNLOAD = booleanPreferencesKey("wifi_only_download")
        val MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        val SLEEP_FADE_OUT_SECONDS = intPreferencesKey("sleep_fade_out_seconds")
        val SHAKE_TO_EXTEND_ENABLED = booleanPreferencesKey("shake_to_extend_enabled")
        val KEEP_ALIVE_GUIDE_SHOWN = booleanPreferencesKey("keep_alive_guide_shown")
        val WIFI_ONLY_ONLINE_PLAY = booleanPreferencesKey("wifi_only_online_play")
        val ONLINE_CACHE_LIMIT_MB = intPreferencesKey("online_cache_limit_mb")
        val MOBILE_DATA_ONLINE_NOTICE_SHOWN = booleanPreferencesKey("mobile_data_online_notice_shown")
        val CLIPBOARD_AUTO_DETECT = booleanPreferencesKey("clipboard_auto_detect")
        val AUTO_CHECK_COLLECTION_UPDATES = booleanPreferencesKey("auto_check_collection_updates")
        val SKIP_SILENCE_ENABLED = booleanPreferencesKey("skip_silence_enabled")
        val VOLUME_NORMALIZATION_ENABLED = booleanPreferencesKey("volume_normalization_enabled")
        val REWIND_ON_TIMER_STOP_SECONDS = intPreferencesKey("rewind_on_timer_stop_seconds")
        val NIGHTLY_AUTO_TIMER_ENABLED = booleanPreferencesKey("nightly_auto_timer_enabled")
        val NIGHTLY_AUTO_TIMER_START_HOUR = intPreferencesKey("nightly_auto_timer_start_hour")
        val NIGHTLY_AUTO_TIMER_MINUTES = intPreferencesKey("nightly_auto_timer_minutes")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            storageLocation = prefs[Keys.STORAGE_LOCATION]
                ?.let { runCatching { StorageLocation.valueOf(it) }.getOrNull() }
                ?: StorageLocation.PUBLIC_MUSIC,
            defaultSpeed = PlaybackSpeedPresets.clamp(prefs[Keys.DEFAULT_SPEED] ?: 1.0f),
            rewindSeconds = (prefs[Keys.REWIND_SECONDS] ?: 15).coerceIn(5, 60),
            forwardSeconds = (prefs[Keys.FORWARD_SECONDS] ?: 30).coerceIn(5, 60),
            pauseOnAudioNoisy = prefs[Keys.PAUSE_ON_AUDIO_NOISY] ?: true,
            customParserEndpoint = prefs[Keys.CUSTOM_PARSER_ENDPOINT].orEmpty(),
            trackSortOrder = prefs[Keys.TRACK_SORT_ORDER]
                ?.let { runCatching { TrackSortOrder.valueOf(it) }.getOrNull() }
                ?: TrackSortOrder.DOWNLOAD_TIME_DESC,
            playbackMode = prefs[Keys.PLAYBACK_MODE]
                ?.let { runCatching { PlaybackMode.valueOf(it) }.getOrNull() }
                ?: PlaybackMode.SEQUENTIAL,
            lastPlayedTrackId = prefs[Keys.LAST_PLAYED_TRACK_ID],
            writeMetadataTags = prefs[Keys.WRITE_METADATA_TAGS] ?: true,
            wifiOnlyDownload = prefs[Keys.WIFI_ONLY_DOWNLOAD] ?: false,
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: 2).coerceIn(1, 3),
            sleepFadeOutSeconds = (prefs[Keys.SLEEP_FADE_OUT_SECONDS] ?: 30).coerceIn(0, 60),
            shakeToExtendEnabled = prefs[Keys.SHAKE_TO_EXTEND_ENABLED] ?: true,
            keepAliveGuideShown = prefs[Keys.KEEP_ALIVE_GUIDE_SHOWN] ?: false,
            wifiOnlyOnlinePlay = prefs[Keys.WIFI_ONLY_ONLINE_PLAY] ?: false,
            onlineCacheLimitMb = (prefs[Keys.ONLINE_CACHE_LIMIT_MB] ?: 500).coerceIn(100, 4096),
            mobileDataOnlineNoticeShown = prefs[Keys.MOBILE_DATA_ONLINE_NOTICE_SHOWN] ?: false,
            clipboardAutoDetectEnabled = prefs[Keys.CLIPBOARD_AUTO_DETECT] ?: true,
            autoCheckCollectionUpdates = prefs[Keys.AUTO_CHECK_COLLECTION_UPDATES] ?: true,
            skipSilenceEnabled = prefs[Keys.SKIP_SILENCE_ENABLED] ?: false,
            volumeNormalizationEnabled = prefs[Keys.VOLUME_NORMALIZATION_ENABLED] ?: false,
            rewindOnTimerStopSeconds = (prefs[Keys.REWIND_ON_TIMER_STOP_SECONDS] ?: 30).coerceIn(0, 120),
            nightlyAutoTimerEnabled = prefs[Keys.NIGHTLY_AUTO_TIMER_ENABLED] ?: false,
            nightlyAutoTimerStartHour = (prefs[Keys.NIGHTLY_AUTO_TIMER_START_HOUR] ?: 22).coerceIn(0, 23),
            nightlyAutoTimerMinutes = (prefs[Keys.NIGHTLY_AUTO_TIMER_MINUTES] ?: 30).coerceIn(10, 120),
        )
    }

    suspend fun setStorageLocation(location: StorageLocation) {
        context.settingsDataStore.edit { it[Keys.STORAGE_LOCATION] = location.name }
    }

    suspend fun setDefaultSpeed(speed: Float) {
        context.settingsDataStore.edit { it[Keys.DEFAULT_SPEED] = PlaybackSpeedPresets.clamp(speed) }
    }

    suspend fun setRewindSeconds(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.REWIND_SECONDS] = seconds.coerceIn(5, 60) }
    }

    suspend fun setForwardSeconds(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.FORWARD_SECONDS] = seconds.coerceIn(5, 60) }
    }

    suspend fun setPauseOnAudioNoisy(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.PAUSE_ON_AUDIO_NOISY] = enabled }
    }

    suspend fun setCustomParserEndpoint(endpoint: String) {
        context.settingsDataStore.edit { it[Keys.CUSTOM_PARSER_ENDPOINT] = endpoint.trim() }
    }

    suspend fun setTrackSortOrder(order: TrackSortOrder) {
        context.settingsDataStore.edit { it[Keys.TRACK_SORT_ORDER] = order.name }
    }

    suspend fun setPlaybackMode(mode: PlaybackMode) {
        context.settingsDataStore.edit { it[Keys.PLAYBACK_MODE] = mode.name }
    }

    suspend fun setLastPlayedTrackId(trackId: String?) {
        context.settingsDataStore.edit {
            if (trackId == null) {
                it.remove(Keys.LAST_PLAYED_TRACK_ID)
            } else {
                it[Keys.LAST_PLAYED_TRACK_ID] = trackId
            }
        }
    }

    suspend fun setWriteMetadataTags(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WRITE_METADATA_TAGS] = enabled }
    }

    suspend fun setWifiOnlyDownload(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY_DOWNLOAD] = enabled }
    }

    suspend fun setMaxConcurrentDownloads(count: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT_DOWNLOADS] = count.coerceIn(1, 3) }
    }

    suspend fun setSleepFadeOutSeconds(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.SLEEP_FADE_OUT_SECONDS] = seconds.coerceIn(0, 60) }
    }

    suspend fun setShakeToExtendEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SHAKE_TO_EXTEND_ENABLED] = enabled }
    }

    suspend fun markKeepAliveGuideShown() {
        context.settingsDataStore.edit { it[Keys.KEEP_ALIVE_GUIDE_SHOWN] = true }
    }

    suspend fun setWifiOnlyOnlinePlay(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY_ONLINE_PLAY] = enabled }
    }

    suspend fun setOnlineCacheLimitMb(limitMb: Int) {
        context.settingsDataStore.edit { it[Keys.ONLINE_CACHE_LIMIT_MB] = limitMb.coerceIn(100, 4096) }
    }

    suspend fun markMobileDataOnlineNoticeShown() {
        context.settingsDataStore.edit { it[Keys.MOBILE_DATA_ONLINE_NOTICE_SHOWN] = true }
    }

    suspend fun setClipboardAutoDetectEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CLIPBOARD_AUTO_DETECT] = enabled }
    }

    suspend fun setAutoCheckCollectionUpdates(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_CHECK_COLLECTION_UPDATES] = enabled }
    }

    suspend fun setSkipSilenceEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SKIP_SILENCE_ENABLED] = enabled }
    }

    suspend fun setVolumeNormalizationEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.VOLUME_NORMALIZATION_ENABLED] = enabled }
    }

    suspend fun setRewindOnTimerStopSeconds(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.REWIND_ON_TIMER_STOP_SECONDS] = seconds.coerceIn(0, 120) }
    }

    suspend fun setNightlyAutoTimer(enabled: Boolean, startHour: Int? = null, minutes: Int? = null) {
        context.settingsDataStore.edit {
            it[Keys.NIGHTLY_AUTO_TIMER_ENABLED] = enabled
            if (startHour != null) it[Keys.NIGHTLY_AUTO_TIMER_START_HOUR] = startHour.coerceIn(0, 23)
            if (minutes != null) it[Keys.NIGHTLY_AUTO_TIMER_MINUTES] = minutes.coerceIn(10, 120)
        }
    }
}

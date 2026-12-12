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

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dagger.hilt.android.AndroidEntryPoint
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineAudioCacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground Media3 [MediaSessionService] providing:
 * - Background & screen-off playback (local `.m4a` and online stream-while-caching via SimpleCache)
 * - Increased buffer window (up to 3 minutes) to handle night-time Wi-Fi drops
 * - Skip silence (`skipSilenceEnabled`) and loudness normalization (`LoudnessEnhancer`)
 * - Notification/lockscreen controls, Bluetooth/headset buttons, audio focus, and noisy-audio pause
 */
@AndroidEntryPoint
class PillowCastPlaybackService : MediaSessionService() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var onlineCacheManager: OnlineAudioCacheManager

    private var mediaSession: MediaSession? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var volumeNormalizationEnabled: Boolean = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 180_000,
                /* bufferForPlaybackMs = */ 2_000,
                /* bufferForPlaybackAfterRebufferMs = */ 4_000,
            )
            .build()

        val mediaSourceFactory = DefaultMediaSourceFactory(
            onlineCacheManager.buildPlaybackDataSourceFactory(),
        )

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                applyLoudnessEnhancer(audioSessionId, volumeNormalizationEnabled)
            }
        })

        serviceScope.launch {
            settingsRepository.settings
                .map { Triple(it.pauseOnAudioNoisy, it.skipSilenceEnabled, it.volumeNormalizationEnabled) }
                .distinctUntilChanged()
                .collect { (noisyPause, skipSilence, normalize) ->
                    player.setHandleAudioBecomingNoisy(noisyPause)
                    player.skipSilenceEnabled = skipSilence
                    volumeNormalizationEnabled = normalize
                    applyLoudnessEnhancer(player.audioSessionId, normalize)
                }
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val sessionBuilder = MediaSession.Builder(this, SmoothFadePlayer(player, serviceScope))
        if (sessionActivityPendingIntent != null) {
            sessionBuilder.setSessionActivity(sessionActivityPendingIntent)
        }
        mediaSession = sessionBuilder.build()
    }

    private fun applyLoudnessEnhancer(audioSessionId: Int, enabled: Boolean) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId <= 0) return
        runCatching {
            if (!enabled) {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null
                return
            }
            if (loudnessEnhancer == null) {
                loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                    setTargetGain(350) // Gentle +3.5 dB speech leveling
                }
            }
            loudnessEnhancer?.enabled = true
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        runCatching {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
        }
        mediaSession?.run {
            (player as? SmoothFadePlayer)?.cancelFade()
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    @UnstableApi
    private class SmoothFadePlayer(
        wrapped: Player,
        scope: CoroutineScope,
    ) : ForwardingPlayer(wrapped) {

        private val fader = PlaybackVolumeFader(
            scope = scope,
            getVolume = { super.getVolume() },
            setVolume = { vol -> super.setVolume(vol) },
            isPlaying = { super.isPlaying() },
            doPause = { super.pause() },
            doStop = { super.stop() },
            doPlay = { super.play() },
        )

        fun cancelFade() {
            fader.cancel()
        }

        override fun setVolume(volume: Float) {
            fader.onExternalVolumeSet(volume)
        }

        override fun pause() {
            fader.requestPause()
        }

        override fun stop() {
            fader.requestStop()
        }

        override fun play() {
            fader.requestPlay()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) {
                fader.requestPlay()
            } else {
                fader.requestPause()
            }
        }
    }
}

/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.zhangfengran.pillowcast.core.datastore.SecureBilibiliCookieStorage
import io.github.zhangfengran.pillowcast.core.datastore.SettingsRepository
import io.github.zhangfengran.pillowcast.core.media.auth.BilibiliSessionKeepAliveManager
import io.github.zhangfengran.pillowcast.core.media.player.PlaybackController
import io.github.zhangfengran.pillowcast.parser.PlatformLinkDetector
import io.github.zhangfengran.pillowcast.ui.account.BilibiliLoginScreen
import io.github.zhangfengran.pillowcast.ui.downloads.DownloadsScreen
import io.github.zhangfengran.pillowcast.ui.library.CollectionDetailScreen
import io.github.zhangfengran.pillowcast.ui.library.LibraryScreen
import io.github.zhangfengran.pillowcast.ui.library.PlaylistDetailScreen
import io.github.zhangfengran.pillowcast.ui.parse.ParseResultBottomSheet
import io.github.zhangfengran.pillowcast.ui.parse.ParseSheetUiState
import io.github.zhangfengran.pillowcast.ui.parse.ParseSheetViewModel
import io.github.zhangfengran.pillowcast.ui.player.MiniPlayerBar
import io.github.zhangfengran.pillowcast.ui.player.PlayerScreen
import io.github.zhangfengran.pillowcast.ui.player.PlayerViewModel
import io.github.zhangfengran.pillowcast.ui.settings.KeepAliveGuideScreen
import io.github.zhangfengran.pillowcast.ui.settings.SettingsScreen
import io.github.zhangfengran.pillowcast.ui.settings.SettingsViewModel
import io.github.zhangfengran.pillowcast.ui.settings.isIgnoringBatteryOptimizations
import io.github.zhangfengran.pillowcast.ui.theme.PillowCastTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var bilibiliCookieStorage: SecureBilibiliCookieStorage

    @Inject
    lateinit var bilibiliKeepAliveManager: BilibiliSessionKeepAliveManager

    private val detectedClipboardFlow = MutableStateFlow<String?>(null)
    private var lastHandledClipboardUrl: String? = null

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* Optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        requestNotificationPermissionIfNeeded()
        playbackController.restoreLastSessionIfNeeded()
        lifecycleScope.launch {
            if (bilibiliCookieStorage.profile.value.isLoggedIn) {
                bilibiliKeepAliveManager.syncPeriodicKeepAlive(enabled = true)
                bilibiliKeepAliveManager.ensureSessionFresh(forceCheck = false)
            }
        }

        setContent {
            PillowCastTheme {
                val detectedClipboard by detectedClipboardFlow.collectAsStateWithLifecycle()
                PillowCastRootScreen(
                    detectedClipboardText = detectedClipboard,
                    onConsumeClipboard = {
                        detectedClipboardFlow.value = null
                    },
                )
            }
        }
    }

    /**
     * Android 10+ allows clipboard reads only after the window gains focus (PRD §4.1.3 P1).
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        lifecycleScope.launch {
            val enabled = settingsRepository.settings.first().clipboardAutoDetectEnabled
            if (!enabled) return@launch
            checkClipboardForDouyinLink()
        }
    }

    private fun checkClipboardForDouyinLink() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        if (!cm.hasPrimaryClip()) return
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
        if (text.isBlank()) return
        val detected = PlatformLinkDetector.detect(text) ?: return
        if (detected.rawUrl == lastHandledClipboardUrl) return
        lastHandledClipboardUrl = detected.rawUrl
        detectedClipboardFlow.value = text
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun PillowCastRootScreen(
    detectedClipboardText: String?,
    onConsumeClipboard: () -> Unit,
    playerViewModel: PlayerViewModel = hiltViewModel(),
    parseViewModel: ParseSheetViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val playbackState by playerViewModel.playbackState.collectAsStateWithLifecycle()
    val parseState by parseViewModel.state.collectAsStateWithLifecycle()
    val showMobileDataWarning by parseViewModel.showMobileDataWarning.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var activeCollectionId by rememberSaveable { mutableStateOf<String?>(null) }
    var activePlaylistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showKeepAliveGuide by rememberSaveable { mutableStateOf(false) }
    var showBilibiliLogin by rememberSaveable { mutableStateOf(false) }
    var playerExpanded by rememberSaveable { mutableStateOf(false) }
    var showFirstPlayKeepAliveDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(playbackState.isPlaying, settings.keepAliveGuideShown) {
        if (playbackState.isPlaying && !settings.keepAliveGuideShown && !isIgnoringBatteryOptimizations(context)) {
            showFirstPlayKeepAliveDialog = true
            settingsViewModel.markKeepAliveGuideShown()
        }
    }

    BackHandler(
        enabled = playerExpanded || showKeepAliveGuide || showBilibiliLogin || activeCollectionId != null || activePlaylistId != null,
    ) {
        when {
            playerExpanded -> playerExpanded = false
            showBilibiliLogin -> showBilibiliLogin = false
            showKeepAliveGuide -> showKeepAliveGuide = false
            activeCollectionId != null -> activeCollectionId = null
            activePlaylistId != null -> activePlaylistId = null
        }
    }

    when {
        playerExpanded -> {
            PlayerScreen(
                onBack = { playerExpanded = false },
                viewModel = playerViewModel,
            )
        }

        showBilibiliLogin -> {
            BilibiliLoginScreen(
                onBack = { showBilibiliLogin = false },
            )
        }

        showKeepAliveGuide -> {
            KeepAliveGuideScreen(
                onBack = { showKeepAliveGuide = false },
            )
        }

        else -> {
            Scaffold(
                bottomBar = {
                    Column {
                        if (playbackState.currentTrack != null) {
                            MiniPlayerBar(
                                state = playbackState,
                                onOpenPlayer = { playerExpanded = true },
                                onTogglePlayPause = playerViewModel::togglePlayPause,
                                onSkipNext = playerViewModel::skipToNext,
                            )
                        }
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = {
                                    selectedTab = 0
                                    activeCollectionId = null
                                    activePlaylistId = null
                                },
                                icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = "资料库") },
                                label = { Text("资料库") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = {
                                    selectedTab = 1
                                    activeCollectionId = null
                                    activePlaylistId = null
                                },
                                icon = { Icon(Icons.Rounded.Download, contentDescription = "下载") },
                                label = { Text("下载") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = {
                                    selectedTab = 2
                                    activeCollectionId = null
                                    activePlaylistId = null
                                },
                                icon = { Icon(Icons.Rounded.Settings, contentDescription = "设置") },
                                label = { Text("设置") },
                            )
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    when {
                        selectedTab == 0 && activeCollectionId != null -> {
                            CollectionDetailScreen(
                                collectionId = activeCollectionId!!,
                                onBack = { activeCollectionId = null },
                                onOpenPlayer = { playerExpanded = true },
                                onDownloadRemaining = { mixId, mixName ->
                                    parseViewModel.loadMixById(mixId, mixName)
                                },
                            )
                        }
                        selectedTab == 0 && activePlaylistId != null -> {
                            PlaylistDetailScreen(
                                playlistId = activePlaylistId!!,
                                onBack = { activePlaylistId = null },
                                onOpenPlayer = { playerExpanded = true },
                            )
                        }
                        selectedTab == 0 -> {
                            LibraryScreen(
                                detectedClipboardText = detectedClipboardText,
                                onParseClipboard = {
                                    val text = detectedClipboardText
                                    onConsumeClipboard()
                                    if (!text.isNullOrBlank()) parseViewModel.parse(text)
                                },
                                onDismissClipboard = onConsumeClipboard,
                                onParseLink = parseViewModel::parse,
                                onOpenCollection = { cid -> activeCollectionId = cid },
                                onOpenPlaylist = { pid -> activePlaylistId = pid },
                                onOpenPlayer = { playerExpanded = true },
                            )
                        }
                        selectedTab == 1 -> DownloadsScreen()
                        selectedTab == 2 -> SettingsScreen(
                            onOpenKeepAliveGuide = { showKeepAliveGuide = true },
                            onOpenBilibiliLogin = { showBilibiliLogin = true },
                            viewModel = settingsViewModel,
                        )
                    }
                }
            }
        }
    }

    if (parseState !is ParseSheetUiState.Idle) {
        ParseResultBottomSheet(
            state = parseState,
            isFromShare = false,
            showMobileDataWarning = showMobileDataWarning,
            onConfirmMobileData = parseViewModel::confirmMobileDataOnlinePlay,
            onDismissMobileData = parseViewModel::dismissMobileDataWarning,
            onDismiss = parseViewModel::reset,
            onRetry = parseViewModel::parse,
            onDownloadSingle = parseViewModel::startSingleDownload,
            onPlayOnlineSingle = { video ->
                parseViewModel.playOnlineSingle(video) { playerExpanded = true }
            },
            onLoadMixForVideo = parseViewModel::loadMixForVideo,
            onEnqueueMix = parseViewModel::enqueueMixEpisodes,
            onVerifiedMixCaptured = parseViewModel::onVerifiedMixCaptured,
            onPlayOnlineMix = { mix ->
                parseViewModel.playOnlineMix(mix) { playerExpanded = true }
            },
            onPlayNow = { track ->
                parseViewModel.playTrack(track)
                playerExpanded = true
            },
            onOpenDownloads = {
                selectedTab = 1
                activeCollectionId = null
                activePlaylistId = null
            },
        )
    }

    if (showFirstPlayKeepAliveDialog) {
        AlertDialog(
            onDismissRequest = { showFirstPlayKeepAliveDialog = false },
            title = { Text("开启息屏防杀后台") },
            text = {
                Text("为防止锁屏听音频时被系统省电策略中断，建议将「枕边声」加入电池优化白名单。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showFirstPlayKeepAliveDialog = false
                        playerExpanded = false
                        showKeepAliveGuide = true
                    },
                ) { Text("去设置") }
            },
            dismissButton = {
                TextButton(onClick = { showFirstPlayKeepAliveDialog = false }) { Text("稍后再说") }
            },
        )
    }
}

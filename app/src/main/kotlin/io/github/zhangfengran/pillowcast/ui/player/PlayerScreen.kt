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

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.zhangfengran.pillowcast.core.model.PlaybackMode
import io.github.zhangfengran.pillowcast.core.model.PlaybackSpeedPresets
import io.github.zhangfengran.pillowcast.core.model.SleepTimerMode
import io.github.zhangfengran.pillowcast.core.model.SleepTimerState
import io.github.zhangfengran.pillowcast.core.model.Track
import io.github.zhangfengran.pillowcast.ui.common.Formatters
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    onBack: () -> Unit,
    viewModel: PlayerViewModel = hiltViewModel(),
) {
    val state by viewModel.playbackState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isFavorite by viewModel.isCurrentFavorite.collectAsStateWithLifecycle()
    val track = state.currentTrack
    val context = LocalContext.current

    var nightBedsideMode by rememberSaveable { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTimerSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragPositionMs by remember { mutableFloatStateOf(0f) }

    // Pure-black ultra-low-brightness OLED bedside mode (PRD §4.4.5)
    DisposableEffect(nightBedsideMode) {
        val window = (context as? Activity)?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (nightBedsideMode) 0.04f else -1f
            window.attributes = lp
        }
        onDispose {
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = -1f
                window.attributes = lp
            }
        }
    }

    if (nightBedsideMode && track != null) {
        OledNightPlayerContent(
            track = track,
            state = state,
            rewindSeconds = settings.rewindSeconds,
            forwardSeconds = settings.forwardSeconds,
            onExitNightMode = { nightBedsideMode = false },
            onBack = onBack,
            onTogglePlayPause = viewModel::togglePlayPause,
            onRewind = viewModel::rewind,
            onFastForward = viewModel::fastForward,
            onOpenTimer = { showTimerSheet = true },
            onOpenSpeed = { showSpeedSheet = true },
        )
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = when {
                                state.shakeExtendedNotice != null -> state.shakeExtendedNotice!!
                                state.isRefreshingStream -> "正在刷新在线播放地址…"
                                state.statusNotice != null -> state.statusNotice!!
                                state.sleepTimer.isActive -> when (state.sleepTimer.mode) {
                                    SleepTimerMode.END_OF_EPISODE -> "定时：播完本集停止"
                                    SleepTimerMode.AFTER_N_EPISODES -> "定时：再听 ${state.sleepTimer.remainingEpisodes} 集停止"
                                    SleepTimerMode.DURATION -> {
                                        val prefix = when {
                                            state.sleepTimer.isPaused -> "定时已暂停 · "
                                            state.sleepTimer.isFadingOut -> "渐弱中 · "
                                            else -> "定时剩余 "
                                        }
                                        prefix + Formatters.formatDuration(state.sleepTimer.remainingMs)
                                    }
                                    SleepTimerMode.OFF -> if (track?.isOnlineOnly == true) "在线播放" else "正在播放"
                                }
                                track?.isOnlineOnly == true -> "在线播放（边听边缓存）"
                                else -> "正在播放"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (state.sleepTimer.isActive || state.shakeExtendedNotice != null || state.statusNotice != null) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "收起播放器")
                        }
                    },
                    actions = {
                        if (track != null) {
                            IconButton(onClick = viewModel::toggleFavoriteCurrentTrack) {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (isFavorite) "取消收藏" else "收藏",
                                    tint = if (isFavorite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (track.isOnlineOnly) {
                                IconButton(onClick = viewModel::saveCurrentOnlineTrackToLocal) {
                                    Icon(Icons.Rounded.Download, contentDescription = "转存到本地")
                                }
                            }
                            IconButton(onClick = { nightBedsideMode = true }) {
                                Icon(Icons.Rounded.DarkMode, contentDescription = "纯黑夜间模式")
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
        if (track == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text("暂无正在播放的音频", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Cover art
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (!track.coverUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = track.coverUrl,
                        contentDescription = track.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    Icon(
                        Icons.Rounded.MusicNote,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // Title & Author
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Seek bar
            Column(modifier = Modifier.fillMaxWidth()) {
                val duration = state.durationMs.coerceAtLeast(1L).toFloat()
                val sliderVal = if (isDraggingSlider) dragPositionMs else state.positionMs.toFloat().coerceIn(0f, duration)
                Slider(
                    value = sliderVal,
                    onValueChange = {
                        isDraggingSlider = true
                        dragPositionMs = it
                    },
                    onValueChangeFinished = {
                        viewModel.seekTo(dragPositionMs.toLong())
                        isDraggingSlider = false
                    },
                    valueRange = 0f..duration,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        Formatters.formatDuration(sliderVal.toLong()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        Formatters.formatDuration(state.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Primary playback controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = viewModel::skipToPrevious) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一集", modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = viewModel::rewind) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Replay10, contentDescription = "快退", modifier = Modifier.size(26.dp))
                        Text("-${settings.rewindSeconds}s", style = MaterialTheme.typography.labelSmall)
                    }
                }
                FilledIconButton(
                    onClick = viewModel::togglePlayPause,
                    modifier = Modifier.size(68.dp),
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (state.isPlaying) "暂停" else "播放",
                        modifier = Modifier.size(38.dp),
                    )
                }
                IconButton(onClick = viewModel::fastForward) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Forward30, contentDescription = "快进", modifier = Modifier.size(26.dp))
                        Text("+${settings.forwardSeconds}s", style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(onClick = viewModel::skipToNext) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一集", modifier = Modifier.size(32.dp))
                }
            }

            // Secondary sleep-player toolbar: Mode / Speed / Sleep Timer / Queue
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (modeIcon, modeLabel) = when (state.playbackMode) {
                    PlaybackMode.SEQUENTIAL -> Icons.Rounded.Repeat to "顺序"
                    PlaybackMode.REPEAT_ONE -> Icons.Rounded.RepeatOne to "单曲"
                    PlaybackMode.REPEAT_ALL -> Icons.Rounded.Repeat to "循环"
                    PlaybackMode.SHUFFLE -> Icons.Rounded.Shuffle to "随机"
                }
                PlayerActionChip(
                    icon = modeIcon,
                    label = modeLabel,
                    highlighted = state.playbackMode != PlaybackMode.SEQUENTIAL,
                    onClick = viewModel::cyclePlaybackMode,
                )
                PlayerActionChip(
                    icon = Icons.Rounded.Speed,
                    label = Formatters.formatSpeed(state.playbackSpeed),
                    highlighted = state.playbackSpeed != 1.0f,
                    onClick = { showSpeedSheet = true },
                )
                PlayerActionChip(
                    icon = Icons.Rounded.Bedtime,
                    label = when (state.sleepTimer.mode) {
                        SleepTimerMode.OFF -> "定时"
                        SleepTimerMode.END_OF_EPISODE -> "本集停"
                        SleepTimerMode.AFTER_N_EPISODES -> "剩${state.sleepTimer.remainingEpisodes}集"
                        SleepTimerMode.DURATION -> Formatters.formatDuration(state.sleepTimer.remainingMs)
                    },
                    highlighted = state.sleepTimer.isActive,
                    onClick = { showTimerSheet = true },
                )
                PlayerActionChip(
                    icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    label = "列表",
                    highlighted = false,
                    onClick = { showQueueSheet = true },
                )
            }
        }
    }
    }

    if (showSpeedSheet) {
        SpeedBottomSheet(
            currentSpeed = state.playbackSpeed,
            onSelectSpeed = viewModel::setSpeed,
            onDismiss = { showSpeedSheet = false },
        )
    }

    if (showTimerSheet) {
        SleepTimerBottomSheet(
            timerState = state.sleepTimer,
            fadeOutSeconds = settings.sleepFadeOutSeconds,
            shakeToExtendEnabled = settings.shakeToExtendEnabled,
            onSelectMinutes = {
                viewModel.setSleepTimerMinutes(it)
                showTimerSheet = false
            },
            onSelectEndOfEpisode = {
                viewModel.setSleepTimerEndOfEpisode()
                showTimerSheet = false
            },
            onSelectAfterEpisodes = { count ->
                viewModel.setSleepTimerAfterEpisodes(count)
                showTimerSheet = false
            },
            onExtendMinutes = {
                viewModel.extendSleepTimer(10)
                showTimerSheet = false
            },
            onCancelTimer = {
                viewModel.cancelSleepTimer()
                showTimerSheet = false
            },
            onDismiss = { showTimerSheet = false },
        )
    }

    if (showQueueSheet) {
        QueueBottomSheet(
            queue = state.queue,
            currentTrackId = state.currentTrack?.id,
            onSelectTrack = {
                viewModel.playFromQueue(it)
                showQueueSheet = false
            },
            onDismiss = { showQueueSheet = false },
        )
    }
}

@Composable
private fun OledNightPlayerContent(
    track: Track,
    state: io.github.zhangfengran.pillowcast.core.media.player.PlaybackUiState,
    rewindSeconds: Int,
    forwardSeconds: Int,
    onExitNightMode: () -> Unit,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onFastForward: () -> Unit,
    onOpenTimer: () -> Unit,
    onOpenSpeed: () -> Unit,
) {
    val dimText = Color(0xFF5A6378)
    val dimAccent = Color(0xFF7B88A8)
    val dimButtonBg = Color(0xFF10131A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "返回", tint = dimText)
            }
            Text("纯黑助眠模式", style = MaterialTheme.typography.labelLarge, color = dimText)
            IconButton(onClick = onExitNightMode) {
                Icon(Icons.Rounded.LightMode, contentDescription = "退出夜间模式", tint = dimAccent)
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleLarge,
                color = dimAccent,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${Formatters.formatDuration(state.positionMs)} / ${Formatters.formatDuration(state.durationMs)}",
                style = MaterialTheme.typography.headlineSmall,
                color = dimText,
            )
            if (state.sleepTimer.isActive) {
                val timerText = when (state.sleepTimer.mode) {
                    SleepTimerMode.END_OF_EPISODE -> "播完本集后停止"
                    SleepTimerMode.AFTER_N_EPISODES -> "剩余 ${state.sleepTimer.remainingEpisodes} 集后停止"
                    SleepTimerMode.DURATION -> {
                        val t = Formatters.formatDuration(state.sleepTimer.remainingMs)
                        if (state.sleepTimer.isPaused) "定时已暂停 $t" else "定时剩余 $t"
                    }
                    SleepTimerMode.OFF -> ""
                }
                Text(timerText, style = MaterialTheme.typography.bodyMedium, color = dimAccent)
            }
        }

        // Extra-large low-glare touch targets for pitch-black bedroom operation
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(dimButtonBg)
                    .clickable(onClick = onRewind),
                contentAlignment = Alignment.Center,
            ) {
                Text("-${rewindSeconds}s", color = dimAccent, style = MaterialTheme.typography.titleMedium)
            }
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF171C26))
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.isPlaying) "暂停" else "播放",
                    tint = dimAccent,
                    modifier = Modifier.size(48.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(dimButtonBg)
                    .clickable(onClick = onFastForward),
                contentAlignment = Alignment.Center,
            ) {
                Text("+${forwardSeconds}s", color = dimAccent, style = MaterialTheme.typography.titleMedium)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = dimButtonBg,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenTimer),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("定时关闭", color = dimAccent, style = MaterialTheme.typography.titleSmall)
                }
            }
            Surface(
                color = dimButtonBg,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenSpeed),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        "倍速 ${Formatters.formatSpeed(state.playbackSpeed)}",
                        color = dimAccent,
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SheetOptionTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedBottomSheet(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("播放倍速（变速不变调）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    Formatters.formatSpeed(currentSpeed),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            @Suppress("DEPRECATION")
            Slider(
                value = currentSpeed,
                onValueChange = { raw ->
                    val stepped = (raw * 10f).roundToInt() / 10f
                    onSelectSpeed(stepped)
                },
                valueRange = 0.5f..2.0f,
                steps = 14,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackSpeedPresets.STEPS.chunked(4).forEach { rowSteps ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowSteps.forEach { step ->
                            SheetOptionTile(
                                label = Formatters.formatSpeed(step),
                                selected = kotlin.math.abs(step - currentSpeed) < 0.01f,
                                onClick = { onSelectSpeed(step) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerBottomSheet(
    timerState: SleepTimerState,
    fadeOutSeconds: Int,
    shakeToExtendEnabled: Boolean,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfEpisode: () -> Unit,
    onSelectAfterEpisodes: (Int) -> Unit,
    onExtendMinutes: () -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val presets = listOf(10, 15, 20, 30, 45, 60, 90, 120)
    val episodePresets = listOf(2, 3, 5)
    var customMinutes by remember { mutableIntStateOf(25) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("助眠定时关闭", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val featureHint = buildString {
                        if (fadeOutSeconds > 0) append("结束前 ${fadeOutSeconds}s 音量渐弱")
                        if (fadeOutSeconds > 0 && shakeToExtendEnabled) append(" · ")
                        if (shakeToExtendEnabled) append("摇一摇延长 10 分钟")
                    }
                    if (featureHint.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            featureHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (timerState.isActive) {
                    Spacer(Modifier.width(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (timerState.mode == SleepTimerMode.DURATION) {
                            OutlinedButton(
                                onClick = onExtendMinutes,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("+10分", maxLines = 1, softWrap = false)
                            }
                        }
                        OutlinedButton(
                            onClick = onCancelTimer,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("关闭", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // Preset durations in a symmetrical 4x2 equal-width grid (PRD §4.4.3)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.chunked(4).forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowPresets.forEach { mins ->
                            SheetOptionTile(
                                label = "${mins}分钟",
                                selected = false,
                                onClick = { onSelectMinutes(mins) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // Stop after current episode or N episodes (PRD §4.4.3 P0 & P1)
            val isEndOfEpisode = timerState.mode == SleepTimerMode.END_OF_EPISODE
            Surface(
                color = if (isEndOfEpisode) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isEndOfEpisode) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onSelectEndOfEpisode),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "播完本集后停止",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "适合故事类音频，不在情节中间突然中断",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isEndOfEpisode) {
                        Text(
                            "已启用",
                            color = MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "再听几集后停止",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    episodePresets.forEach { count ->
                        SheetOptionTile(
                            label = "播完 $count 集",
                            selected = timerState.mode == SleepTimerMode.AFTER_N_EPISODES && timerState.remainingEpisodes == count,
                            onClick = { onSelectAfterEpisodes(count) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Custom minutes selector (PRD §4.4.3 P0)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "自定义时长：$customMinutes 分钟",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { onSelectMinutes(customMinutes) },
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text("设为 $customMinutes 分钟", maxLines = 1, softWrap = false)
                        }
                    }
                    @Suppress("DEPRECATION")
                    Slider(
                        value = customMinutes.toFloat(),
                        onValueChange = { customMinutes = it.roundToInt().coerceIn(1, 180) },
                        valueRange = 1f..180f,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueBottomSheet(
    queue: List<Track>,
    currentTrackId: String?,
    onSelectTrack: (Track) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "播放队列 (${queue.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(queue, key = { it.id }) { item ->
                    val isCurrent = item.id == currentTrackId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectTrack(item) }
                            .background(
                                if (isCurrent) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                item.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (item.durationMs > 0L) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                Formatters.formatDuration(item.durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

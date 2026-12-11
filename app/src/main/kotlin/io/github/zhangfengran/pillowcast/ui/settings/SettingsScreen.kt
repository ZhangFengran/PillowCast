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

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.zhangfengran.pillowcast.BuildConfig
import io.github.zhangfengran.pillowcast.core.model.StorageLocation
import io.github.zhangfengran.pillowcast.ui.common.Formatters
import io.github.zhangfengran.pillowcast.update.AppUpdateChecker
import io.github.zhangfengran.pillowcast.update.UpdateCheckResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenKeepAliveGuide: () -> Unit,
    onOpenBilibiliLogin: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val bilibiliProfile by viewModel.bilibiliProfile.collectAsStateWithLifecycle()
    val storageStats by viewModel.storageStats.collectAsStateWithLifecycle()
    val backupMessage by viewModel.backupMessage.collectAsStateWithLifecycle()
    val checkingAppUpdate by viewModel.checkingAppUpdate.collectAsStateWithLifecycle()
    val updateCheckResult by viewModel.updateCheckResult.collectAsStateWithLifecycle()
    val batteryWhitelisted = remember { isIgnoringBatteryOptimizations(context) }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) viewModel.exportLibraryToUri(uri)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importLibraryFromUri(uri)
    }

    var showStorageDialog by remember { mutableStateOf(false) }
    var showConcurrencyDialog by remember { mutableStateOf(false) }
    var showSeekDialog by remember { mutableStateOf(false) }
    var showFadeOutDialog by remember { mutableStateOf(false) }
    var showRewindOnStopDialog by remember { mutableStateOf(false) }
    var showNightlyDialog by remember { mutableStateOf(false) }
    var showCacheLimitDialog by remember { mutableStateOf(false) }
    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showParserDialog by remember { mutableStateOf(false) }
    var showDisclaimerDialog by remember { mutableStateOf(false) }
    var showCreditsDialog by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("设置", fontWeight = FontWeight.Bold) })

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item { SectionHeader("账号（可选）") }
            item {
                val biliSubtitle = if (bilibiliProfile.isLoggedIn) {
                    val name = bilibiliProfile.nickname.ifBlank { "UID ${bilibiliProfile.userId}" }
                    val keepAliveHint = if (bilibiliProfile.hasRefreshToken) "自动续期保活中" else "已连接"
                    "已登录：$name · $keepAliveHint（支持拉取 UP 主全量投稿）"
                } else {
                    "未登录 · 登录后可解除 UP 主主页 30 条匿名分页限制（凭证仅硬件加密存于本机）"
                }
                SettingRow(
                    title = "哔哩哔哩账号",
                    subtitle = biliSubtitle,
                    onClick = onOpenBilibiliLogin,
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("链接与追更") }
            item {
                SettingSwitchRow(
                    title = "剪贴板自动检测",
                    subtitle = "回到应用时自动识别剪贴板里的抖音或哔哩哔哩链接并弹出提示条",
                    checked = settings.clipboardAutoDetectEnabled,
                    onCheckedChange = viewModel::setClipboardAutoDetectEnabled,
                )
            }
            item {
                SettingSwitchRow(
                    title = "订阅合集每日自动检查更新",
                    subtitle = "联网时每天在后台检查已订阅合集的新集数并自动入队下载",
                    checked = settings.autoCheckCollectionUpdates,
                    onCheckedChange = viewModel::setAutoCheckCollectionUpdates,
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("下载与存储") }
            item {
                SettingRow(
                    title = "音频存储位置",
                    subtitle = when (settings.storageLocation) {
                        StorageLocation.PUBLIC_MUSIC -> "公共音乐目录（/Music/枕边声/，按合集分子目录）"
                        StorageLocation.APP_PRIVATE -> "应用私有目录（卸载应用时一同清理）"
                    },
                    onClick = { showStorageDialog = true },
                )
            }
            item {
                SettingSwitchRow(
                    title = "仅 Wi-Fi 下载",
                    subtitle = "开启后使用移动流量时将自动暂停批量下载队列",
                    checked = settings.wifiOnlyDownload,
                    onCheckedChange = viewModel::setWifiOnlyDownload,
                )
            }
            item {
                SettingRow(
                    title = "同时下载任务数",
                    subtitle = "当前：${settings.maxConcurrentDownloads} 个（建议保持 2 个以避免触发平台风控）",
                    onClick = { showConcurrencyDialog = true },
                )
            }
            item {
                SettingSwitchRow(
                    title = "写入音频元数据标签",
                    subtitle = "写入标题、作者、合集专辑名、集数与封面，其他播放器也能自动归类",
                    checked = settings.writeMetadataTags,
                    onCheckedChange = viewModel::setWriteMetadataTags,
                )
            }
            item {
                SettingRow(
                    title = "自建解析服务地址（高级 / 可选）",
                    subtitle = settings.customParserEndpoint.ifBlank { "未配置（默认本地解析 + WebView 降级）" },
                    onClick = { showParserDialog = true },
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("播放与助眠") }
            item {
                SettingRow(
                    title = "默认播放倍速",
                    subtitle = "${Formatters.formatSpeed(settings.defaultSpeed)}（合集内可在合集详情单独设置倍速）",
                    onClick = {
                        val next = when {
                            settings.defaultSpeed < 1.0f -> 1.0f
                            settings.defaultSpeed < 1.2f -> 1.2f
                            settings.defaultSpeed < 1.5f -> 1.5f
                            else -> 0.8f
                        }
                        viewModel.setDefaultSpeed(next)
                    },
                )
            }
            item {
                SettingRow(
                    title = "快退 / 快进秒数",
                    subtitle = "快退 ${settings.rewindSeconds} 秒 · 快进 ${settings.forwardSeconds} 秒",
                    onClick = { showSeekDialog = true },
                )
            }
            item {
                SettingRow(
                    title = "定时结束音量渐弱",
                    subtitle = if (settings.sleepFadeOutSeconds == 0) {
                        "已关闭（到时直接暂停）"
                    } else {
                        "结束前 ${settings.sleepFadeOutSeconds} 秒逐渐降低音量再暂停"
                    },
                    onClick = { showFadeOutDialog = true },
                )
            }
            item {
                SettingRow(
                    title = "定时停止后自动回退",
                    subtitle = if (settings.rewindOnTimerStopSeconds == 0) {
                        "已关闭"
                    } else {
                        "定时暂停时自动回退 ${settings.rewindOnTimerStopSeconds} 秒，避免睡着漏听"
                    },
                    onClick = { showRewindOnStopDialog = true },
                )
            }
            item {
                SettingSwitchRow(
                    title = "每晚自动定时",
                    subtitle = if (settings.nightlyAutoTimerEnabled) {
                        "每晚 ${settings.nightlyAutoTimerStartHour}:00 后开始播放自动定时 ${settings.nightlyAutoTimerMinutes} 分钟（点击下方调整）"
                    } else {
                        "夜间开始播放时自动启用助眠定时"
                    },
                    checked = settings.nightlyAutoTimerEnabled,
                    onCheckedChange = { viewModel.setNightlyAutoTimer(enabled = it) },
                )
            }
            if (settings.nightlyAutoTimerEnabled) {
                item {
                    SettingRow(
                        title = "调整每晚自动定时规则",
                        subtitle = "${settings.nightlyAutoTimerStartHour}:00 起 · 自动定时 ${settings.nightlyAutoTimerMinutes} 分钟",
                        onClick = { showNightlyDialog = true },
                    )
                }
            }
            item {
                SettingSwitchRow(
                    title = "定时结束前摇一摇延长",
                    subtitle = "开启定时后摇动手机自动延长 10 分钟并轻微震动反馈",
                    checked = settings.shakeToExtendEnabled,
                    onCheckedChange = viewModel::setShakeToExtendEnabled,
                )
            }
            item {
                SettingSwitchRow(
                    title = "跳过静音片段",
                    subtitle = "自动缩短人声间的长时间停顿（ExoPlayer SkipSilence）",
                    checked = settings.skipSilenceEnabled,
                    onCheckedChange = viewModel::setSkipSilenceEnabled,
                )
            }
            item {
                SettingSwitchRow(
                    title = "音量均衡 / 人声响度增强",
                    subtitle = "缩小不同视频间音量落差，避免某一集突然很响",
                    checked = settings.volumeNormalizationEnabled,
                    onCheckedChange = viewModel::setVolumeNormalizationEnabled,
                )
            }
            item {
                SettingSwitchRow(
                    title = "拔出耳机 / 蓝牙断开自动暂停",
                    subtitle = "防止睡着后耳机脱落或断开时转为外放",
                    checked = settings.pauseOnAudioNoisy,
                    onCheckedChange = viewModel::setPauseOnAudioNoisy,
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("在线听与缓存") }
            item {
                SettingSwitchRow(
                    title = "仅 Wi-Fi 在线听",
                    subtitle = "开启后处于移动网络时禁止在线流式播放，避免消耗大额流量",
                    checked = settings.wifiOnlyOnlinePlay,
                    onCheckedChange = viewModel::setWifiOnlyOnlinePlay,
                )
            }
            item {
                SettingRow(
                    title = "在线播放缓存上限",
                    subtitle = "当前上限：${settings.onlineCacheLimitMb} MB（超出后按 LRU 自动淘汰）",
                    onClick = { showCacheLimitDialog = true },
                )
            }
            item {
                SettingRow(
                    title = "存储占用统计与清除缓存",
                    subtitle = "本地音频 ${storageStats.downloadedTrackCount} 首（${Formatters.formatFileSize(storageStats.downloadedBytes).ifEmpty { "0 B" }}）· 在线缓存 ${Formatters.formatFileSize(storageStats.onlineCacheBytes).ifEmpty { "0 B" }}（点击清理缓存）",
                    onClick = { showClearCacheConfirm = true },
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("数据备份与迁移") }
            item {
                SettingRow(
                    title = "导出资料库数据（JSON）",
                    subtitle = "导出合集、音频记录、播放进度与歌单（不包含任何登录凭证）",
                    onClick = { exportLauncher.launch("pillowcast_backup.json") },
                )
            }
            item {
                SettingRow(
                    title = "导入资料库数据（JSON）",
                    subtitle = "从备份文件恢复合集、进度与歌单",
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                )
            }
            if (!backupMessage.isNullOrBlank()) {
                item {
                    Text(
                        text = backupMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("后台保活") }
            item {
                SettingRow(
                    title = "息屏防杀后台与电池优化引导",
                    subtitle = if (batteryWhitelisted) {
                        "已关闭系统电池优化 · 点击查看小米/华为/OPPO/vivo 保活步骤"
                    } else {
                        "未关闭系统电池优化 · 建议点击完成配置以防锁屏断播"
                    },
                    onClick = onOpenKeepAliveGuide,
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("关于枕边声") }
            item {
                SettingRow(
                    title = "检查应用更新",
                    subtitle = if (checkingAppUpdate) {
                        "正在查询 GitHub Releases…"
                    } else {
                        "当前版本 v${BuildConfig.VERSION_NAME} · 点击检查 GitHub 新版本"
                    },
                    onClick = { viewModel.checkForAppUpdates() },
                )
            }
            item {
                SettingRow(
                    title = "开源仓库（GitHub）",
                    subtitle = "ZhangFengran/PillowCast · GPL-3.0 开源协议",
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdateChecker.REPO_URL)),
                            )
                        }
                    },
                )
            }
            item {
                SettingRow(
                    title = "开源致谢",
                    subtitle = "查看本项目依赖与参考的开源项目",
                    onClick = { showCreditsDialog = true },
                )
            }
            item {
                SettingRow(
                    title = "免责声明",
                    subtitle = "个人学习研究与版权说明",
                    onClick = { showDisclaimerDialog = true },
                )
            }
        }
    }

    if (showStorageDialog) {
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            title = { Text("选择音频存储位置") },
            text = {
                Column {
                    RadioOptionRow(
                        title = "公共音乐目录 (/Music/枕边声/)",
                        selected = settings.storageLocation == StorageLocation.PUBLIC_MUSIC,
                        onSelect = {
                            viewModel.setStorageLocation(StorageLocation.PUBLIC_MUSIC)
                            showStorageDialog = false
                        },
                    )
                    RadioOptionRow(
                        title = "应用私有目录",
                        selected = settings.storageLocation == StorageLocation.APP_PRIVATE,
                        onSelect = {
                            viewModel.setStorageLocation(StorageLocation.APP_PRIVATE)
                            showStorageDialog = false
                        },
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showStorageDialog = false }) { Text("关闭") } },
        )
    }

    if (showConcurrencyDialog) {
        AlertDialog(
            onDismissRequest = { showConcurrencyDialog = false },
            title = { Text("同时下载任务数") },
            text = {
                Column {
                    listOf(1, 2, 3).forEach { count ->
                        RadioOptionRow(
                            title = "$count 个并行任务" + if (count == 2) "（推荐）" else "",
                            selected = settings.maxConcurrentDownloads == count,
                            onSelect = {
                                viewModel.setMaxConcurrentDownloads(count)
                                showConcurrencyDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showConcurrencyDialog = false }) { Text("关闭") } },
        )
    }

    if (showSeekDialog) {
        val options = listOf(10 to 15, 15 to 30, 30 to 30, 15 to 45)
        AlertDialog(
            onDismissRequest = { showSeekDialog = false },
            title = { Text("快退 / 快进秒数") },
            text = {
                Column {
                    options.forEach { (rew, fwd) ->
                        RadioOptionRow(
                            title = "快退 ${rew} 秒 / 快进 ${fwd} 秒",
                            selected = settings.rewindSeconds == rew && settings.forwardSeconds == fwd,
                            onSelect = {
                                viewModel.setRewindSeconds(rew)
                                viewModel.setForwardSeconds(fwd)
                                showSeekDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSeekDialog = false }) { Text("关闭") } },
        )
    }

    if (showFadeOutDialog) {
        AlertDialog(
            onDismissRequest = { showFadeOutDialog = false },
            title = { Text("定时结束渐弱时长") },
            text = {
                Column {
                    listOf(0 to "关闭（直接暂停）", 15 to "15 秒渐弱", 30 to "30 秒渐弱（推荐）", 60 to "60 秒渐弱").forEach { (sec, label) ->
                        RadioOptionRow(
                            title = label,
                            selected = settings.sleepFadeOutSeconds == sec,
                            onSelect = {
                                viewModel.setSleepFadeOutSeconds(sec)
                                showFadeOutDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFadeOutDialog = false }) { Text("关闭") } },
        )
    }

    if (showRewindOnStopDialog) {
        AlertDialog(
            onDismissRequest = { showRewindOnStopDialog = false },
            title = { Text("定时停止后自动回退") },
            text = {
                Column {
                    listOf(0 to "不回退", 30 to "自动回退 30 秒（推荐）", 60 to "自动回退 1 分钟").forEach { (sec, label) ->
                        RadioOptionRow(
                            title = label,
                            selected = settings.rewindOnTimerStopSeconds == sec,
                            onSelect = {
                                viewModel.setRewindOnTimerStopSeconds(sec)
                                showRewindOnStopDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRewindOnStopDialog = false }) { Text("关闭") } },
        )
    }

    if (showNightlyDialog) {
        val presets = listOf(
            21 to 30,
            22 to 30,
            22 to 45,
            23 to 30,
            23 to 45,
        )
        AlertDialog(
            onDismissRequest = { showNightlyDialog = false },
            title = { Text("每晚自动定时规则") },
            text = {
                Column {
                    presets.forEach { (hour, mins) ->
                        RadioOptionRow(
                            title = "每晚 ${hour}:00 后自动定时 ${mins} 分钟",
                            selected = settings.nightlyAutoTimerStartHour == hour && settings.nightlyAutoTimerMinutes == mins,
                            onSelect = {
                                viewModel.setNightlyAutoTimer(true, startHour = hour, minutes = mins)
                                showNightlyDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showNightlyDialog = false }) { Text("关闭") } },
        )
    }

    if (showCacheLimitDialog) {
        AlertDialog(
            onDismissRequest = { showCacheLimitDialog = false },
            title = { Text("在线播放缓存上限") },
            text = {
                Column {
                    listOf(200 to "200 MB", 500 to "500 MB（推荐）", 1024 to "1 GB", 2048 to "2 GB").forEach { (mb, label) ->
                        RadioOptionRow(
                            title = label,
                            selected = settings.onlineCacheLimitMb == mb,
                            onSelect = {
                                viewModel.setOnlineCacheLimitMb(mb)
                                showCacheLimitDialog = false
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCacheLimitDialog = false }) { Text("关闭") } },
        )
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            title = { Text("清除在线播放缓存？") },
            text = { Text("将清理所有「在线听」产生的临时流媒体缓存，不会影响已下载到本地资料库的音频文件。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearOnlineCache()
                        showClearCacheConfirm = false
                    },
                ) { Text("清除") }
            },
            dismissButton = { TextButton(onClick = { showClearCacheConfirm = false }) { Text("取消") } },
        )
    }

    if (showParserDialog) {
        var endpointDraft by remember(settings.customParserEndpoint) {
            mutableStateOf(settings.customParserEndpoint)
        }
        AlertDialog(
            onDismissRequest = { showParserDialog = false },
            title = { Text("自建解析服务地址") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "可选：填写自建 Douyin_TikTok_Download_API 服务地址（如 https://api.example.com，用于抖音解析；哔哩哔哩始终使用内置直连解析）。留空则使用默认本地解析。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = endpointDraft,
                        onValueChange = { endpointDraft = it },
                        singleLine = true,
                        placeholder = { Text("https://...") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setCustomParserEndpoint(endpointDraft)
                        showParserDialog = false
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showParserDialog = false }) { Text("取消") } },
        )
    }

    if (showDisclaimerDialog) {
        AlertDialog(
            onDismissRequest = { showDisclaimerDialog = false },
            title = { Text("免责声明") },
            text = {
                Text(
                    """
                    1. 本项目仅供个人学习与研究使用，下载内容仅限个人离线收听。
                    2. 下载内容的版权归原作者及平台所有，禁止用于任何商业用途或二次传播。
                    3. 使用者应遵守相关平台用户协议及当地法律法规，因使用本项目产生的一切后果由使用者自行承担。
                    4. 本应用无服务端、无广告、无任何统计埋点，所有数据仅保存在本机。
                    5. 若相关权利人认为本项目侵权，请通过 GitHub Issue 联系，确认后立即处理。
                    """.trimIndent(),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = { TextButton(onClick = { showDisclaimerDialog = false }) { Text("我知道了") } },
        )
    }

    if (showCreditsDialog) {
        AlertDialog(
            onDismissRequest = { showCreditsDialog = false },
            title = { Text("开源致谢") },
            text = {
                Text(
                    """
                    本项目以 GPL-3.0 协议开源，依赖或参考了以下开源项目：

                    • AndroidX Media3 (Apache-2.0)
                    • Jetpack Compose / Room / DataStore / Hilt / WorkManager (Apache-2.0)
                    • OkHttp & Coil 3 & ZXing Core (Apache-2.0)
                    • Douyin_TikTok_Download_API (Apache-2.0)
                    • DouK-Downloader (GPL-3.0)
                    • bilibili-API-collect（哔哩哔哩接口与 WBI 签名规范参考）
                    • yt-dlp (Unlicense)
                    • AntennaPod & Voice (GPL-3.0)
                    • Seal & NewPipe (GPL-3.0)
                    • Don't kill my app!（保活引导思路）
                    """.trimIndent(),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = { TextButton(onClick = { showCreditsDialog = false }) { Text("关闭") } },
        )
    }

    val updateResult = updateCheckResult
    if (updateResult != null) {
        when (updateResult) {
            is UpdateCheckResult.UpdateAvailable -> {
                val rel = updateResult.release
                val downloadTarget = rel.apkDownloadUrl ?: rel.htmlUrl
                AlertDialog(
                    onDismissRequest = viewModel::dismissUpdateDialog,
                    title = { Text("发现新版本 ${rel.tagName}") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "当前版本：v${BuildConfig.VERSION_NAME} → 最新版本：${rel.tagName}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (rel.changelog.isNotBlank()) {
                                Text(
                                    text = rel.changelog.take(600),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.dismissUpdateDialog()
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(downloadTarget)),
                                    )
                                }
                            },
                        ) { Text("前往下载") }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissUpdateDialog) { Text("稍后") }
                    },
                )
            }

            is UpdateCheckResult.UpToDate -> {
                AlertDialog(
                    onDismissRequest = viewModel::dismissUpdateDialog,
                    title = { Text("已是最新版本") },
                    text = { Text("当前运行的枕边声 v${updateResult.currentVersion} 已是最新正式版本。") },
                    confirmButton = {
                        TextButton(onClick = viewModel::dismissUpdateDialog) { Text("好的") }
                    },
                )
            }

            is UpdateCheckResult.NoReleasePublished -> {
                AlertDialog(
                    onDismissRequest = viewModel::dismissUpdateDialog,
                    title = { Text("暂未检测到已发布版本") },
                    text = { Text("GitHub Releases 页面尚未发布正式包，可稍后前往项目仓库查看。") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.dismissUpdateDialog()
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(updateResult.releasesPageUrl)),
                                    )
                                }
                            },
                        ) { Text("打开 Releases") }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissUpdateDialog) { Text("关闭") }
                    },
                )
            }

            is UpdateCheckResult.Error -> {
                AlertDialog(
                    onDismissRequest = viewModel::dismissUpdateDialog,
                    title = { Text("检查更新失败") },
                    text = { Text(updateResult.message) },
                    confirmButton = {
                        TextButton(onClick = viewModel::dismissUpdateDialog) { Text("关闭") }
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(text = title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun RadioOptionRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
    }
}

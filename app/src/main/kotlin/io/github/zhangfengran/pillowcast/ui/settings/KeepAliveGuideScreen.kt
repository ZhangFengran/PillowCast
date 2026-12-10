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

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private data class RomKeepAliveGuide(
    val brandKey: String,
    val title: String,
    val steps: List<String>,
)

fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

@SuppressLint("BatteryLife")
fun openBatteryOptimizationRequest(context: Context) {
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    runCatching { context.startActivity(directIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}

fun openAppDetailsSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching { context.startActivity(intent) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeepAliveGuideScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isWhitelisted by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isWhitelisted = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val manufacturer = Build.MANUFACTURER.orEmpty()
    val detectedKey = remember(manufacturer) { detectBrandKey(manufacturer) }
    val guides = remember(detectedKey) {
        ALL_ROM_GUIDES.sortedByDescending { it.brandKey == detectedKey }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("后台保活与息屏设置", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    color = if (isWhitelisted) {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                    },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isWhitelisted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = if (isWhitelisted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(26.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (isWhitelisted) "已关闭系统电池优化" else "建议关闭电池优化",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "当前设备：$manufacturer ${Build.MODEL}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Text(
                            text = "部分国产系统会在锁屏 15～30 分钟后自动清理后台音频服务，导致助眠播放或批量下载意外中断。完成以下设置即可稳定息屏播放。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { openBatteryOptimizationRequest(context) },
                                modifier = Modifier.weight(1.2f),
                            ) {
                                Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isWhitelisted) "重新检查电池优化" else "一键关闭电池优化")
                            }
                            OutlinedButton(
                                onClick = { openAppDetailsSettings(context) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("应用详情页")
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "各品牌手机保活步骤（已置顶你的机型）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            items(guides, key = { it.brandKey }) { guide ->
                val isCurrentBrand = guide.brandKey == detectedKey
                Surface(
                    color = if (isCurrentBrand) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = guide.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (isCurrentBrand) {
                                Text(
                                    text = "当前设备",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        guide.steps.forEachIndexed { idx, step ->
                            Text(
                                text = "${idx + 1}. $step",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun detectBrandKey(manufacturer: String): String {
    val m = manufacturer.lowercase()
    return when {
        m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> "xiaomi"
        m.contains("huawei") || m.contains("honor") -> "huawei"
        m.contains("oppo") || m.contains("oneplus") || m.contains("realme") -> "oppo"
        m.contains("vivo") || m.contains("iqoo") -> "vivo"
        else -> "generic"
    }
}

private val ALL_ROM_GUIDES = listOf(
    RomKeepAliveGuide(
        brandKey = "xiaomi",
        title = "小米 / 红米（HyperOS / MIUI）",
        steps = listOf(
            "打开「应用详情页 → 省电策略」，选择「无限制」；",
            "在「应用详情页」中开启「允许自启动」；",
            "在最近任务界面长按「枕边声」卡片，点击锁形图标将其锁定。",
        ),
    ),
    RomKeepAliveGuide(
        brandKey = "huawei",
        title = "华为 / 荣耀（HarmonyOS / MagicOS）",
        steps = listOf(
            "打开「设置 → 应用和服务 → 应用启动管理」找到「枕边声」；",
            "关闭「自动管理」，手动勾选「允许自启动」「允许关联启动」「允许后台活动」；",
            "在最近任务界面下拉「枕边声」卡片加锁，防止一键清理。",
        ),
    ),
    RomKeepAliveGuide(
        brandKey = "oppo",
        title = "OPPO / 一加 / 真我（ColorOS）",
        steps = listOf(
            "打开「应用详情页 → 耗电管理」，开启「允许完全后台行为」与「允许自启动」；",
            "如使用「睡眠待机优化」，请将「枕边声」加入不优化名单；",
            "在最近任务中点击「枕边声」右上角菜单 → 选择「锁定」。",
        ),
    ),
    RomKeepAliveGuide(
        brandKey = "vivo",
        title = "vivo / iQOO（OriginOS）",
        steps = listOf(
            "打开「应用详情页 → 耗电管理 → 后台耗电管理」，选择「允许后台高耗电」；",
            "在「i 管家 → 应用管理 → 权限管理 → 自启动」中允许「枕边声」；",
            "在最近任务中下拉「枕边声」卡片锁定后台。",
        ),
    ),
    RomKeepAliveGuide(
        brandKey = "generic",
        title = "原生 Android / 三星 / 其他机型",
        steps = listOf(
            "点击上方「一键关闭电池优化」，将「枕边声」设为「不受限制」；",
            "确保已授予「通知权限」，以免前台播放服务被系统降级。",
        ),
    ),
)

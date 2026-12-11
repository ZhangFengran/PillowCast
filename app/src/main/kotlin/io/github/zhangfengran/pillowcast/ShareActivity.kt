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

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.github.zhangfengran.pillowcast.ui.parse.ParseResultBottomSheet
import io.github.zhangfengran.pillowcast.ui.parse.ParseSheetUiState
import io.github.zhangfengran.pillowcast.ui.parse.ParseSheetViewModel
import io.github.zhangfengran.pillowcast.ui.theme.PillowCastTheme

/**
 * Translucent Share Intent receiver (PRD §4.1.1): shows a bottom sheet directly over the
 * calling app so the user can download a single audio or enqueue an entire mix and return to Douyin.
 */
@AndroidEntryPoint
class ShareActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val sharedText = extractSharedText(intent)
        if (sharedText.isBlank()) {
            finish()
            return
        }

        setContent {
            PillowCastTheme {
                val viewModel: ParseSheetViewModel = hiltViewModel()
                val state by viewModel.state.collectAsStateWithLifecycle()
                val showMobileDataWarning by viewModel.showMobileDataWarning.collectAsStateWithLifecycle()

                LaunchedEffect(sharedText) {
                    viewModel.parse(sharedText)
                }

                if (state !is ParseSheetUiState.Idle) {
                    ParseResultBottomSheet(
                        state = state,
                        isFromShare = true,
                        showMobileDataWarning = showMobileDataWarning,
                        onConfirmMobileData = viewModel::confirmMobileDataOnlinePlay,
                        onDismissMobileData = viewModel::dismissMobileDataWarning,
                        onDismiss = {
                            viewModel.reset()
                            finish()
                        },
                        onRetry = viewModel::parse,
                        onDownloadSingle = viewModel::startSingleDownload,
                        onPlayOnlineSingle = { video ->
                            viewModel.playOnlineSingle(video) {
                                startActivity(
                                    Intent(this@ShareActivity, MainActivity::class.java).apply {
                                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    },
                                )
                                finish()
                            }
                        },
                        onLoadMixForVideo = viewModel::loadMixForVideo,
                        onEnqueueMix = viewModel::enqueueMixEpisodes,
                        onVerifiedMixCaptured = viewModel::onVerifiedMixCaptured,
                        onPlayOnlineMix = { mix ->
                            viewModel.playOnlineMix(mix) {
                                startActivity(
                                    Intent(this@ShareActivity, MainActivity::class.java).apply {
                                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    },
                                )
                                finish()
                            }
                        },
                        onPlayNow = { track ->
                            viewModel.playTrack(track)
                            startActivity(
                                Intent(this@ShareActivity, MainActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                                },
                            )
                            finish()
                        },
                    )
                }
            }
        }
    }

    private fun extractSharedText(intent: Intent?): String {
        if (intent?.action != Intent.ACTION_SEND) return ""
        return intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            .ifBlank { intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty() }
    }
}

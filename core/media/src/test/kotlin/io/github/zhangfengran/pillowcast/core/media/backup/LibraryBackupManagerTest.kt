/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LibraryBackupManagerTest {

    @Test
    fun `backup payload round trips collections tracks progress and playlists cleanly`() {
        val original = LibraryBackupPayload(
            schemaVersion = 1,
            exportedAtMs = 1796880000000L,
            collections = listOf(
                BackupCollection(
                    id = "mix_001",
                    name = "晚安历史",
                    author = "说书人",
                    totalEpisodes = 10,
                    isSubscribed = true,
                    customSpeed = 1.2f,
                    skipIntroSec = 15,
                    skipOutroSec = 20,
                ),
            ),
            tracks = listOf(
                BackupTrack(
                    id = "aweme_1",
                    collectionId = "mix_001",
                    episodeNumber = 1,
                    title = "第一集",
                    author = "说书人",
                    durationMs = 300_000L,
                    isOnlineOnly = true,
                ),
            ),
            progress = listOf(BackupProgress("aweme_1", 120_000L, 1796880000000L)),
            playlists = listOf(BackupPlaylist("我的收藏", isFavorites = true, trackIds = listOf("aweme_1"))),
        )

        val decoded = LibraryBackupManager.roundTripPayload(original)
        assertEquals(original, decoded)
        assertFalse(decoded.toString().contains("cookie", ignoreCase = true))
    }
}

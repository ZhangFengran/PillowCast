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

import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.PlaybackProgressDao
import io.github.zhangfengran.pillowcast.core.database.dao.PlaylistDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaybackProgressEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistItemEntity
import io.github.zhangfengran.pillowcast.core.database.entity.TrackEntity
import io.github.zhangfengran.pillowcast.core.media.cache.OnlineAudioCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

data class StorageStats(
    val downloadedTrackCount: Int = 0,
    val downloadedBytes: Long = 0L,
    val onlineCacheBytes: Long = 0L,
) {
    val totalBytes: Long get() = downloadedBytes + onlineCacheBytes
}

@Serializable
data class LibraryBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val collections: List<BackupCollection> = emptyList(),
    val tracks: List<BackupTrack> = emptyList(),
    val progress: List<BackupProgress> = emptyList(),
    val playlists: List<BackupPlaylist> = emptyList(),
)

@Serializable
data class BackupCollection(
    val id: String,
    val name: String,
    val author: String,
    val coverUrl: String? = null,
    val totalEpisodes: Int = 0,
    val isSubscribed: Boolean = false,
    val customSpeed: Float? = null,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val lastPlayedTrackId: String? = null,
    val updatedAt: Long = 0L,
)

@Serializable
data class BackupTrack(
    val id: String,
    val collectionId: String? = null,
    val episodeNumber: Int? = null,
    val title: String,
    val author: String,
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val localPath: String = "",
    val fileSizeBytes: Long = 0L,
    val downloadedAt: Long = 0L,
    val isCompleted: Boolean = false,
    val isBackgroundMusicOnly: Boolean = false,
    val isOnlineOnly: Boolean = false,
)

@Serializable
data class BackupProgress(
    val trackId: String,
    val positionMs: Long,
    val lastPlayedAt: Long,
)

@Serializable
data class BackupPlaylist(
    val name: String,
    val isFavorites: Boolean = false,
    val trackIds: List<String> = emptyList(),
)

data class ImportSummary(
    val collectionsImported: Int,
    val tracksImported: Int,
    val progressImported: Int,
    val playlistsImported: Int,
)

/**
 * Computes storage statistics and exports/imports library metadata as JSON (PRD §4.6).
 * Strictly excludes any login cookies or secrets (PRD §4.8.2).
 */
@Singleton
class LibraryBackupManager @Inject constructor(
    private val collectionDao: CollectionDao,
    private val trackDao: TrackDao,
    private val progressDao: PlaybackProgressDao,
    private val playlistDao: PlaylistDao,
    private val onlineCacheManager: OnlineAudioCacheManager,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun getStorageStats(): StorageStats = withContext(Dispatchers.IO) {
        StorageStats(
            downloadedTrackCount = trackDao.getDownloadedTrackCount(),
            downloadedBytes = trackDao.getTotalDownloadedBytes(),
            onlineCacheBytes = onlineCacheManager.getCacheSizeBytes(),
        )
    }

    suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val collections = collectionDao.getAll().map {
            BackupCollection(
                id = it.id,
                name = it.name,
                author = it.author,
                coverUrl = it.coverUrl,
                totalEpisodes = it.totalEpisodes,
                isSubscribed = it.isSubscribed,
                customSpeed = it.customSpeed,
                skipIntroSec = it.skipIntroSec,
                skipOutroSec = it.skipOutroSec,
                lastPlayedTrackId = it.lastPlayedTrackId,
                updatedAt = it.updatedAt,
            )
        }
        val tracks = trackDao.getAllTrackEntities().map {
            BackupTrack(
                id = it.id,
                collectionId = it.collectionId,
                episodeNumber = it.episodeNumber,
                title = it.title,
                author = it.author,
                coverUrl = it.coverUrl,
                durationMs = it.durationMs,
                localPath = it.localPath,
                fileSizeBytes = it.fileSizeBytes,
                downloadedAt = it.downloadedAt,
                isCompleted = it.isCompleted,
                isBackgroundMusicOnly = it.isBackgroundMusicOnly,
                isOnlineOnly = it.isOnlineOnly,
            )
        }
        val progress = progressDao.getAll().map {
            BackupProgress(it.trackId, it.positionMs, it.lastPlayedAt)
        }
        val playlistEntities = playlistDao.getAllPlaylists()
        val itemsByPlaylist = playlistDao.getAllPlaylistItems().groupBy { it.playlistId }
        val playlists = playlistEntities.map { pl ->
            BackupPlaylist(
                name = pl.name,
                isFavorites = pl.isFavorites,
                trackIds = itemsByPlaylist[pl.id]?.sortedBy { it.position }?.map { it.trackId }.orEmpty(),
            )
        }

        val payload = LibraryBackupPayload(
            schemaVersion = 1,
            exportedAtMs = System.currentTimeMillis(),
            collections = collections,
            tracks = tracks,
            progress = progress,
            playlists = playlists,
        )
        json.encodeToString(payload)
    }

    suspend fun importFromJson(rawJson: String): ImportSummary = withContext(Dispatchers.IO) {
        val payload = json.decodeFromString<LibraryBackupPayload>(rawJson)

        payload.collections.forEach { c ->
            collectionDao.upsert(
                CollectionEntity(
                    id = c.id,
                    name = c.name,
                    author = c.author,
                    coverUrl = c.coverUrl,
                    totalEpisodes = c.totalEpisodes,
                    isSubscribed = c.isSubscribed,
                    customSpeed = c.customSpeed,
                    skipIntroSec = c.skipIntroSec,
                    skipOutroSec = c.skipOutroSec,
                    lastPlayedTrackId = c.lastPlayedTrackId,
                    updatedAt = c.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                ),
            )
        }

        val existingIds = trackDao.getAllTrackIds().toHashSet()
        var importedTracks = 0
        payload.tracks.forEach { t ->
            if (t.id !in existingIds) {
                trackDao.upsert(
                    TrackEntity(
                        id = t.id,
                        collectionId = t.collectionId,
                        episodeNumber = t.episodeNumber,
                        title = t.title,
                        author = t.author,
                        coverUrl = t.coverUrl,
                        durationMs = t.durationMs,
                        localPath = t.localPath,
                        fileSizeBytes = t.fileSizeBytes,
                        downloadedAt = t.downloadedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        isCompleted = t.isCompleted,
                        isBackgroundMusicOnly = t.isBackgroundMusicOnly,
                        // If local path isn't present on target device, mark online so user can stream or re-download
                        isOnlineOnly = t.isOnlineOnly || t.localPath.isBlank(),
                    ),
                )
                existingIds.add(t.id)
                importedTracks++
            }
        }

        var importedProgress = 0
        payload.progress.forEach { p ->
            if (p.trackId in existingIds) {
                progressDao.upsert(PlaybackProgressEntity(p.trackId, p.positionMs, p.lastPlayedAt))
                importedProgress++
            }
        }

        var importedPlaylists = 0
        payload.playlists.forEach { pl ->
            val playlistId = if (pl.isFavorites) {
                playlistDao.getFavoritesPlaylist()?.id
                    ?: playlistDao.insertPlaylist(PlaylistEntity(name = "我的收藏", isFavorites = true))
            } else {
                playlistDao.insertPlaylist(PlaylistEntity(name = pl.name, isFavorites = false))
            }
            pl.trackIds.forEachIndexed { idx, tid ->
                if (tid in existingIds) {
                    playlistDao.insertItem(PlaylistItemEntity(playlistId = playlistId, trackId = tid, position = idx))
                }
            }
            importedPlaylists++
        }

        ImportSummary(
            collectionsImported = payload.collections.size,
            tracksImported = importedTracks,
            progressImported = importedProgress,
            playlistsImported = importedPlaylists,
        )
    }

    companion object {
        internal fun roundTripPayload(payload: LibraryBackupPayload): LibraryBackupPayload {
            val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val encoded = codec.encodeToString(payload)
            return codec.decodeFromString(encoded)
        }
    }
}

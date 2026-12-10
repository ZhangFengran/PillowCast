/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import io.github.zhangfengran.pillowcast.core.model.AudioCollection
import io.github.zhangfengran.pillowcast.core.model.AudioPlaylist
import io.github.zhangfengran.pillowcast.core.model.DownloadStatus
import io.github.zhangfengran.pillowcast.core.model.DownloadTask
import io.github.zhangfengran.pillowcast.core.model.Track

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val author: String,
    @ColumnInfo(name = "cover_url") val coverUrl: String? = null,
    @ColumnInfo(name = "total_episodes") val totalEpisodes: Int = 0,
    @ColumnInfo(name = "is_subscribed") val isSubscribed: Boolean = false,
    @ColumnInfo(name = "custom_speed") val customSpeed: Float? = null,
    @ColumnInfo(name = "skip_intro_sec") val skipIntroSec: Int = 0,
    @ColumnInfo(name = "skip_outro_sec") val skipOutroSec: Int = 0,
    @ColumnInfo(name = "last_played_track_id") val lastPlayedTrackId: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "tracks",
    indices = [Index(value = ["collection_id"])],
)
data class TrackEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "collection_id") val collectionId: String? = null,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int? = null,
    val title: String,
    val author: String,
    @ColumnInfo(name = "cover_url") val coverUrl: String? = null,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0L,
    @ColumnInfo(name = "local_path") val localPath: String,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @ColumnInfo(name = "downloaded_at") val downloadedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "is_completed") val isCompleted: Boolean = false,
    @ColumnInfo(name = "is_background_music_only") val isBackgroundMusicOnly: Boolean = false,
    @ColumnInfo(name = "is_online_only") val isOnlineOnly: Boolean = false,
)

@Entity(
    tableName = "playback_progress",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PlaybackProgressEntity(
    @PrimaryKey @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "position_ms") val positionMs: Long = 0L,
    @ColumnInfo(name = "last_played_at") val lastPlayedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "download_tasks",
    indices = [Index(value = ["track_id"]), Index(value = ["collection_id"])],
)
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "collection_id") val collectionId: String? = null,
    @ColumnInfo(name = "collection_name") val collectionName: String? = null,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int? = null,
    val title: String,
    val author: String,
    @ColumnInfo(name = "cover_url") val coverUrl: String? = null,
    @ColumnInfo(name = "source_url") val sourceUrl: String,
    val status: String = DownloadStatus.QUEUED.name,
    val progress: Float = 0f,
    @ColumnInfo(name = "retry_count") val retryCount: Int = 0,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    @ColumnInfo(name = "is_favorites") val isFavorites: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "playlist_items",
    primaryKeys = ["playlist_id", "track_id"],
    indices = [Index(value = ["track_id"])],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PlaylistItemEntity(
    @ColumnInfo(name = "playlist_id") val playlistId: Long,
    @ColumnInfo(name = "track_id") val trackId: String,
    val position: Int = 0,
    @ColumnInfo(name = "added_at") val addedAt: Long = System.currentTimeMillis(),
)

data class PlaylistWithItems(
    @Embedded val playlist: PlaylistEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "playlist_id",
    )
    val items: List<PlaylistItemEntity>,
)

data class TrackWithProgress(
    @Embedded val track: TrackEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "track_id",
    )
    val progress: PlaybackProgressEntity?,
)

data class CollectionWithTracks(
    @Embedded val collection: CollectionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "collection_id",
    )
    val tracks: List<TrackEntity>,
)

fun TrackWithProgress.toDomain(): Track = Track(
    id = track.id,
    collectionId = track.collectionId,
    episodeNumber = track.episodeNumber,
    title = track.title,
    author = track.author,
    coverUrl = track.coverUrl,
    durationMs = track.durationMs,
    localPath = track.localPath,
    fileSizeBytes = track.fileSizeBytes,
    downloadedAt = track.downloadedAt,
    isCompleted = track.isCompleted,
    isBackgroundMusicOnly = track.isBackgroundMusicOnly,
    isOnlineOnly = track.isOnlineOnly,
    progressMs = progress?.positionMs ?: 0L,
    lastPlayedAt = progress?.lastPlayedAt ?: 0L,
)

fun CollectionWithTracks.toDomain(): AudioCollection {
    val lastEp = collection.lastPlayedTrackId?.let { lastId ->
        tracks.firstOrNull { it.id == lastId }?.episodeNumber
    }
    val downloadedCount = tracks.count { !it.isOnlineOnly }
    val onlineCount = tracks.count { it.isOnlineOnly }
    return AudioCollection(
        id = collection.id,
        name = collection.name,
        author = collection.author,
        coverUrl = collection.coverUrl ?: tracks.firstOrNull()?.coverUrl,
        totalEpisodes = maxOf(collection.totalEpisodes, tracks.size),
        downloadedEpisodes = downloadedCount,
        onlineEpisodes = onlineCount,
        isOnlineOnly = downloadedCount == 0 && onlineCount > 0,
        isSubscribed = collection.isSubscribed,
        customSpeed = collection.customSpeed,
        skipIntroSec = collection.skipIntroSec,
        skipOutroSec = collection.skipOutroSec,
        lastPlayedTrackId = collection.lastPlayedTrackId,
        lastPlayedEpisodeNumber = lastEp,
        updatedAt = collection.updatedAt,
    )
}

fun CollectionEntity.toDomain(downloadedCount: Int = 0): AudioCollection = AudioCollection(
    id = id,
    name = name,
    author = author,
    coverUrl = coverUrl,
    totalEpisodes = maxOf(totalEpisodes, downloadedCount),
    downloadedEpisodes = downloadedCount,
    isSubscribed = isSubscribed,
    customSpeed = customSpeed,
    skipIntroSec = skipIntroSec,
    skipOutroSec = skipOutroSec,
    lastPlayedTrackId = lastPlayedTrackId,
    updatedAt = updatedAt,
)

fun DownloadTaskEntity.toDomain(): DownloadTask = DownloadTask(
    id = id,
    trackId = trackId,
    collectionId = collectionId,
    collectionName = collectionName,
    episodeNumber = episodeNumber,
    title = title,
    author = author,
    coverUrl = coverUrl,
    sourceUrl = sourceUrl,
    status = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.QUEUED),
    progress = progress,
    retryCount = retryCount,
    errorMessage = errorMessage,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun PlaylistWithItems.toDomain(): AudioPlaylist = AudioPlaylist(
    id = playlist.id,
    name = playlist.name,
    isFavorites = playlist.isFavorites,
    trackCount = items.size,
    createdAt = playlist.createdAt,
)

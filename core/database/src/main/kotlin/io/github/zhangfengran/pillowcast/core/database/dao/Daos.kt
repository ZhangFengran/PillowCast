/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionWithTracks
import io.github.zhangfengran.pillowcast.core.database.entity.DownloadTaskEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaybackProgressEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistItemEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistWithItems
import io.github.zhangfengran.pillowcast.core.database.entity.TrackEntity
import io.github.zhangfengran.pillowcast.core.database.entity.TrackWithProgress
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Transaction
    @Query("SELECT * FROM tracks ORDER BY downloaded_at DESC")
    fun observeAllTracks(): Flow<List<TrackWithProgress>>

    @Transaction
    @Query("SELECT * FROM tracks WHERE collection_id IS NULL ORDER BY downloaded_at DESC")
    fun observeStandaloneTracks(): Flow<List<TrackWithProgress>>

    @Transaction
    @Query("SELECT * FROM tracks WHERE collection_id = :collectionId ORDER BY CASE WHEN episode_number IS NULL THEN 999999 ELSE episode_number END ASC, downloaded_at ASC")
    fun observeTracksByCollection(collectionId: String): Flow<List<TrackWithProgress>>

    @Query("SELECT * FROM tracks WHERE collection_id = :collectionId")
    suspend fun getTrackEntitiesByCollection(collectionId: String): List<TrackEntity>

    @Query("SELECT id FROM tracks WHERE collection_id = :collectionId")
    suspend fun getTrackIdsByCollection(collectionId: String): List<String>

    @Query("SELECT id FROM tracks WHERE is_online_only = 0")
    suspend fun getAllDownloadedTrackIds(): List<String>

    @Query("SELECT id FROM tracks")
    suspend fun getAllTrackIds(): List<String>

    @Transaction
    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackWithProgress?

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE id = :trackId AND is_online_only = 0)")
    suspend fun existsDownloaded(trackId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE id = :trackId)")
    suspend fun exists(trackId: String): Boolean

    /**
     * Uses Room `@Upsert` (INSERT or in-place UPDATE) instead of `OnConflictStrategy.REPLACE`
     * so upgrading an online-only track to a local download NEVER fires SQLite `ON DELETE CASCADE`
     * on `playlist_items` (favorites / custom playlists) or `playback_progress`.
     */
    @Upsert
    suspend fun upsert(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(tracks: List<TrackEntity>)

    @Query("UPDATE tracks SET is_completed = :completed WHERE id = :trackId")
    suspend fun setCompleted(trackId: String, completed: Boolean)

    @Query("UPDATE tracks SET collection_id = :collectionId WHERE id IN (:trackIds)")
    suspend fun moveTracksToCollection(trackIds: List<String>, collectionId: String?)

    @Query("SELECT COALESCE(SUM(file_size_bytes), 0) FROM tracks WHERE is_online_only = 0")
    suspend fun getTotalDownloadedBytes(): Long

    @Query("SELECT COUNT(*) FROM tracks WHERE is_online_only = 0")
    suspend fun getDownloadedTrackCount(): Int

    @Query("SELECT * FROM tracks")
    suspend fun getAllTrackEntities(): List<TrackEntity>

    @Query("DELETE FROM tracks WHERE id IN (:trackIds)")
    suspend fun deleteByIds(trackIds: List<String>)

    @Query("DELETE FROM tracks WHERE collection_id = :collectionId")
    suspend fun deleteByCollectionId(collectionId: String)
}

@Dao
interface PlaybackProgressDao {
    @Upsert
    suspend fun upsert(progress: PlaybackProgressEntity)

    @Query("SELECT * FROM playback_progress WHERE track_id = :trackId LIMIT 1")
    suspend fun getByTrackId(trackId: String): PlaybackProgressEntity?

    @Query("SELECT * FROM playback_progress")
    suspend fun getAll(): List<PlaybackProgressEntity>
}

@Dao
interface CollectionDao {
    @Transaction
    @Query("SELECT * FROM collections ORDER BY updated_at DESC")
    fun observeAllWithTracks(): Flow<List<CollectionWithTracks>>

    @Transaction
    @Query("SELECT * FROM collections WHERE id = :collectionId LIMIT 1")
    fun observeByIdWithTracks(collectionId: String): Flow<CollectionWithTracks?>

    @Query("SELECT * FROM collections ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM collections")
    suspend fun getAll(): List<CollectionEntity>

    @Query("SELECT * FROM collections WHERE is_subscribed = 1")
    suspend fun getSubscribedCollections(): List<CollectionEntity>

    @Upsert
    suspend fun upsert(collection: CollectionEntity)

    @Query("SELECT * FROM collections WHERE id = :collectionId LIMIT 1")
    suspend fun getById(collectionId: String): CollectionEntity?

    @Query("UPDATE collections SET is_subscribed = :subscribed, updated_at = :updatedAt WHERE id = :collectionId")
    suspend fun updateSubscribed(
        collectionId: String,
        subscribed: Boolean,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE collections SET skip_intro_sec = :skipIntroSec, skip_outro_sec = :skipOutroSec, updated_at = :updatedAt WHERE id = :collectionId")
    suspend fun updateSkipIntroOutro(
        collectionId: String,
        skipIntroSec: Int,
        skipOutroSec: Int,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE collections SET custom_speed = :speed, updated_at = :updatedAt WHERE id = :collectionId")
    suspend fun updateCustomSpeed(
        collectionId: String,
        speed: Float?,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE collections SET last_played_track_id = :trackId, updated_at = :updatedAt WHERE id = :collectionId")
    suspend fun updateLastPlayedTrack(
        collectionId: String,
        trackId: String,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM collections WHERE id = :collectionId")
    suspend fun deleteById(collectionId: String)
}

@Dao
interface PlaylistDao {
    @Transaction
    @Query("SELECT * FROM playlists ORDER BY is_favorites DESC, created_at ASC")
    fun observeAllWithItems(): Flow<List<PlaylistWithItems>>

    @Query("SELECT * FROM playlists WHERE is_favorites = 1 LIMIT 1")
    suspend fun getFavoritesPlaylist(): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    suspend fun getById(playlistId: Long): PlaylistEntity?

    @Query("SELECT * FROM playlists")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_items")
    suspend fun getAllPlaylistItems(): List<PlaylistItemEntity>

    @Transaction
    @Query(
        """
        SELECT tracks.* FROM tracks
        INNER JOIN playlist_items ON tracks.id = playlist_items.track_id
        WHERE playlist_items.playlist_id = :playlistId
        ORDER BY playlist_items.position ASC, playlist_items.added_at DESC
        """,
    )
    fun observeTracksInPlaylist(playlistId: Long): Flow<List<TrackWithProgress>>

    @Query("SELECT EXISTS(SELECT 1 FROM playlist_items WHERE playlist_id = :playlistId AND track_id = :trackId)")
    fun observeIsInPlaylist(playlistId: Long, trackId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM playlist_items WHERE playlist_id = :playlistId AND track_id = :trackId)")
    suspend fun isInPlaylist(playlistId: Long, trackId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItem(item: PlaylistItemEntity)

    @Query("DELETE FROM playlist_items WHERE playlist_id = :playlistId AND track_id = :trackId")
    suspend fun removeItem(playlistId: Long, trackId: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId AND is_favorites = 0")
    suspend fun deleteCustomPlaylist(playlistId: Long)
}

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY created_at DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status IN (:statuses) ORDER BY created_at ASC")
    suspend fun getByStatuses(statuses: List<String>): List<DownloadTaskEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM download_tasks WHERE track_id = :trackId AND status IN ('QUEUED', 'PARSING', 'DOWNLOADING', 'EXTRACTING'))")
    suspend fun hasActiveTaskForTrack(trackId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tasks: List<DownloadTaskEntity>): List<Long>

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, error_message = :errorMessage, updated_at = :updatedAt WHERE id = :taskId",
    )
    suspend fun updateState(
        taskId: Long,
        status: String,
        progress: Float,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, retry_count = :retryCount, error_message = :errorMessage, updated_at = :updatedAt WHERE id = :taskId",
    )
    suspend fun updateStateAndRetry(
        taskId: Long,
        status: String,
        progress: Float,
        retryCount: Int,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE download_tasks SET status = 'PAUSED', updated_at = :updatedAt WHERE status IN ('QUEUED', 'PARSING', 'DOWNLOADING', 'EXTRACTING')")
    suspend fun pauseAllActive(updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE download_tasks SET status = 'QUEUED', error_message = NULL, updated_at = :updatedAt WHERE status = 'PAUSED'")
    suspend fun resumeAllPaused(updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE download_tasks SET status = 'QUEUED', retry_count = 0, progress = 0, error_message = NULL, updated_at = :updatedAt WHERE status = 'FAILED'")
    suspend fun retryAllFailed(updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE download_tasks SET status = 'QUEUED', updated_at = :updatedAt WHERE status IN ('PARSING', 'DOWNLOADING', 'EXTRACTING')")
    suspend fun resetInProgressToQueued(updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteById(taskId: Long)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()
}

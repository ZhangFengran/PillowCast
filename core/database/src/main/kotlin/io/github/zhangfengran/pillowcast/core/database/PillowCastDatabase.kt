/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.zhangfengran.pillowcast.core.database.dao.CollectionDao
import io.github.zhangfengran.pillowcast.core.database.dao.DownloadTaskDao
import io.github.zhangfengran.pillowcast.core.database.dao.PlaybackProgressDao
import io.github.zhangfengran.pillowcast.core.database.dao.PlaylistDao
import io.github.zhangfengran.pillowcast.core.database.dao.TrackDao
import io.github.zhangfengran.pillowcast.core.database.entity.CollectionEntity
import io.github.zhangfengran.pillowcast.core.database.entity.DownloadTaskEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaybackProgressEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistEntity
import io.github.zhangfengran.pillowcast.core.database.entity.PlaylistItemEntity
import io.github.zhangfengran.pillowcast.core.database.entity.TrackEntity
import javax.inject.Singleton

@Database(
    entities = [
        CollectionEntity::class,
        TrackEntity::class,
        PlaybackProgressEntity::class,
        DownloadTaskEntity::class,
        PlaylistEntity::class,
        PlaylistItemEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class PillowCastDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playbackProgressDao(): PlaybackProgressDao
    abstract fun collectionDao(): CollectionDao
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun playlistDao(): PlaylistDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN collection_id TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN collection_name TEXT")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN episode_number INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_download_tasks_collection_id ON download_tasks(collection_id)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN is_online_only INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS playlists (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        is_favorites INTEGER NOT NULL DEFAULT 0,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS playlist_items (
                        playlist_id INTEGER NOT NULL,
                        track_id TEXT NOT NULL,
                        position INTEGER NOT NULL DEFAULT 0,
                        added_at INTEGER NOT NULL,
                        PRIMARY KEY(playlist_id, track_id),
                        FOREIGN KEY(playlist_id) REFERENCES playlists(id) ON DELETE CASCADE,
                        FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playlist_items_track_id ON playlist_items(track_id)")
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PillowCastDatabase =
        Room.databaseBuilder(
            context,
            PillowCastDatabase::class.java,
            "pillowcast.db",
        ).addMigrations(
            PillowCastDatabase.MIGRATION_1_2,
            PillowCastDatabase.MIGRATION_2_3,
            PillowCastDatabase.MIGRATION_3_4,
        ).build()

    @Provides
    fun provideTrackDao(db: PillowCastDatabase): TrackDao = db.trackDao()

    @Provides
    fun providePlaybackProgressDao(db: PillowCastDatabase): PlaybackProgressDao = db.playbackProgressDao()

    @Provides
    fun provideCollectionDao(db: PillowCastDatabase): CollectionDao = db.collectionDao()

    @Provides
    fun provideDownloadTaskDao(db: PillowCastDatabase): DownloadTaskDao = db.downloadTaskDao()

    @Provides
    fun providePlaylistDao(db: PillowCastDatabase): PlaylistDao = db.playlistDao()
}

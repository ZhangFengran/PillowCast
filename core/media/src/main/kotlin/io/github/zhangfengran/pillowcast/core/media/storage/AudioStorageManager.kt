/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.model.StorageLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class StoredAudioFile(
    val uriOrPath: String,
    val fileSizeBytes: Long,
)

@Singleton
class AudioStorageManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /**
     * Persists a temporary audio file into either `/Music/枕边声/<subDir>/` (MediaStore)
     * or the App's private music directory.
     */
    suspend fun saveAudioFile(
        sourceFile: File,
        fileName: String,
        subFolder: String = DEFAULT_SUBFOLDER,
        mimeType: String = "audio/mp4",
        storageLocation: StorageLocation,
    ): StoredAudioFile = withContext(Dispatchers.IO) {
        when (storageLocation) {
            StorageLocation.PUBLIC_MUSIC -> saveToPublicMusic(sourceFile, fileName, subFolder, mimeType)
            StorageLocation.APP_PRIVATE -> saveToAppPrivate(sourceFile, fileName, subFolder)
        }
    }

    suspend fun saveCollectionCover(
        coverBytes: ByteArray,
        subFolder: String,
        storageLocation: StorageLocation,
    ): String? = withContext(Dispatchers.IO) {
        if (coverBytes.isEmpty()) return@withContext null
        runCatching {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
            val targetDir = File(baseDir, "$ROOT_FOLDER/$subFolder").apply { mkdirs() }
            val coverFile = File(targetDir, "cover.jpg")
            coverFile.writeBytes(coverBytes)

            // Also save to public Music folder on API < 29 when writable
            if (storageLocation == StorageLocation.PUBLIC_MUSIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                val musicRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val publicDir = File(musicRoot, "$ROOT_FOLDER/$subFolder").apply { mkdirs() }
                if (publicDir.canWrite()) {
                    File(publicDir, "cover.jpg").writeBytes(coverBytes)
                }
            }
            coverFile.absolutePath
        }.getOrNull()
    }

    suspend fun deleteAudioFile(uriOrPath: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (uriOrPath.startsWith("content://")) {
                val deleted = context.contentResolver.delete(Uri.parse(uriOrPath), null, null)
                deleted > 0
            } else {
                val file = File(uriOrPath)
                !file.exists() || file.delete()
            }
        }.getOrDefault(false)
    }

    private fun saveToPublicMusic(
        sourceFile: File,
        fileName: String,
        subFolder: String,
        mimeType: String,
    ): StoredAudioFile {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relativePath = "${Environment.DIRECTORY_MUSIC}/$ROOT_FOLDER/$subFolder"
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法在公共音乐目录创建音频文件")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                } ?: throw IOException("无法写入公共音乐目录")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return StoredAudioFile(
                    uriOrPath = uri.toString(),
                    fileSizeBytes = sourceFile.length(),
                )
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val musicRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val targetDir = File(musicRoot, "$ROOT_FOLDER/$subFolder").apply { mkdirs() }
            if (!targetDir.canWrite()) {
                return saveToAppPrivate(sourceFile, fileName, subFolder)
            }
            val targetFile = uniqueTargetFile(targetDir, fileName)
            sourceFile.copyTo(targetFile, overwrite = true)
            return StoredAudioFile(
                uriOrPath = targetFile.absolutePath,
                fileSizeBytes = targetFile.length(),
            )
        }
    }

    private fun saveToAppPrivate(
        sourceFile: File,
        fileName: String,
        subFolder: String,
    ): StoredAudioFile {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        val targetDir = File(baseDir, "$ROOT_FOLDER/$subFolder").apply { mkdirs() }
        val targetFile = uniqueTargetFile(targetDir, fileName)
        sourceFile.copyTo(targetFile, overwrite = true)
        return StoredAudioFile(
            uriOrPath = targetFile.absolutePath,
            fileSizeBytes = targetFile.length(),
        )
    }

    private fun uniqueTargetFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val name = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (true) {
            val next = File(dir, "${name}_$index$ext")
            if (!next.exists()) return next
            index++
        }
    }

    companion object {
        const val ROOT_FOLDER = "枕边声"
        const val DEFAULT_SUBFOLDER = "未分类"
    }
}

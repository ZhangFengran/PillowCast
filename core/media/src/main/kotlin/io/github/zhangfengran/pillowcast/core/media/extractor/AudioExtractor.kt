/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.extractor

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

data class ExtractionResult(
    val outputFile: File,
    val durationMs: Long,
    val mimeType: String,
)

/**
 * Losslessly extracts the audio track from an MP4 video into an `.m4a` container
 * using Android native [MediaExtractor] and [MediaMuxer] (no transcoding, zero extra APK size).
 */
@Singleton
class AudioExtractor @Inject constructor() {

    suspend fun extractToM4a(
        inputVideoFile: File,
        outputM4aFile: File,
        onProgress: suspend (Float) -> Unit = {},
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(inputVideoFile.absolutePath)
            val audioTrackIndex = findAudioTrackIndex(extractor)
                ?: throw IOException("视频文件中未找到音轨")

            extractor.selectTrack(audioTrackIndex)
            val format = extractor.getTrackFormat(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            outputM4aFile.parentFile?.mkdirs()
            if (outputM4aFile.exists()) {
                outputM4aFile.delete()
            }

            muxer = MediaMuxer(outputM4aFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrackIndex = muxer.addTrack(format)
            muxer.start()
            muxerStarted = true

            val bufferSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(DEFAULT_BUFFER_SIZE)
            } else {
                DEFAULT_BUFFER_SIZE
            }
            val buffer = ByteBuffer.allocate(bufferSize)
            val bufferInfo = MediaCodec.BufferInfo()

            var lastReportedProgress = 0f
            while (true) {
                bufferInfo.offset = 0
                bufferInfo.size = extractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) {
                    break
                }
                bufferInfo.presentationTimeUs = extractor.sampleTime
                bufferInfo.flags = mapSampleFlags(extractor.sampleFlags)
                muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)

                if (durationUs > 0 && bufferInfo.presentationTimeUs >= 0) {
                    val progress = (bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f)
                    if (progress - lastReportedProgress >= 0.05f) {
                        lastReportedProgress = progress
                        onProgress(progress)
                    }
                }
                extractor.advance()
            }
            onProgress(1f)

            ExtractionResult(
                outputFile = outputM4aFile,
                durationMs = (durationUs / 1000L).coerceAtLeast(0L),
                mimeType = mime,
            )
        } catch (e: Exception) {
            outputM4aFile.delete()
            throw IOException("音轨抽取失败：${e.message ?: "不支持的音频格式"}", e)
        } finally {
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: Exception) {
                // Ignore stop failure on partial stream
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) {
                return i
            }
        }
        return null
    }

    private fun mapSampleFlags(extractorFlags: Int): Int {
        var flags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 512 * 1024
    }
}

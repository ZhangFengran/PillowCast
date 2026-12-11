/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.media.tagger

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

data class AudioMetadataTags(
    val title: String,
    val artist: String,
    val album: String? = null,
    val trackNumber: Int? = null,
    val totalTracks: Int? = null,
    val coverBytes: ByteArray? = null,
)

/**
 * Lightweight pure-Kotlin ISO BMFF (`.m4a` / MP4) metadata tagger (PRD §4.2.5).
 * Writes standard iTunes atoms (`©nam`, `©ART`, `©alb`, `trkn`, `covr`) inside
 * `moov -> udta -> meta -> ilst` without adding any heavy third-party JARs.
 */
@Singleton
class M4aMetadataTagger @Inject constructor() {

    fun writeTags(m4aFile: File, tags: AudioMetadataTags): Boolean {
        if (!m4aFile.exists() || m4aFile.length() < 16L) return false
        return runCatching {
            val original = m4aFile.readBytes()
            val updated = injectMetadata(original, tags) ?: return false
            val tempFile = File(m4aFile.parentFile, "${m4aFile.name}.tagtmp")
            tempFile.writeBytes(updated)
            if (!m4aFile.delete() || !tempFile.renameTo(m4aFile)) {
                tempFile.copyTo(m4aFile, overwrite = true)
                tempFile.delete()
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Returns true if [file] is a fragmented MP4 / DASH `.m4s` stream (`moof` or `sidx` top-level box).
     * Fragmented streams should be remuxed into a standard non-fragmented `.m4a` container first.
     */
    fun isFragmentedMp4(file: File): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return runCatching {
            // Inspect only the first 64 KB (ftyp + moov + sidx/moof header live near the start)
            val prefixLen = minOf(file.length(), 64L * 1024L).toInt()
            val prefix = ByteArray(prefixLen)
            file.inputStream().use { input ->
                var readTotal = 0
                while (readTotal < prefixLen) {
                    val r = input.read(prefix, readTotal, prefixLen - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
            }
            var offset = 0
            while (offset + 8 <= prefix.size) {
                val size32 = readIntBE(prefix, offset).toLong() and 0xFFFFFFFFL
                val type = String(prefix, offset + 4, 4, StandardCharsets.ISO_8859_1)
                if (type == "moof" || type == "sidx") return@runCatching true
                val boxSize = when (size32) {
                    0L -> break
                    1L -> if (offset + 16 <= prefix.size) readLongBE(prefix, offset + 8) else break
                    else -> size32
                }
                if (boxSize < 8L || offset + boxSize > Int.MAX_VALUE) break
                offset += boxSize.toInt()
            }
            false
        }.getOrDefault(false)
    }

    internal fun injectMetadata(mp4Bytes: ByteArray, tags: AudioMetadataTags): ByteArray? {
        val topBoxes = parseBoxes(mp4Bytes, 0, mp4Bytes.size)
        if (topBoxes.any { it.type == "moof" || it.type == "sidx" }) return null
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return null
        val mdatBox = topBoxes.firstOrNull { it.type == "mdat" }

        val moovChildren = parseBoxes(mp4Bytes, moovBox.contentOffset, moovBox.endOffset)
        val newUdta = buildUdtaBox(tags)

        val moovPayload = ByteArrayOutputStream()
        for (child in moovChildren) {
            if (child.type != "udta") {
                moovPayload.write(mp4Bytes, child.startOffset, child.size)
            }
        }
        moovPayload.write(newUdta)
        var newMoovBytes = wrapBox("moov", moovPayload.toByteArray())

        val sizeDelta = newMoovBytes.size - moovBox.size
        val moovBeforeMdat = mdatBox != null && moovBox.startOffset < mdatBox.startOffset
        if (moovBeforeMdat && sizeDelta != 0) {
            newMoovBytes = shiftChunkOffsetsInMoov(newMoovBytes, sizeDelta)
        }

        val out = ByteArrayOutputStream(mp4Bytes.size + sizeDelta.coerceAtLeast(0))
        for (box in topBoxes) {
            if (box.startOffset == moovBox.startOffset) {
                out.write(newMoovBytes)
            } else {
                out.write(mp4Bytes, box.startOffset, box.size)
            }
        }
        return out.toByteArray()
    }

    private fun buildUdtaBox(tags: AudioMetadataTags): ByteArray {
        val ilstContent = ByteArrayOutputStream()

        if (tags.title.isNotBlank()) {
            ilstContent.write(buildTextAtom("\u00A9nam", tags.title))
        }
        if (tags.artist.isNotBlank()) {
            ilstContent.write(buildTextAtom("\u00A9ART", tags.artist))
        }
        if (!tags.album.isNullOrBlank()) {
            ilstContent.write(buildTextAtom("\u00A9alb", tags.album))
        }
        if (tags.trackNumber != null && tags.trackNumber > 0) {
            ilstContent.write(buildTrackNumberAtom(tags.trackNumber, tags.totalTracks ?: 0))
        }
        if (tags.coverBytes != null && tags.coverBytes.isNotEmpty()) {
            val isPng = tags.coverBytes.size >= 8 &&
                tags.coverBytes[0] == 0x89.toByte() &&
                tags.coverBytes[1] == 0x50.toByte()
            val dataType = if (isPng) 14 else 13 // 13 = JPEG, 14 = PNG
            ilstContent.write(buildDataAtom("covr", dataType, tags.coverBytes))
        }

        val ilst = wrapBox("ilst", ilstContent.toByteArray())
        val hdlr = buildMetaHdlrBox()

        // FullBox `meta`: 4 bytes version+flags (0) + hdlr + ilst
        val metaPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4))
            write(hdlr)
            write(ilst)
        }.toByteArray()

        val meta = wrapBox("meta", metaPayload)
        return wrapBox("udta", meta)
    }

    private fun buildMetaHdlrBox(): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // version + flags
            write(ByteArray(4)) // pre_defined
            write("mdir".toByteArray(StandardCharsets.ISO_8859_1))
            write("appl".toByteArray(StandardCharsets.ISO_8859_1))
            write(ByteArray(8)) // reserved
            write(0) // empty name null terminator
        }.toByteArray()
        return wrapBox("hdlr", payload)
    }

    private fun buildTextAtom(atomName: String, value: String): ByteArray =
        buildDataAtom(atomName, 1, value.toByteArray(StandardCharsets.UTF_8))

    private fun buildTrackNumberAtom(trackNumber: Int, totalTracks: Int): ByteArray {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(0)
        buf.putShort(trackNumber.coerceIn(0, 65535).toShort())
        buf.putShort(totalTracks.coerceIn(0, 65535).toShort())
        buf.putShort(0)
        return buildDataAtom("trkn", 0, buf.array())
    }

    private fun buildDataAtom(atomName: String, typeIndicator: Int, payloadBytes: ByteArray): ByteArray {
        val dataPayload = ByteBuffer.allocate(8 + payloadBytes.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(typeIndicator) // version (1 byte = 0) + type (3 bytes)
            putInt(0) // locale
            put(payloadBytes)
        }.array()
        val dataBox = wrapBox("data", dataPayload)
        return wrapBox(atomName, dataBox)
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray {
        val totalSize = 8 + payload.size
        val typeBytes = type.toByteArray(StandardCharsets.ISO_8859_1)
        require(typeBytes.size == 4) { "MP4 box type must be 4 bytes: $type" }
        return ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(totalSize)
            put(typeBytes)
            put(payload)
        }.array()
    }

    private fun shiftChunkOffsetsInMoov(moovBytes: ByteArray, delta: Int): ByteArray {
        val mutable = moovBytes.copyOf()
        shiftChunkOffsetsRecursive(mutable, 8, mutable.size, delta)
        return mutable
    }

    private fun shiftChunkOffsetsRecursive(bytes: ByteArray, start: Int, end: Int, delta: Int) {
        val containers = setOf("trak", "mdia", "minf", "stbl", "edts")
        val boxes = parseBoxes(bytes, start, end)
        for (box in boxes) {
            when (box.type) {
                in containers -> shiftChunkOffsetsRecursive(bytes, box.contentOffset, box.endOffset, delta)
                "stco" -> {
                    val buf = ByteBuffer.wrap(bytes, box.contentOffset, box.endOffset - box.contentOffset)
                        .order(ByteOrder.BIG_ENDIAN)
                    if (buf.remaining() >= 8) {
                        buf.int // version + flags
                        val count = buf.int
                        for (i in 0 until count) {
                            if (buf.remaining() < 4) break
                            val pos = buf.position()
                            val oldOffset = buf.int
                            buf.putInt(pos, oldOffset + delta)
                        }
                    }
                }
                "co64" -> {
                    val buf = ByteBuffer.wrap(bytes, box.contentOffset, box.endOffset - box.contentOffset)
                        .order(ByteOrder.BIG_ENDIAN)
                    if (buf.remaining() >= 8) {
                        buf.int
                        val count = buf.int
                        for (i in 0 until count) {
                            if (buf.remaining() < 8) break
                            val pos = buf.position()
                            val oldOffset = buf.long
                            buf.putLong(pos, oldOffset + delta.toLong())
                        }
                    }
                }
            }
        }
    }

    private data class Mp4Box(
        val type: String,
        val startOffset: Int,
        val contentOffset: Int,
        val endOffset: Int,
    ) {
        val size: Int get() = endOffset - startOffset
    }

    private fun parseBoxes(data: ByteArray, start: Int, end: Int): List<Mp4Box> {
        val result = mutableListOf<Mp4Box>()
        var offset = start
        while (offset + 8 <= end) {
            val size32 = readIntBE(data, offset).toLong() and 0xFFFFFFFFL
            val type = String(data, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val headerSize: Int
            val boxSize: Long
            when (size32) {
                0L -> {
                    headerSize = 8
                    boxSize = (end - offset).toLong()
                }
                1L -> {
                    if (offset + 16 > end) break
                    headerSize = 16
                    boxSize = readLongBE(data, offset + 8)
                }
                else -> {
                    headerSize = 8
                    boxSize = size32
                }
            }
            if (boxSize < headerSize || offset + boxSize > end) break
            result.add(
                Mp4Box(
                    type = type,
                    startOffset = offset,
                    contentOffset = offset + headerSize,
                    endOffset = (offset + boxSize).toInt(),
                ),
            )
            offset = (offset + boxSize).toInt()
        }
        return result
    }

    private fun readIntBE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    private fun readLongBE(data: ByteArray, offset: Int): Long =
        ((readIntBE(data, offset).toLong() and 0xFFFFFFFFL) shl 32) or
            (readIntBE(data, offset + 4).toLong() and 0xFFFFFFFFL)
}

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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class M4aMetadataTaggerTest {

    private val tagger = M4aMetadataTagger()

    @Test
    fun `injects title artist album track number and cover when moov follows mdat`() {
        val syntheticMp4 = buildMinimalMp4(moovFirst = false)
        val tagged = tagger.injectMetadata(
            syntheticMp4,
            AudioMetadataTags(
                title = "第一集 夜雨听书",
                artist = "枕边说书人",
                album = "晚安奇谈",
                trackNumber = 1,
                totalTracks = 20,
                coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
            ),
        )

        assertNotNull(tagged)
        val asUtf8 = String(tagged!!, StandardCharsets.UTF_8)
        assertTrue(asUtf8.contains("第一集 夜雨听书"))
        assertTrue(asUtf8.contains("枕边说书人"))
        assertTrue(asUtf8.contains("晚安奇谈"))
        val asLatin = String(tagged, StandardCharsets.ISO_8859_1)
        assertTrue(asLatin.contains("udta"))
        assertTrue(asLatin.contains("ilst"))
        assertTrue(asLatin.contains("trkn"))
        assertTrue(asLatin.contains("covr"))
    }

    @Test
    fun `shifts stco chunk offsets when moov precedes mdat`() {
        val originalChunkOffset = 200
        val syntheticMp4 = buildMinimalMp4(moovFirst = true, stcoOffset = originalChunkOffset)
        val tagged = tagger.injectMetadata(
            syntheticMp4,
            AudioMetadataTags(title = "测试标题", artist = "测试作者", album = "合集A"),
        )!!

        val delta = tagged.size - syntheticMp4.size
        assertTrue(delta > 0)

        // Locate stco inside tagged bytes and verify its chunk offset increased by delta
        val stcoIdx = String(tagged, StandardCharsets.ISO_8859_1).indexOf("stco")
        assertTrue(stcoIdx > 0)
        // stco box header: [4 size][4 "stco"][4 version/flags][4 count][4 offset]
        val newChunkOffset = ByteBuffer.wrap(tagged, stcoIdx + 12, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(originalChunkOffset + delta, newChunkOffset)
    }

    @Test
    fun `detects fragmented DASH m4s and safely skips un-remuxed metadata injection`() {
        val fmp4Bytes = ByteArrayOutputStream().apply {
            write(box("ftyp", "iso5".toByteArray() + ByteArray(8)))
            write(box("moov", ByteArray(16)))
            write(box("sidx", ByteArray(16)))
            write(box("moof", ByteArray(16)))
            write(box("mdat", ByteArray(32) { 0x22 }))
        }.toByteArray()

        val tempFmp4 = File.createTempFile("bili_dash_", ".m4s")
        val tempStd = File.createTempFile("std_audio_", ".m4a")
        try {
            tempFmp4.writeBytes(fmp4Bytes)
            tempStd.writeBytes(buildMinimalMp4(moovFirst = true))

            assertTrue(tagger.isFragmentedMp4(tempFmp4))
            assertFalse(tagger.isFragmentedMp4(tempStd))
            assertNull(
                tagger.injectMetadata(
                    fmp4Bytes,
                    AudioMetadataTags(title = "B站音频", artist = "UP主"),
                ),
            )
        } finally {
            tempFmp4.delete()
            tempStd.delete()
        }
    }

    private fun buildMinimalMp4(moovFirst: Boolean, stcoOffset: Int = 64): ByteArray {
        val ftyp = box("ftyp", "M4A ".toByteArray() + ByteArray(8))
        val stcoPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(0) // version/flags
            .putInt(1) // entry count
            .putInt(stcoOffset)
            .array()
        val stbl = box("stbl", box("stco", stcoPayload))
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        val moov = box("moov", trak)
        val mdat = box("mdat", ByteArray(32) { 0x11 })

        return ByteArrayOutputStream().apply {
            write(ftyp)
            if (moovFirst) {
                write(moov)
                write(mdat)
            } else {
                write(mdat)
                write(moov)
            }
        }.toByteArray()
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(8 + payload.size)
            .put(type.toByteArray(StandardCharsets.ISO_8859_1))
            .put(payload)
            .array()
}

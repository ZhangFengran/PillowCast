/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.parser

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Pure-Kotlin implementation of Bilibili's Web Interface (WBI) query parameter signing algorithm
 * (`w_rid` + `wts`), as documented by the open-source `SocialSisterYi/bilibili-API-collect` project.
 */
object BilibiliWbiSigner {

    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    private val DISALLOWED_VALUE_CHARS = Regex("""[!'()*]""")

    data class WbiKeys(
        val imgKey: String,
        val subKey: String,
        val fetchedAtMs: Long = System.currentTimeMillis(),
    ) {
        val mixinKey: String = computeMixinKey(imgKey, subKey)
    }

    fun extractKeyFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val afterSlash = url.substringAfterLast('/')
        val key = afterSlash.substringBefore('.')
        return key.takeIf { it.length >= 16 }
    }

    fun computeMixinKey(imgKey: String, subKey: String): String {
        val raw = imgKey + subKey
        if (raw.length < 64) return raw
        val sb = StringBuilder(32)
        for (i in 0 until 32) {
            sb.append(raw[MIXIN_KEY_ENC_TAB[i]])
        }
        return sb.toString()
    }

    /**
     * Signs [params] with [mixinKey] at UNIX timestamp [wtsSeconds] and returns the ready-to-append
     * URL query string (including `wts` and `w_rid`).
     */
    fun signQuery(
        params: Map<String, String>,
        mixinKey: String,
        wtsSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val withWts = params.toMutableMap()
        withWts["wts"] = wtsSeconds.toString()

        val sortedEncodedPairs = withWts.entries
            .sortedBy { it.key }
            .map { (k, v) ->
                val sanitizedVal = v.replace(DISALLOWED_VALUE_CHARS, "")
                "${encodeComponent(k)}=${encodeComponent(sanitizedVal)}"
            }

        val canonicalQuery = sortedEncodedPairs.joinToString("&")
        val wRid = md5Hex(canonicalQuery + mixinKey)
        return "$canonicalQuery&w_rid=$wRid"
    }

    private fun encodeComponent(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%7E", "~")

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        val hexChars = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }
}

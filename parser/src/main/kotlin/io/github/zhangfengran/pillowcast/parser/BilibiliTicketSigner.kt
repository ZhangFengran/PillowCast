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

import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Generates Bilibili web anti-risk-control tokens & fingerprint parameters required to prevent
 * HTTP 412 Precondition Failed responses on anonymous requests:
 * - `bili_ticket` HMAC-SHA256 (`GenWebTicket` endpoint, key `XgwSnGZ1p`)
 * - Client tracking cookies (`_uuid`, `b_nut`, fallback `buvid3` with 5-digit ms + `infoc`)
 * - WBI WebGL/DOM fingerprint query parameters (`dm_img_list`, `dm_img_str`, `dm_cover_img_str`, `dm_img_inter`)
 */
internal object BilibiliTicketSigner {

    private const val HMAC_KEY = "XgwSnGZ1p"
    private const val HMAC_ALGO = "HmacSHA256"

    // Standard Chromium WebGL base64 prefixes (trailing `=` padding stripped per Bilibili frontend spec)
    private const val DEFAULT_DM_IMG_STR = "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ"
    private const val DEFAULT_DM_COVER_IMG_STR =
        "QU5HTEUgKEdvb2dsZSwgVnVsa2FuIDEuMy4wIChTd2lmdFNoYWRlciBEZXZpY2UgKFN1Ynplcm8pICgweDAwMDBDMERFKSkp"
    private const val DEFAULT_DM_IMG_INTER = """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}"""

    private val defaultJson = Json { ignoreUnknownKeys = true; isLenient = true }

    data class WebTicketResult(
        val ticket: String,
        val wbiKeys: BilibiliWbiSigner.WbiKeys?,
    )

    fun computeTicketHexSign(timestampSec: Long): String {
        val mac = Mac.getInstance(HMAC_ALGO)
        mac.init(SecretKeySpec(HMAC_KEY.toByteArray(StandardCharsets.UTF_8), HMAC_ALGO))
        val bytes = mac.doFinal("ts$timestampSec".toByteArray(StandardCharsets.UTF_8))
        val hexChars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }

    fun parseGenWebTicketResponse(rawJson: String): WebTicketResult? {
        val root = runCatching { defaultJson.parseToJsonElement(rawJson).asObjectOrNull() }.getOrNull()
            ?: return null
        if ((root["code"]?.asIntOrNull() ?: -1) != 0) return null
        val data = root["data"]?.asObjectOrNull() ?: return null
        val ticket = data.stringField("ticket")?.takeIf { it.isNotBlank() } ?: return null

        val nav = data["nav"]?.asObjectOrNull()
        val imgKey = BilibiliWbiSigner.extractKeyFromUrl(nav?.stringField("img"))
        val subKey = BilibiliWbiSigner.extractKeyFromUrl(nav?.stringField("sub"))
        val wbiKeys = if (imgKey != null && subKey != null) {
            BilibiliWbiSigner.WbiKeys(imgKey = imgKey, subKey = subKey)
        } else {
            null
        }
        return WebTicketResult(ticket = ticket, wbiKeys = wbiKeys)
    }

    /**
     * Generates a valid `_uuid` / fallback `buvid3` value matching `[UUIDv4][5-digit-ms]infoc`.
     */
    fun generateClientInfocId(nowMs: Long = System.currentTimeMillis()): String {
        val uuid = UUID.randomUUID().toString().uppercase(Locale.ROOT)
        val msPart = String.format(Locale.ROOT, "%05d", (nowMs % 100_000L).coerceAtLeast(0L))
        return "${uuid}${msPart}infoc"
    }

    fun appendDmFingerprintParams(params: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>(params.size + 4)
        out.putAll(params)
        out["dm_img_list"] = "[]"
        out["dm_img_str"] = DEFAULT_DM_IMG_STR
        out["dm_cover_img_str"] = DEFAULT_DM_COVER_IMG_STR
        out["dm_img_inter"] = DEFAULT_DM_IMG_INTER
        return out
    }
}

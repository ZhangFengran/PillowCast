/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.datastore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zhangfengran.pillowcast.core.model.BilibiliAccountProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class BilibiliStoredSession(
    val cookieHeader: String,
    val refreshToken: String = "",
    val userId: Long = 0L,
    val nickname: String = "",
    val avatarUrl: String? = null,
    val savedAtMs: Long = 0L,
    val lastRefreshedAtMs: Long = 0L,
    val lastValidatedAtMs: Long = 0L,
)

/**
 * Encrypts optional Bilibili login cookies and `refresh_token` (`ac_time_value`) at rest
 * using Android Keystore AES-256-GCM.
 *
 * - Strictly stored on-device only; never logged, uploaded, or included in JSON backups.
 * - Exposes a fast volatile cache for synchronous OkHttp cookie lookup alongside a StateFlow
 *   of sanitized [BilibiliAccountProfile] for UI display.
 */
@Singleton
class SecureBilibiliCookieStorage @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val _profile = MutableStateFlow(BilibiliAccountProfile())
    val profile: StateFlow<BilibiliAccountProfile> = _profile.asStateFlow()

    @Volatile
    private var cachedPayload: BilibiliStoredSession? = null

    init {
        val loaded = runCatching { readDecryptedPayloadSync() }.getOrNull()
        cachedPayload = loaded
        if (loaded != null && loaded.cookieHeader.isNotBlank()) {
            _profile.value = loaded.toProfile()
        }
    }

    /** Fast non-blocking read used by [BilibiliParser]'s cookie provider. */
    fun getCookieHeaderSync(): String? = cachedPayload?.cookieHeader?.takeIf { it.isNotBlank() }

    suspend fun getSession(): BilibiliStoredSession? = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedPayload?.takeIf { it.cookieHeader.isNotBlank() }
                ?: runCatching { readDecryptedPayloadSync() }.getOrNull()?.also {
                    cachedPayload = it
                    _profile.value = it.toProfile()
                }
        }
    }

    suspend fun saveSession(
        cookieHeader: String,
        refreshToken: String,
        userId: Long,
        nickname: String,
        avatarUrl: String?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val payload = BilibiliStoredSession(
                cookieHeader = cookieHeader.trim(),
                refreshToken = refreshToken.trim(),
                userId = userId,
                nickname = nickname.trim().ifBlank { "B站用户" },
                avatarUrl = avatarUrl?.takeIf { it.startsWith("http") },
                savedAtMs = now,
                lastRefreshedAtMs = now,
                lastValidatedAtMs = now,
            )
            persistLocked(payload)
        }
    }

    suspend fun updateTokens(
        newCookieHeader: String,
        newRefreshToken: String,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = cachedPayload ?: runCatching { readDecryptedPayloadSync() }.getOrNull() ?: return@withLock
            val now = System.currentTimeMillis()
            val updated = existing.copy(
                cookieHeader = newCookieHeader.trim(),
                refreshToken = newRefreshToken.trim().ifBlank { existing.refreshToken },
                lastRefreshedAtMs = now,
                lastValidatedAtMs = now,
            )
            persistLocked(updated)
        }
    }

    suspend fun markValidated(
        nickname: String? = null,
        avatarUrl: String? = null,
        userId: Long? = null,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = cachedPayload ?: runCatching { readDecryptedPayloadSync() }.getOrNull() ?: return@withLock
            val updated = existing.copy(
                userId = userId?.takeIf { it > 0L } ?: existing.userId,
                nickname = nickname?.takeIf { it.isNotBlank() } ?: existing.nickname,
                avatarUrl = avatarUrl?.takeIf { it.startsWith("http") } ?: existing.avatarUrl,
                lastValidatedAtMs = System.currentTimeMillis(),
            )
            persistLocked(updated)
        }
    }

    suspend fun clearSession() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedPayload = null
            runCatching {
                if (storageFile.exists()) storageFile.delete()
            }
            _profile.value = BilibiliAccountProfile()
        }
    }

    private fun persistLocked(payload: BilibiliStoredSession) {
        val plainBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        val encrypted = encrypt(plainBytes)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        tmp.writeBytes(encrypted)
        if (storageFile.exists()) storageFile.delete()
        tmp.renameTo(storageFile)

        cachedPayload = payload
        _profile.value = payload.toProfile()
    }

    private fun BilibiliStoredSession.toProfile(): BilibiliAccountProfile = BilibiliAccountProfile(
        isLoggedIn = cookieHeader.isNotBlank(),
        userId = userId,
        nickname = nickname.ifBlank { "B站用户" },
        avatarUrl = avatarUrl,
        hasRefreshToken = refreshToken.isNotBlank(),
        savedAtMs = savedAtMs,
        lastRefreshedAtMs = lastRefreshedAtMs,
        lastValidatedAtMs = lastValidatedAtMs,
    )

    private fun readDecryptedPayloadSync(): BilibiliStoredSession? {
        if (!storageFile.exists()) return null
        val encrypted = storageFile.readBytes()
        if (encrypted.size <= 16) return null
        val decrypted = decrypt(encrypted)
        val text = String(decrypted, StandardCharsets.UTF_8)
        return json.decodeFromString<BilibiliStoredSession>(text)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainBytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plainBytes)
        return ByteBuffer.allocate(4 + iv.size + cipherText.size)
            .putInt(iv.size)
            .put(iv)
            .put(cipherText)
            .array()
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val buf = ByteBuffer.wrap(blob)
        val ivLen = buf.int
        require(ivLen in 12..16 && buf.remaining() > ivLen) { "Corrupted encrypted cookie payload" }
        val iv = ByteArray(ivLen)
        buf.get(iv)
        val cipherText = ByteArray(buf.remaining())
        buf.get(cipherText)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherText)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pillowcast_bilibili_cookie_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FILE_NAME = "secure_bilibili_auth.enc"
    }
}

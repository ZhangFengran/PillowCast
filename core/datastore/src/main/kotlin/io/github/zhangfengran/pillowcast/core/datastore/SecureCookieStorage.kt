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
import io.github.zhangfengran.pillowcast.core.model.DouyinAccountProfile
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
private data class StoredAuthPayload(
    val cookieHeader: String,
    val nickname: String = "",
    val avatarUrl: String? = null,
    val savedAtMs: Long = 0L,
)

/**
 * Encrypts optional Douyin login cookies at rest using Android Keystore AES-256-GCM (PRD §4.8.2).
 * - Cookies are never logged, uploaded, or exported.
 * - UI only observes sanitized [DouyinAccountProfile] (nickname/avatar/status).
 */
@Singleton
class SecureCookieStorage @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val storageFile: File
        get() = File(context.filesDir, FILE_NAME)

    private val _profile = MutableStateFlow(DouyinAccountProfile())
    val profile: StateFlow<DouyinAccountProfile> = _profile.asStateFlow()

    @Volatile
    private var cachedPayload: StoredAuthPayload? = null

    init {
        val loaded = runCatching { readDecryptedPayloadSync() }.getOrNull()
        cachedPayload = loaded
        if (loaded != null && loaded.cookieHeader.isNotBlank()) {
            _profile.value = DouyinAccountProfile(
                isLoggedIn = true,
                nickname = loaded.nickname.ifBlank { "抖音用户" },
                avatarUrl = loaded.avatarUrl,
                savedAtMs = loaded.savedAtMs,
            )
        }
    }

    suspend fun saveSession(
        cookieHeader: String,
        nickname: String,
        avatarUrl: String?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val payload = StoredAuthPayload(
                cookieHeader = cookieHeader.trim(),
                nickname = nickname.trim().ifBlank { "抖音用户" },
                avatarUrl = avatarUrl?.takeIf { it.startsWith("http") },
                savedAtMs = System.currentTimeMillis(),
            )
            val plainBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val encrypted = encrypt(plainBytes)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeBytes(encrypted)
            if (storageFile.exists()) storageFile.delete()
            tmp.renameTo(storageFile)

            cachedPayload = payload
            _profile.value = DouyinAccountProfile(
                isLoggedIn = true,
                nickname = payload.nickname,
                avatarUrl = payload.avatarUrl,
                savedAtMs = payload.savedAtMs,
            )
        }
    }

    suspend fun updateProfile(nickname: String, avatarUrl: String?) = withContext(Dispatchers.IO) {
        val existing = getCookieHeader() ?: return@withContext
        saveSession(existing, nickname, avatarUrl)
    }

    suspend fun getCookieHeader(): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedPayload?.cookieHeader?.takeIf { it.isNotBlank() }
                ?: runCatching { readDecryptedPayloadSync() }.getOrNull()?.also {
                    cachedPayload = it
                }?.cookieHeader?.takeIf { it.isNotBlank() }
        }
    }

    suspend fun clearSession() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedPayload = null
            runCatching {
                if (storageFile.exists()) storageFile.delete()
            }
            _profile.value = DouyinAccountProfile()
        }
    }

    private fun readDecryptedPayloadSync(): StoredAuthPayload? {
        if (!storageFile.exists()) return null
        val encrypted = storageFile.readBytes()
        if (encrypted.size <= 16) return null
        val decrypted = decrypt(encrypted)
        val text = String(decrypted, StandardCharsets.UTF_8)
        return json.decodeFromString<StoredAuthPayload>(text)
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
        private const val KEY_ALIAS = "pillowcast_douyin_cookie_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FILE_NAME = "secure_douyin_auth.enc"
    }
}

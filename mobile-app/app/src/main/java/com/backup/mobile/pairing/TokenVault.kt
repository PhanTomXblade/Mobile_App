package com.backup.mobile.pairing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where device tokens live. Never Room, logs or plain preferences. */
interface TokenStore {
    fun save(deviceId: String, token: String)
    fun load(deviceId: String): String?
    fun delete(deviceId: String)
}

/**
 * Tokens are encrypted with an AES-256-GCM key that is generated inside the Android Keystore and cannot be exported.
 * Only the ciphertext (IV + data) is written to app-private preferences.
 */
class TokenVault(context: Context) : TokenStore {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun save(deviceId: String, token: String) {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val enc = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + enc
        check(prefs.edit().putString(prefKey(deviceId), Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Could not persist token"
        }
    }

    override fun load(deviceId: String): String? {
        val packed = prefs.getString(prefKey(deviceId), null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        if (packed.size <= IV_BYTES) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORM).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, IV_BYTES))
            }
            String(cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            // Key invalidated (e.g. lock screen removed) or data damaged: treat as unpaired so the user re-pairs.
            null
        }
    }

    override fun delete(deviceId: String) {
        prefs.edit().remove(prefKey(deviceId)).commit()
    }

    private fun prefKey(deviceId: String) = "token_$deviceId"

    private fun key(): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance(ANDROID_KS).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KS)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        val keyLock = Any()
        const val PREFS = "backup_token_vault"
        const val ANDROID_KS = "AndroidKeyStore"
        const val ALIAS = "backup_device_token_v1"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

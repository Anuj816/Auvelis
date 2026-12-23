package com.anuj.obsidian.data.repository

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.anuj.obsidian.util.formatHexBytes
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM codec backed by a non-exportable Android Keystore key, used for the handful of
 * credentials kept in SharedPreferences. Stored format: `enc:v1:<hex iv>:<hex payload>`.
 *
 * [readMigrating] returns legacy plaintext unchanged so the caller can re-encrypt it in place,
 * and resolves anything that cannot be decrypted to "" instead of throwing.
 */
internal class SecretPrefsCrypto(
    private val keyProvider: () -> SecretKey? = { androidKeystoreSecretKey() }
) {
    fun encrypt(plaintext: String): String? {
        if (plaintext.isEmpty()) return ""
        val key = keyProvider() ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val payload = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            "$PREFIX${formatHexBytes(cipher.iv)}:${formatHexBytes(payload)}"
        } catch (t: Throwable) {
            Log.w(TAG, "Credential encryption failed: ${t.message}")
            null
        }
    }

    fun decrypt(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return null
        val body = stored.substring(PREFIX.length)
        val separator = body.indexOf(':')
        if (separator <= 0) return null
        val iv = fromHex(body.substring(0, separator)) ?: return null
        val payload = fromHex(body.substring(separator + 1)) ?: return null
        val key = keyProvider() ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "Credential decryption failed: ${t.message}")
            null
        }
    }

    /**
     * Returns the usable secret for [stored]: decrypts ciphertext, or keeps a legacy plaintext
     * value working while handing its encrypted form to [persistEncrypted] for migration.
     */
    fun readMigrating(stored: String, persistEncrypted: (String) -> Unit): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) {
            encrypt(stored)?.let(persistEncrypted)
            return stored
        }
        return decrypt(stored) ?: ""
    }

    companion object {
        const val PREFIX = "enc:v1:"
        private const val TAG = "SecretPrefsCrypto"
        private const val KEY_ALIAS = "obsidian_secret_prefs_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private val KEY_LOCK = Any()

        private fun androidKeystoreSecretKey(): SecretKey? = synchronized(KEY_LOCK) {
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                    ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
                        init(
                            KeyGenParameterSpec.Builder(
                                KEY_ALIAS,
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                            )
                                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                                .setKeySize(256)
                                .setRandomizedEncryptionRequired(true)
                                .build()
                        )
                        generateKey()
                    }
            } catch (t: Throwable) {
                Log.w(TAG, "Android Keystore key unavailable: ${t.message}")
                null
            }
        }

        private fun fromHex(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
                val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
    }
}

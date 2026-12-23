package com.anuj.obsidian

import com.anuj.obsidian.data.repository.SecretPrefsCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Regression coverage for at-rest credential storage: AES-GCM ciphertext only, tamper/wrong-key
 * rejection, and in-place migration of legacy plaintext values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecretPrefsCryptoTest {

    private fun aesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptsInKeystoreFormatAndRoundTrips() {
        val key = aesKey()
        val crypto = SecretPrefsCrypto { key }
        val plaintext = "lastfm-session-secret"

        val encrypted = crypto.encrypt(plaintext)

        assertNotNull(encrypted)
        assertTrue(encrypted!!.startsWith(SecretPrefsCrypto.PREFIX))
        assertFalse("Ciphertext must not contain the plaintext", encrypted.contains(plaintext))
        assertEquals(plaintext, crypto.decrypt(encrypted))
    }

    @Test
    fun refusesTamperedForeignOrMalformedCiphertext() {
        val key = aesKey()
        val crypto = SecretPrefsCrypto { key }
        val encrypted = crypto.encrypt("secret")!!

        val tampered = encrypted.dropLast(2) + if (encrypted.endsWith("00")) "01" else "00"
        assertNull("GCM must reject tampered ciphertext", crypto.decrypt(tampered))
        assertNull("A different key must not decrypt", SecretPrefsCrypto { aesKey() }.decrypt(encrypted))
        assertNull("Legacy plaintext is not ciphertext", crypto.decrypt("plain-value"))
        assertNull(crypto.decrypt("enc:v1:not-hex:zz"))
        assertNull(crypto.decrypt("enc:v1:"))
    }

    @Test
    fun migratesLegacyPlaintextOnRead() {
        val key = aesKey()
        val crypto = SecretPrefsCrypto { key }
        var migrated: String? = null

        assertEquals("legacy-token", crypto.readMigrating("legacy-token") { migrated = it })

        assertNotNull(migrated)
        assertEquals("legacy-token", crypto.decrypt(migrated!!))
    }

    @Test
    fun undecryptableValueFallsBackToEmpty() {
        val crypto = SecretPrefsCrypto { aesKey() }
        var migrated: String? = null

        assertEquals("", crypto.readMigrating("enc:v1:00:00") { migrated = it })
        assertNull("Broken ciphertext must not be re-persisted", migrated)
        assertEquals("", crypto.readMigrating("") { fail("empty value must not be migrated") })
    }
}

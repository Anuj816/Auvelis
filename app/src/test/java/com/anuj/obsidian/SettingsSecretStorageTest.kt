package com.anuj.obsidian

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.repository.SecretPrefsCrypto
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Verifies that the four credential settings are stored encrypted, legacy plaintext values are
 * migrated on first read, and undecryptable values degrade to empty instead of crashing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsSecretStorageTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var crypto: SecretPrefsCrypto

    private val prefs: SharedPreferences
        get() = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        crypto = SecretPrefsCrypto { key }
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        prefs.edit().clear().commit()
        scope.cancel()
        db.close()
    }

    private fun newRepo() = SettingsRepository(context, db.trackDao(), scope, crypto)

    @Test
    fun plaintextCredentialsAreMigratedOnFirstRead() {
        prefs.edit()
            .putString("lastFmSessionKey", "legacy-session")
            .putString("listenBrainzToken", "legacy-token")
            .commit()

        val repo = newRepo()

        assertEquals("legacy-session", repo.settings.value.lastFmSessionKey)
        assertEquals("legacy-token", repo.settings.value.listenBrainzToken)
        val storedSession = prefs.getString("lastFmSessionKey", "").orEmpty()
        assertTrue("Migrated value must be ciphertext", storedSession.startsWith(SecretPrefsCrypto.PREFIX))
        assertFalse("Migrated value must not keep the plaintext", storedSession.contains("legacy-session"))
        assertEquals("legacy-session", crypto.decrypt(storedSession))
        assertEquals("legacy-token", crypto.decrypt(prefs.getString("listenBrainzToken", "").orEmpty()))

        assertEquals("legacy-session", newRepo().settings.value.lastFmSessionKey)
    }

    @Test
    fun persistedCredentialsAreEncryptedAndRestored() {
        newRepo().persistScrobbleSettings(
            lastFmSessionKey = "session-secret",
            lastFmApiKey = "api-key",
            lastFmApiSecret = "api-secret",
            listenBrainzToken = "lb-token"
        )

        for (name in listOf("lastFmSessionKey", "lastFmApiKey", "lastFmApiSecret", "listenBrainzToken")) {
            val stored = prefs.getString(name, "").orEmpty()
            assertTrue("$name must be encrypted at rest", stored.startsWith(SecretPrefsCrypto.PREFIX))
        }

        val restored = newRepo().settings.value
        assertEquals("session-secret", restored.lastFmSessionKey)
        assertEquals("api-key", restored.lastFmApiKey)
        assertEquals("api-secret", restored.lastFmApiSecret)
        assertEquals("lb-token", restored.listenBrainzToken)
    }

    @Test
    fun undecryptableCredentialsFallBackToEmptyWithoutCrash() {
        prefs.edit()
            .putString("lastFmApiKey", "enc:v1:00:00")
            .putString("lastFmApiSecret", "enc:v1:zz")
            .commit()

        val repo = newRepo()

        assertEquals("", repo.settings.value.lastFmApiKey)
        assertEquals("", repo.settings.value.lastFmApiSecret)
    }
}

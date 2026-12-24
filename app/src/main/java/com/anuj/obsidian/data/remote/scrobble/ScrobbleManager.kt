package com.anuj.obsidian.data.remote.scrobble

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.PendingScrobbleDao
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PendingScrobbleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.TreeMap
import java.util.concurrent.TimeUnit

/**
 * Dual-service scrobbler supporting Last.fm (Audioscrobbler v2.0 with MD5 api_sig)
 * and ListenBrainz (/1/submit-listens), backed by Room offline retry queueing.
 */
object ScrobbleManager {
    private const val TAG = "ScrobbleManager"
    private const val LASTFM_ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
    private const val LISTENBRAINZ_ENDPOINT = "https://api.listenbrainz.org/1/submit-listens"
    private val USER_AGENT = "AuvelisAudio/${com.anuj.obsidian.BuildConfig.VERSION_NAME} (Android)"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client by lazy {
        com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val SCROBBLE_SECRET_REGEX = Regex(
        """((?:password|api_key|api_sig|sk|token|session|secret)\s*[=:]\s*)[^\s,&"']+""",
        RegexOption.IGNORE_CASE
    )
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    internal fun redactScrobbleText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(SCROBBLE_SECRET_REGEX, "$1[REDACTED]")
            .take(240)
    }

    private fun sanitizeScrobbleThrowable(t: Throwable): Throwable {
        val msg = t.message ?: return t
        val redacted = redactScrobbleText(msg)
        return if (redacted == msg) t else IllegalStateException(redacted)
    }

    /**
     * Computes Last.fm v2.0 MD5 `api_sig`:
     * Alphabetically sorted key+value pairs (excluding "format" and "callback") + apiSecret.
     */
    fun buildLastFmSignature(params: Map<String, String>, apiSecret: String): String {
        val sorted = TreeMap<String, String>()
        for ((k, v) in params) {
            if (k != "format" && k != "callback") {
                sorted[k] = v
            }
        }
        val sb = StringBuilder(sorted.size * 24 + apiSecret.length)
        for ((k, v) in sorted) {
            sb.append(k).append(v)
        }
        sb.append(apiSecret)
        val digest = MessageDigest.getInstance("MD5").digest(sb.toString().toByteArray(Charsets.UTF_8))
        val hexChars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = HEX_DIGITS[v ushr 4]
            hexChars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(hexChars)
    }

    suspend fun authenticateLastFmMobileSession(
        username: String,
        password: String,
        apiKey: String,
        apiSecret: String
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUser = username.trim()
            val cleanPass = password
            val cleanKey = apiKey.trim()
            val cleanSecret = apiSecret.trim()
            require(cleanUser.isNotBlank() && cleanPass.isNotBlank()) { "Username and password required" }
            require(cleanKey.isNotBlank() && cleanSecret.isNotBlank()) { "Last.fm API Key and Secret required" }

            val params = mapOf(
                "method" to "auth.getMobileSession",
                "username" to cleanUser,
                "password" to cleanPass,
                "api_key" to cleanKey
            )
            val sig = buildLastFmSignature(params, cleanSecret)
            val bodyBuilder = FormBody.Builder()
            params.forEach { (k, v) -> bodyBuilder.add(k, v) }
            bodyBuilder.add("api_sig", sig)
            bodyBuilder.add("format", "json")

            val request = Request.Builder()
                .url(LASTFM_ENDPOINT)
                .header("User-Agent", USER_AGENT)
                .post(bodyBuilder.build())
                .build()

            client.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Last.fm HTTP ${resp.code}")
                }
                val json = JSONObject(raw)
                if (json.has("error")) {
                    throw IllegalStateException(json.optString("message", "Last.fm auth failed (${json.optInt("error")})"))
                }
                val session = json.optJSONObject("session")
                    ?: throw IllegalStateException("Last.fm response missing session payload")
                val sk = session.optString("key", "").trim()
                if (sk.isBlank()) {
                    throw IllegalStateException("Last.fm response missing session key")
                }
                val resolvedName = session.optString("name", cleanUser).ifBlank { cleanUser }
                sk to resolvedName
            }
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
        }
    }

    suspend fun submitNowPlaying(track: DownloadedTrack, settings: AppSettings) = withContext(Dispatchers.IO) {
        val artist = track.artist.trim().ifBlank { "Unknown Artist" }
        val title = track.title.trim()
        if (title.isBlank()) return@withContext

        if (settings.lastFmEnabled &&
            settings.lastFmSessionKey.isNotBlank() &&
            settings.lastFmApiKey.isNotBlank() &&
            settings.lastFmApiSecret.isNotBlank()
        ) {
            runCatching {
                val params = mutableMapOf(
                    "method" to "track.updateNowPlaying",
                    "artist" to artist,
                    "track" to title,
                    "api_key" to settings.lastFmApiKey.trim(),
                    "sk" to settings.lastFmSessionKey.trim()
                )
                if (track.album.isNotBlank()) params["album"] = track.album.trim()
                if (track.durationSeconds > 0) params["duration"] = track.durationSeconds.toString()
                postLastFmSigned(params, settings.lastFmApiSecret.trim())
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                if (com.anuj.obsidian.BuildConfig.DEBUG) {
                    Log.d(TAG, "Last.fm nowPlaying failed: ${redactScrobbleText(it.message)}")
                }
            }
        }

        if (settings.listenBrainzEnabled && settings.listenBrainzToken.isNotBlank()) {
            runCatching {
                postListenBrainz(
                    listenType = "playing_now",
                    artist = artist,
                    title = title,
                    album = track.album.trim(),
                    durationSec = track.durationSeconds,
                    timestampSec = null,
                    token = settings.listenBrainzToken.trim()
                )
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                if (com.anuj.obsidian.BuildConfig.DEBUG) {
                    Log.d(TAG, "ListenBrainz playing_now failed: ${redactScrobbleText(it.message)}")
                }
            }
        }
    }

    suspend fun submitOrQueueScrobble(
        context: Context,
        pendingDao: PendingScrobbleDao,
        track: DownloadedTrack,
        startedAtEpochSec: Long,
        settings: AppSettings
    ) = withContext(Dispatchers.IO) {
        val artist = track.artist.trim().ifBlank { "Unknown Artist" }
        val title = track.title.trim()
        if (title.isBlank()) return@withContext
        val album = track.album.trim()

        var needsFlushWorker = false

        if (settings.lastFmEnabled &&
            settings.lastFmSessionKey.isNotBlank() &&
            settings.lastFmApiKey.isNotBlank() &&
            settings.lastFmApiSecret.isNotBlank()
        ) {
            val ok = sendLastFmScrobble(
                artist = artist,
                title = title,
                album = album,
                timestampEpochSec = startedAtEpochSec,
                durationSeconds = track.durationSeconds,
                settings = settings
            )
            if (!ok) {
                pendingDao.insert(
                    PendingScrobbleEntity(
                        artist = artist,
                        trackTitle = title,
                        album = album,
                        timestampEpochSec = startedAtEpochSec,
                        durationSeconds = track.durationSeconds,
                        targetService = "LASTFM"
                    )
                )
                needsFlushWorker = true
            }
        }

        if (settings.listenBrainzEnabled && settings.listenBrainzToken.isNotBlank()) {
            val ok = postListenBrainz(
                listenType = "single",
                artist = artist,
                title = title,
                album = album,
                durationSec = track.durationSeconds,
                timestampSec = startedAtEpochSec,
                token = settings.listenBrainzToken.trim()
            )
            if (!ok) {
                pendingDao.insert(
                    PendingScrobbleEntity(
                        artist = artist,
                        trackTitle = title,
                        album = album,
                        timestampEpochSec = startedAtEpochSec,
                        durationSeconds = track.durationSeconds,
                        targetService = "LISTENBRAINZ"
                    )
                )
                needsFlushWorker = true
            }
        }

        if (needsFlushWorker) {
            ScrobbleFlushWorker.enqueue(context)
        }
    }

    suspend fun flushPendingScrobbles(
        pendingDao: PendingScrobbleDao,
        settings: AppSettings
    ): Int = withContext(Dispatchers.IO) {
        val pending = pendingDao.getAllPending()
        if (pending.isEmpty()) return@withContext 0

        val sentIds = mutableListOf<Long>()
        val expiredIds = mutableListOf<Long>()
        for (item in pending) {
            if (item.retryCount >= 20) {
                expiredIds.add(item.id)
                continue
            }
            val success = when (item.targetService) {
                "LASTFM" -> {
                    if (!settings.lastFmEnabled || settings.lastFmSessionKey.isBlank()) {
                        false
                    } else {
                        sendLastFmScrobble(
                            artist = item.artist,
                            title = item.trackTitle,
                            album = item.album,
                            timestampEpochSec = item.timestampEpochSec,
                            durationSeconds = item.durationSeconds,
                            settings = settings
                        )
                    }
                }
                "LISTENBRAINZ" -> {
                    if (!settings.listenBrainzEnabled || settings.listenBrainzToken.isBlank()) {
                        false
                    } else {
                        postListenBrainz(
                            listenType = "single",
                            artist = item.artist,
                            title = item.trackTitle,
                            album = item.album,
                            durationSec = item.durationSeconds,
                            timestampSec = item.timestampEpochSec,
                            token = settings.listenBrainzToken.trim()
                        )
                    }
                }
                else -> true
            }
            if (success) {
                sentIds.add(item.id)
                // Delete immediately so a cancelled flush can never re-send this row
                pendingDao.deleteByIds(listOf(item.id))
            } else {
                pendingDao.incrementRetry(item.id)
            }
        }

        if (expiredIds.isNotEmpty()) {
            // Keep them out of the retry loop, but never report them as sent.
            android.util.Log.w("ScrobbleManager", "Dropping ${expiredIds.size} scrobble(s) after 20 failed attempts")
            pendingDao.deleteByIds(expiredIds)
        }
        sentIds.size
    }

    private fun sendLastFmScrobble(
        artist: String,
        title: String,
        album: String,
        timestampEpochSec: Long,
        durationSeconds: Int,
        settings: AppSettings
    ): Boolean {
        return runCatching {
            val params = mutableMapOf(
                "method" to "track.scrobble",
                "artist" to artist,
                "track" to title,
                "timestamp" to timestampEpochSec.toString(),
                "api_key" to settings.lastFmApiKey.trim(),
                "sk" to settings.lastFmSessionKey.trim()
            )
            if (album.isNotBlank()) params["album"] = album
            if (durationSeconds > 0) params["duration"] = durationSeconds.toString()
            postLastFmSigned(params, settings.lastFmApiSecret.trim())
        }.onFailure {
            ObsidianCrashLogger.logException(sanitizeScrobbleThrowable(it), "ScrobbleManager.sendLastFmScrobble")
        }.getOrDefault(false)
    }

    private fun postLastFmSigned(params: Map<String, String>, apiSecret: String): Boolean {
        val sig = buildLastFmSignature(params, apiSecret)
        val bodyBuilder = FormBody.Builder()
        params.forEach { (k, v) -> bodyBuilder.add(k, v) }
        bodyBuilder.add("api_sig", sig)
        bodyBuilder.add("format", "json")

        val request = Request.Builder()
            .url(LASTFM_ENDPOINT)
            .header("User-Agent", USER_AGENT)
            .post(bodyBuilder.build())
            .build()

        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return false
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
            if (json.has("error")) return false
            // A 200 can still reject the scrobble (accepted=0); queue it for retry instead
            // of dropping it.
            val accepted = json.optJSONObject("scrobbles")
                ?.optJSONObject("@attr")
                ?.optInt("accepted", -1)
            return accepted != 0
        }
    }

    private fun postListenBrainz(
        listenType: String,
        artist: String,
        title: String,
        album: String,
        durationSec: Int,
        timestampSec: Long?,
        token: String
    ): Boolean {
        return runCatching {
            val trackMeta = JSONObject().apply {
                put("artist_name", artist)
                put("track_name", title)
                if (album.isNotBlank()) put("release_name", album)
                if (durationSec > 0) {
                    put("additional_info", JSONObject().apply {
                        put("duration", durationSec)
                        put("media_player", "Auvelis")
                    })
                }
            }
            val listenEntry = JSONObject().apply {
                if (timestampSec != null) put("listened_at", timestampSec)
                put("track_metadata", trackMeta)
            }
            val payload = JSONObject().apply {
                put("listen_type", listenType)
                put("payload", JSONArray().put(listenEntry))
            }
            val request = Request.Builder()
                .url(LISTENBRAINZ_ENDPOINT)
                .header("Authorization", "Token $token")
                .header("User-Agent", USER_AGENT)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp -> resp.isSuccessful }
        }.onFailure {
            ObsidianCrashLogger.logException(sanitizeScrobbleThrowable(it), "ScrobbleManager.postListenBrainz")
        }.getOrDefault(false)
    }
}

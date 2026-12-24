package com.anuj.obsidian.data.repository.discovery

import android.content.Context
import android.content.SharedPreferences
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class DiscoveryBucket {
    STRONG,
    ADJACENT,
    EXPERIMENTAL
}

enum class SessionInteractionType {
    PLAY_START,
    COMPLETED,
    SKIPPED,
    FAVORITED,
    PLAYLIST_ADDED,
    NOT_INTERESTED
}

data class SessionTrackSignal(
    val songKey: String,
    val title: String,
    val artist: String,
    val genre: String,
    val album: String,
    val interaction: SessionInteractionType,
    val bucket: DiscoveryBucket? = null,
    val timestampMs: Long
)

data class ExploreExploitRatios(
    val strongRatio: Float = DEFAULT_STRONG_RATIO,
    val adjacentRatio: Float = DEFAULT_ADJACENT_RATIO,
    val experimentalRatio: Float = DEFAULT_EXPERIMENTAL_RATIO
) {
    companion object {
        const val DEFAULT_STRONG_RATIO = 0.60f
        const val DEFAULT_ADJACENT_RATIO = 0.25f
        const val DEFAULT_EXPERIMENTAL_RATIO = 0.15f
    }
}

data class PersonalizationFeedbackSnapshot(
    val notInterestedSongKeys: Set<String> = emptySet(),
    val notInterestedArtists: Set<String> = emptySet(),
    val playlistBoostedSongKeys: Set<String> = emptySet(),
    val sessionSignals: List<SessionTrackSignal> = emptyList(),
    val exploreExploitRatios: ExploreExploitRatios = ExploreExploitRatios(),
    val resetEpochMs: Long = 0L,
    val revision: Long = 0L
)

/**
 * Strictly local-only feedback & adaptive exploration store for Auvelis music discovery.
 *
 * Persists explicit negative feedback ("Not interested"), playlist-addition boosts,
 * adaptive explore/exploit bucket outcomes, and the personalisation reset epoch in local
 * SharedPreferences without requiring any Room schema migration or uploading personal data.
 * Calling [resetPersonalization] resets learned personalisation state without deleting the
 * user's downloaded library or listening history records.
 */
class PersonalizationFeedbackStore(
    private val prefs: SharedPreferences? = null
) {
    private val lock = Any()
    private val notInterestedSongs = LinkedHashSet<String>()
    private val notInterestedArtists = LinkedHashSet<String>()
    private val playlistBoostedSongs = LinkedHashSet<String>()
    private val sessionSignals = ArrayDeque<SessionTrackSignal>()
    private val trackBucketMemory = HashMap<String, DiscoveryBucket>()

    private var strongCompletions = 0
    private var strongSkips = 0
    private var adjacentCompletions = 0
    private var adjacentSkips = 0
    private var experimentalCompletions = 0
    private var experimentalSkips = 0
    private var resetEpochMs: Long = 0L
    private var revision: Long = 0L

    private val _snapshot = MutableStateFlow(PersonalizationFeedbackSnapshot())
    val snapshot: StateFlow<PersonalizationFeedbackSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromPrefs()
    }

    fun getSnapshot(): PersonalizationFeedbackSnapshot = _snapshot.value

    fun rememberRecommendationBuckets(items: List<Pair<String, DiscoveryBucket>>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            if (trackBucketMemory.size > 300) {
                trackBucketMemory.clear()
            }
            for ((songKey, bucket) in items) {
                trackBucketMemory[songKey] = bucket
            }
        }
    }

    fun recordSessionInteraction(
        track: DownloadedTrack,
        interaction: SessionInteractionType,
        explicitBucket: DiscoveryBucket? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (track.title.isBlank()) return
        val songKey = PlayedSongHistory.buildSongKey(track.title, track.artist)
        synchronized(lock) {
            val resolvedBucket = explicitBucket ?: trackBucketMemory[songKey]
            when (interaction) {
                SessionInteractionType.COMPLETED -> {
                    when (resolvedBucket) {
                        DiscoveryBucket.STRONG -> strongCompletions++
                        DiscoveryBucket.ADJACENT -> adjacentCompletions++
                        DiscoveryBucket.EXPERIMENTAL -> experimentalCompletions++
                        null -> Unit
                    }
                    // Completing a previously hidden song restores interest in that song
                    notInterestedSongs.remove(songKey)
                }
                SessionInteractionType.SKIPPED -> {
                    when (resolvedBucket) {
                        DiscoveryBucket.STRONG -> strongSkips++
                        DiscoveryBucket.ADJACENT -> adjacentSkips++
                        DiscoveryBucket.EXPERIMENTAL -> experimentalSkips++
                        null -> Unit
                    }
                }
                SessionInteractionType.PLAYLIST_ADDED -> {
                    playlistBoostedSongs.add(songKey)
                    trimSet(playlistBoostedSongs, MAX_STORED_KEYS)
                    notInterestedSongs.remove(songKey)
                }
                SessionInteractionType.FAVORITED -> {
                    notInterestedSongs.remove(songKey)
                }
                SessionInteractionType.NOT_INTERESTED -> {
                    notInterestedSongs.add(songKey)
                    trimSet(notInterestedSongs, MAX_STORED_KEYS)
                    if (resolvedBucket == DiscoveryBucket.ADJACENT) adjacentSkips += 2
                    if (resolvedBucket == DiscoveryBucket.EXPERIMENTAL) experimentalSkips += 2
                }
                SessionInteractionType.PLAY_START -> Unit
            }

            sessionSignals.addLast(
                SessionTrackSignal(
                    songKey = songKey,
                    title = track.title.trim(),
                    artist = track.artist.trim(),
                    genre = track.genre.trim(),
                    album = track.album.trim(),
                    interaction = interaction,
                    bucket = resolvedBucket,
                    timestampMs = nowMs
                )
            )
            while (sessionSignals.size > MAX_SESSION_SIGNALS) {
                sessionSignals.removeFirst()
            }

            // PLAY_START mutates only the in-memory session signals (sets/stats unchanged):
            // skip the prefs rewrite and the snapshot republish (the revision bump busts
            // the discovery fingerprint cache every track). The signal rides along on the
            // next COMPLETED/SKIPPED/favorite publish.
            if (interaction != SessionInteractionType.PLAY_START) {
                persistLocked()
                publishSnapshotLocked()
            }
        }
    }

    fun markTrackNotInterested(
        track: DownloadedTrack,
        suppressArtist: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (track.title.isBlank()) return
        val songKey = PlayedSongHistory.buildSongKey(track.title, track.artist)
        synchronized(lock) {
            notInterestedSongs.add(songKey)
            trimSet(notInterestedSongs, MAX_STORED_KEYS)
            if (suppressArtist) {
                val primaryArtist = MusicSimilarityScorer.extractPrimaryArtistNorm(track.artist)
                if (primaryArtist.isNotBlank()) {
                    notInterestedArtists.add(primaryArtist)
                    trimSet(notInterestedArtists, MAX_STORED_ARTISTS)
                }
            }
            val bucket = trackBucketMemory[songKey]
            if (bucket == DiscoveryBucket.ADJACENT) adjacentSkips += 2
            if (bucket == DiscoveryBucket.EXPERIMENTAL) experimentalSkips += 2

            sessionSignals.addLast(
                SessionTrackSignal(
                    songKey = songKey,
                    title = track.title.trim(),
                    artist = track.artist.trim(),
                    genre = track.genre.trim(),
                    album = track.album.trim(),
                    interaction = SessionInteractionType.NOT_INTERESTED,
                    bucket = bucket,
                    timestampMs = nowMs
                )
            )
            while (sessionSignals.size > MAX_SESSION_SIGNALS) {
                sessionSignals.removeFirst()
            }

            persistLocked()
            publishSnapshotLocked()
        }
    }

    fun markArtistNotInterested(artistName: String) {
        val norm = MusicSimilarityScorer.extractPrimaryArtistNorm(artistName)
        if (norm.isBlank()) return
        synchronized(lock) {
            notInterestedArtists.add(norm)
            trimSet(notInterestedArtists, MAX_STORED_ARTISTS)
            persistLocked()
            publishSnapshotLocked()
        }
    }

    fun isTrackNotInterested(track: DownloadedTrack): Boolean {
        val songKey = PlayedSongHistory.buildSongKey(track.title, track.artist)
        val snap = _snapshot.value
        if (songKey in snap.notInterestedSongKeys) return true
        val primary = MusicSimilarityScorer.extractPrimaryArtistNorm(track.artist)
        return primary.isNotBlank() && primary in snap.notInterestedArtists
    }

    /**
     * Resets personalisation feedback, adaptive exploration drift, and current-session state
     * by advancing the personalisation epoch — without deleting any library tracks or
     * PlayedSongHistory database rows.
     */
    fun resetPersonalization(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            notInterestedSongs.clear()
            notInterestedArtists.clear()
            playlistBoostedSongs.clear()
            sessionSignals.clear()
            trackBucketMemory.clear()
            strongCompletions = 0
            strongSkips = 0
            adjacentCompletions = 0
            adjacentSkips = 0
            experimentalCompletions = 0
            experimentalSkips = 0
            resetEpochMs = nowMs
            persistLocked()
            publishSnapshotLocked()
        }
    }

    fun computeExploreExploitRatios(): ExploreExploitRatios = synchronized(lock) {
        computeRatiosLocked()
    }

    private fun computeRatiosLocked(): ExploreExploitRatios {
        val adjacentTotal = adjacentCompletions + adjacentSkips
        val experimentalTotal = experimentalCompletions + experimentalSkips
        if (adjacentTotal < 3 && experimentalTotal < 3) {
            return ExploreExploitRatios()
        }

        val adjacentSuccess = if (adjacentTotal >= 3) {
            (adjacentCompletions.toFloat() / adjacentTotal.toFloat()) - 0.5f
        } else {
            0f
        }
        val experimentalSuccess = if (experimentalTotal >= 3) {
            (experimentalCompletions.toFloat() / experimentalTotal.toFloat()) - 0.5f
        } else {
            0f
        }

        val adjRatio = (ExploreExploitRatios.DEFAULT_ADJACENT_RATIO + adjacentSuccess * 0.14f)
            .coerceIn(0.16f, 0.34f)
        val expRatio = (ExploreExploitRatios.DEFAULT_EXPERIMENTAL_RATIO + experimentalSuccess * 0.14f)
            .coerceIn(0.08f, 0.24f)
        val strongRatio = (1f - adjRatio - expRatio).coerceIn(0.45f, 0.76f)
        val sum = strongRatio + adjRatio + expRatio
        return ExploreExploitRatios(
            strongRatio = strongRatio / sum,
            adjacentRatio = adjRatio / sum,
            experimentalRatio = expRatio / sum
        )
    }

    private fun loadFromPrefs() {
        val storage = prefs ?: return
        synchronized(lock) {
            runCatching {
                readStringSet(storage.getString(KEY_NOT_INTERESTED_SONGS, null), notInterestedSongs)
                readStringSet(storage.getString(KEY_NOT_INTERESTED_ARTISTS, null), notInterestedArtists)
                readStringSet(storage.getString(KEY_PLAYLIST_BOOSTED_SONGS, null), playlistBoostedSongs)
                resetEpochMs = storage.getLong(KEY_RESET_EPOCH_MS, 0L)
                val statsJson = storage.getString(KEY_BUCKET_STATS, null)
                if (!statsJson.isNullOrBlank()) {
                    val obj = JSONObject(statsJson)
                    strongCompletions = obj.optInt("sc", 0).coerceAtLeast(0)
                    strongSkips = obj.optInt("ss", 0).coerceAtLeast(0)
                    adjacentCompletions = obj.optInt("ac", 0).coerceAtLeast(0)
                    adjacentSkips = obj.optInt("as", 0).coerceAtLeast(0)
                    experimentalCompletions = obj.optInt("ec", 0).coerceAtLeast(0)
                    experimentalSkips = obj.optInt("es", 0).coerceAtLeast(0)
                }
            }
            publishSnapshotLocked()
        }
    }

    private fun persistLocked() {
        val storage = prefs ?: return
        runCatching {
            val stats = JSONObject().apply {
                put("sc", strongCompletions)
                put("ss", strongSkips)
                put("ac", adjacentCompletions)
                put("as", adjacentSkips)
                put("ec", experimentalCompletions)
                put("es", experimentalSkips)
            }
            storage.edit()
                .putString(KEY_NOT_INTERESTED_SONGS, encodeStringSet(notInterestedSongs))
                .putString(KEY_NOT_INTERESTED_ARTISTS, encodeStringSet(notInterestedArtists))
                .putString(KEY_PLAYLIST_BOOSTED_SONGS, encodeStringSet(playlistBoostedSongs))
                .putString(KEY_BUCKET_STATS, stats.toString())
                .putLong(KEY_RESET_EPOCH_MS, resetEpochMs)
                .apply()
        }
    }

    private fun publishSnapshotLocked() {
        revision++
        _snapshot.value = PersonalizationFeedbackSnapshot(
            notInterestedSongKeys = LinkedHashSet(notInterestedSongs),
            notInterestedArtists = LinkedHashSet(notInterestedArtists),
            playlistBoostedSongKeys = LinkedHashSet(playlistBoostedSongs),
            sessionSignals = ArrayList(sessionSignals),
            exploreExploitRatios = computeRatiosLocked(),
            resetEpochMs = resetEpochMs,
            revision = revision
        )
    }

    private fun readStringSet(rawJson: String?, target: MutableSet<String>) {
        if (rawJson.isNullOrBlank()) return
        val arr = JSONArray(rawJson)
        for (i in 0 until arr.length()) {
            val item = arr.optString(i, "").trim().lowercase(Locale.ROOT)
            if (item.isNotBlank()) target.add(item)
        }
    }

    private fun encodeStringSet(values: Set<String>): String {
        val arr = JSONArray()
        for (v in values) arr.put(v)
        return arr.toString()
    }

    private fun trimSet(set: LinkedHashSet<String>, maxSize: Int) {
        while (set.size > maxSize) {
            val first = set.firstOrNull() ?: break
            set.remove(first)
        }
    }

    companion object {
        private const val PREFS_NAME = "obsidian_personalization_v1"
        private const val KEY_NOT_INTERESTED_SONGS = "not_interested_songs_json"
        private const val KEY_NOT_INTERESTED_ARTISTS = "not_interested_artists_json"
        private const val KEY_PLAYLIST_BOOSTED_SONGS = "playlist_boosted_songs_json"
        private const val KEY_BUCKET_STATS = "explore_exploit_stats_json"
        private const val KEY_RESET_EPOCH_MS = "personalization_reset_epoch_ms"
        private const val MAX_STORED_KEYS = 400
        private const val MAX_STORED_ARTISTS = 120
        private const val MAX_SESSION_SIGNALS = 64

        fun create(context: Context): PersonalizationFeedbackStore {
            return PersonalizationFeedbackStore(
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            )
        }
    }
}

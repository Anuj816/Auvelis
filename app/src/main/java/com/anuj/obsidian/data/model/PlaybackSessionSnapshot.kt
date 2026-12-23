package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.player.ShuffleMode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full serializable snapshot of active playback: the playing track, exact timestamp,
 * active context playlist/collection, manual up-next queue, and engine modes.
 */
@Immutable
data class PlaybackSessionSnapshot(
    val currentTrack: DownloadedTrack?,
    val positionSec: Float = 0f,
    val contextTracks: List<DownloadedTrack> = emptyList(),
    val contextPosition: Int = 0,
    val sourceType: PlaybackSourceType = PlaybackSourceType.ALL_SONGS,
    val sourceId: String = "",
    val sourceTitle: String = "",
    val explicitQueueTracks: List<DownloadedTrack> = emptyList(),
    val explicitQueuePlayNextCount: Int = 0,
    val explicitQueueManuallyQueuedIndices: List<Int> = emptyList(),
    val isShuffle: Boolean = false,
    val advancedShuffleMode: AdvancedShuffleMode = AdvancedShuffleMode.SHUFFLE_OFF,
    val smartShuffleMode: String = ShuffleMode.OFF.name,
    val repeatMode: Int = 0,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val savedAtTimestamp: Long = System.currentTimeMillis(),
    val shuffledTrackIds: List<Long> = emptyList(),
    val shuffledPosition: Int = -1,
    // Null only for pre-field snapshots: repeat OFF cannot tell AUTOPLAY_LIBRARY from
    // STOP_AFTER_TRACK, so restore derives ONE/ALL from repeatMode and leaves the
    // manager's current setting untouched for OFF (the old behavior).
    val autoplayMode: AutoplayMode? = null
) {
    fun toJsonString(): String {
        val safeContextPos = contextPosition.coerceIn(0, (contextTracks.size - 1).coerceAtLeast(0))
        val root = JSONObject().apply {
            put("version", 2)
            put("positionSec", positionSec.takeIf { it.isFinite() }?.toDouble() ?: 0.0)
            put("contextPosition", safeContextPos)
            put("sourceType", sourceType.name)
            put("sourceId", sourceId)
            put("sourceTitle", sourceTitle)
            put("isShuffle", isShuffle)
            put("advancedShuffleMode", advancedShuffleMode.name)
            put("smartShuffleMode", smartShuffleMode)
            put("repeatMode", repeatMode)
            autoplayMode?.let { put("autoplayMode", it.name) }
            put("speed", speed.takeIf { it.isFinite() }?.toDouble() ?: 1.0)
            put("pitch", pitch.takeIf { it.isFinite() }?.toDouble() ?: 1.0)
            put("savedAtTimestamp", savedAtTimestamp)
            if (currentTrack != null) {
                put("currentTrack", trackToJson(currentTrack, includeLyrics = true))
            }
            // Persist ALL context & explicit queue tracks with no artificial 400/200 song cap.
            // Omit bulky lyrics on non-current entries since Room stores lyrics per track.
            put("contextTracks", JSONArray().apply {
                for (i in contextTracks.indices) {
                    put(trackToJson(contextTracks[i], includeLyrics = false))
                }
            })
            put("explicitQueueTracks", JSONArray().apply {
                for (i in explicitQueueTracks.indices) {
                    put(trackToJson(explicitQueueTracks[i], includeLyrics = false))
                }
            })
            put("explicitQueuePlayNextCount", explicitQueuePlayNextCount)
            put("explicitQueueManuallyQueuedIndices", JSONArray().apply {
                for (i in explicitQueueManuallyQueuedIndices) put(i)
            })
            if (isShuffle && shuffledTrackIds.isNotEmpty()) {
                put("shuffledPosition", shuffledPosition)
                put("shuffledTrackIds", JSONArray().apply {
                    for (i in shuffledTrackIds.indices) {
                        put(shuffledTrackIds[i])
                    }
                })
            }
        }
        return root.toString()
    }

    companion object {
        fun fromJsonString(raw: String): PlaybackSessionSnapshot? {
            if (raw.isBlank()) return null
            return runCatching {
                val root = JSONObject(raw)
                val currentTrack = root.optJSONObject("currentTrack")?.let { trackFromJson(it) }
                val contextArray = root.optJSONArray("contextTracks")
                val contextTracks = if (contextArray != null) {
                    ArrayList<DownloadedTrack>(contextArray.length()).apply {
                        for (i in 0 until contextArray.length()) {
                            contextArray.optJSONObject(i)?.let { add(trackFromJson(it)) }
                        }
                    }
                } else emptyList()
                val queueArray = root.optJSONArray("explicitQueueTracks")
                val explicitQueue = if (queueArray != null) {
                    ArrayList<DownloadedTrack>(queueArray.length()).apply {
                        for (i in 0 until queueArray.length()) {
                            queueArray.optJSONObject(i)?.let { add(trackFromJson(it)) }
                        }
                    }
                } else emptyList()
                val shuffledIdsArray = root.optJSONArray("shuffledTrackIds")
                val shuffledTrackIds = if (shuffledIdsArray != null) {
                    ArrayList<Long>(shuffledIdsArray.length()).apply {
                        for (i in 0 until shuffledIdsArray.length()) {
                            add(shuffledIdsArray.optLong(i, 0L))
                        }
                    }
                } else emptyList()
                val sourceTypeName = root.optString("sourceType", PlaybackSourceType.ALL_SONGS.name)
                val sourceType = PlaybackSourceType.entries.firstOrNull { it.name == sourceTypeName }
                    ?: PlaybackSourceType.ALL_SONGS
                val advName = root.optString("advancedShuffleMode", AdvancedShuffleMode.SHUFFLE_OFF.name)
                val advMode = AdvancedShuffleMode.entries.firstOrNull { it.name == advName }
                    ?: AdvancedShuffleMode.SHUFFLE_OFF

                PlaybackSessionSnapshot(
                    currentTrack = currentTrack,
                    positionSec = root.optDouble("positionSec", 0.0).toFloat().coerceAtLeast(0f),
                    contextTracks = contextTracks,
                    contextPosition = root.optInt("contextPosition", 0).coerceAtLeast(0),
                    sourceType = sourceType,
                    sourceId = root.optString("sourceId", ""),
                    sourceTitle = root.optString("sourceTitle", ""),
                    explicitQueueTracks = explicitQueue,
                    explicitQueuePlayNextCount = root.optInt("explicitQueuePlayNextCount", 0).coerceIn(0, explicitQueue.size),
                    explicitQueueManuallyQueuedIndices = root.optJSONArray("explicitQueueManuallyQueuedIndices")?.let { arr ->
                        (0 until arr.length()).map { arr.optInt(it, -1) }.filter { it in explicitQueue.indices }
                    } ?: emptyList(),
                    isShuffle = root.optBoolean("isShuffle", false),
                    advancedShuffleMode = advMode,
                    smartShuffleMode = root.optString("smartShuffleMode", ShuffleMode.OFF.name),
                    repeatMode = root.optInt("repeatMode", 0),
                    speed = root.optDouble("speed", 1.0).toFloat().coerceIn(0.25f, 3.0f),
                    pitch = root.optDouble("pitch", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                    savedAtTimestamp = root.optLong("savedAtTimestamp", 0L),
                    shuffledTrackIds = shuffledTrackIds,
                    shuffledPosition = root.optInt("shuffledPosition", -1),
                    autoplayMode = root.optString("autoplayMode", "").takeIf { it.isNotBlank() }
                        ?.let { name -> AutoplayMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
                )
            }.getOrNull()
        }

        fun trackToJson(track: DownloadedTrack, includeLyrics: Boolean = true): JSONObject {
            return JSONObject().apply {
                put("id", track.id)
                put("title", track.title)
                put("artist", track.artist)
                put("album", track.album)
                put("durationSeconds", track.durationSeconds)
                put("format", track.format)
                put("bitDepth", track.bitDepth)
                put("sampleRate", track.sampleRate)
                put("bitrateKbps", track.bitrateKbps)
                put("localFilePath", track.localFilePath)
                put("albumArtUrl", track.albumArtUrl)
                put("fileSizeMb", track.fileSizeMb.takeIf { it.isFinite() }?.toDouble() ?: 0.0)
                if (includeLyrics && track.lyrics.isNotEmpty()) {
                    put("lyrics", track.lyrics)
                }
                put("isrc", track.isrc)
                put("releaseDate", track.releaseDate)
                put("genre", track.genre)
                put("providerSource", track.providerSource)
                put("trackNumber", track.trackNumber)
                put("discNumber", track.discNumber)
                put("isFavorite", track.isFavorite)
                put("dateAddedTimestamp", track.dateAddedTimestamp)
                put("tagsLoaded", track.tagsLoaded)
                put("isVirtualCueTrack", track.isVirtualCueTrack)
                put("cueStartOffsetMs", track.cueStartOffsetMs)
                put("cueDurationMs", track.cueDurationMs)
                put("cueSheetPath", track.cueSheetPath)
                track.loudnessLufs?.takeIf { it.isFinite() }?.let { put("loudnessLufs", it.toDouble()) }
                track.truePeakDb?.takeIf { it.isFinite() }?.let { put("truePeakDb", it.toDouble()) }
                track.bpm?.takeIf { it.isFinite() }?.let { put("bpm", it.toDouble()) }
                put("musicalKey", track.musicalKey)
            }
        }

        fun trackFromJson(obj: JSONObject): DownloadedTrack {
            return DownloadedTrack(
                id = obj.optLong("id", 0L),
                title = obj.optString("title", "Studio Master"),
                artist = obj.optString("artist", "Unknown Artist"),
                album = obj.optString("album", "Unknown Album"),
                durationSeconds = obj.optInt("durationSeconds", 0),
                format = obj.optString("format", "FLAC"),
                bitDepth = obj.optString("bitDepth", "16-bit"),
                sampleRate = obj.optString("sampleRate", "44.1 kHz"),
                bitrateKbps = obj.optInt("bitrateKbps", 320),
                albumArtUrl = obj.optString("albumArtUrl", ""),
                localFilePath = obj.optString("localFilePath", ""),
                fileSizeMb = obj.optDouble("fileSizeMb", 0.0).toFloat(),
                lyrics = obj.optString("lyrics", ""),
                isrc = obj.optString("isrc", ""),
                releaseDate = obj.optString("releaseDate", ""),
                genre = obj.optString("genre", ""),
                providerSource = obj.optString("providerSource", "Local"),
                trackNumber = obj.optInt("trackNumber", 1),
                discNumber = obj.optInt("discNumber", 1),
                isFavorite = obj.optBoolean("isFavorite", false),
                dateAddedTimestamp = obj.optLong("dateAddedTimestamp", System.currentTimeMillis()),
                tagsLoaded = obj.optBoolean("tagsLoaded", true),
                isVirtualCueTrack = obj.optBoolean("isVirtualCueTrack", false),
                cueStartOffsetMs = obj.optLong("cueStartOffsetMs", 0L),
                cueDurationMs = obj.optLong("cueDurationMs", 0L),
                cueSheetPath = obj.optString("cueSheetPath", ""),
                loudnessLufs = if (obj.has("loudnessLufs") && !obj.isNull("loudnessLufs")) obj.optDouble("loudnessLufs").toFloat() else null,
                truePeakDb = if (obj.has("truePeakDb") && !obj.isNull("truePeakDb")) obj.optDouble("truePeakDb").toFloat() else null,
                bpm = if (obj.has("bpm") && !obj.isNull("bpm")) obj.optDouble("bpm").toFloat() else null,
                musicalKey = obj.optString("musicalKey", "")
            )
        }
    }
}

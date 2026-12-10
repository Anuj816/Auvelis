package com.anuj.obsidian.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_scrobbles",
    indices = [
        Index(value = ["targetService"]),
        Index(value = ["timestampEpochSec"])
    ]
)
data class PendingScrobbleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val artist: String,
    val trackTitle: String,
    val album: String = "",
    val timestampEpochSec: Long,
    val durationSeconds: Int = 0,
    val targetService: String, // "LASTFM" or "LISTENBRAINZ"
    val retryCount: Int = 0,
    val lastAttemptMs: Long = 0L
)

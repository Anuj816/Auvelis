package com.anuj.obsidian.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@androidx.compose.runtime.Immutable
@Entity(tableName = "smart_playlists")
data class SmartPlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val description: String = "",
    val matchAll: Boolean = true, // true = AND, false = OR
    val rulesJson: String = "[]", // Serialized List<SmartPlaylistRule>
    val sortBy: String = "RECENT", // RECENT, TITLE, ARTIST, BPM_ASC, HIGHEST_RESOLUTION
    val maxTracks: Int = 200,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

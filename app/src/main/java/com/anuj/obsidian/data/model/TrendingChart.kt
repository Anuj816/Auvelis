package com.anuj.obsidian.data.model

@androidx.compose.runtime.Immutable
data class TrendingChart(
    val id: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val provider: String,
    val iconEmoji: String = "🔥",
    val badgeColorHex: Long = 0xFF1DB954L,
    val tracks: List<SearchResultItem> = emptyList()
)

package com.anuj.obsidian.audio.lyrics

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class WordSync(
    val word: String,
    val startMs: Long,
    val endMs: Long
)

@Immutable
data class KaraokeLine(
    val startMs: Long,
    val endMs: Long,
    val originalText: String,
    val romanizedText: String = "",
    val translatedText: String = "",
    val words: List<WordSync> = emptyList()
)

object SyncedKaraokeLyricsManager {

    /**
     * Parses raw LRC text into a list of structured KaraokeLine items using SyncedLyricsParser.
     */
    suspend fun parseKaraokeLyrics(rawLrc: String): List<KaraokeLine> = withContext(Dispatchers.Default) {
        SyncedLyricsParser.parse(rawLrc).map { line ->
            KaraokeLine(
                startMs = line.startMs,
                endMs = line.endMs,
                originalText = line.rawText,
                romanizedText = line.romanizedText,
                translatedText = line.translationText,
                words = line.words.map { WordSync(it.word, it.startMs, it.endMs) }
            )
        }
    }

    fun romanizeText(text: String): String = SyncedLyricsParser.romanize(text)
}

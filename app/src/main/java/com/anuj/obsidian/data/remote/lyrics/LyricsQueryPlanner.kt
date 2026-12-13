package com.anuj.obsidian.data.remote.lyrics

import java.util.Locale

/**
 * Generates ordered, deduplicated multi-query discovery plans from [NormalizedLyricsMetadata].
 * Avoids excessively broad single-word or empty-artist searches unless artist metadata is absent
 * and the title itself has enough specificity to safely verify.
 */
object LyricsQueryPlanner {

    fun buildPlan(meta: NormalizedLyricsMetadata): List<LyricsSearchQuery> {
        val queries = ArrayList<LyricsSearchQuery>(8)
        val seen = HashSet<String>()

        fun addQuery(title: String, artist: String, album: String = "", alternateTitle: String = "", label: String, priority: Int) {
            val t = title.trim()
            val a = artist.trim()
            if (t.isBlank()) return
            // Guard against overly broad title-only searches on tiny generic titles
            if (a.isBlank() && t.length < 5) return
            val key = "${t.lowercase(Locale.ROOT)}|${a.lowercase(Locale.ROOT)}|${album.lowercase(Locale.ROOT)}"
            if (seen.add(key)) {
                queries.add(
                    LyricsSearchQuery(
                        title = t,
                        artist = a,
                        album = album.trim(),
                        alternateTitle = alternateTitle,
                        label = label,
                        priority = priority
                    )
                )
            }
        }

        // 1. Clean title + primary artist (+ album hint)
        addQuery(
            title = meta.cleanTitle,
            artist = meta.primaryArtist,
            album = meta.cleanAlbum,
            label = "clean_primary",
            priority = 1
        )

        // 2. Clean title + full/multi artist string when different from primary
        val joinedArtists = meta.allArtists.take(2).joinToString(" ")
        if (joinedArtists.isNotBlank() && !joinedArtists.equals(meta.primaryArtist, ignoreCase = true)) {
            addQuery(
                title = meta.cleanTitle,
                artist = joinedArtists,
                album = meta.cleanAlbum,
                label = "clean_multi_artist",
                priority = 2
            )
        }

        // 3. Original title (light promo strip) + cleaned original artist when different
        val strippedOriginal = LyricsMetadataNormalizer.stripPromoClutter(meta.originalTitle)
        val cleanedOrigArtist = LyricsMetadataNormalizer.cleanUploaderSuffix(meta.originalArtist)
            .takeUnless { it.equals("Unknown Artist", ignoreCase = true) }
            .orEmpty()
        if (!strippedOriginal.equals(meta.cleanTitle, ignoreCase = true) ||
            (cleanedOrigArtist.isNotBlank() && !cleanedOrigArtist.equals(meta.primaryArtist, ignoreCase = true))
        ) {
            addQuery(
                title = strippedOriginal.ifBlank { meta.cleanTitle },
                artist = cleanedOrigArtist.ifBlank { meta.primaryArtist },
                album = meta.cleanAlbum,
                label = "original_cleaned",
                priority = 3
            )
        }

        // 4. Alternate titles + primary artist
        for (alt in meta.alternateTitles.take(2)) {
            addQuery(
                title = alt,
                artist = meta.primaryArtist,
                album = meta.cleanAlbum,
                alternateTitle = alt,
                label = "alternate_title",
                priority = 4
            )
        }

        // 5. Clean title + featured artist (covers collab swaps on YouTube/catalogs)
        meta.featuredArtists.firstOrNull()?.let { featArtist ->
            addQuery(
                title = meta.cleanTitle,
                artist = featArtist,
                label = "title_featured_artist",
                priority = 5
            )
        }

        // 6. Clean title + album (helpful when track credits differ from album artist / soundtrack)
        if (meta.cleanAlbum.isNotBlank() &&
            !meta.cleanAlbum.equals(meta.cleanTitle, ignoreCase = true) &&
            !meta.cleanAlbum.equals(meta.primaryArtist, ignoreCase = true)
        ) {
            addQuery(
                title = meta.cleanTitle,
                artist = meta.primaryArtist.ifBlank { meta.cleanAlbum },
                album = meta.cleanAlbum,
                label = "title_album",
                priority = 6
            )
        }

        // 7. Relaxed title (without version tag) + primary artist as last query variant;
        // LyricsMatchVerifier still enforces version compatibility & artist similarity on results.
        if (!meta.relaxedTitle.equals(meta.cleanTitle, ignoreCase = true) && meta.primaryArtist.isNotBlank()) {
            addQuery(
                title = meta.relaxedTitle,
                artist = meta.primaryArtist,
                album = meta.cleanAlbum,
                label = "relaxed_primary",
                priority = 7
            )
        }

        return queries
    }
}

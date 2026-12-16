package com.anuj.obsidian

import com.anuj.obsidian.data.local.FastAlbumArtHelper
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun addition_isCorrect() {
        assertEquals(4, 2 + 2)
    }

    @Test
    fun artworkUrlUpgrade_upgradesRemoteProvidersToOptimalQuality() {
        val appleLowRes = "https://is1-ssl.mzstatic.com/image/thumb/Music116/v4/ab/cd/ef/cover/170x170bb.jpg"
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music116/v4/ab/cd/ef/cover/1200x1200bb.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(appleLowRes)
        )

        val saavnLowRes = "https://c.saavncdn.com/123/Song-Title-2024-150x150.jpg"
        assertEquals(
            "https://c.saavncdn.com/123/Song-Title-2024-500x500.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(saavnLowRes)
        )

        val tidalLowRes = "https://resources.tidal.com/images/abcd/320x320.jpg"
        assertEquals(
            "https://resources.tidal.com/images/abcd/1280x1280.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(tidalLowRes)
        )

        val deezerLowRes = "https://e-cdns-images.dzcdn.net/images/cover/abcd/250x250-000000-80-0-0.jpg"
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abcd/1000x1000-000000-80-0-0.jpg",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(deezerLowRes)
        )
    }

    @Test
    fun providerNetworkDiagnostics_identifiesSearchProvidersAndClassifiesFailures() {
        assertEquals(
            "JioSaavn-Official",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://www.jiosaavn.com/api.php?__call=search.getResults")
        )
        assertEquals(
            "JioSaavn-Mirror",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://saavn.dev/api/search/songs?query=test")
        )
        assertEquals(
            "JioSaavn-CDN",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://aac.saavncdn.com/123/track_320.mp4")
        )
        assertEquals(
            "Deezer",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://api.deezer.com/search?q=test")
        )
        assertEquals(
            "Apple-iTunes",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://itunes.apple.com/in/rss/topsongs/limit=20/json")
        )
        assertEquals(
            "Jamendo-SoundCloud",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://api.jamendo.com/v3.0/tracks/")
        )
        assertEquals(
            "AmazonMusic",
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.identifyProviderFromUrl("https://na.mesk.skill.music.a2z.com/api/showSearch")
        )

        assertEquals(
            com.anuj.obsidian.data.remote.NetworkFailureCategory.DNS_RESOLUTION_FAILURE,
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.classifyFailure(java.net.UnknownHostException("Unable to resolve host www.jiosaavn.com"))
        )
        assertEquals(
            com.anuj.obsidian.data.remote.NetworkFailureCategory.SOCKET_CONNECT_TIMEOUT,
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.classifyFailure(java.net.SocketTimeoutException("connect timed out"))
        )
        assertEquals(
            com.anuj.obsidian.data.remote.NetworkFailureCategory.SOCKET_READ_TIMEOUT,
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.classifyFailure(java.net.SocketTimeoutException("Read timed out"))
        )
        assertEquals(
            com.anuj.obsidian.data.remote.NetworkFailureCategory.SOCKET_CONNECTION_REFUSED,
            com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.classifyFailure(java.net.ConnectException("Failed to connect to /1.2.3.4:443 (Connection refused)"))
        )
    }

    @Test
    fun networkReachabilityState_computesActiveInternetAndSummary() {
        val state = com.anuj.obsidian.util.NetworkReachabilityState(
            isConnected = true,
            isValidated = true,
            isMetered = false,
            transportType = "WIFI",
            dnsServers = listOf("8.8.8.8", "1.1.1.1"),
            interfaceName = "wlan0"
        )
        assertTrue(state.hasActiveInternet)
        assertTrue(state.toDiagnosticSummary().contains("transport=WIFI"))
        assertTrue(state.toDiagnosticSummary().contains("8.8.8.8"))
    }

    @Test
    fun jioSaavnFallbackCandidates_expandsAllBitratesForResilientPlayback() {
        val from320 = com.anuj.obsidian.data.remote.providers.JioSaavnProvider.getFallbackCandidateUrls(
            "https://aac.saavncdn.com/123/song_320.mp4"
        )
        assertEquals(
            listOf(
                "https://aac.saavncdn.com/123/song_320.mp4",
                "https://aac.saavncdn.com/123/song_160.mp4",
                "https://aac.saavncdn.com/123/song_96.mp4"
            ),
            from320
        )

        val from160 = com.anuj.obsidian.data.remote.providers.JioSaavnProvider.getFallbackCandidateUrls(
            "https://aac.saavncdn.com/123/song_160.mp4"
        )
        assertEquals(
            listOf(
                "https://aac.saavncdn.com/123/song_160.mp4",
                "https://aac.saavncdn.com/123/song_96.mp4",
                "https://aac.saavncdn.com/123/song_320.mp4"
            ),
            from160
        )
    }

    @Test
    fun popularityRanking_ordersMostPopularOriginalTracksFirst() {
        val lowPopTrack = com.anuj.obsidian.data.model.SearchResultItem(
            id = "saavn_low",
            title = "Blinding Lights",
            artist = "Unknown Indie Cover",
            album = "Covers Vol 1",
            durationSeconds = 200,
            coverUrl = "",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "JioSaavn",
            releaseYear = "2024",
            streamUrl = "https://aac.saavncdn.com/123/low_320.mp4",
            popularityScore = 1_500L
        )
        val karaokeClone = com.anuj.obsidian.data.model.SearchResultItem(
            id = "saavn_karaoke",
            title = "Blinding Lights (Karaoke Tribute Version)",
            artist = "Party Karaoke Kings",
            album = "Karaoke Hits",
            durationSeconds = 200,
            coverUrl = "",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "JioSaavn",
            releaseYear = "2023",
            streamUrl = "https://aac.saavncdn.com/123/karaoke_320.mp4",
            popularityScore = 250_000L
        )
        val highPopOriginal = com.anuj.obsidian.data.model.SearchResultItem(
            id = "saavn_high",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "JioSaavn",
            releaseYear = "2020",
            streamUrl = "https://aac.saavncdn.com/123/high_320.mp4",
            popularityScore = 45_000_000L
        )

        val ranked = com.anuj.obsidian.data.remote.MusicApiService.rankSearchResultsByPopularity(
            query = "Blinding Lights",
            items = listOf(lowPopTrack, karaokeClone, highPopOriginal)
        )

        assertEquals("saavn_high", ranked.first().id)
        assertEquals("saavn_karaoke", ranked.last().id)
    }
}


package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.github.GitHubReleaseAsset
import com.anuj.obsidian.data.remote.github.GitHubUpdateManager
import com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WrappedAndGitHubUpdatesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("obsidian_rewind_analytics_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("obsidian_github_updates_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        ListeningAnalyticsAndFolderManager.clearCache()
    }

    @Test
    fun gitHubNormalizeRepoSlug_handlesValidAndRejectsUnsafeInputs() {
        assertEquals("anuj/obsidian", GitHubUpdateManager.normalizeRepoSlug("anuj/obsidian"))
        assertEquals("anuj/obsidian", GitHubUpdateManager.normalizeRepoSlug("https://github.com/anuj/obsidian"))
        assertEquals("anuj/obsidian", GitHubUpdateManager.normalizeRepoSlug("https://github.com/anuj/obsidian/releases/latest"))
        assertEquals("anuj/obsidian", GitHubUpdateManager.normalizeRepoSlug("github.com/anuj/obsidian.git"))

        assertNull(GitHubUpdateManager.normalizeRepoSlug(""))
        assertNull(GitHubUpdateManager.normalizeRepoSlug("just-owner"))
        assertNull(GitHubUpdateManager.normalizeRepoSlug("../secret"))
        assertNull(GitHubUpdateManager.normalizeRepoSlug("owner/.."))
        assertNull(GitHubUpdateManager.normalizeRepoSlug("owner/repo?evil=1"))
    }

    @Test
    fun gitHubTrustedUrlCheck_allowsOnlyHttpsGitHubHosts() {
        assertTrue(GitHubUpdateManager.isTrustedGitHubUrl("https://github.com/anuj/obsidian/releases/tag/v2.7.0"))
        assertTrue(GitHubUpdateManager.isTrustedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset/app.apk"))

        assertFalse(GitHubUpdateManager.isTrustedGitHubUrl("http://github.com/anuj/obsidian"))
        assertFalse(GitHubUpdateManager.isTrustedGitHubUrl("https://evil.example.com/github.com/app.apk"))
        assertFalse(GitHubUpdateManager.isTrustedGitHubUrl("javascript:alert(1)"))
    }

    @Test
    fun gitHubCompareVersions_handlesSemverAndPreReleases() {
        assertTrue(GitHubUpdateManager.compareVersions("v2.7.0", "2.6.1") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("2.10.0", "2.6.1") > 0)
        assertEquals(0, GitHubUpdateManager.compareVersions("v2.6.1", "2.6.1"))
        assertTrue(GitHubUpdateManager.compareVersions("2.6.2-beta.1", "2.6.1") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("2.6.1-rc1", "2.6.1") < 0)
        assertTrue(GitHubUpdateManager.compareVersions("2.6.1", "2.6.1-rc1") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("2.5.9", "2.6.1") < 0)
    }

    @Test
    fun gitHubSelectBestApkAsset_matchesAbiAndUniversalFallback() {
        val assets = listOf(
            GitHubReleaseAsset("checksums.txt", "https://github.com/a/b/releases/download/v2.7.0/checksums.txt", 128),
            GitHubReleaseAsset("obsidian-armeabi-v7a-release.apk", "https://github.com/a/b/releases/download/v2.7.0/obsidian-armeabi-v7a-release.apk", 18_000_000),
            GitHubReleaseAsset("obsidian-arm64-v8a-release.apk", "https://github.com/a/b/releases/download/v2.7.0/obsidian-arm64-v8a-release.apk", 20_000_000),
            GitHubReleaseAsset("obsidian-universal-release.apk", "https://github.com/a/b/releases/download/v2.7.0/obsidian-universal-release.apk", 30_000_000)
        )

        val arm64 = GitHubUpdateManager.selectBestApkAsset(assets, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("obsidian-arm64-v8a-release.apk", arm64?.name)

        val arm32 = GitHubUpdateManager.selectBestApkAsset(assets, arrayOf("armeabi-v7a"))
        assertEquals("obsidian-armeabi-v7a-release.apk", arm32?.name)

        val x86Fallback = GitHubUpdateManager.selectBestApkAsset(assets, arrayOf("x86_64"))
        assertEquals("obsidian-universal-release.apk", x86Fallback?.name)
    }

    @Test
    fun gitHubSelectBestApkAsset_excludesDebugAndPrefersReleaseApk() {
        // 1. Even if a debug APK matches the primary ABI, never select it; redirect to the release APK
        val debugAndGenericRelease = listOf(
            GitHubReleaseAsset("auvelis-arm64-v8a-debug.apk", "https://github.com/a/b/releases/download/v2.8.0/auvelis-arm64-v8a-debug.apk", 22_000_000),
            GitHubReleaseAsset("app-debug-androidTest.apk", "https://github.com/a/b/releases/download/v2.8.0/app-debug-androidTest.apk", 5_000_000),
            GitHubReleaseAsset("AuvelisDebug.apk", "https://github.com/a/b/releases/download/v2.8.0/AuvelisDebug.apk", 22_000_000),
            GitHubReleaseAsset("auvelis-universal-release.apk", "https://github.com/a/b/releases/download/v2.8.0/auvelis-universal-release.apk", 31_000_000)
        )
        val pickedRelease = GitHubUpdateManager.selectBestApkAsset(debugAndGenericRelease, arrayOf("arm64-v8a"))
        assertEquals("auvelis-universal-release.apk", pickedRelease?.name)

        // 2. Explicit release APK beats untagged APK for the same ABI
        val explicitBeatsUntagged = listOf(
            GitHubReleaseAsset("auvelis-arm64-v8a.apk", "https://github.com/a/b/releases/download/v2.8.0/auvelis-arm64-v8a.apk", 20_000_000),
            GitHubReleaseAsset("auvelis-arm64-v8a-release.apk", "https://github.com/a/b/releases/download/v2.8.0/auvelis-arm64-v8a-release.apk", 20_000_000)
        )
        assertEquals(
            "auvelis-arm64-v8a-release.apk",
            GitHubUpdateManager.selectBestApkAsset(explicitBeatsUntagged, arrayOf("arm64-v8a"))?.name
        )

        // 3. Only debug/androidTest APKs attached -> must return null instead of offering a debug APK
        val onlyDebugAssets = listOf(
            GitHubReleaseAsset("app-debug.apk", "https://github.com/a/b/releases/download/v2.8.0/app-debug.apk", 24_000_000),
            GitHubReleaseAsset("app-arm64-v8a-debug.apk", "https://github.com/a/b/releases/download/v2.8.0/app-arm64-v8a-debug.apk", 20_000_000)
        )
        assertNull(GitHubUpdateManager.selectBestApkAsset(onlyDebugAssets, arrayOf("arm64-v8a")))
    }

    @Test
    fun gitHubParseReleasesArray_skipsDraftsAndRespectsPreReleaseFlag() {
        val raw = """
            [
              {
                "tag_name": "v2.8.0-draft",
                "name": "Draft",
                "draft": true,
                "prerelease": false,
                "html_url": "https://github.com/anuj/obsidian/releases/tag/v2.8.0-draft",
                "assets": []
              },
              {
                "tag_name": "v2.7.1-beta.1",
                "name": "Obsidian 2.7.1 Beta",
                "body": "Beta DSP improvements",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-01T12:00:00Z",
                "html_url": "https://github.com/anuj/obsidian/releases/tag/v2.7.1-beta.1",
                "assets": [
                  {
                    "name": "obsidian-arm64-v8a.apk",
                    "browser_download_url": "https://github.com/anuj/obsidian/releases/download/v2.7.1-beta.1/obsidian-arm64-v8a.apk",
                    "size": 19500000
                  }
                ]
              },
              {
                "tag_name": "v2.7.0",
                "name": "Obsidian 2.7.0",
                "body": "Wrapped & GitHub Updates",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-11-28T10:00:00Z",
                "html_url": "https://github.com/anuj/obsidian/releases/tag/v2.7.0",
                "assets": []
              }
            ]
        """.trimIndent()

        val stable = GitHubUpdateManager.parseReleasesArray(raw, includePreReleases = false, supportedAbis = arrayOf("arm64-v8a"))
        assertNotNull(stable)
        assertEquals("v2.7.0", stable!!.tagName)

        val pre = GitHubUpdateManager.parseReleasesArray(raw, includePreReleases = true, supportedAbis = arrayOf("arm64-v8a"))
        assertNotNull(pre)
        assertEquals("v2.7.1-beta.1", pre!!.tagName)
        assertTrue(pre.isPreRelease)
        assertEquals("obsidian-arm64-v8a.apk", pre.matchedApkAsset?.name)

        // Direct single-object parser sanity
        val singleObj = JSONObject(
            """{"tag_name":"v2.7.0","name":"2.7.0","html_url":"https://github.com/anuj/obsidian/releases/tag/v2.7.0","assets":[]}"""
        )
        assertEquals("v2.7.0", GitHubUpdateManager.parseReleaseObject(singleObj)?.tagName)
    }

    @Test
    fun gitHubConfigPersistence_roundTripsCleanly() {
        GitHubUpdateManager.savePreReleasePreference(context, includePreReleases = true)
        val loaded = GitHubUpdateManager.loadConfig(context)
        assertTrue(loaded.includePreReleases)
        assertEquals("Anuj816/obsidian-music-player-", loaded.repoSlug)
        assertEquals("Anuj816/obsidian-music-player-", GitHubUpdateManager.resolveConfiguredRepo())
        assertEquals("Anuj816/obsidian-music-player-", GitHubUpdateManager.normalizeRepoSlug("https://github.com/Anuj816/obsidian-music-player-"))
    }

    @Test
    fun wrappedReport_neverFabricatesPlaysWhenNothingWasListenedTo() {
        val library = listOf(
            DownloadedTrack(id = 1, title = "Song A", artist = "Artist A", album = "Album A", durationSeconds = 240, format = "FLAC"),
            DownloadedTrack(id = 2, title = "Song B", artist = "Artist B", album = "Album B", durationSeconds = 200, format = "FLAC")
        )
        val report = ListeningAnalyticsAndFolderManager.buildRewindReport(context, library)
        assertFalse(report.hasListeningData)
        assertEquals(0, report.totalPlaysRecorded)
        assertEquals(0L, report.totalListeningMinutes)
        assertTrue(report.topTracks.isEmpty())
    }

    @Test
    fun wrappedReport_tracksTotalHeardCountTop5AndPeriodWindowsAccurately() {
        val now = 1_800_000_000_000L
        val tenDaysAgo = now - 10L * 24L * 60L * 60L * 1000L
        val twoDaysAgo = now - 2L * 24L * 60L * 60L * 1000L

        val tracks = (1..6).map { i ->
            DownloadedTrack(
                id = i.toLong(),
                title = "Track $i",
                artist = if (i <= 2) "Top Artist" else "Artist $i",
                album = "Album $i",
                genre = if (i % 2 == 0) "Electronic" else "Jazz",
                durationSeconds = 240, // 4 min each
                format = if (i <= 4) "FLAC" else "MP3"
            )
        }

        // Track 1 heard 4 times (2 old, 2 recent) -> #1 All-Time
        repeat(2) { ListeningAnalyticsAndFolderManager.recordTrackPlay(context, tracks[0], tenDaysAgo) }
        repeat(2) { ListeningAnalyticsAndFolderManager.recordTrackPlay(context, tracks[0], twoDaysAgo) }
        // Track 2 heard 3 times recent -> #1 Last 7 Days
        repeat(3) { ListeningAnalyticsAndFolderManager.recordTrackPlay(context, tracks[1], twoDaysAgo) }
        // Tracks 3..6 heard once recent
        for (idx in 2..5) {
            ListeningAnalyticsAndFolderManager.recordTrackPlay(context, tracks[idx], twoDaysAgo)
        }

        val allTime = ListeningAnalyticsAndFolderManager.buildRewindReport(context, tracks, sinceTimestampMs = 0L)
        assertTrue(allTime.hasListeningData)
        assertEquals(11, allTime.totalPlaysRecorded)
        assertEquals(44L, allTime.totalListeningMinutes)
        assertEquals(5, allTime.topTracks.size)
        assertEquals("Track 1", allTime.topTracks[0].title)
        assertEquals(4, allTime.topTracks[0].playCount)
        assertEquals("Top Artist", allTime.topArtists.first().first)
        assertEquals(7, allTime.topArtists.first().second)

        val last7Days = ListeningAnalyticsAndFolderManager.buildRewindReport(
            context,
            tracks,
            sinceTimestampMs = now - 7L * 24L * 60L * 60L * 1000L
        )
        assertEquals(9, last7Days.totalPlaysRecorded)
        assertEquals("Track 2", last7Days.topTracks.first().title)
        assertEquals(3, last7Days.topTracks.first().playCount)

        val shareText = ListeningAnalyticsAndFolderManager.buildShareableWrappedText(
            periodLabel = "All Time",
            totalMinutes = allTime.totalListeningMinutes,
            totalPlays = allTime.totalPlaysRecorded,
            topArtist = allTime.topArtists.firstOrNull()?.first,
            topTracks = allTime.topTracks.map { "${it.title} — ${it.artist}" to it.playCount }
        )
        assertTrue(shareText.contains("My Auvelis Wrapped"))
        assertTrue(shareText.contains("Total Heard Count: 11 plays"))
        assertTrue(shareText.contains("1. Track 1 — Top Artist (4 plays)"))
    }

    @Test
    fun auvelisBrandDefaults_matchStudioVelvetDefaultAndSignaturePreset() {
        assertEquals("com.anuj.auvelis", BuildConfig.APPLICATION_ID)
        val defaultSettings = com.anuj.obsidian.data.model.AppSettings()
        assertEquals("velvet", defaultSettings.themePreset)
        val defaultPalette = com.anuj.obsidian.ui.theme.getActiveThemePalette(defaultSettings)
        assertEquals("Studio Velvet", defaultPalette.name)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), defaultPalette.background)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFA243C), defaultPalette.primary)

        val signaturePalette = com.anuj.obsidian.ui.theme.getActiveThemePalette(
            defaultSettings.copy(themePreset = "auvelis")
        )
        assertEquals("Auvelis Signature", signaturePalette.name)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF080B10), signaturePalette.background)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD6BE96), signaturePalette.primary)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFC8CDD4), signaturePalette.secondary)
    }
}

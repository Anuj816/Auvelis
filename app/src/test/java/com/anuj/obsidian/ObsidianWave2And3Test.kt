package com.anuj.obsidian

import com.anuj.obsidian.audio.analysis.AudioAnalysisScanner
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.data.model.PlaybackSessionSnapshot
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import com.anuj.obsidian.data.remote.scrobble.ScrobbleManager
import com.anuj.obsidian.data.repository.PlaylistIoHelper
import com.anuj.obsidian.data.repository.RuleField
import com.anuj.obsidian.data.repository.RuleOp
import com.anuj.obsidian.data.repository.SmartPlaylistEngine
import com.anuj.obsidian.data.repository.SmartPlaylistRule
import com.anuj.obsidian.ui.dsp.AutoEqParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ObsidianWave2And3Test {

    @Test
    fun autoEqParser_parsesParametricAndGraphicAndRoundTripsApo() {
        val rawParametric = """
            Preamp: -5.4 dB
            Filter 1: ON LSC Fc 105 Hz Gain 4.5 dB Q 0.71
            Filter 2: ON PK Fc 2400 Hz Gain -3.2 dB Q 1.85
            Filter 3: OFF HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
        """.trimIndent()

        val parsed = AutoEqParser.parse(rawParametric, "HD650.txt")
        assertEquals("HD650", parsed.profileName)
        assertEquals(-5.4f, parsed.preampDb, 0.01f)
        assertEquals(3, parsed.bands.size)
        assertEquals(ParametricFilterType.LOW_SHELF, parsed.bands[0].type)
        assertEquals(ParametricFilterType.PEAKING, parsed.bands[1].type)
        assertEquals(false, parsed.bands[2].enabled)

        val dspState = ObsidianDspState(
            isParametricEqEnabled = true,
            preampGainDb = parsed.preampDb,
            parametricBands = parsed.bands
        )
        val exported = AutoEqParser.exportToEqualizerApo(dspState)
        val reparsed = AutoEqParser.parse(exported, "RoundTrip")
        assertEquals(parsed.preampDb, reparsed.preampDb, 0.05f)
        assertEquals(parsed.bands.size, reparsed.bands.size)

        val rawGraphic = "GraphicEQ: 31.5 3.5; 63 2.0; 1000 -2.4; 8000 1.8"
        val graphicParsed = AutoEqParser.parse(rawGraphic, "Graphic.txt")
        assertEquals("AUTOEQ_GRAPHIC", graphicParsed.sourceFormat)
        assertEquals(4, graphicParsed.bands.size)
        assertTrue(graphicParsed.preampDb <= -3.4f)
    }

    @Test
    fun playlistIoHelper_m3uAndPlsExportParseAndLibraryMatch() {
        val library = listOf(
            DownloadedTrack(
                id = 101L,
                title = "Midnight City",
                artist = "M83",
                album = "Hurry Up, We're Dreaming",
                durationSeconds = 243,
                format = "FLAC",
                localFilePath = "/storage/emulated/0/Music/M83 - Midnight City.flac"
            ),
            DownloadedTrack(
                id = 202L,
                title = "Starboy",
                artist = "The Weeknd",
                album = "Starboy",
                durationSeconds = 230,
                format = "FLAC",
                localFilePath = "/storage/emulated/0/Music/Starboy.flac"
            )
        )

        val m3u = PlaylistIoHelper.exportM3u("Synthwave", library)
        val parsedM3u = PlaylistIoHelper.parseM3u(m3u)
        assertEquals(2, parsedM3u.size)
        val matchedFromM3u = PlaylistIoHelper.matchEntriesToLibrary(parsedM3u, library)
        assertEquals(listOf(101L, 202L), matchedFromM3u.map { it.id })

        val pls = PlaylistIoHelper.exportPls("Synthwave", library)
        val parsedPls = PlaylistIoHelper.parsePls(pls)
        assertEquals(2, parsedPls.size)
        val matchedFromPls = PlaylistIoHelper.matchEntriesToLibrary(parsedPls, library)
        assertEquals(listOf(101L, 202L), matchedFromPls.map { it.id })
    }

    @Test
    fun smartPlaylistEngine_serializesAndEvaluatesRules() {
        val tracks = listOf(
            DownloadedTrack(
                id = 1L,
                title = "Hyperdrive",
                artist = "Anuj",
                album = "Obsidian Vol. 1",
                durationSeconds = 220,
                sampleRate = "96 kHz",
                bpm = 132f,
                loudnessLufs = -11.5f,
                musicalKey = "A Minor (8A)",
                isFavorite = true
            ),
            DownloadedTrack(
                id = 2L,
                title = "Chill Acoustic",
                artist = "Anuj",
                album = "Obsidian Vol. 2",
                durationSeconds = 195,
                sampleRate = "44.1 kHz",
                bpm = 88f,
                loudnessLufs = -16.2f,
                musicalKey = "C Major (8B)",
                isFavorite = false
            )
        )

        val rules = listOf(
            SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, "120"),
            SmartPlaylistRule(RuleField.FAVORITE, RuleOp.IS_TRUE, ""),
            SmartPlaylistRule(RuleField.SAMPLE_RATE, RuleOp.GREATER_THAN, "48")
        )
        val json = SmartPlaylistEngine.serializeRules(rules)
        val entity = SmartPlaylistEntity(
            name = "Hi-Res Workout",
            matchAll = true,
            rulesJson = json,
            sortBy = "BPM_DESC"
        )
        val evaluated = SmartPlaylistEngine.evaluate(entity, tracks)
        assertEquals(1, evaluated.size)
        assertEquals(1L, evaluated.first().id)
    }

    @Test
    fun scrobbleManager_buildsDeterministicLastFmMd5Signature() {
        val params = mapOf(
            "method" to "track.scrobble",
            "artist" to "Daft Punk",
            "track" to "Giorgio by Moroder",
            "api_key" to "test_api_key_123",
            "sk" to "session_xyz",
            "timestamp" to "1700000000",
            "format" to "json"
        )
        val sig1 = ScrobbleManager.buildLastFmSignature(params, "secret_999")
        val sig2 = ScrobbleManager.buildLastFmSignature(params.minus("format"), "secret_999")
        assertEquals(32, sig1.length)
        assertEquals(sig1, sig2)
    }

    @Test
    fun audioAnalysisScanner_analyzesSineWaveLoudnessAndKey() {
        val sampleRate = 44100
        val seconds = 3
        val totalSamples = sampleRate * seconds
        val samples = FloatArray(totalSamples) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
        }
        val result = AudioAnalysisScanner.analyzePcmWindow(
            leftSamples = samples,
            sampleRate = sampleRate,
            rightSamples = samples
        )
        assertTrue("Expected realistic LUFS, got ${result.loudnessLufs}", result.loudnessLufs in -20f..-4f)
        assertTrue("Expected truePeakDb near -6 dB, got ${result.truePeakDb}", result.truePeakDb in -7.5f..-4.5f)
        assertTrue("Expected non-blank musical key", result.musicalKey.isNotBlank())
    }

    @Test
    fun playbackSessionSnapshot_roundTripsAllFieldsIncludingEbuR128AndBpm() {
        val track = DownloadedTrack(
            id = 77L,
            title = "Obsidian Overture",
            artist = "Anuj Studio",
            album = "Reference Sessions",
            durationSeconds = 312,
            format = "FLAC",
            bitDepth = "24-bit",
            sampleRate = "96 kHz",
            loudnessLufs = -13.8f,
            truePeakDb = -1.1f,
            bpm = 126f,
            musicalKey = "F Minor (4A)"
        )
        val snapshot = PlaybackSessionSnapshot(
            currentTrack = track,
            positionSec = 142.5f,
            contextTracks = listOf(track),
            contextPosition = 0,
            sourceType = PlaybackSourceType.PLAYLIST,
            sourceId = "42",
            sourceTitle = "Audiophile Master",
            explicitQueueTracks = listOf(track),
            isShuffle = true,
            advancedShuffleMode = AdvancedShuffleMode.SHUFFLE_ALL
        )
        val json = snapshot.toJsonString()
        val restored = PlaybackSessionSnapshot.fromJsonString(json)
        assertNotNull(restored)
        assertEquals(77L, restored!!.currentTrack?.id)
        assertEquals(142.5f, restored.positionSec, 0.01f)
        assertEquals(-13.8f, restored.currentTrack?.loudnessLufs ?: 0f, 0.01f)
        assertEquals(-1.1f, restored.currentTrack?.truePeakDb ?: 0f, 0.01f)
        assertEquals(126f, restored.currentTrack?.bpm ?: 0f, 0.01f)
        assertEquals("F Minor (4A)", restored.currentTrack?.musicalKey)
        assertEquals(PlaybackSourceType.PLAYLIST, restored.sourceType)
        assertEquals("Audiophile Master", restored.sourceTitle)
    }

    @Test
    fun notificationLyricsAndTiming_resolvesActiveLyricAndFormattedSongTime() {
        val syncedLrc = """
            [00:10.00]First verse in the dark
            [00:25.00]Second chorus shining bright
        """.trimIndent()
        val trackWithLyrics = DownloadedTrack(
            id = 10L,
            title = "Night Drive",
            artist = "Anuj",
            album = "Obsidian",
            durationSeconds = 200,
            lyrics = syncedLrc
        )
        val subtitle = com.anuj.obsidian.ui.player.MediaNotificationManager.resolveNotificationSubtitle(
            track = trackWithLyrics,
            shiftedPositionMs = 14_000L,
            liveLyricsEnabled = true,
            preParsedLines = null,
            durationMs = 200_000L,
            rawPositionMs = 14_000L
        )
        assertTrue("Expected live synced lyric in notification subtitle, got: $subtitle", subtitle.contains("First verse in the dark"))
        assertTrue("Expected formatted timing 00:14 / 03:20 in subtitle, got: $subtitle", subtitle.contains("00:14 / 03:20"))

        val trackWithoutLyrics = DownloadedTrack(
            id = 11L,
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            durationSeconds = 180,
            lyrics = ""
        )
        val fallback = com.anuj.obsidian.ui.player.MediaNotificationManager.resolveNotificationSubtitle(
            track = trackWithoutLyrics,
            shiftedPositionMs = 65_000L,
            liveLyricsEnabled = true,
            preParsedLines = null,
            durationMs = 180_000L,
            rawPositionMs = 65_000L
        )
        assertTrue("Expected artist/album + timing fallback, got: $fallback", fallback.contains("M83 • Hurry Up"))
        assertTrue("Expected 01:05 / 03:00 in fallback, got: $fallback", fallback.contains("01:05 / 03:00"))
    }

    @Test
    fun karaokeTtmlParser_convertsTtmlWordSpansToEnhancedLrc() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="00:12.00" end="00:16.00">
                    <span begin="00:12.00" end="00:13.50">Hello</span>
                    <span begin="00:13.50" end="00:16.00">Obsidian</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val normalized = com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter.normalizeLyricsFormat(ttml)
        assertTrue("Expected enhanced LRC word tags, got: $normalized", normalized.contains("<00:12.00> Hello"))
        val parsed = com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.parse(normalized)
        assertEquals(1, parsed.size)
        assertEquals(2, parsed.first().words.size)
        assertEquals("Obsidian", parsed.first().words[1].word)
    }

    @Test
    fun harmonicAutomixEngine_ordersTracksByCamelotWheelAndBpm() {
        val anchor = DownloadedTrack(
            id = 1L,
            title = "Anchor 8A",
            artist = "DJ",
            album = "Mix",
            durationSeconds = 200,
            bpm = 124f,
            musicalKey = "8A"
        )
        val clash = DownloadedTrack(
            id = 2L,
            title = "Far Key 2B",
            artist = "DJ",
            album = "Mix",
            durationSeconds = 200,
            bpm = 170f,
            musicalKey = "2B"
        )
        val smoothStep = DownloadedTrack(
            id = 3L,
            title = "Neighbor 9A",
            artist = "DJ",
            album = "Mix",
            durationSeconds = 200,
            bpm = 125f,
            musicalKey = "9A"
        )
        val ordered = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.orderTracksHarmonically(
            anchorTrack = anchor,
            candidates = listOf(clash, smoothStep)
        )
        assertEquals(2, ordered.size)
        assertEquals(3L, ordered.first().track.id)
    }

    @Test
    fun dspBiquadResponseAndSonicRadioAndFolders_computeDeterministically() {
        val bands = listOf(
            ParametricBand(freqHz = 100f, gainDb = 4.5f, q = 0.71f, type = ParametricFilterType.LOW_SHELF, enabled = true),
            ParametricBand(freqHz = 3000f, gainDb = -3.0f, q = 1.4f, type = ParametricFilterType.PEAKING, enabled = true)
        )
        val curve = com.anuj.obsidian.ui.components.DspBiquadResponseCalculator.computeFrequencyResponseCurveDb(
            bands = bands,
            preampDb = -1.5f,
            numPoints = 64
        )
        assertEquals(64, curve.size)

        val seed = DownloadedTrack(id = 10L, title = "Seed", artist = "Anuj", album = "A", durationSeconds = 210, bpm = 120f, musicalKey = "8A", localFilePath = "/Music/FLAC/Seed.flac")
        val cand1 = DownloadedTrack(id = 11L, title = "Close", artist = "Anuj", album = "A", durationSeconds = 215, bpm = 121f, musicalKey = "8A", localFilePath = "/Music/FLAC/Close.flac")
        val cand2 = DownloadedTrack(id = 12L, title = "Distant", artist = "Other", album = "B", durationSeconds = 300, bpm = 175f, musicalKey = "2B", localFilePath = "/Music/MP3/Distant.mp3")

        val radio = com.anuj.obsidian.data.repository.SonicSimilarityAndDossierEngine.generateSonicSimilarRadio(
            seedTrack = seed,
            library = listOf(seed, cand1, cand2),
            maxTracks = 5
        )
        assertEquals(2, radio.size)
        assertEquals(11L, radio.first().track.id)

        val folders = com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager.buildFolderHierarchy(
            listOf(seed, cand1, cand2)
        )
        assertEquals(2, folders.size)
        assertEquals("FLAC", folders.first().folderName)
        assertEquals(2, folders.first().tracks.size)
    }

    @Test
    fun masteringIntegrityAndSetlistArcEngine_analyzesPcmAndBuildsEnergyArc() {
        val sampleRate = 44100
        val pcm = FloatArray(16384) { i ->
            (0.45 * sin(2.0 * PI * 1000.0 * i / sampleRate) +
                0.15 * sin(2.0 * PI * 19500.0 * i / sampleRate)).toFloat()
        }
        val flacTrack = DownloadedTrack(
            id = 501L,
            title = "Audiophile Reference",
            artist = "Anuj",
            album = "Mastering Lab",
            durationSeconds = 240,
            format = "FLAC",
            bitDepth = "24-bit",
            sampleRate = "44.1 kHz",
            bitrateKbps = 1411
        )
        val report = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.analyzePcmForIntegrity(
            track = flacTrack,
            pcmMono = pcm,
            sampleRateHz = sampleRate
        )
        assertEquals(32, report.bandEnergiesDb.size)
        assertTrue("Expected realistic DR score, got ${report.dynamicRangeDrScore}", report.dynamicRangeDrScore in 2..22)
        assertTrue("Expected high cutoff for signal with 19.5 kHz carrier, got ${report.effectiveCutoffHz}", report.effectiveCutoffHz >= 18000)

        val warm = DownloadedTrack(id = 1L, title = "Warmup", artist = "A", album = "Set", durationSeconds = 200, bpm = 100f, loudnessLufs = -16f, musicalKey = "8A")
        val mid = DownloadedTrack(id = 2L, title = "Builder", artist = "A", album = "Set", durationSeconds = 200, bpm = 118f, loudnessLufs = -13f, musicalKey = "8A")
        val peak = DownloadedTrack(id = 3L, title = "Climax", artist = "A", album = "Set", durationSeconds = 200, bpm = 134f, loudnessLufs = -9.5f, musicalKey = "9A")

        val arc = com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
            anchorTrack = null,
            candidates = listOf(peak, warm, mid),
            arcMode = com.anuj.obsidian.audio.mastering.SetlistArcMode.WARMUP_TO_PEAK
        )
        assertEquals(3, arc.orderedTracks.size)
        assertEquals(1L, arc.orderedTracks.first().id)
        assertEquals(3L, arc.orderedTracks.last().id)
    }

    @Test
    fun libraryIntegrityDoctorEngine_detectsDuplicateMastersAndHealsIncompleteTags() {
        val flacMaster = DownloadedTrack(
            id = 901L,
            title = "Midnight City (Remastered 2024)",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            durationSeconds = 243,
            format = "FLAC",
            bitDepth = "24-bit",
            sampleRate = "96 kHz",
            bitrateKbps = 2800,
            fileSizeMb = 48.0f,
            isFavorite = false,
            lyrics = ""
        )
        val mp3DuplicateWithLyrics = DownloadedTrack(
            id = 902L,
            title = "Midnight City (Official Audio)",
            artist = "M83 feat. Guest",
            album = "Unknown Album",
            durationSeconds = 244,
            format = "MP3",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            bitrateKbps = 320,
            fileSizeMb = 9.5f,
            isFavorite = true,
            lyrics = "[00:12.00]Waiting in a car",
            loudnessLufs = null,
            bpm = null,
            musicalKey = ""
        )

        val engine = com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
        engine.invalidateCache()
        val audit = engine.auditLibraryHealth(listOf(flacMaster, mp3DuplicateWithLyrics))
        assertEquals(1, audit.duplicateClusters.size)
        val cluster = audit.duplicateClusters.first()
        assertEquals(901L, cluster.referenceMaster.id)
        assertEquals(1, cluster.redundantCopies.size)
        assertEquals(902L, cluster.redundantCopies.first().id)
        assertEquals(9.5, cluster.reclaimableSizeMb, 0.05)

        // Verify purge plan transfers favorite + lyrics from redundant MP3 onto the surviving 24-bit FLAC master
        val purgePlan = engine.buildDuplicatePurgePlan(audit.duplicateClusters)
        assertEquals(1, purgePlan.upgradedMastersToSave.size)
        val upgradedMaster = purgePlan.upgradedMastersToSave.first()
        assertEquals(901L, upgradedMaster.id)
        assertTrue(upgradedMaster.isFavorite)
        assertTrue(upgradedMaster.lyrics.contains("Waiting in a car"))
        assertEquals(1, purgePlan.redundantTracksToDelete.size)
        assertEquals(902L, purgePlan.redundantTracksToDelete.first().id)

        // Verify identity healing; acoustic fields must stay unknown when not measured
        val healed = engine.healTrackAcousticAndIdentityTags(mp3DuplicateWithLyrics)
        assertEquals(mp3DuplicateWithLyrics.loudnessLufs, healed.loudnessLufs)
        assertEquals(mp3DuplicateWithLyrics.truePeakDb, healed.truePeakDb)
        assertEquals(mp3DuplicateWithLyrics.musicalKey.trim(), healed.musicalKey)
        assertTrue(healed.album != "Unknown Album")
    }
}



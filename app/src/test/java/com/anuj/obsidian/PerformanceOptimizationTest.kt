@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.QualityBadge
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.theme.ObsidianTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PerformanceOptimizationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun formatSecToTime_handlesAllEdgeCasesAccurately() {
        assertEquals("0:00", formatSecToTime(0))
        assertEquals("0:00", formatSecToTime(-42))
        assertEquals("0:05", formatSecToTime(5))
        assertEquals("0:09", formatSecToTime(9))
        assertEquals("0:10", formatSecToTime(10))
        assertEquals("1:00", formatSecToTime(60))
        assertEquals("3:07", formatSecToTime(187))
        assertEquals("61:04", formatSecToTime(3664))

        assertEquals("0:00", formatSecToTime(Float.NaN))
        assertEquals("0:00", formatSecToTime(Float.POSITIVE_INFINITY))
        assertEquals("0:00", formatSecToTime(Float.NEGATIVE_INFINITY))
        assertEquals("2:05", formatSecToTime(125.9f))
    }

    @Test
    fun qualityBadge_andPlaceholder_renderWithoutErrors() {
        composeTestRule.setContent {
            ObsidianTheme {
                Column {
                    TrackArtworkPlaceholder(modifier = Modifier.size(56.dp))
                    QualityBadge(
                        format = "flac",
                        bitDepth = "24-bit",
                        sampleRate = "96 kHz",
                        compact = false
                    )
                    QualityBadge(
                        format = "mp3",
                        bitDepth = "",
                        sampleRate = "",
                        compact = true
                    )
                    FormatChip(text = "LOSSLESS")
                }
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithText("FLAC • 24-bit / 96 kHz").fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("MP3").fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            composeTestRule.onAllNodesWithText("LOSSLESS").fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    fun pcmDspProcessor_optimizedHotLoopProducesFiniteBoundedStereoOutput() {
        val processor = ObsidianPcmDspAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        processor.updateState(
            ObsidianDspState(
                isMasterEnabled = true,
                preampGainDb = 0.0f,
                isEqEnabled = true,
                eqGains = listOf(3.0f, 1.5f, 0f, 0f, 0f, 0f, 1.0f, 2.0f, 2.5f, 3.0f),
                isTubeEnabled = true,
                tubeDrivePercent = 55f,
                isBassEnabled = true,
                bassGainDb = 8.0f,
                isClarityEnabled = true,
                clarityGainDb = 6.0f,
                isFieldSurroundEnabled = true,
                haasDelayMs = 14f,
                surroundWidthPercent = 160f,
                isConvolverEnabled = false
            )
        )

        val frames = 256
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val l = if (i == 10) Float.NaN else (kotlin.math.sin(i * 0.15) * 1.4).toFloat()
            val r = if (i == 20) Float.POSITIVE_INFINITY else (kotlin.math.cos(i * 0.15) * 1.4).toFloat()
            input.putFloat(l)
            input.putFloat(r)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.getOutput()
        assertEquals(frames * 2 * 4, output.remaining())

        var nonZeroCount = 0
        while (output.hasRemaining()) {
            val sample = output.float
            assertTrue("Expected finite output sample", sample.isFinite())
            assertTrue("Expected limiter-clamped sample <= 0.99", abs(sample) <= 0.99f)
            if (abs(sample) > 1e-5f) nonZeroCount++
        }
        assertTrue("Expected active DSP audio output", nonZeroCount > frames)
    }

    @Test
    fun obsidianHttpClient_sharesConnectionPoolAndDispatcherAcrossDerivedClients() {
        val clientA = com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val clientB = com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()

        assertTrue(
            "Derived clients must share the same ConnectionPool instance",
            clientA.connectionPool === clientB.connectionPool
        )
        assertTrue(
            "Derived clients must share the same Dispatcher instance",
            clientA.dispatcher === clientB.dispatcher
        )
        assertEquals(5000, clientA.connectTimeoutMillis)
        assertEquals(30000, clientB.readTimeoutMillis)
    }

    @Test
    fun convolutionEngine_bufferSyncedFastPathProducesBoundedFiniteOutput() {
        val convolver = com.anuj.obsidian.ui.dsp.ObsidianConvolutionEngine()
        convolver.generateSyntheticImpulse(decayTimeMs = 400, sampleRate = 48000)
        assertTrue("Expected IR snapshot ready after sync", convolver.syncIrSnapshotForBuffer())

        val out = FloatArray(2)
        for (i in 0 until 128) {
            val inL = if (i == 0) 0.9f else if (i == 5) Float.NaN else 0f
            val inR = if (i == 0) 0.8f else if (i == 6) Float.POSITIVE_INFINITY else 0f
            convolver.processSampleFast(inL, inR, 0.35f, out)
            assertTrue("Convolver L output must be finite", out[0].isFinite())
            assertTrue("Convolver R output must be finite", out[1].isFinite())
            assertTrue("Convolver L output bounded", abs(out[0]) <= 1.0f)
            assertTrue("Convolver R output bounded", abs(out[1]) <= 1.0f)
        }
    }

    @Test
    fun audioAnalysisEngine_feedPcmSamplesHandlesStereoMonoAndNonFiniteSafely() {
        val stereo = floatArrayOf(0.5f, -0.5f, Float.NaN, 0.25f, 2.5f, -2.5f)
        com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.feedPcmSamples(stereo, stereo.size, 2)

        val mono = floatArrayOf(0.3f, Float.NEGATIVE_INFINITY, -0.4f)
        com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.feedPcmSamples(mono, mono.size, 1)

        val state = com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.getVisualizationState()
        assertEquals(com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.BANDS_COUNT, state.normalizedBins.size)
    }

    @Test
    fun biquadFilter_handlesInvalidSampleRatesAndNonFiniteInputsGracefully() {
        val filter = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter()
        filter.configure(
            type = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter.Type.PEAKING,
            centerFreqHz = 1000f,
            sampleRate = 10f,
            gainDb = 6f,
            q = 1.4f
        )
        assertEquals(0.5f, filter.processLeft(0.5f), 1e-4f)

        filter.configure(
            type = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter.Type.LOW_SHELF,
            centerFreqHz = Float.NaN,
            sampleRate = 48000f,
            gainDb = Float.NaN,
            q = Float.POSITIVE_INFINITY
        )
        val outL = filter.processLeft(0.25f)
        val outR = filter.processRight(-0.25f)
        assertTrue("Expected finite L output after non-finite config", outL.isFinite())
        assertTrue("Expected finite R output after non-finite config", outR.isFinite())
    }

    @Test
    fun audioFingerprintRecognizer_computeSpectrumBandsHandlesInvalidSampleRateSafely() {
        val tone = ShortArray(2048) { i ->
            (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 44100.0) * 16000.0).toInt().toShort()
        }
        val zeroRateBands = com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer.computeSpectrumBands(
            samples = tone,
            count = tone.size,
            bandCount = 16,
            sampleRate = 0
        )
        val negativeRateBands = com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer.computeSpectrumBands(
            samples = tone,
            count = tone.size,
            bandCount = 16,
            sampleRate = -44100
        )

        assertEquals(16, zeroRateBands.size)
        assertEquals(16, negativeRateBands.size)
        assertTrue("All bands must be finite and in [0, 1]", zeroRateBands.all { it.isFinite() && it in 0f..1f })
        assertTrue("All bands must be finite and in [0, 1]", negativeRateBands.all { it.isFinite() && it in 0f..1f })
    }

    @Test
    fun djDeckEngine_ignoresNonFiniteControlsWithoutCrashing() {
        val before = com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.mixerState.value
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.seekToFraction("DECK_A", Float.NaN)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.setPitchPercent("DECK_A", Float.POSITIVE_INFINITY)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.setDeckVolume("DECK_A", Float.NaN)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.setMasterVolume(Float.NEGATIVE_INFINITY)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.setDeckTrim("DECK_A", Float.NaN)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.setCrossfader(Float.NaN)
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.toggleLoop("DECK_A", Float.NaN)

        val after = com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.mixerState.value
        assertEquals(before.crossfaderPosition, after.crossfaderPosition, 1e-5f)
        assertEquals(before.masterVolume, after.masterVolume, 1e-5f)
        assertTrue(after.deckA.pitchPercent.isFinite())
        assertTrue(after.deckA.volume.isFinite())
        assertTrue(after.deckA.trimGain.isFinite())
        // Toggle loop back off so shared singleton state stays clean
        com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine.toggleLoop("DECK_A", 4.0f)
    }

    @Test
    fun networkMusicServerManager_skipsCorruptedEntriesWhilePreservingValidServers() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = context.getSharedPreferences("obsidian_nas_servers", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(
            "servers_json",
            """
            [
              "not_an_object",
              {"id": "", "serverUrl": "https://missing-id.local"},
              {"id": "srv_unknown_type", "name": "My Navidrome", "serverType": "LEGACY_INVALID", "serverUrl": "https://music.local:4533"},
              {"id": "srv_valid", "name": "Home WebDAV", "serverType": "WEBDAV", "serverUrl": "https://nas.local/music"}
            ]
            """.trimIndent()
        ).commit()

        com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager.init(context)
        val loaded = com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager.servers.value
        assertEquals(2, loaded.size)
        assertEquals(com.anuj.obsidian.data.remote.nas.ServerType.SUBSONIC, loaded[0].serverType)
        assertEquals("Home WebDAV", loaded[1].name)
        assertEquals(com.anuj.obsidian.data.remote.nas.ServerType.WEBDAV, loaded[1].serverType)
    }

    @Test
    fun milkdropClampNode_handlesNanMinWithNegativeMaxWithoutInvertedRangeCrash() {
        val clampNode = com.anuj.obsidian.ui.visualizer.ExpressionASTNode.ClampNode(
            expr = com.anuj.obsidian.ui.visualizer.ExpressionASTNode.ConstantNode(-2f),
            minExpr = com.anuj.obsidian.ui.visualizer.ExpressionASTNode.ConstantNode(Float.NaN),
            maxExpr = com.anuj.obsidian.ui.visualizer.ExpressionASTNode.ConstantNode(-5f)
        )
        val result = clampNode.eval(FloatArray(16), null)
        assertTrue("Clamp result must be finite", result.isFinite())
        assertTrue("Clamp result must lie within [-5, 0]", result in -5f..0f)
    }

    @Test
    fun partyLinkManager_enforcesStrictRfc1918LanIpv4Ranges() {
        val public172Json = """
            {"protocol":"OBSIDIAN_PARTY_V1","hostId":"h1","hostIp":"172.217.16.14","httpPort":49453,"trackTitle":"Test"}
        """.trimIndent()
        val invalidOctetJson = """
            {"protocol":"OBSIDIAN_PARTY_V1","hostId":"h2","hostIp":"192.168.999.1","httpPort":49453,"trackTitle":"Test"}
        """.trimIndent()
        val validPrivate172Json = """
            {"protocol":"OBSIDIAN_PARTY_V1","hostId":"h3","hostIp":"172.16.10.42","httpPort":49453,"trackTitle":"Test"}
        """.trimIndent()

        assertEquals(null, com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.parseBeaconPayload(public172Json))
        assertEquals(null, com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.parseBeaconPayload(invalidOctetJson))
        val parsed = com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.parseBeaconPayload(validPrivate172Json)
        assertTrue("Valid RFC1918 172.16.x.x host must be accepted", parsed != null && parsed.hostIp == "172.16.10.42")
    }

    @Test
    fun listeningAnalytics_recoversCleanlyWhenRewindJsonIsCorrupted() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = context.getSharedPreferences("obsidian_rewind_analytics_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("play_events_v1", "{corrupted_not_an_array").commit()

        val sampleTrack = com.anuj.obsidian.data.model.DownloadedTrack(
            id = 42L,
            title = "Recovery Test",
            artist = "Obsidian Artist",
            album = "Studio Album",
            durationSeconds = 200,
            format = "FLAC",
            localFilePath = "/tmp/test.flac"
        )
        com.anuj.obsidian.data.repository.ListeningAnalyticsAndFolderManager.recordTrackPlay(context, sampleTrack)
        val saved = prefs.getString("play_events_v1", null)
        assertTrue("Expected valid JSON array after recovery", saved != null && saved.startsWith("[") && saved.contains("Recovery Test"))
    }
}



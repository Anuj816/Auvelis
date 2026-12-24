@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.anuj.obsidian.audio.dj.DjThreeBandEqProcessor
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer
import com.anuj.obsidian.audio.usb.DacClassification
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoreEngineOptimizationTest {

    @Test
    fun `SyncedLyricsParser parses enhanced karaoke tags, offset, secondary translations, and romanizes scripts`() {
        val mainLrc = """
            [ti:Neon Skyline]
            [offset:+500]
            [00:10.00] <00:10.00>नमस्ते <00:10.80>दुनिया
            [00:13.00] きゃりー きって しんぶん
            [00:16.00] 한국어 사랑해
        """.trimIndent()

        val translationLrc = """
            [00:10.50] Hello World
            [00:13.50] Kyary Cut Newspaper
            [00:16.50] Korean Love You
        """.trimIndent()

        val lines = SyncedLyricsParser.parseWithTranslation(mainLrc, translationLrc)
        assertEquals(3, lines.size)

        val hindiLine = lines[0]
        assertEquals(10_500L, hindiLine.startMs) // 10000 + offset 500
        assertTrue(hindiLine.hasExplicitWordTimings)
        assertEquals(2, hindiLine.words.size)
        assertTrue("Hindi romanization should contain ASCII transliteration: ${hindiLine.romanizedText}",
            hindiLine.romanizedText.lowercase().contains("namaste"))
        assertEquals("Hello World", hindiLine.translationText)

        val japaneseLine = lines[1]
        val jaRom = japaneseLine.romanizedText.lowercase()
        assertTrue("Japanese digraphs failed: $jaRom", jaRom.contains("kya"))
        assertTrue("Japanese sokuon gemination failed: $jaRom", jaRom.contains("kitte"))
        assertEquals("Kyary Cut Newspaper", japaneseLine.translationText)

        val koreanLine = lines[2]
        val koRom = koreanLine.romanizedText.lowercase()
        assertTrue("Korean Hangul romanization failed: $koRom", koRom.contains("hangugeo"))
        assertEquals("Korean Love You", koreanLine.translationText)

        val snapshot = SyncedLyricsParser.evaluatePlaybackSnapshot(lines, 11_400L)
        assertEquals(0, snapshot.currentLineIndex)
        assertEquals(1, snapshot.activeWordIndex)

        var soughtMs = -1L
        SyncedLyricsParser.onWordTapToSeek(hindiLine, 1) { soughtMs = it }
        assertEquals(11_300L, soughtMs)
    }

    @Test
    fun `DjThreeBandEqProcessor lowKill attenuates bass sine while passing treble sine`() {
        val processor = DjThreeBandEqProcessor()
        val format16 = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format16)
        processor.flush()

        fun processSineAndMeasureRms(freqHz: Double, lowKill: Boolean, highKill: Boolean): Float {
            processor.flush()
            processor.setKills(low = lowKill, mid = false, high = highKill)
            val frames = 2048
            val buf = ByteBuffer.allocateDirect(frames * 2 * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val sample = (sin(2.0 * PI * freqHz * i / 44100.0) * 16000.0).toInt().toShort()
                buf.putShort(sample)
                buf.putShort(sample)
            }
            buf.flip()
            processor.queueInput(buf)
            val out = processor.output
            // Skip first half (filter settling) and measure second half RMS
            val totalShorts = out.remaining() / 2
            val startIdx = totalShorts / 2
            var sumSq = 0.0
            var count = 0
            for (idx in 0 until totalShorts) {
                val s = out.getShort() / 32768.0
                if (idx >= startIdx) {
                    sumSq += s * s
                    count++
                }
            }
            return sqrt(sumSq / count.coerceAtLeast(1)).toFloat()
        }

        val bassPassRms = processSineAndMeasureRms(80.0, lowKill = false, highKill = false)
        val bassKilledRms = processSineAndMeasureRms(80.0, lowKill = true, highKill = false)
        assertTrue(
            "lowKill must strongly attenuate 80 Hz signal (pass=$bassPassRms, killed=$bassKilledRms)",
            bassKilledRms < bassPassRms * 0.25f
        )

        val treblePassRms = processSineAndMeasureRms(9000.0, lowKill = true, highKill = false)
        assertTrue("Treble 9 kHz signal should pass cleanly even with lowKill=true (rms=$treblePassRms)", treblePassRms > 0.2f)
        assertTrue("VU level must reflect active signal", processor.currentVuLevel > 0.0f)

        // Also test ENCODING_PCM_FLOAT path
        val formatFloat = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT)
        processor.configure(formatFloat)
        processor.flush()
        val fBuf = ByteBuffer.allocateDirect(256 * 2 * 4).order(ByteOrder.nativeOrder())
        repeat(256 * 2) { fBuf.putFloat(0.4f) }
        fBuf.flip()
        processor.queueInput(fBuf)
        assertEquals(256 * 2 * 4, processor.output.remaining())
        processor.reset()
    }

    @Test
    fun `AudioFingerprintRecognizer FFT spectrum peaks cleanly at 1kHz and zeroes on silence`() {
        val sampleRate = 44100
        val sineSamples = ShortArray(2048) { i ->
            (sin(2.0 * PI * 1000.0 * i / sampleRate) * 24000.0).toInt().toShort()
        }

        val bands = AudioFingerprintRecognizer.computeSpectrumBands(
            samples = sineSamples,
            count = sineSamples.size,
            bandCount = 32,
            sampleRate = sampleRate
        )
        assertEquals(32, bands.size)
        val peakIndex = bands.indices.maxByOrNull { bands[it] } ?: -1
        assertTrue("1 kHz peak band should sit in mid-spectrum (12..20), got $peakIndex", peakIndex in 12..20)
        assertTrue("1 kHz peak amplitude should exceed 0.6, got ${bands[peakIndex]}", bands[peakIndex] > 0.6f)

        val silentSamples = ShortArray(2048)
        val silentBands = AudioFingerprintRecognizer.computeSpectrumBands(silentSamples)
        assertEquals(32, silentBands.size)
        assertTrue("Silent input must produce zeroed spectrum", silentBands.all { it == 0f })
    }

    @Test
    fun `UsbDacOutputManager classification and ProjectMNative JVM safe fallbacks behave cleanly`() {
        assertEquals("USB Direct DAC", DacClassification.USB_DIRECT.label)
        assertEquals("PCM 24-Bit", UsbDacOutputManager.getEncodingName(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals("PCM 32-Bit Float", UsbDacOutputManager.getEncodingName(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals("Direct Stream Digital (DSD)", UsbDacOutputManager.getEncodingName(AudioFormat.ENCODING_DSD))

        val sessionId = ProjectMNative.createSession()
        assertTrue(sessionId > 0)
        // On host JVM without device native .so, ProjectMNative guards all calls safely without UnsatisfiedLinkError
        assertFalse(ProjectMNative.safeInit(720, 1280, null))
        ProjectMNative.safeResize(720, 1280)
        ProjectMNative.safeRender()
        ProjectMNative.safeAddPcmF32(floatArrayOf(0.1f, -0.1f), 2)
        assertFalse(ProjectMNative.safeLoadPresetDataSmooth("[preset00]\nfDecay=0.97\n", true))
        assertNull(ProjectMNative.safeGetLastPresetError())
        ProjectMNative.destroySession(sessionId)
    }

    @Test
    fun `Modular controllers and ObsidianAppContainer enforce stream MIME types, offload rules, CUE clipping, and error recovery`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

        // 1. ObsidianMediaItemFactory: HLS (.m3u8), DASH (.mpd), HTTPS artwork upgrade, and CUE clipping
        val cueTrack = com.anuj.obsidian.data.model.DownloadedTrack(
            id = 77L,
            title = "Cue Sub-Track",
            artist = "Audiophile Artist",
            album = "Master Vinyl",
            durationSeconds = 180,
            albumArtUrl = "http://cdn.example.com/cover.jpg",
            isVirtualCueTrack = true,
            cueStartOffsetMs = 15_000L,
            cueDurationMs = 120_000L
        )
        val hlsItem = com.anuj.obsidian.ui.player.ObsidianMediaItemFactory.buildMediaItem(
            context,
            cueTrack,
            android.net.Uri.parse("https://stream.example.com/live/master.m3u8?token=abc")
        )
        assertEquals(androidx.media3.common.MimeTypes.APPLICATION_M3U8, hlsItem.localConfiguration?.mimeType)
        val artworkUri = hlsItem.mediaMetadata.artworkUri
        assertTrue(artworkUri.toString().startsWith("obsidian://art?trackId=77"))
        // Credential-free artwork URI: no signed art URL or local path leaks to clients.
        assertNull(artworkUri?.getQueryParameter("art"))
        assertNull(artworkUri?.getQueryParameter("path"))
        assertEquals(15_000L, hlsItem.clippingConfiguration.startPositionMs)
        assertEquals(135_000L, hlsItem.clippingConfiguration.endPositionMs)

        val dashUri = android.net.Uri.parse("https://stream.example.com/manifest.mpd?sig=xyz")
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_MPD,
            com.anuj.obsidian.ui.player.ObsidianMediaItemFactory.inferStreamMimeType(dashUri)
        )

        // 2. AudioOffloadController eligibility matrix
        assertTrue(
            com.anuj.obsidian.ui.player.AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            com.anuj.obsidian.ui.player.AudioOffloadController.isOffloadEligible(
                hasActiveDsp = true,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true
            )
        )
        assertFalse(
            com.anuj.obsidian.ui.player.AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = true,
                isDacOffloadSupported = true
            )
        )

        // 3. PlayerErrorRecoveryCoordinator classifications
        val deadObjectError = androidx.media3.common.PlaybackException(
            "AudioTrack write failed: -6 DEAD_OBJECT",
            null,
            androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        )
        assertTrue(com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isAudioTrackWriteFailure(deadObjectError))
        assertEquals(4000L, com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.computeRetryBackoffMs(2))

        val http404Error = androidx.media3.common.PlaybackException(
            "Response code: 404",
            null,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )
        assertTrue(com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isHttp404Error(http404Error))
        assertEquals(
            "Audio source not found (HTTP 404)",
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(http404Error)
        )
        val genericBadHttpError = androidx.media3.common.PlaybackException(
            "Unexpected server rejection",
            null,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )
        assertEquals(
            "Stream rejected by server (HTTP 403/404)",
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(genericBadHttpError)
        )

        // 4. VolumeNormalizationController bounds
        val normController = com.anuj.obsidian.ui.player.VolumeNormalizationController(
            context,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
        )
        assertEquals(2.0f, normController.clampPlaybackVolume(4.5f), 0.001f)
        assertEquals(0.05f, normController.clampPlaybackVolume(0.001f), 0.001f)
        assertEquals(650, normController.computeTargetGainMillibels(6.5f))
        assertEquals(1500, normController.computeTargetGainMillibels(25.0f))
        normController.release()

        // 5. ObsidianAppContainer wiring
        val container = ObsidianApplication.appContainer
        assertEquals(ObsidianApplication.database, container.database)
        assertEquals( com.anuj.obsidian.ui.player.ObsidianMediaItemFactory, container.mediaItemFactory)
    }
}

package com.anuj.obsidian.audio.dualdeck

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.replaygain.ReplayGainMode
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ObsidianDualDeckEngineTest {

    @Test
    fun `equal power gains preserve total acoustic energy across curve`() {
        val steps = listOf(0f, 0.15f, 0.35f, 0.5f, 0.75f, 1.0f)
        for (p in steps) {
            val (outGain, inGain) = ObsidianDualDeckEngine.computeEqualPowerGains(p, baseVolume = 1.0f)
            val totalEnergy = outGain * outGain + inGain * inGain
            assertEquals("Equal power sum^2 invariant broken at p=$p", 1.0f, totalEnergy, 0.01f)
            assertTrue(outGain in 0f..1f)
            assertTrue(inGain in 0f..1f)
        }
        val (startOut, startIn) = ObsidianDualDeckEngine.computeEqualPowerGains(0f, 0.8f)
        assertEquals(0.8f, startOut, 0.005f)
        assertEquals(0.0f, startIn, 0.005f)

        val (endOut, endIn) = ObsidianDualDeckEngine.computeEqualPowerGains(1f, 0.8f)
        assertEquals(0.0f, endOut, 0.005f)
        assertEquals(0.8f, endIn, 0.005f)
    }

    @Test
    fun `beat aligned crossfade window snaps to musical bars and clamps safely`() {
        // At 120 BPM, 1 beat = 500ms, 1 bar = 2000ms. 6.0s request = 3 bars = 6000ms.
        val window120 = ObsidianDualDeckEngine.computeBeatAlignedCrossfadeWindowMs(
            outgoingBpm = 120f,
            incomingBpm = 122f,
            configuredSec = 6.0f,
            trackDurationMs = 180_000L
        )
        assertEquals(6000L, window120)

        // Short track (< 16s) gracefully caps crossfade tail
        val shortWindow = ObsidianDualDeckEngine.computeBeatAlignedCrossfadeWindowMs(
            outgoingBpm = 120f,
            incomingBpm = 120f,
            configuredSec = 10.0f,
            trackDurationMs = 12_000L
        )
        assertTrue(shortWindow in 1500L..4000L)
    }

    @Test
    fun `beat matched tempo ratio stays inside harmonic range and relaxes to 1`() {
        val initialRatio = ObsidianDualDeckEngine.computeBeatMatchedTempoRatio(
            outgoingBpm = 126f,
            incomingBpm = 120f,
            mixProgress = 0.1f
        )
        assertEquals(1.05f, initialRatio, 0.005f)

        val settledRatio = ObsidianDualDeckEngine.computeBeatMatchedTempoRatio(
            outgoingBpm = 126f,
            incomingBpm = 120f,
            mixProgress = 1.0f
        )
        assertEquals(1.0f, settledRatio, 0.002f)

        // Far-apart tempos should never pitch-bend unnaturally
        val extremeRatio = ObsidianDualDeckEngine.computeBeatMatchedTempoRatio(
            outgoingBpm = 140f,
            incomingBpm = 90f,
            mixProgress = 0.1f
        )
        assertEquals(1.0f, extremeRatio, 0.001f)
    }

    @Test
    fun `pcm analyzer estimates peak lufs and synthetic 120bpm pulse accurately`() {
        val sampleRate = 44100
        val durationSec = 6
        val totalSamples = sampleRate * durationSec
        val pcm = FloatArray(totalSamples)

        // Synthesize clear 120 BPM drum pulse (every 0.5s) + continuous warm carrier wave
        val samplesPerBeat = sampleRate / 2
        for (i in 0 until totalSamples) {
            val carrier = (0.18 * sin(2.0 * PI * 220.0 * i / sampleRate)).toFloat()
            val posInBeat = i % samplesPerBeat
            val kickEnvelope = if (posInBeat < sampleRate / 12) {
                (0.55f * (1f - posInBeat.toFloat() / (sampleRate / 12)))
            } else {
                0f
            }
            pcm[i] = (carrier + kickEnvelope).coerceIn(-1f, 1f)
        }

        val analysis = ObsidianAudioAnalyzer.analyzePcmWindow(
            samples = pcm,
            sampleRate = sampleRate,
            channels = 1,
            trackDurationMs = durationSec * 1000L,
            trackId = 42L
        )

        assertTrue(analysis.isFromDecodedPcm)
        assertTrue("Expected finite LUFS, got ${analysis.integratedLufs}", analysis.integratedLufs in -30f..-2f)
        assertTrue("Expected realistic peak, got ${analysis.peakLinear}", analysis.peakLinear in 0.45f..0.95f)
        assertTrue("Expected BPM around 120 (within 108..132), got ${analysis.estimatedBpm}", analysis.estimatedBpm in 108f..132f)

        // Verify LUFS normalization avoids clipping
        val sampleTrack = DownloadedTrack(
            id = 42L,
            title = "Pulse",
            artist = "Anuj",
            album = "Test Album",
            durationSeconds = durationSec
        )
        val (gainLinear, gainDb) = ObsidianDualDeckEngine.computeEffectiveReplayGain(
            context = null,
            track = sampleTrack,
            analysis = analysis,
            isAlbumContext = false,
            mode = ReplayGainMode.TRACK_GAIN
        )
        assertTrue(gainLinear in 0.15f..1.0f)
        assertTrue(gainDb <= 0.1f)
    }

    @Test
    fun `settings repository defaults unified dual-deck engine and persists liquid glass and smart shuffle preferences`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val db = AppDatabase.getDatabase(context, scope)

        try {
            val repo1 = SettingsRepository(context, db.trackDao(), scope)
            assertEquals("OBSIDIAN_ENGINE", repo1.settings.value.playbackEngineMode)
            assertFalse(repo1.settings.value.liquidGlassEnabled)

            repo1.persistDualDeckEngineSettings(
                engineMode = PlaybackEngineCore.OBSIDIAN_ENGINE.id,
                autoMixEnabled = true,
                autoMixDurationSec = 8.5f,
                aAudioLowLatency = false,
                replayGainMode = "ALBUM_GAIN"
            )
            repo1.persistLiquidGlassSettings(enabled = false, intensity = 0.48f)
            repo1.persistSmartShuffleMode("ENERGY_FLOW")
            repo1.persistPlayerControlsFade(enabled = true, opacity = 0.30f)

            val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
            assertEquals(0.48f, prefs.getFloat("liquidGlassIntensity", 0f), 0.02f)

            val repo2 = SettingsRepository(context, db.trackDao(), scope)
            val loaded = repo2.settings.value
            assertEquals(PlaybackEngineCore.OBSIDIAN_ENGINE.id, loaded.playbackEngineMode)
            assertTrue(loaded.dualDeckAutoMixEnabled)
            assertEquals(8.5f, loaded.dualDeckAutoMixDurationSec, 0.05f)
            assertFalse(loaded.dualDeckAAudioLowLatency)
            assertEquals("ALBUM_GAIN", loaded.dualDeckReplayGainMode)
            assertFalse(loaded.liquidGlassEnabled)
            assertEquals("ENERGY_FLOW", loaded.smartShuffleMode)
            assertTrue(loaded.playerControlsFadeEnabled)
            assertEquals(0.30f, loaded.playerControlsFadeOpacity, 0.02f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `telemetry defaults to unified dual-deck float32 engine without legacy branding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = ObsidianDualDeckEngine(context)
        assertTrue(engine.isActive)
        assertEquals(PlaybackEngineCore.OBSIDIAN_ENGINE, engine.telemetry.value.engineCore)

        engine.updateConfiguration(
            core = PlaybackEngineCore.OBSIDIAN_ENGINE,
            autoMix = true,
            autoMixSec = 7.0f,
            lowLatency = true,
            rgMode = ReplayGainMode.SMART_AUTO
        )
        assertTrue(engine.isActive)
        assertEquals(PlaybackEngineCore.OBSIDIAN_ENGINE, engine.telemetry.value.engineCore)
        assertTrue(abs(engine.autoMixDurationSec - 7.0f) < 0.01f)
        assertTrue(engine.telemetry.value.outputPipelineLabel.contains("Obsidian Float32 Direct"))
        assertTrue(engine.telemetry.value.outputPipelineLabel.contains("Obsidian", ignoreCase = true))

        engine.updateConfiguration(lowLatency = false)
        assertTrue(engine.telemetry.value.outputPipelineLabel.contains("Obsidian Dual-Deck"))
    }

    @Test
    fun `smart shuffle manager persists mode and orders energy flow tracks cleanly`() {
        val manager = com.anuj.obsidian.ui.player.ShuffleManager()
        val tracks = listOf(
            DownloadedTrack(id = 1L, title = "Intro", artist = "A", album = "Album", genre = "Ambient", durationSeconds = 180),
            DownloadedTrack(id = 2L, title = "Fast", artist = "B", album = "Album", genre = "Electronic", durationSeconds = 360),
            DownloadedTrack(id = 3L, title = "Warm", artist = "A", album = "Album", genre = "Ambient", durationSeconds = 190),
            DownloadedTrack(id = 4L, title = "Mid", artist = "C", album = "Album", genre = "Electronic", durationSeconds = 240)
        )
        manager.setLibraryTracks(tracks)
        manager.setLibraryContext(tracks, startIndex = 0, shuffle = false)
        manager.setShuffleMode(com.anuj.obsidian.ui.player.ShuffleMode.ENERGY_FLOW, tracks.first())
        assertEquals(com.anuj.obsidian.ui.player.ShuffleMode.ENERGY_FLOW, manager.getSmartShuffleMode())
        assertTrue(manager.isShuffleEnabled())

        val order = manager.getShuffledList()
        assertEquals(tracks.size, order.size)
        assertEquals(1L, order.first().id)
        assertEquals(tracks.map { it.id }.toSet(), order.map { it.id }.toSet())
    }
}

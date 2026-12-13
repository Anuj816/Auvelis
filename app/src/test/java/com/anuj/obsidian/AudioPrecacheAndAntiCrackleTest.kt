@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.dualdeck.ObsidianAudioAnalyzer
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.QueuePrefetchCacheManager
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AudioPrecacheAndAntiCrackleTest {

    private fun sampleTrack(id: Long, title: String, bpm: Float? = null, lufs: Float? = null): DownloadedTrack =
        DownloadedTrack(
            id = id,
            title = title,
            artist = "Obsidian Artist",
            album = "Obsidian Album",
            durationSeconds = 210,
            localFilePath = "https://stream.obsidian.test/track_$id.flac",
            bpm = bpm,
            loudnessLufs = lufs
        )

    @Test
    fun `precache manager targets current song slot 0 plus next 3 songs slots 1 to 3`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = QueuePrefetchCacheManager(context, scope)
            val current = sampleTrack(10L, "Now Playing").toQueueEntry()
            val upcoming = listOf(
                sampleTrack(11L, "Next 1").toQueueEntry(),
                sampleTrack(12L, "Next 2").toQueueEntry(),
                sampleTrack(13L, "Next 3").toQueueEntry(),
                sampleTrack(14L, "Next 4 Overflow").toQueueEntry()
            )

            val targets = manager.buildPrecacheTargets(currentEntry = current, upcomingEntries = upcoming)
            assertEquals(4, targets.size)
            assertEquals(0 to 10L, targets[0].first to targets[0].second.track.id)
            assertEquals(1 to 11L, targets[1].first to targets[1].second.track.id)
            assertEquals(2 to 12L, targets[2].first to targets[2].second.track.id)
            assertEquals(3 to 13L, targets[3].first to targets[3].second.track.id)
            manager.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `precache targets deduplicate repeating current track from upcoming slots`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = QueuePrefetchCacheManager(context, scope)
            val current = sampleTrack(10L, "Current").toQueueEntry()
            val upcoming = listOf(
                sampleTrack(10L, "Duplicate Current").toQueueEntry(),
                sampleTrack(20L, "Up 1").toQueueEntry(),
                sampleTrack(30L, "Up 2").toQueueEntry(),
                sampleTrack(40L, "Up 3").toQueueEntry()
            )

            val targets = manager.buildPrecacheTargets(currentEntry = current, upcomingEntries = upcoming)
            assertEquals(listOf(10L, 20L, 30L, 40L), targets.map { it.second.track.id })
            assertEquals(listOf(0, 1, 2, 3), targets.map { it.first })
            manager.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `audio analyzer skips concurrent MediaCodec decoding during active playback and preserves track metadata`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ObsidianAudioAnalyzer.clearCache()
        val localTrack = sampleTrack(
            id = 555L,
            title = "Lossless Master",
            bpm = 128f,
            lufs = -11.5f
        ).copy(localFilePath = "/storage/emulated/0/Music/nonexistent_master.flac")

        val analysis = ObsidianAudioAnalyzer.analyzeTrackAsync(
            context = context,
            track = localTrack,
            uri = Uri.parse("file:///storage/emulated/0/Music/nonexistent_master.flac"),
            allowConcurrentCodecDecode = false
        )

        assertFalse("Must never run concurrent MediaCodec decode when allowConcurrentCodecDecode=false", analysis.isFromDecodedPcm)
        assertEquals(128f, analysis.estimatedBpm, 0.01f)
        assertEquals(-11.5f, analysis.integratedLufs, 0.01f)
        assertEquals(555L, analysis.trackId)
    }

    @Test
    fun `audio buffer config evaluator provisions balanced device-aware anti-underrun headroom with snappy startup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cfg = AudioBufferConfigEvaluator.evaluate(context)
        assertTrue("Startup playback buffer must stay responsive", cfg.bufferForPlaybackMs in 300..900)
        assertTrue("Rebuffer safety margin should prevent repeated stutters", cfg.bufferForPlaybackAfterRebufferMs in 1_200..2_500)
        assertTrue("minBufferMs should balance headroom and RAM footprint", cfg.minBufferMs in 20_000..35_000)
        assertTrue("maxBufferMs should prevent game/multitasking memory pressure", cfg.maxBufferMs in 50_000..80_000)
        assertTrue("AudioTrack PCM min buffer must avoid 1000ms+ lag", cfg.minPcmBufferDurationUs in 180_000..500_000)
        assertTrue("AudioTrack PCM max buffer must avoid 2000ms+ lag", cfg.maxPcmBufferDurationUs in 360_000..800_000)
        assertTrue("PCM multiplier must stay within 2..3", cfg.pcmBufferMultiplicationFactor in 2..3)
    }

    @Test
    fun `block-rate dynamic system DSP processes stereo PCM smoothly without NaN or clipping`() {
        val processor = ObsidianPcmDspAudioProcessor()
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush()
        processor.updateState(
            ObsidianDspState(
                isMasterEnabled = true,
                isDynamicSystemEnabled = true,
                dynamicBassProtection = true,
                isBassEnabled = true,
                bassGainDb = 6f,
                limiterThresholdDb = -0.5f
            )
        )

        val frames = 512 // 16 control-rate blocks of 32 frames
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val low = (0.85 * sin(2.0 * Math.PI * 60.0 * i / 48_000.0)).toFloat()
            val mid = (0.45 * sin(2.0 * Math.PI * 1000.0 * i / 48_000.0)).toFloat()
            val sample = (low + mid).coerceIn(-1f, 1f)
            input.putFloat(sample)
            input.putFloat(sample)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(frames * 2 * 4, output.remaining())
        var maxSample = 0f
        while (output.hasRemaining()) {
            val s = output.getFloat()
            assertTrue("DSP output sample must stay finite", s.isFinite())
            if (abs(s) > maxSample) maxSample = abs(s)
        }
        assertTrue("DSP output should carry active signal", maxSample > 0.05f)
        assertTrue("DSP limiter should keep output bounded <= 1.0", maxSample <= 1.0f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `custom ObsidianCacheDataSourceFactory precaches FLAC payload into SimpleCache and serves 100 percent from disk`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFlacFile = java.io.File(context.cacheDir, "test_hi_res_master_${System.nanoTime()}.flac")
        val cacheDir = java.io.File(context.cacheDir, "test_simple_cache_${System.nanoTime()}")
        var testCache: androidx.media3.datasource.cache.SimpleCache? = null
        try {
            // Create a synthetic 192 KB FLAC-headered audio payload
            val payloadSize = 192 * 1024
            val flacBytes = ByteArray(payloadSize) { idx ->
                when (idx) {
                    0 -> 0x66.toByte() // 'f'
                    1 -> 0x4C.toByte() // 'L'
                    2 -> 0x61.toByte() // 'a'
                    3 -> 0x43.toByte() // 'C'
                    else -> ((idx * 31) and 0xFF).toByte()
                }
            }
            tempFlacFile.writeBytes(flacBytes)

            val dbProvider = androidx.media3.database.StandaloneDatabaseProvider(context)
            testCache = androidx.media3.datasource.cache.SimpleCache(
                cacheDir,
                androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(
                    com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.MAX_SIMPLE_CACHE_BYTES
                ),
                dbProvider
            )

            val track = sampleTrack(909L, "Hi-Res FLAC Track")
            val expectedKey = com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.buildTrackCacheKey(track)
            val mediaItem = com.anuj.obsidian.ui.player.ObsidianMediaItemFactory.buildMediaItem(
                context = context,
                track = track,
                uri = Uri.parse("https://cdn.obsidian.test/master_909.flac?token=abc")
            )
            assertEquals(
                "Remote MediaItem customCacheKey must match ObsidianCacheDataSourceFactory key",
                expectedKey,
                mediaItem.localConfiguration?.customCacheKey
            )

            val factory = com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory(
                context = context,
                simpleCache = testCache,
                upstreamFactory = androidx.media3.datasource.FileDataSource.Factory(),
                cachePriority = C.PRIORITY_PLAYBACK
            )
            val prefetchDataSource = factory.createPrefetchCacheDataSource()!!
            val writeSpec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(Uri.fromFile(tempFlacFile))
                .setKey(expectedKey)
                .build()

            val writer = androidx.media3.datasource.cache.CacheWriter(
                prefetchDataSource,
                writeSpec,
                ByteArray(32 * 1024),
                null
            )
            val pm = com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory.priorityTaskManager
            pm.add(C.PRIORITY_DOWNLOAD)
            try {
                writer.cache()
            } finally {
                pm.remove(C.PRIORITY_DOWNLOAD)
            }

            val cachedBytes = testCache.getCachedBytes(expectedKey, 0L, payloadSize.toLong())
            assertEquals("Full FLAC payload must be persisted in SimpleCache", payloadSize.toLong(), cachedBytes)

            // Delete upstream source file to prove playback DataSource reads 100% from SimpleCache disk cache
            assertTrue(tempFlacFile.delete())

            val playbackDataSource = factory.createDataSource()
            val readSpec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(Uri.parse("https://cdn.obsidian.test/master_909.flac?token=rotated_token"))
                .setKey(expectedKey)
                .build()
            val openedLength = playbackDataSource.open(readSpec)
            assertEquals(payloadSize.toLong(), openedLength)

            val readBack = ByteArray(payloadSize)
            var totalRead = 0
            while (totalRead < payloadSize) {
                val n = playbackDataSource.read(readBack, totalRead, payloadSize - totalRead)
                if (n == C.RESULT_END_OF_INPUT) break
                totalRead += n
            }
            playbackDataSource.close()

            assertEquals(payloadSize, totalRead)
            assertEquals(0x66.toByte(), readBack[0])
            assertEquals(0x4C.toByte(), readBack[1])
            assertEquals(0x61.toByte(), readBack[2])
            assertEquals(0x43.toByte(), readBack[3])
            assertEquals(flacBytes.last(), readBack.last())
        } finally {
            runCatching { testCache?.release() }
            runCatching { tempFlacFile.delete() }
            runCatching { cacheDir.deleteRecursively() }
        }
    }

    @Test
    fun `jank monitor computes accurate P50 P90 P95 P99 frame percentiles without mutating input buffer`() {
        val samples = LongArray(90) { idx -> ((90 - idx).toLong()) * 1_000_000L } // 90ms down to 1ms
        val originalFirst = samples[0]
        val scratch = LongArray(90)
        val report = com.anuj.obsidian.ui.animation.ObsidianJankMonitor.computePercentilesMs(samples, 90, scratch)
        assertEquals(90, report.sampledFrames)
        assertEquals("Input ring buffer must remain unmutated", originalFirst, samples[0])
        assertEquals(45.5f, report.avgFrameMs, 0.05f)
        assertEquals(45.0f, report.p50FrameMs, 1.0f)
        assertEquals(81.0f, report.p90FrameMs, 1.0f)
        assertEquals(85.0f, report.p95FrameMs, 1.0f)
        assertEquals(89.0f, report.p99FrameMs, 1.0f)
    }

    @Test
    fun `search playback coordinator bounds stream cache under heavy prewarming`() {
        val coordinator = SearchPlaybackCoordinator()
        val totalToInsert = SearchPlaybackCoordinator.MAX_STREAM_CACHE_ENTRIES + 120
        for (i in 0 until totalToInsert) {
            val item = SearchResultItem(
                id = "track_$i",
                title = "Title $i",
                artist = "Artist $i",
                album = "Album $i",
                durationSeconds = 200,
                coverUrl = "",
                streamUrl = "https://cdn.obsidian.test/stream_$i.flac",
                provider = "Test"
            )
            coordinator.prewarmStreamUrl(item, item.streamUrl)
        }
        assertTrue(
            "Stream cache must stay bounded at or below MAX_STREAM_CACHE_ENTRIES",
            coordinator.cacheSize() <= SearchPlaybackCoordinator.MAX_STREAM_CACHE_ENTRIES
        )
        coordinator.clearCache()
        assertEquals(0, coordinator.cacheSize())
    }

    @Test
    fun `dsp processor reset safely cancels pending work and stays reusable`() {
        val processor = ObsidianPcmDspAudioProcessor()
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush()
        processor.updateState(ObsidianDspState(isMasterEnabled = true, isConvolverEnabled = true))
        processor.reset()

        // Reconfigure after reset and verify clean finite PCM output
        processor.configure(format)
        processor.flush()
        processor.updateState(ObsidianDspState(isMasterEnabled = true, isEqEnabled = true))
        val input = ByteBuffer.allocateDirect(64 * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until 64) {
            val s = (0.4 * sin(2.0 * Math.PI * 440.0 * i / 48_000.0)).toFloat()
            input.putFloat(s)
            input.putFloat(s)
        }
        input.flip()
        processor.queueInput(input)
        val out = processor.output
        assertEquals(64 * 2 * 4, out.remaining())
        while (out.hasRemaining()) {
            val sample = out.float
            assertTrue("Output sample after reset must be finite", sample.isFinite())
            assertTrue("Output sample must stay within [-1, 1]", abs(sample) <= 1.0f)
        }
    }

    @Test
    fun `biquad bypass reset and convolver wet ramp eliminate transient pops and premature hard clipping`() {
        val filter = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter()
        filter.configure(
            type = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter.Type.PEAKING,
            centerFreqHz = 31f,
            sampleRate = 48_000f,
            gainDb = 12f,
            q = 1.4f
        )
        val left = FloatArray(128) { 0.85f }
        val right = FloatArray(128) { -0.85f }
        filter.processStereoBlock(left, right, 128)

        // Bypassing and re-enabling must clear stale delay states so silence remains zero without pop
        filter.setBypass()
        filter.configure(
            type = com.anuj.obsidian.ui.dsp.ObsidianBiquadFilter.Type.PEAKING,
            centerFreqHz = 31f,
            sampleRate = 48_000f,
            gainDb = 12f,
            q = 1.4f
        )
        val silentL = FloatArray(16) { 0f }
        val silentR = FloatArray(16) { 0f }
        filter.processStereoBlock(silentL, silentR, 16)
        assertEquals("Re-enabled biquad on silence must not emit stale delay pop", 0f, silentL[0], 1e-6f)
        assertEquals("Re-enabled biquad on silence must not emit stale delay pop", 0f, silentR[0], 1e-6f)

        val convolver = com.anuj.obsidian.ui.dsp.ObsidianConvolutionEngine()
        convolver.generateSyntheticImpulse(decayTimeMs = 600, sampleRate = 48_000)
        assertTrue(convolver.syncIrSnapshotForBuffer())
        val convL = FloatArray(64) { 0.9f }
        val convR = FloatArray(64) { 0.9f }
        convolver.processStereoBlock(convL, convR, 64, wetRatio = 0.8f)
        // First sample after IR load uses smoothed wet envelope (~0.25% of target) rather than an abrupt step
        assertTrue("First sample after IR load should ramp smoothly without step jump", convL[0].isFinite() && abs(convL[0] - 0.9f) < 0.05f)
    }
}

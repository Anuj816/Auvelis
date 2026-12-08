package com.anuj.obsidian

import android.content.Context
import android.net.Uri
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.cue.CueSheetParser
import com.anuj.obsidian.data.cue.CueVirtualTrackManager
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.player.ObsidianMediaItemFactory
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.util.AudioCutterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineParityAndAudioCutterTest {

    @Test
    fun `wav chunk parser and direct slicer handle preceding JUNK chunk and fade in out`() {
        val cacheDir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val srcWav = File(cacheDir, "test_junk_padded.wav")
        val dstWav = File(cacheDir, "test_junk_sliced.wav")

        val sampleRate = 44100
        val channels = 2
        val bitsPerSample = 16
        val totalSeconds = 3
        val totalFrames = sampleRate * totalSeconds
        val pcmDataSize = totalFrames * channels * 2

        val junkPayload = ByteArray(13) { 0x55 } // odd size 13 -> requires 1 pad byte in RIFF!
        val fmtChunkSize = 16
        val riffPayloadSize = 4 + (8 + 13 + 1) + (8 + fmtChunkSize) + (8 + pcmDataSize)

        val baos = ByteArrayOutputStream()
        fun writeAscii(s: String) = baos.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) = baos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeShortLE(v: Short) = baos.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v).array())

        writeAscii("RIFF")
        writeIntLE(riffPayloadSize)
        writeAscii("WAVE")

        // Odd-sized JUNK chunk before fmt
        writeAscii("JUNK")
        writeIntLE(junkPayload.size)
        baos.write(junkPayload)
        baos.write(0) // word-alignment pad byte

        // fmt chunk
        writeAscii("fmt ")
        writeIntLE(fmtChunkSize)
        writeShortLE(1) // PCM
        writeShortLE(channels.toShort())
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * channels * 2)
        writeShortLE((channels * 2).toShort())
        writeShortLE(bitsPerSample.toShort())

        // data chunk filled with constant +10000 amplitude across all samples
        writeAscii("data")
        writeIntLE(pcmDataSize)
        val pcmSampleBuf = ByteBuffer.allocate(pcmDataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames * channels) {
            pcmSampleBuf.putShort(10000.toShort())
        }
        baos.write(pcmSampleBuf.array())
        srcWav.writeBytes(baos.toByteArray())

        // Verify parseWavInfo skips JUNK+pad and reads fmt + data accurately
        val parsed = RandomAccessFile(srcWav, "r").use { AudioCutterEngine.parseWavInfo(it) }
        assertNotNull(parsed)
        assertEquals(1, parsed!!.audioFormat)
        assertEquals(2, parsed.channels)
        assertEquals(44100, parsed.sampleRate)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(pcmDataSize.toLong(), parsed.dataSize)

        // Slice 500ms..1500ms (1 second = 44100 frames) with fades enabled
        val sliceMeta = AudioCutterEngine.sliceWavDirectly(
            sourceFile = srcWav,
            destinationFile = dstWav,
            startMs = 500L,
            endMs = 1500L,
            fadeIn = true,
            fadeOut = true
        )
        assertTrue(sliceMeta.success)
        assertTrue(dstWav.exists())

        val slicedInfo = RandomAccessFile(dstWav, "r").use { AudioCutterEngine.parseWavInfo(it) }
        assertNotNull(slicedInfo)
        assertEquals(44100L * 4L, slicedInfo!!.dataSize)

        // Verify first sample faded near 0, midpoint stayed at 10000, final sample faded near 0
        RandomAccessFile(dstWav, "r").use { raf ->
            raf.seek(slicedInfo.dataOffset)
            val b0 = raf.read()
            val b1 = raf.read()
            val firstSample = ((b1 shl 8) or (b0 and 0xFF)).toShort().toInt()
            assertEquals("First sample should be faded to 0", 0, firstSample)

            raf.seek(slicedInfo.dataOffset + (slicedInfo.dataSize / 2L))
            val m0 = raf.read()
            val m1 = raf.read()
            val midSample = ((m1 shl 8) or (m0 and 0xFF)).toShort().toInt()
            assertEquals("Midpoint sample outside fade window must stay full amplitude", 10000, midSample)

            raf.seek(slicedInfo.dataOffset + slicedInfo.dataSize - 2L)
            val e0 = raf.read()
            val e1 = raf.read()
            val endSample = ((e1 shl 8) or (e0 and 0xFF)).toShort().toInt()
            assertEquals("Final sample should be faded to 0", 0, endSample)
        }

        srcWav.delete()
        dstWav.delete()
    }

    @Test
    fun `cue sheet parser and virtual track manager resolve last track duration and media item clipping`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = context.cacheDir
        val flacFile = File(cacheDir, "album_mix.flac").apply { writeBytes(ByteArray(4096)) }
        val cueFile = File(cacheDir, "album_mix.cue")

        val cueContent = """
            REM GENRE Electronic
            PERFORMER "Artist X"
            TITLE "Continuous Mix"
            FILE "album_mix.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Opening"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Main Groove"
                INDEX 01 01:30:00
              TRACK 03 AUDIO
                TITLE "Closing"
                INDEX 01 03:00:00
        """.trimIndent()
        cueFile.writeText(cueContent)

        val discovered = CueVirtualTrackManager.findCueSheetForAudioFile(flacFile)
        assertNotNull("Auto-discovery should match album_mix.cue to album_mix.flac", discovered)

        val baseTrack = DownloadedTrack(
            id = 77L,
            title = "album_mix",
            artist = "Unknown",
            album = "Unknown",
            durationSeconds = 240, // 4 minutes total
            localFilePath = flacFile.absolutePath
        )

        val virtualTracks = CueVirtualTrackManager.generateVirtualTracks(cueFile, baseTrack, context)
        assertEquals(3, virtualTracks.size)

        assertEquals(0L, virtualTracks[0].id)
        assertTrue(virtualTracks[0].tagsLoaded)
        assertEquals("Opening", virtualTracks[0].title)
        assertEquals(0L, virtualTracks[0].cueStartOffsetMs)
        assertEquals(90_000L, virtualTracks[0].cueDurationMs)

        assertEquals("Main Groove", virtualTracks[1].title)
        assertEquals(90_000L, virtualTracks[1].cueStartOffsetMs)
        assertEquals(90_000L, virtualTracks[1].cueDurationMs)

        // Final track fills remaining container duration (240s - 180s = 60s)
        assertEquals("Closing", virtualTracks[2].title)
        assertEquals(180_000L, virtualTracks[2].cueStartOffsetMs)
        assertEquals(60_000L, virtualTracks[2].cueDurationMs)

        // Verify ObsidianMediaItemFactory keeps start clipping even when duration == 0 on final fallback tracks
        val openEndedLastTrack = virtualTracks[2].copy(cueDurationMs = 0L)
        val item = ObsidianMediaItemFactory.buildMediaItem(
            context = context,
            entry = openEndedLastTrack.toQueueEntry(),
            uri = Uri.fromFile(flacFile)
        )
        assertEquals(180_000L, item.clippingConfiguration.startPositionMs)

        cueFile.delete()
        flacFile.delete()
    }

    @Test
    fun `dual deck engine clamps crossfade 1 to 12 seconds and tracks per-deck processors cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = ObsidianDualDeckEngine(context)

        engine.updateConfiguration(autoMixSec = 1.0f)
        assertEquals(1.0f, engine.autoMixDurationSec, 0.01f)
        engine.updateConfiguration(autoMixSec = 25.0f)
        assertEquals(12.0f, engine.autoMixDurationSec, 0.01f)

        val window1s = ObsidianDualDeckEngine.computeBeatAlignedCrossfadeWindowMs(
            outgoingBpm = 0f,
            incomingBpm = 0f,
            configuredSec = 1.0f,
            trackDurationMs = 120_000L
        )
        assertEquals(1000L, window1s)

        val deck1 = ExoPlayer.Builder(context).build()
        val deck2 = ExoPlayer.Builder(context).build()
        val proc1 = ObsidianDspEngine.createPcmAudioProcessor()
        val proc2 = ObsidianDspEngine.createPcmAudioProcessor()
        val pcmFormat = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT
        )
        proc1.configure(pcmFormat)
        proc2.configure(pcmFormat)

        engine.registerDeckProcessor(deck1, proc1)
        engine.registerDeckProcessor(deck2, proc2)

        // Unregistering deck2 must NOT remove deck1's processor from global DSP propagation
        engine.unregisterDeckProcessor(deck2)
        ObsidianDspEngine.updateDspState(ObsidianDspState(isMasterEnabled = true, preampGainDb = 3.0f))

        assertTrue("Deck 1 processor must remain responsive after Deck 2 unregister", proc1.isActive())

        engine.unregisterDeckProcessor(deck1)
        ObsidianDspEngine.updateDspState(ObsidianDspState(isMasterEnabled = false))
        deck1.release()
        deck2.release()
    }

    @Test
    fun `shuffle manager batch queue reorder and metadata sync keep queue intact`() {
        val manager = ShuffleManager()
        val tracks = (1..5).map { i ->
            DownloadedTrack(
                id = i.toLong(),
                title = "Track $i",
                artist = "Artist",
                album = "Album",
                durationSeconds = 180,
                isFavorite = false
            )
        }
        manager.setLibraryContext(tracks, startIndex = 0, shuffle = false)

        val q1 = tracks[1].toQueueEntry().copy(entryId = "q1")
        val q2 = tracks[2].toQueueEntry().copy(entryId = "q2")
        val q3 = tracks[3].toQueueEntry().copy(entryId = "q3")
        manager.replaceExplicitQueueEntries(listOf(q1, q2, q3))
        assertEquals(listOf("q1", "q2", "q3"), manager.getExplicitQueueEntries().map { it.entryId })

        // Reorder explicit queue (batch commit on drag drop)
        manager.replaceExplicitQueueEntries(listOf(q3, q1, q2))
        assertEquals(listOf("q3", "q1", "q2"), manager.getExplicitQueueEntries().map { it.entryId })

        // Reorder upcoming entries in playback context (keeping played position intact)
        val upcomingBefore = manager.getUpcomingQueueEntries()
        assertFalse(upcomingBefore.isEmpty())
        val reversedUpcoming = upcomingBefore.reversed()
        manager.replaceUpcomingEntries(reversedUpcoming)
        assertEquals(reversedUpcoming.map { it.entryId }, manager.getUpcomingQueueEntries().map { it.entryId })

        // Toggle favorite via updateTrackMetadataInState without clearing queue order
        val favoritedTrack2 = tracks[1].copy(isFavorite = true)
        manager.updateTrackMetadataInState(favoritedTrack2)

        assertTrue(manager.getExplicitQueueEntries().first { it.entryId == "q1" }.track.isFavorite)
        assertTrue(manager.getUpcomingQueueEntries().first { it.track.id == 2L }.track.isFavorite)
    }
}

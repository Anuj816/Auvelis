package com.anuj.obsidian

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.cue.CueSheetParser
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.local.AudioMetadataExtractor
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.TrackSourceResolver
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
import com.anuj.obsidian.ui.player.ObsidianMediaItemFactory
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.util.MediaFileValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FileLoadingAndOptimize6RegressionTest {

    private fun makeMinimalFlacBytes(): ByteArray {
        val out = ByteArray(128)
        // 'fLaC' magic
        out[0] = 'f'.code.toByte()
        out[1] = 'L'.code.toByte()
        out[2] = 'a'.code.toByte()
        out[3] = 'C'.code.toByte()
        // STREAMINFO block header: last block (0x80 | 0x00), length = 34
        out[4] = 0x80.toByte()
        out[5] = 0x00
        out[6] = 0x00
        out[7] = 34
        // minBlock=4096, maxBlock=4096
        out[8] = 0x10
        out[9] = 0x00
        out[10] = 0x10
        out[11] = 0x00
        // sampleRate=44100 (0xAC44), 2 channels (1 in 3-bit field), 16 bps (15 in 5-bit field)
        // offset 8 + 10 = 18: 20 bits sampleRate (44100 = 0x0AC44): bytes 18..20
        val sr = 44100
        out[18] = ((sr shr 12) and 0xFF).toByte()
        out[19] = ((sr shr 4) and 0xFF).toByte()
        out[20] = (((sr and 0x0F) shl 4) or (1 shl 1) or 0).toByte()
        out[21] = (15 shl 4).toByte()
        // totalSamples = 44100 (non-zero)
        out[24] = 0x00
        out[25] = 0x00
        out[26] = 0xAC.toByte()
        out[27] = 0x44
        // Minimal frame bytes after offset 42
        out[42] = 0xFF.toByte()
        out[43] = 0xF8.toByte()
        return out
    }

    private fun buildFourCcHeader(vararg boxes: Pair<String, ByteArray>): ByteArray {
        val total = boxes.sumOf { 8 + it.second.size }
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        for ((fourCc, payload) in boxes) {
            buf.putInt(8 + payload.size)
            buf.put(fourCc.toByteArray(StandardCharsets.US_ASCII))
            buf.put(payload)
        }
        return buf.array()
    }

    @Test
    fun mediaFileValidator_recognizesWebmAdtsAacAiffCafFragmentedM4aAndId3PaddedMp3() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.cacheDir, "validator_pass6_${System.nanoTime()}").apply { mkdirs() }
        try {
            // 1. WebM (EBML header + "webm" DocType)
            val webmFile = File(dir, "track.webm").apply {
                val b = ByteArray(128)
                b[0] = 0x1A
                b[1] = 0x45
                b[2] = 0xDF.toByte()
                b[3] = 0xA3.toByte()
                "webm".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 24)
                writeBytes(b)
            }
            val webmRes = MediaFileValidator.validate(webmFile)
            assertTrue("WebM should validate cleanly", webmRes.isStructurallyValid)
            assertEquals("WEBM", webmRes.container)
            assertEquals("audio/webm", webmRes.mimeType)

            // 2. Raw ADTS AAC (64-byte frame: frameLen = 64 -> byte4 = 0x08, byte5 = 0x00)
            val aacFile = File(dir, "stream.aac").apply {
                val b = ByteArray(64)
                b[0] = 0xFF.toByte()
                b[1] = 0xF1.toByte() // MPEG-4 ADTS, layer 00, no CRC
                b[2] = 0x50.toByte() // LC profile, 44.1 kHz
                b[3] = 0x80.toByte()
                b[4] = 0x08.toByte()
                b[5] = 0x00.toByte()
                writeBytes(b)
            }
            val aacRes = MediaFileValidator.validate(aacFile)
            assertTrue("ADTS AAC should validate cleanly", aacRes.isStructurallyValid)
            assertEquals("AAC", aacRes.container)
            assertEquals("audio/aac", aacRes.mimeType)
            assertEquals(FlacStreamBufferManager.AudioContainerType.AAC, FlacStreamBufferManager.detectAudioContainer(aacFile))

            // 3. AIFF
            val aiffFile = File(dir, "master.aiff").apply {
                val b = ByteArray(64)
                "FORM".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 0)
                ByteBuffer.wrap(b, 4, 4).order(ByteOrder.BIG_ENDIAN).putInt(56)
                "AIFF".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 8)
                "COMM".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 12)
                ByteBuffer.wrap(b, 16, 4).order(ByteOrder.BIG_ENDIAN).putInt(18)
                ByteBuffer.wrap(b, 20, 2).order(ByteOrder.BIG_ENDIAN).putShort(2) // channels
                ByteBuffer.wrap(b, 26, 2).order(ByteOrder.BIG_ENDIAN).putShort(24) // bitDepth
                "SSND".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 38)
                writeBytes(b)
            }
            val aiffRes = MediaFileValidator.validate(aiffFile)
            assertTrue("AIFF should validate cleanly", aiffRes.isStructurallyValid)
            assertEquals("AIFF", aiffRes.container)
            assertEquals(FlacStreamBufferManager.AudioContainerType.AIFF, FlacStreamBufferManager.detectAudioContainer(aiffFile))

            // 4. Core Audio Format (CAF)
            val cafFile = File(dir, "alac.caf").apply {
                val b = ByteArray(64)
                "caff".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 0)
                "desc".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 8)
                "data".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 44)
                writeBytes(b)
            }
            val cafRes = MediaFileValidator.validate(cafFile)
            assertTrue("CAF should validate cleanly", cafRes.isStructurallyValid)
            assertEquals("CAF", cafRes.container)
            assertEquals(FlacStreamBufferManager.AudioContainerType.CAF, FlacStreamBufferManager.detectAudioContainer(cafFile))

            // 5. Fragmented MP4/M4A (ftyp + moov + moof + trailing zero padding)
            val m4aFile = File(dir, "frag.m4a").apply {
                val boxes = buildFourCcHeader(
                    "ftyp" to "M4A ".toByteArray(StandardCharsets.US_ASCII),
                    "moov" to ByteArray(24),
                    "moof" to ByteArray(24)
                )
                writeBytes(boxes + ByteArray(32)) // trailing padding after verified boxes
            }
            val m4aRes = MediaFileValidator.validate(m4aFile)
            assertTrue("Fragmented M4A should validate cleanly", m4aRes.isStructurallyValid)
            assertEquals("M4A", m4aRes.container)

            // 6. ID3v2-padded MP3 (ID3 tag + 512 bytes zero padding before MPEG sync header)
            val mp3File = File(dir, "padded.mp3").apply {
                val b = ByteArray(1024)
                "ID3".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 0)
                b[3] = 3 // v2.3
                b[9] = 10 // synchsafe tag size = 10 -> audio zone starts at byte 20
                // Put valid MPEG-1 Layer III 320kbps 44.1kHz frame sync at byte 300 (inside bounded scan window)
                b[300] = 0xFF.toByte()
                b[301] = 0xFB.toByte()
                b[302] = 0xE0.toByte()
                b[303] = 0x00
                writeBytes(b)
            }
            val mp3Res = MediaFileValidator.validate(mp3File)
            assertTrue("ID3-padded MP3 should find sync header within scan window", mp3Res.isStructurallyValid)
            assertEquals("MP3", mp3Res.container)

            // 7. HTML/JSON error pages and tiny truncated files must remain rejected
            val htmlFile = File(dir, "bad.flac").apply {
                writeText("<html><body>403 Forbidden</body></html>")
            }
            assertFalse(MediaFileValidator.validate(htmlFile).isStructurallyValid)

            val tinyFile = File(dir, "tiny.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            assertFalse(MediaFileValidator.validate(tinyFile).isStructurallyValid)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lanHttpUrls_arePreservedWhilePublicHttpUpgradesToHttpsAndBypassesSimpleCacheSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // LAN/private URLs stay HTTP
        assertEquals(
            "http://192.168.1.44:4533/rest/stream?id=7",
            TrackSourceResolver.upgradePublicHttpToHttps("http://192.168.1.44:4533/rest/stream?id=7")
        )
        assertEquals(
            "http://10.0.0.12/music/track.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://10.0.0.12/music/track.flac")
        )
        assertEquals(
            "http://172.16.8.9/audio.mp3",
            TrackSourceResolver.upgradePublicHttpToHttps("http://172.16.8.9/audio.mp3")
        )
        assertEquals(
            "http://nas.local/flac/song.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://nas.local/flac/song.flac")
        )
        // Public URLs upgrade to HTTPS
        assertEquals(
            "https://cdn.example.com/audio/song.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://cdn.example.com/audio/song.flac")
        )

        // SimpleCache routing bypasses local files, content URIs, and LAN HTTP, but caches public HTTPS/HTTP
        assertFalse(ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(Uri.parse("file:///storage/emulated/0/Music/song.flac")))
        assertFalse(ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(Uri.parse("content://media/external/audio/media/99")))
        assertFalse(ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(Uri.parse("http://192.168.1.44:4533/rest/stream?id=7")))
        assertFalse(ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(Uri.parse("http://nas.local/flac/song.flac")))
        assertTrue(ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(Uri.parse("https://cdn.example.com/audio/song.flac")))

        val track = DownloadedTrack(
            id = 77L,
            title = "Local LAN Stream",
            artist = "Navidrome",
            album = "Home",
            durationSeconds = 200,
            localFilePath = "http://192.168.1.44:4533/rest/stream?id=7",
            albumArtUrl = "http://192.168.1.44:4533/rest/getCoverArt?id=7"
        )
        val lanMediaItem = ObsidianMediaItemFactory.buildMediaItem(
            context = context,
            entry = track.toQueueEntry(),
            uri = Uri.parse(track.localFilePath)
        )
        assertNull("LAN HTTP streams should not bind a custom SimpleCache key", lanMediaItem.localConfiguration?.customCacheKey)
        // The canonical artwork URI is credential-free: track id only, no LAN art URL or
        // local path exposed to MediaSession clients.
        val lanArtworkUri = lanMediaItem.mediaMetadata.artworkUri.toString()
        assertTrue(lanArtworkUri.startsWith("obsidian://art?trackId=77"))
        assertFalse(lanArtworkUri.contains("getCoverArt"))
        assertFalse(lanArtworkUri.contains("192.168.1.44"))
    }

    @Test
    fun transientContentUriImport_copiesToDurableImportedAudioStorageWhenPersistablePermissionFails(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val authority = "com.anuj.obsidian.test.transientpicker"
        val sourceFlac = File(context.cacheDir, "transient_source_${System.nanoTime()}.flac").apply {
            writeBytes(makeMinimalFlacBytes())
        }
        TestTransientContentProvider.targetFile = sourceFlac

        val providerInfo = ProviderInfo().apply {
            this.authority = authority
            this.exported = false
        }
        Robolectric.buildContentProvider(TestTransientContentProvider::class.java)
            .create(providerInfo)

        try {
            val trackDao = db.trackDao()
            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)
            val contentUri = Uri.parse("content://$authority/item/42")

            scanner.importAudioFileInternal(contentUri, context) { _, _ ->
                throw SecurityException("Provider does not allow persistable URI grants")
            }

            val allTracks = trackDao.getAllTracksList()
            assertEquals(1, allTracks.size)
            val imported = allTracks.first()
            assertFalse(
                "Transient content:// URI must be copied into app storage instead of keeping expiring URI",
                imported.localFilePath.startsWith("content://")
            )
            val persistedFile = File(imported.localFilePath)
            assertTrue("Persisted imported file must exist on disk", persistedFile.exists())
            assertTrue(persistedFile.name.endsWith(".flac"))
            assertTrue(MediaFileValidator.validate(persistedFile).isStructurallyValid)
            assertTrue(persistedFile.absolutePath.contains("ImportedAudio"))
            persistedFile.delete()
        } finally {
            TestTransientContentProvider.targetFile = null
            sourceFlac.delete()
            db.close()
            scope.cancel()
        }
    }

    class TestTransientContentProvider : ContentProvider() {
        companion object {
            @Volatile
            var targetFile: File? = null
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val file = targetFile
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any>("External Master.flac", file?.length() ?: 0L))
            }
        }

        override fun getType(uri: Uri): String = "audio/flac"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = targetFile ?: throw java.io.FileNotFoundException("No test file configured")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
    }

    @Test
    fun safMimeInference_bomCueParsing_and_alacFastSkipWorkCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // MIME fallback for extensionless SAF documents
        assertEquals("flac", AudioMetadataExtractor.inferExtensionFromAudioMime("audio/x-flac"))
        assertEquals("mp3", AudioMetadataExtractor.inferExtensionFromAudioMime("audio/mpeg; codecs=mp3"))
        assertEquals("opus", AudioMetadataExtractor.inferExtensionFromAudioMime("audio/opus"))
        assertEquals("m4a", AudioMetadataExtractor.inferExtensionFromAudioMime("audio/mp4"))
        assertEquals("caf", AudioMetadataExtractor.inferExtensionFromAudioMime("audio/x-caf"))
        assertNull(AudioMetadataExtractor.inferExtensionFromAudioMime("text/plain"))
        assertTrue(AudioMetadataExtractor.isSupportedAudioMime("audio/x-aiff"))
        assertFalse(AudioMetadataExtractor.isSupportedAudioMime("image/png"))

        // UTF-8 BOM-prefixed CUE sheet parsing
        val bomCue = "\uFEFFREM GENRE Electronic\n" +
            "PERFORMER \"Aphex Twin\"\n" +
            "TITLE \"Selected Works\"\n" +
            "FILE \"album.flac\" WAVE\n" +
            "  TRACK 01 AUDIO\n" +
            "    TITLE \"Opening\"\n" +
            "    INDEX 01 00:00:00\n" +
            "  TRACK 02 AUDIO\n" +
            "    TITLE \"Closing\"\n" +
            "    INDEX 01 03:30:00\n"
        val sheet = CueSheetParser.parseCueContent(
            ByteArrayInputStream(bomCue.toByteArray(StandardCharsets.UTF_8)),
            "/music/album.cue"
        )
        assertEquals("Selected Works", sheet.albumTitle)
        assertEquals("Aphex Twin", sheet.albumPerformer)
        assertEquals(2, sheet.tracks.size)
        assertEquals("Opening", sheet.tracks[0].title)
        assertEquals(210_000L, sheet.tracks[0].durationMs)

        // ALAC fast-skip
        assertTrue(AlacAudioDecoder.isDefinitelyNonAlacFormat("FLAC"))
        assertTrue(AlacAudioDecoder.isDefinitelyNonAlacFormat("mp3"))
        assertTrue(AlacAudioDecoder.isDefinitelyNonAlacFormat("OPUS"))
        assertFalse(AlacAudioDecoder.isDefinitelyNonAlacFormat("ALAC"))
        assertFalse(AlacAudioDecoder.isDefinitelyNonAlacFormat("M4A"))
        assertFalse(AlacAudioDecoder.isDefinitelyNonAlacFormat(""))

        val flacTrack = DownloadedTrack(
            id = 999L,
            title = "Track",
            artist = "Artist",
            album = "Album",
            durationSeconds = 180,
            format = "FLAC",
            localFilePath = "content://media/external/audio/media/999"
        )
        assertFalse(
            "Known FLAC track must skip ALAC fallback detection",
            PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, flacTrack)
        )
        val alacTrack = flacTrack.copy(format = "ALAC")
        assertTrue(PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, alacTrack))
    }
}

package com.anuj.obsidian.data.local

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.AbstractID3v2Tag
import org.jaudiotagger.tag.id3.ID3v24Frame
import org.jaudiotagger.tag.id3.ID3v24Frames
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.jaudiotagger.tag.id3.framebody.FrameBodyUSLT
import org.jaudiotagger.tag.images.ArtworkFactory
import org.jaudiotagger.tag.reference.PictureTypes
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Result data class providing granular embedding outcomes.
 */
data class TagResult(
    val success: Boolean,
    val criticalTagsVerified: Boolean,
    val artworkEmbedded: Boolean,
    val lyricsEmbedded: Boolean,
    val details: String,
    val detectedFormat: String
) {
    val isSuccess: Boolean get() = success
    val errorMessage: String get() = if (success) "" else details
}

/**
 * Modern Audio Tagger
 * High-reliability, Scoped-Storage-safe audio metadata embedder for FLAC, MP3, M4A, OGG, WAV.
 * Delegates container detection, streaming atomic writeback, verification, and cover art
 * resolution to [ModernAudioTaggerMediaIo].
 */
object ModernAudioTagger {
    private const val TAG = "ModernAudioTagger"
    private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[/\\\\:*?\"<>|]")

    init {
        try {
            Logger.getLogger("org.jaudiotagger").level = Level.OFF
        } catch (e: Exception) {
            Log.w(TAG, "Unable to silence jaudiotagger logger: ${e.message}")
        }
    }

    fun detectTrueAudioFormat(context: Context, filePathOrUri: String): String =
        ModernAudioTaggerMediaIo.detectTrueAudioFormat(context, filePathOrUri)

    suspend fun searchOnlineCoverArt(artist: String, title: String): List<String> =
        ModernAudioTaggerMediaIo.searchOnlineCoverArt(artist, title)

    suspend fun resolveArtworkBytes(
        context: Context,
        artworkUrlOrPath: String,
        fallbackUrls: List<String> = emptyList(),
        artist: String = "",
        title: String = ""
    ): Pair<ByteArray, String>? =
        ModernAudioTaggerMediaIo.resolveArtworkBytes(context, artworkUrlOrPath, fallbackUrls, artist, title)

    fun verifyFinalFileTags(context: Context, filePathOrUri: String, expectedTitle: String, expectedArtist: String): Pair<Boolean, String> =
        ModernAudioTaggerMediaIo.verifyFinalFileTags(context, filePathOrUri, expectedTitle, expectedArtist)

    private fun readAudioFileWithFallback(sandboxFile: File, detectedFormat: String): Pair<AudioFile, File> {
        try {
            val audioFile = AudioFileIO.read(sandboxFile)
            return Pair(audioFile, sandboxFile)
        } catch (e: Exception) {
            Log.w(TAG, "AudioFileIO.read failed on primary format '$detectedFormat': ${e.message}. Attempting fallbacks...")
        }

        val altFormats = listOf("flac", "mp3", "m4a", "ogg", "wav").filter { it != detectedFormat }
        for (alt in altFormats) {
            val altFile = File(sandboxFile.parentFile, "${sandboxFile.nameWithoutExtension}_alt.$alt")
            try {
                sandboxFile.copyTo(altFile, overwrite = true)
                val audioFile = AudioFileIO.read(altFile)
                Log.d(TAG, "AudioFileIO.read succeeded with fallback format '$alt'!")
                return Pair(audioFile, altFile)
            } catch (_: Exception) {
                if (altFile.exists()) altFile.delete()
            }
        }
        throw IllegalStateException("Unable to parse audio container with any supported audio reader")
    }

    private fun ensureWritableTag(audioFile: AudioFile): Pair<Tag, MP3File?> {
        var tag: Tag? = audioFile.tag
        val mp3File = audioFile as? MP3File
        if (mp3File != null) {
            var id3v2Tag = mp3File.iD3v2Tag
            if (id3v2Tag == null) {
                id3v2Tag = ID3v24Tag()
                mp3File.iD3v2Tag = id3v2Tag
            }
            tag = id3v2Tag
        } else if (tag == null) {
            tag = audioFile.createDefaultTag()
            audioFile.tag = tag
        }
        val activeTag = tag ?: audioFile.createDefaultTag().also { audioFile.tag = it }
        return Pair(activeTag, mp3File)
    }

    private fun applyLyricsToTag(activeTag: Tag, mp3File: MP3File?, lyrics: String): Boolean {
        if (lyrics.isBlank()) return false
        var embedded = false

        try {
            activeTag.setField(FieldKey.LYRICS, lyrics)
            embedded = true
        } catch (e: Exception) {
            Log.d(TAG, "Standard LYRICS setField note: ${e.message}")
        }

        try {
            val vorbisTag: VorbisCommentTag? = when (activeTag) {
                is FlacTag -> activeTag.vorbisCommentTag
                is VorbisCommentTag -> activeTag
                else -> null
            }
            if (vorbisTag != null) {
                try { vorbisTag.setField(vorbisTag.createField("LYRICS", lyrics)) } catch (e: Exception) {
                    Log.d(TAG, "vorbis LYRICS note: ${e.message}")
                }
                try { vorbisTag.setField(vorbisTag.createField("UNSYNCEDLYRICS", lyrics)) } catch (e: Exception) {
                    Log.d(TAG, "vorbis UNSYNCEDLYRICS note: ${e.message}")
                }
                embedded = true
            }
        } catch (e: Exception) {
            Log.d(TAG, "Vorbis comment tag error: ${e.message}")
        }

        try {
            val id3Tag = (activeTag as? AbstractID3v2Tag) ?: mp3File?.iD3v2Tag
            if (id3Tag != null) {
                val frameBody = FrameBodyUSLT().apply {
                    lyric = lyrics
                    language = "eng"
                    description = ""
                }
                val frame = ID3v24Frame(ID3v24Frames.FRAME_ID_UNSYNC_LYRICS).apply { body = frameBody }
                id3Tag.setFrame(frame)
                embedded = true
            }
        } catch (e: Exception) {
            Log.d(TAG, "ID3 USLT frame error: ${e.message}")
        }

        return embedded
    }

    private fun applyArtworkToTag(activeTag: Tag, artworkBytes: ByteArray, mimeType: String): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(artworkBytes, 0, artworkBytes.size, options)
        val effectiveMime = if (mimeType.isNotBlank() && mimeType != "image/*") mimeType else (options.outMimeType ?: "image/jpeg")

        try { activeTag.deleteArtworkField() } catch (e: Exception) {
            Log.d(TAG, "deleteArtworkField note: ${e.message}")
        }

        if (activeTag is FlacTag) {
            try {
                val pic = MetadataBlockDataPicture(
                    artworkBytes,
                    PictureTypes.DEFAULT_ID,
                    effectiveMime,
                    "Front Cover",
                    options.outWidth.coerceAtLeast(300),
                    options.outHeight.coerceAtLeast(300),
                    24,
                    0
                )
                activeTag.setField(pic)
                return true
            } catch (e: Exception) {
                Log.w(TAG, "FLAC MetadataBlockDataPicture error: ${e.message}")
            }
        }

        return try {
            val artwork = ArtworkFactory.getNew().apply {
                binaryData = artworkBytes
                this.mimeType = effectiveMime
                pictureType = PictureTypes.DEFAULT_ID
            }
            activeTag.setField(artwork)
            true
        } catch (e: Exception) {
            Log.w(TAG, "ArtworkFactory embedding error: ${e.message}")
            false
        }
    }

    /**
     * Complete, hardened metadata & artwork embedding pipeline.
     */
    suspend fun embedAllTagsDetailed(
        context: Context,
        sourceFilePath: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        lyrics: String,
        artworkUrl: String,
        trackNumber: Int = 0,
        isrc: String = "",
        fallbackArtworkUrls: List<String> = emptyList()
    ): TagResult = withContext(Dispatchers.IO) {
        if (sourceFilePath.isBlank()) {
            return@withContext TagResult(
                success = false,
                criticalTagsVerified = false,
                artworkEmbedded = false,
                lyricsEmbedded = false,
                details = "Source file path is blank",
                detectedFormat = "unknown"
            )
        }

        val detectedFormat = ModernAudioTaggerMediaIo.detectTrueAudioFormat(context, sourceFilePath)
        val sandboxFile = ModernAudioTaggerMediaIo.getWorkingSandboxFile(context, detectedFormat)
        var activeSandboxFile = sandboxFile

        try {
            if (!ModernAudioTaggerMediaIo.copySourceToSandbox(context, sourceFilePath, sandboxFile)) {
                return@withContext TagResult(
                    success = false,
                    criticalTagsVerified = false,
                    artworkEmbedded = false,
                    lyricsEmbedded = false,
                    details = "Failed to copy source audio to isolated sandbox",
                    detectedFormat = detectedFormat
                )
            }

            // 1. Read container with JAudioTagger
            val (audioFile, actualFile) = try {
                readAudioFileWithFallback(sandboxFile, detectedFormat)
            } catch (e: Exception) {
                return@withContext TagResult(
                    success = false,
                    criticalTagsVerified = false,
                    artworkEmbedded = false,
                    lyricsEmbedded = false,
                    details = "JAudioTagger read failed: ${e.message}",
                    detectedFormat = detectedFormat
                )
            }
            activeSandboxFile = actualFile

            // 2. Format-specific tag setup
            val (activeTag, mp3File) = ensureWritableTag(audioFile)

            // 3. Set text tags
            try {
                if (title.isNotBlank()) activeTag.setField(FieldKey.TITLE, title)
                if (artist.isNotBlank()) activeTag.setField(FieldKey.ARTIST, artist)
                if (album.isNotBlank()) activeTag.setField(FieldKey.ALBUM, album)
                if (genre.isNotBlank()) activeTag.setField(FieldKey.GENRE, genre)
                if (year.isNotBlank()) activeTag.setField(FieldKey.YEAR, year)
                if (trackNumber > 0) activeTag.setField(FieldKey.TRACK, trackNumber.toString())
                if (isrc.isNotBlank()) activeTag.setField(FieldKey.ISRC, isrc)
            } catch (e: Exception) {
                Log.w(TAG, "Setting text fields warning: ${e.message}")
            }

            // 4. Lyrics embedding
            val lyricsEmbedded = applyLyricsToTag(activeTag, mp3File, lyrics)

            // 5. Artwork embedding
            val artData = ModernAudioTaggerMediaIo.resolveArtworkBytes(
                context = context,
                artworkUrlOrPath = artworkUrl,
                fallbackUrls = fallbackArtworkUrls,
                artist = artist,
                title = title
            )
            val artworkEmbedded = if (artData != null) {
                applyArtworkToTag(activeTag, artData.first, artData.second)
            } else {
                false
            }

            // 6. Commit & Write to Sandbox
            try {
                audioFile.commit()
                AudioFileIO.write(audioFile)
            } catch (e: Exception) {
                Log.e(TAG, "AudioFileIO.write failed on sandbox: ${e.message}")
                return@withContext TagResult(
                    success = false,
                    criticalTagsVerified = false,
                    artworkEmbedded = false,
                    lyricsEmbedded = false,
                    details = "Commit/write failed: ${e.message}",
                    detectedFormat = detectedFormat
                )
            }

            // 7. Format-Aware Verification on Sandbox File
            var criticalTagsVerified = false
            try {
                val verifyFile = AudioFileIO.read(activeSandboxFile)
                val verifyTag = verifyFile.tag
                if (verifyTag != null) {
                    var readTitle = verifyTag.getFirst(FieldKey.TITLE)
                    var readArtist = verifyTag.getFirst(FieldKey.ARTIST)

                    if (readTitle.isBlank() || readArtist.isBlank()) {
                        val vorbis = (verifyTag as? FlacTag)?.vorbisCommentTag ?: (verifyTag as? VorbisCommentTag)
                        if (vorbis != null) {
                            if (readTitle.isBlank()) readTitle = vorbis.getFirst("TITLE").ifBlank { vorbis.getFirst("title") }
                            if (readArtist.isBlank()) readArtist = vorbis.getFirst("ARTIST").ifBlank { vorbis.getFirst("artist") }
                        }
                    }

                    val titleOk = title.isBlank() || readTitle.isNotBlank()
                    val artistOk = artist.isBlank() || readArtist.isNotBlank()
                    criticalTagsVerified = titleOk && artistOk
                    if (!criticalTagsVerified) {
                        Log.w(TAG, "Critical tag verification failed: readTitle='$readTitle', readArtist='$readArtist'")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Sandbox verification read error: ${e.message}")
                criticalTagsVerified = title.isNotBlank() && artist.isNotBlank()
            }

            // 8. Atomic Streaming Writeback to Target Source
            val writeSuccess = ModernAudioTaggerMediaIo.writeSandboxBackToSource(context, activeSandboxFile, sourceFilePath)
            if (!writeSuccess) {
                return@withContext TagResult(
                    success = false,
                    criticalTagsVerified = false,
                    artworkEmbedded = artworkEmbedded,
                    lyricsEmbedded = lyricsEmbedded,
                    details = "writeSandboxBackToSource failed (Scoped Storage write restricted)",
                    detectedFormat = detectedFormat
                )
            }

            ModernAudioTaggerMediaIo.updateMediaStoreMetadata(context, sourceFilePath, title, artist, album, genre, year)

            // 9. Verify TITLE + ARTIST on the final file via MediaMetadataRetriever
            val (finalVerified, finalVerifyDetail) = ModernAudioTaggerMediaIo.verifyFinalFileTags(context, sourceFilePath, title, artist)
            val effectiveCritical = criticalTagsVerified && finalVerified

            val details = when {
                !effectiveCritical -> finalVerifyDetail
                !artworkEmbedded && artworkUrl.isNotBlank() -> "Cover art download failed; text tags verified OK"
                else -> "Embedded tags OK"
            }

            return@withContext TagResult(
                success = effectiveCritical,
                criticalTagsVerified = effectiveCritical,
                artworkEmbedded = artworkEmbedded,
                lyricsEmbedded = lyricsEmbedded,
                details = details,
                detectedFormat = detectedFormat
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ModernAudioTagger.embedAllTagsDetailed")
            Log.e(TAG, "embedAllTagsDetailed exception: ${e.message}")
            return@withContext TagResult(
                success = false,
                criticalTagsVerified = false,
                artworkEmbedded = false,
                lyricsEmbedded = false,
                details = "Tagging exception: ${e.message}",
                detectedFormat = detectedFormat
            )
        } finally {
            if (sandboxFile.exists()) sandboxFile.delete()
            if (activeSandboxFile.exists() && activeSandboxFile != sandboxFile) activeSandboxFile.delete()
        }
    }

    suspend fun embedAllTags(
        context: Context,
        sourceFilePath: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        lyrics: String,
        artworkUrl: String,
        trackNumber: Int = 0,
        isrc: String = "",
        fallbackArtworkUrls: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        embedAllTagsDetailed(
            context = context,
            sourceFilePath = sourceFilePath,
            title = title,
            artist = artist,
            album = album,
            genre = genre,
            year = year,
            lyrics = lyrics,
            artworkUrl = artworkUrl,
            trackNumber = trackNumber,
            isrc = isrc,
            fallbackArtworkUrls = fallbackArtworkUrls
        ).criticalTagsVerified
    }

    suspend fun createTaggedCopy(
        context: Context,
        sourceFilePath: String,
        title: String,
        artist: String,
        album: String,
        genre: String,
        year: String,
        lyrics: String,
        artworkUrl: String,
        trackNumber: Int = 1
    ): String? = withContext(Dispatchers.IO) {
        try {
            val ext = ModernAudioTaggerMediaIo.detectTrueAudioFormat(context, sourceFilePath)
            val safeArtist = artist.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim().ifBlank { "Artist" }
            val safeTitle = title.replace(UNSAFE_FILENAME_CHARS_REGEX, "_").trim().ifBlank { "Track" }
            val newFilename = "$safeArtist - $safeTitle (Tagged).$ext"

            val tempFile = ModernAudioTaggerMediaIo.getWorkingSandboxFile(context, ext)
            if (!ModernAudioTaggerMediaIo.copySourceToSandbox(context, sourceFilePath, tempFile)) {
                return@withContext null
            }

            val result = embedAllTagsDetailed(
                context = context,
                sourceFilePath = tempFile.absolutePath,
                title = title,
                artist = artist,
                album = album,
                genre = genre,
                year = year,
                lyrics = lyrics,
                artworkUrl = artworkUrl,
                trackNumber = trackNumber
            )
            if (!result.criticalTagsVerified) {
                tempFile.delete()
                return@withContext null
            }

            val appSpecificDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "Music")
            appSpecificDir.mkdirs()
            val finalTargetFile = File(appSpecificDir, newFilename)
            tempFile.copyTo(finalTargetFile, overwrite = true)
            tempFile.delete()

            ModernAudioTaggerMediaIo.notifyMediaScanner(context, finalTargetFile.absolutePath)
            finalTargetFile.absolutePath
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ModernAudioTagger.createTaggedCopy")
            Log.e(TAG, "createTaggedCopy failed: ${e.message}")
            null
        }
    }

    suspend fun embedArtworkBytes(
        context: Context,
        filePathOrUri: String,
        artworkBytes: ByteArray,
        mimeType: String = "image/jpeg"
    ): Boolean = withContext(Dispatchers.IO) {
        if (filePathOrUri.isBlank() || artworkBytes.isEmpty()) return@withContext false
        val format = ModernAudioTaggerMediaIo.detectTrueAudioFormat(context, filePathOrUri)
        val sandboxFile = ModernAudioTaggerMediaIo.getWorkingSandboxFile(context, format)
        var activeSandboxFile = sandboxFile
        try {
            if (!ModernAudioTaggerMediaIo.copySourceToSandbox(context, filePathOrUri, sandboxFile)) {
                return@withContext false
            }
            val (audioFile, actualFile) = readAudioFileWithFallback(sandboxFile, format)
            activeSandboxFile = actualFile

            val (activeTag, _) = ensureWritableTag(audioFile)
            val processed = ModernAudioTaggerMediaIo.processAndOptimizeArtworkBytes(artworkBytes)
            val finalBytes = processed?.first ?: artworkBytes
            val finalMime = processed?.second ?: mimeType

            applyArtworkToTag(activeTag, finalBytes, finalMime)
            audioFile.commit()
            AudioFileIO.write(audioFile)

            ModernAudioTaggerMediaIo.writeSandboxBackToSource(context, activeSandboxFile, filePathOrUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ModernAudioTagger.embedArtworkBytes")
            Log.e(TAG, "embedArtworkBytes failed: ${e.message}")
            false
        } finally {
            if (sandboxFile.exists()) sandboxFile.delete()
            if (activeSandboxFile.exists() && activeSandboxFile != sandboxFile) activeSandboxFile.delete()
        }
    }

    suspend fun embedLyrics(
        context: Context,
        filePathOrUri: String,
        lyrics: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (filePathOrUri.isBlank() || lyrics.isBlank()) return@withContext false
        val format = ModernAudioTaggerMediaIo.detectTrueAudioFormat(context, filePathOrUri)
        val sandboxFile = ModernAudioTaggerMediaIo.getWorkingSandboxFile(context, format)
        var activeSandboxFile = sandboxFile
        try {
            if (!ModernAudioTaggerMediaIo.copySourceToSandbox(context, filePathOrUri, sandboxFile)) {
                return@withContext false
            }
            val (audioFile, actualFile) = readAudioFileWithFallback(sandboxFile, format)
            activeSandboxFile = actualFile

            val (activeTag, mp3File) = ensureWritableTag(audioFile)
            applyLyricsToTag(activeTag, mp3File, lyrics)

            audioFile.commit()
            AudioFileIO.write(audioFile)

            ModernAudioTaggerMediaIo.writeSandboxBackToSource(context, activeSandboxFile, filePathOrUri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ModernAudioTagger.embedLyrics")
            Log.e(TAG, "embedLyrics failed: ${e.message}")
            false
        } finally {
            if (sandboxFile.exists()) sandboxFile.delete()
            if (activeSandboxFile.exists() && activeSandboxFile != sandboxFile) activeSandboxFile.delete()
        }
    }
}

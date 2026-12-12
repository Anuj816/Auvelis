package com.anuj.obsidian

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.wav.WavExtractor
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.player.AudioPlayerFormatInspector
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.util.AlacContainerParser
import com.anuj.obsidian.util.AlacContainerType
import com.anuj.obsidian.util.AlacDecodeResult
import com.anuj.obsidian.util.AlacInspectResult
import com.anuj.obsidian.util.AppleAlacReferenceDecoder
import com.anuj.obsidian.util.MediaFileValidator
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlacPlaybackVerificationTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "alac_test_suite_${System.nanoTime()}").apply { mkdirs() }
        // Start each test with a clean ALAC cache directory
        File(context.cacheDir, "alac_pcm").deleteRecursively()
        File(context.cacheDir, "alac_stage").deleteRecursively()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        File(context.cacheDir, "alac_pcm").deleteRecursively()
        File(context.cacheDir, "alac_stage").deleteRecursively()
    }

    // ============================================================================================
    // Real FFmpeg ALAC Generation & Bit-for-Bit Verification Helpers
    // ============================================================================================

    private fun requireFfmpeg() {
        val ffmpeg = File("/usr/bin/ffmpeg")
        assumeTrue("Requires /usr/bin/ffmpeg for real ALAC test corpus generation", ffmpeg.exists() && ffmpeg.canExecute())
    }

    private fun runFfmpeg(vararg args: String) {
        val cmd = listOf("/usr/bin/ffmpeg", "-y", "-hide_banner", "-loglevel", "error") + args.toList()
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        assertEquals("ffmpeg failed ($cmd): $output", 0, exitCode)
    }

    /**
     * Generates a real ALAC file using ffmpeg with distinct per-channel harmonic + chirp content
     * (exercising predictor modes, adaptive Golomb-Rice coding, channel decorrelation, shift-off
     * bytes, and partial trailing frames) and extracts ffmpeg's own decoded reference PCM.
     */
    private fun generateAlacAndReferencePcm(
        fileName: String,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        durationSec: String = "0.65",
        extraOutputArgs: List<String> = emptyList()
    ): Pair<File, ByteArray> {
        requireFfmpeg()
        val alacFile = File(tempDir, fileName)
        val refPcmFile = File(tempDir, "$fileName.ref.pcm")

        // Build distinct frequency per channel so any channel swap or mono downmix fails bit-for-bit check
        val channelLayout = when (channels) {
            1 -> "mono"
            2 -> "stereo"
            3 -> "3.0"
            4 -> "4.0"
            5 -> "5.0"
            6 -> "5.1"
            7 -> "6.1(back)"
            8 -> "7.1(wide)"
            else -> error("Unsupported channel count $channels")
        }
        val filterInputs = (0 until channels).joinToString(";") { ch ->
            val freq = 220 + ch * 173
            "sine=frequency=$freq:sample_rate=$sampleRate:duration=$durationSec[c$ch]"
        }
        val mergeInputs = (0 until channels).joinToString("") { "[c$it]" }
        val filterComplex = "$filterInputs;${mergeInputs}amerge=inputs=$channels,aformat=channel_layouts=$channelLayout[out]"

        val sampleFmt = if (bitDepth == 16) "s16p" else "s32p"
        val pcmCodec = if (bitDepth == 16) "pcm_s16le" else "pcm_s24le"
        val pcmFormat = if (bitDepth == 16) "s16le" else "s24le"

        val encodeArgs = mutableListOf(
            "-filter_complex", filterComplex,
            "-map", "[out]",
            "-c:a", "alac",
            "-sample_fmt", sampleFmt,
            "-ar", sampleRate.toString()
        )
        encodeArgs.addAll(extraOutputArgs)
        encodeArgs.add(alacFile.absolutePath)
        runFfmpeg(*encodeArgs.toTypedArray())
        assertTrue("Generated ALAC file missing or empty: $alacFile", alacFile.exists() && alacFile.length() > 64L)

        // Decode the generated ALAC file using ffmpeg itself as the ground-truth PCM reference
        runFfmpeg(
            "-i", alacFile.absolutePath,
            "-f", pcmFormat,
            "-acodec", pcmCodec,
            refPcmFile.absolutePath
        )
        val refPcm = refPcmFile.readBytes()
        assertTrue("Reference PCM empty for $fileName", refPcm.isNotEmpty())
        return alacFile to refPcm
    }

    /**
     * Verifies the decoded WAV file is directly parseable and readable by Android Media3's real
     * [WavExtractor], checking sample rate, channel count, PCM encoding, and total PCM bytes.
     */
    @OptIn(UnstableApi::class)
    private fun verifyMedia3WavExtractorPlayable(
        wavFile: File,
        expectedSampleRate: Int,
        expectedChannels: Int,
        expectedBitsPerSample: Int,
        expectedPcmBytes: ByteArray
    ) {
        val extractor = WavExtractor()
        var capturedFormat: Format? = null
        val capturedPcm = ByteArrayOutputStream(expectedPcmBytes.size)

        val trackOutput = object : TrackOutput {
            override fun format(format: Format) {
                capturedFormat = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val buf = ByteArray(length)
                val read = input.read(buf, 0, length)
                if (read > 0) capturedPcm.write(buf, 0, read)
                return read
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                val buf = ByteArray(length)
                data.readBytes(buf, 0, length)
                capturedPcm.write(buf, 0, length)
            }

            override fun sampleMetadata(
                timeUs: Long,
                flags: Int,
                size: Int,
                offset: Int,
                cryptoData: TrackOutput.CryptoData?
            ) = Unit
        }

        val extractorOutput = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = trackOutput
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        }

        extractor.init(extractorOutput)
        FileInputStream(wavFile).use { fis ->
            val reader = DataReader { buffer, offset, length ->
                val n = fis.read(buffer, offset, length)
                if (n == -1) C.RESULT_END_OF_INPUT else n
            }
            val input = DefaultExtractorInput(reader, 0L, wavFile.length())
            assertTrue("Media3 WavExtractor refused to sniff ${wavFile.name}", extractor.sniff(input))
            input.resetPeekPosition()
            val posHolder = PositionHolder()
            while (true) {
                val res = extractor.read(input, posHolder)
                if (res == Extractor.RESULT_END_OF_INPUT) break
                assertEquals("Unexpected seek result from WavExtractor", Extractor.RESULT_CONTINUE, res)
            }
        }
        extractor.release()

        val fmt = capturedFormat
        assertNotNull("Media3 WavExtractor did not emit TrackOutput Format", fmt)
        assertEquals("Media3 sampleRate mismatch", expectedSampleRate, fmt!!.sampleRate)
        assertEquals("Media3 channelCount mismatch", expectedChannels, fmt.channelCount)
        val expectedEncoding = when (expectedBitsPerSample) {
            16 -> C.ENCODING_PCM_16BIT
            24 -> C.ENCODING_PCM_24BIT
            32 -> C.ENCODING_PCM_32BIT
            else -> error("Unexpected bitsPerSample $expectedBitsPerSample")
        }
        assertEquals("Media3 PCM encoding mismatch", expectedEncoding, fmt.pcmEncoding)
        assertArrayEquals(
            "Media3 WavExtractor PCM output differs from ffmpeg reference",
            expectedPcmBytes,
            capturedPcm.toByteArray()
        )
    }

    private fun assertBitExactAlacDecode(
        alacFile: File,
        expectedPcm: ByteArray,
        expectedContainer: AlacContainerType,
        expectedSampleRate: Int,
        expectedChannels: Int,
        expectedBitDepth: Int,
        allowMediaCodec: Boolean = false
    ): AlacDecodeResult.Success {
        val inspection = AlacAudioDecoder.inspectAlacFile(context, alacFile.absolutePath)
        assertTrue("Expected AlacInspectResult.Alac for ${alacFile.name}, got $inspection", inspection is AlacInspectResult.Alac)
        val info = (inspection as AlacInspectResult.Alac).info
        assertEquals(expectedContainer, info.containerType)
        assertEquals(expectedSampleRate, info.config.sampleRate)
        assertEquals(expectedChannels, info.config.numChannels)
        assertEquals(expectedBitDepth, info.config.bitDepth)
        assertTrue(AlacAudioDecoder.isAlacFile(context, alacFile.absolutePath))

        val fileValidation = MediaFileValidator.validate(alacFile)
        assertTrue("MediaFileValidator rejected ${alacFile.name}: ${fileValidation.failureReason}", fileValidation.isStructurallyValid)
        assertEquals("ALAC", fileValidation.container)
        assertEquals(expectedSampleRate, fileValidation.sampleRate)
        assertEquals(expectedChannels, fileValidation.channels)
        assertEquals(expectedBitDepth, fileValidation.bitDepth)

        val result = AlacAudioDecoder.decodeAlacWithDiagnostics(
            context = context,
            sourcePath = alacFile.absolutePath,
            allowMediaCodec = allowMediaCodec
        )
        assertTrue("Expected AlacDecodeResult.Success for ${alacFile.name}, got $result", result is AlacDecodeResult.Success)
        val success = result as AlacDecodeResult.Success

        assertEquals(expectedSampleRate, success.sampleRate)
        assertEquals(expectedChannels, success.channels)
        assertEquals(expectedBitDepth, success.sourceBitDepth)
        assertEquals(if (expectedBitDepth == 16) 16 else 24, success.outputBitDepth)

        val expectedFrameBytes = expectedChannels * (success.outputBitDepth / 8)
        assertEquals(expectedPcm.size.toLong() / expectedFrameBytes.toLong(), success.totalFrames)

        val wavBytes = success.wavFile.readBytes()
        assertTrue("WAV file too small", wavBytes.size > 44)
        val actualPcm = wavBytes.copyOfRange(44, wavBytes.size)
        assertEquals("Decoded PCM byte length mismatch for ${alacFile.name}", expectedPcm.size, actualPcm.size)
        assertArrayEquals("Decoded PCM is NOT bit-for-bit identical to ffmpeg reference for ${alacFile.name}", expectedPcm, actualPcm)

        verifyMedia3WavExtractorPlayable(
            wavFile = success.wavFile,
            expectedSampleRate = expectedSampleRate,
            expectedChannels = expectedChannels,
            expectedBitsPerSample = success.outputBitDepth,
            expectedPcmBytes = expectedPcm
        )
        return success
    }

    // ============================================================================================
    // Test Cases Covering All Required ALAC Matrix Configurations
    // ============================================================================================

    @Test
    fun `16-bit stereo 44_1kHz MP4 ALAC decodes bit-for-bit identically to ffmpeg`() {
        val (alacFile, refPcm) = generateAlacAndReferencePcm(
            fileName = "stereo_16bit_44100.m4a",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16
        )
        assertBitExactAlacDecode(alacFile, refPcm, AlacContainerType.MP4_M4A, 44100, 2, 16)
    }

    @Test
    fun `24-bit stereo 48kHz MP4 ALAC preserves full 24-bit depth without downgrading to 16-bit`() {
        val (alacFile, refPcm) = generateAlacAndReferencePcm(
            fileName = "stereo_24bit_48000.m4a",
            sampleRate = 48000,
            channels = 2,
            bitDepth = 24
        )
        val decoded = assertBitExactAlacDecode(alacFile, refPcm, AlacContainerType.MP4_M4A, 48000, 2, 24)
        assertEquals(24, decoded.outputBitDepth)
    }

    @Test
    fun `24-bit high-sample-rate 96kHz and 192kHz stereo MP4 ALAC decode bit-for-bit`() {
        val (alac96, ref96) = generateAlacAndReferencePcm(
            fileName = "hires_24bit_96000.m4a",
            sampleRate = 96000,
            channels = 2,
            bitDepth = 24,
            durationSec = "0.40"
        )
        assertBitExactAlacDecode(alac96, ref96, AlacContainerType.MP4_M4A, 96000, 2, 24)

        val (alac192, ref192) = generateAlacAndReferencePcm(
            fileName = "hires_24bit_192000.m4a",
            sampleRate = 192000,
            channels = 2,
            bitDepth = 24,
            durationSec = "0.25"
        )
        assertBitExactAlacDecode(alac192, ref192, AlacContainerType.MP4_M4A, 192000, 2, 24)
    }

    @Test
    fun `mono 16-bit and 24-bit ALAC decode bit-for-bit`() {
        val (mono16, ref16) = generateAlacAndReferencePcm(
            fileName = "mono_16bit_44100.m4a",
            sampleRate = 44100,
            channels = 1,
            bitDepth = 16
        )
        assertBitExactAlacDecode(mono16, ref16, AlacContainerType.MP4_M4A, 44100, 1, 16)

        val (mono24, ref24) = generateAlacAndReferencePcm(
            fileName = "mono_24bit_48000.m4a",
            sampleRate = 48000,
            channels = 1,
            bitDepth = 24
        )
        assertBitExactAlacDecode(mono24, ref24, AlacContainerType.MP4_M4A, 48000, 1, 24)
    }

    @Test
    fun `multichannel 3_0 and 5_1 and 7_1 ALAC preserve all channels in WAVE order without mono downmix`() {
        val (ch3, ref3) = generateAlacAndReferencePcm(
            fileName = "surround_3_0_16bit.m4a",
            sampleRate = 48000,
            channels = 3,
            bitDepth = 16,
            durationSec = "0.40"
        )
        assertBitExactAlacDecode(ch3, ref3, AlacContainerType.MP4_M4A, 48000, 3, 16)

        val (ch6, ref6) = generateAlacAndReferencePcm(
            fileName = "surround_5_1_24bit.m4a",
            sampleRate = 48000,
            channels = 6,
            bitDepth = 24,
            durationSec = "0.40"
        )
        assertBitExactAlacDecode(ch6, ref6, AlacContainerType.MP4_M4A, 48000, 6, 24)

        val (ch8, ref8) = generateAlacAndReferencePcm(
            fileName = "surround_7_1_24bit.m4a",
            sampleRate = 48000,
            channels = 8,
            bitDepth = 24,
            durationSec = "0.35"
        )
        assertBitExactAlacDecode(ch8, ref8, AlacContainerType.MP4_M4A, 48000, 8, 24)
    }

    @Test
    fun `MP4 ALAC with moov before mdat and metadata after config AND moov after mdat both decode bit-for-bit`() {
        val (fastStart, refFast) = generateAlacAndReferencePcm(
            fileName = "moov_before_mdat_with_tags.m4a",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 24,
            extraOutputArgs = listOf(
                "-movflags", "+faststart",
                "-metadata", "title=ALAC FastStart Master",
                "-metadata", "artist=Auvelis Test",
                "-metadata", "comment=alac metadata before mdat"
            )
        )
        assertBitExactAlacDecode(fastStart, refFast, AlacContainerType.MP4_M4A, 44100, 2, 24)

        val (moovEnd, refEnd) = generateAlacAndReferencePcm(
            fileName = "moov_after_mdat_with_tags.m4a",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 24,
            extraOutputArgs = listOf(
                "-metadata", "title=ALAC Moov At End",
                "-metadata", "album=Trailing Atom Test",
                "-metadata", "comment=alac metadata at file tail"
            )
        )
        assertBitExactAlacDecode(moovEnd, refEnd, AlacContainerType.MP4_M4A, 44100, 2, 24)
    }

    @Test
    fun `CAF container ALAC 16-bit stereo and 24-bit 96kHz and 24-bit 5_1 decode bit-for-bit`() {
        val (caf16, refCaf16) = generateAlacAndReferencePcm(
            fileName = "caf_16bit_44100.caf",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16
        )
        assertBitExactAlacDecode(caf16, refCaf16, AlacContainerType.CAF, 44100, 2, 16)

        val (caf24, refCaf24) = generateAlacAndReferencePcm(
            fileName = "caf_24bit_96000.caf",
            sampleRate = 96000,
            channels = 2,
            bitDepth = 24,
            durationSec = "0.35"
        )
        assertBitExactAlacDecode(caf24, refCaf24, AlacContainerType.CAF, 96000, 2, 24)

        val (caf51, refCaf51) = generateAlacAndReferencePcm(
            fileName = "caf_5_1_24bit_48000.caf",
            sampleRate = 48000,
            channels = 6,
            bitDepth = 24,
            durationSec = "0.35"
        )
        assertBitExactAlacDecode(caf51, refCaf51, AlacContainerType.CAF, 48000, 6, 24)
    }

    @Test
    fun `20-bit and 32-bit ALAC reference decoder outputs exact lossless PCM`() {
        // 1. 20-bit stereo uncompressed (escapeFlag=1) ALAC packet -> MSB-aligned 24-bit LE PCM
        val cookie20 = buildAlacCookie(frameLength = 4, bitDepth = 20, numChannels = 2, sampleRate = 48000)
        val dec20 = AppleAlacReferenceDecoder.create(cookie20)
        assertNotNull(dec20)
        val samples20L = intArrayOf(0x12345, -0x12345, 0x7FFFF, -0x80000)
        val samples20R = intArrayOf(-0x04321, 0x04321, 0x00001, -0x00001)
        val pkt20 = buildUncompressedStereoAlacPacket(20, samples20L, samples20R)
        val out20 = ByteArray(4 * 2 * 3)
        val frames20 = dec20!!.decodePacket(pkt20, pkt20.size, out20, 4)
        assertEquals(4, frames20)
        for (i in 0 until 4) {
            val lActual = readSigned24LE(out20, i * 6)
            val rActual = readSigned24LE(out20, i * 6 + 3)
            assertEquals("20-bit L sample #$i mismatch", samples20L[i] shl 4, lActual)
            assertEquals("20-bit R sample #$i mismatch", samples20R[i] shl 4, rActual)
        }

        // 2. 32-bit stereo uncompressed (escapeFlag=1) ALAC packet -> exact 32-bit LE PCM
        val cookie32 = buildAlacCookie(frameLength = 4, bitDepth = 32, numChannels = 2, sampleRate = 96000)
        val dec32 = AppleAlacReferenceDecoder.create(cookie32)
        assertNotNull(dec32)
        val samples32L = intArrayOf(0x12345678, -0x12345678, Int.MAX_VALUE, Int.MIN_VALUE)
        val samples32R = intArrayOf(-0x76543210, 0x01020304, 0, -1)
        val pkt32 = buildUncompressedStereoAlacPacket(32, samples32L, samples32R)
        val out32 = ByteArray(4 * 2 * 4)
        val frames32 = dec32!!.decodePacket(pkt32, pkt32.size, out32, 4)
        assertEquals(4, frames32)
        val bb = ByteBuffer.wrap(out32).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) {
            assertEquals("32-bit L sample #$i mismatch", samples32L[i], bb.int)
            assertEquals("32-bit R sample #$i mismatch", samples32R[i], bb.int)
        }
    }

    @Test
    fun `AAC m4a with literal alac text in metadata and LPCM caf are never misclassified as ALAC`() {
        requireFfmpeg()
        val aacFile = File(tempDir, "aac_with_alac_tags.m4a")
        runFfmpeg(
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=0.4",
            "-c:a", "aac", "-b:a", "192k",
            "-metadata", "title=alac ALAC Apple Lossless",
            "-metadata", "artist=alac",
            "-metadata", "comment=fake alac header text in metadata",
            aacFile.absolutePath
        )
        assertTrue(aacFile.exists() && aacFile.length() > 64L)
        assertFalse("AAC M4A must NOT be classified as ALAC", AlacAudioDecoder.isAlacFile(context, aacFile.absolutePath))
        val inspectAac = AlacContainerParser.inspect(aacFile)
        assertTrue("Expected NotAlac for AAC M4A, got $inspectAac", inspectAac is AlacInspectResult.NotAlac)
        assertEquals("mp4a", (inspectAac as AlacInspectResult.NotAlac).detectedCodec)

        val mislabeledTrack = DownloadedTrack(
            id = 501L,
            title = "AAC Track",
            artist = "Tester",
            album = "Test",
            durationSeconds = 1,
            localFilePath = aacFile.absolutePath,
            format = "ALAC" // Even with stale wrong DB metadata!
        )
        assertFalse(
            "PlayerErrorRecoveryCoordinator must not treat real AAC file as ALAC",
            PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, mislabeledTrack)
        )

        val lpcmCaf = File(tempDir, "lpcm_not_alac.caf")
        runFfmpeg(
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=0.3",
            "-c:a", "pcm_s16be",
            lpcmCaf.absolutePath
        )
        assertFalse("LPCM CAF must NOT be classified as ALAC", AlacAudioDecoder.isAlacFile(context, lpcmCaf.absolutePath))
        val inspectCaf = AlacContainerParser.inspect(lpcmCaf)
        assertTrue("Expected NotAlac for LPCM CAF, got $inspectCaf", inspectCaf is AlacInspectResult.NotAlac)
    }

    @Test
    fun `SAF content URI input decodes 24-bit ALAC bit-for-bit and cleans up staging file`() {
        val (alacFile, refPcm) = generateAlacAndReferencePcm(
            fileName = "saf_source_24bit_48000.m4a",
            sampleRate = 48000,
            channels = 2,
            bitDepth = 24
        )
        val safUri = Uri.parse("content://com.anuj.obsidian.test.saf/document/saf_source_24bit_48000.m4a")
        val shadowCr = Shadows.shadowOf(context.contentResolver)
        shadowCr.registerInputStreamSupplier(safUri) { FileInputStream(alacFile) }

        assertTrue("SAF content:// ALAC must be detected", AlacAudioDecoder.isAlacFile(context, safUri.toString()))
        val result = AlacAudioDecoder.decodeAlacWithDiagnostics(
            context = context,
            sourcePath = safUri.toString(),
            allowMediaCodec = false
        )
        assertTrue("Expected Success for SAF ALAC URI, got $result", result is AlacDecodeResult.Success)
        val success = result as AlacDecodeResult.Success
        val wavBytes = success.wavFile.readBytes()
        assertArrayEquals(refPcm, wavBytes.copyOfRange(44, wavBytes.size))

        // Verify staging directory leaves no leftover temporary SAF copy
        val stageFiles = File(context.cacheDir, "alac_stage").listFiles().orEmpty()
        assertEquals("SAF staging temp files were leaked", 0, stageFiles.size)
    }

    @Test
    fun `corrupt and truncated ALAC files fail cleanly with zero partial cache files left behind`() {
        val (validMp4, _) = generateAlacAndReferencePcm(
            fileName = "valid_for_truncation.m4a",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16,
            extraOutputArgs = listOf("-movflags", "+faststart")
        )
        val fullBytes = validMp4.readBytes()

        // 1. Truncated MP4 (cut off last 35% of mdat audio packets)
        val truncatedMp4 = File(tempDir, "truncated.m4a").apply {
            writeBytes(fullBytes.copyOf((fullBytes.size * 65) / 100))
        }
        val resTruncMp4 = AlacAudioDecoder.decodeAlacWithDiagnostics(context, truncatedMp4.absolutePath)
        assertTrue("Truncated MP4 must fail", resTruncMp4 is AlacDecodeResult.Failure)

        // 2. Corrupt ALAC bitstream inside valid MP4 structure (flip bytes near end of mdat)
        val corruptBitstream = File(tempDir, "corrupt_bitstream.m4a").apply {
            val mutated = fullBytes.copyOf()
            val startCorrupt = (mutated.size * 3) / 4
            for (i in startCorrupt until minOf(startCorrupt + 512, mutated.size)) {
                mutated[i] = 0xFF.toByte()
            }
            writeBytes(mutated)
        }
        val resCorrupt = AlacAudioDecoder.decodeAlacWithDiagnostics(context, corruptBitstream.absolutePath)
        assertTrue("Corrupt ALAC bitstream must fail", resCorrupt is AlacDecodeResult.Failure)

        // 3. Truncated CAF
        val (validCaf, _) = generateAlacAndReferencePcm(
            fileName = "valid_caf_for_trunc.caf",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16
        )
        val cafBytes = validCaf.readBytes()
        val truncatedCaf = File(tempDir, "truncated.caf").apply {
            writeBytes(cafBytes.copyOf((cafBytes.size * 60) / 100))
        }
        val resTruncCaf = AlacAudioDecoder.decodeAlacWithDiagnostics(context, truncatedCaf.absolutePath)
        assertTrue("Truncated CAF must fail", resTruncCaf is AlacDecodeResult.Failure)

        // 4. Empty & fake ASCII "alac" file
        val fakeAlac = File(tempDir, "fake.m4a").apply {
            writeBytes("not a real container alac alac alac".toByteArray())
        }
        assertFalse(AlacAudioDecoder.isAlacFile(context, fakeAlac.absolutePath))
        val resFake = AlacAudioDecoder.decodeAlacWithDiagnostics(context, fakeAlac.absolutePath)
        assertTrue(resFake is AlacDecodeResult.Failure)

        // Ensure ZERO partial .wav or .tmp files remain in alac_pcm cache!
        val leftoverFiles = File(context.cacheDir, "alac_pcm").listFiles().orEmpty()
        assertEquals("Corrupt/failed decodes left partial files: ${leftoverFiles.map { it.name }}", 0, leftoverFiles.size)
    }

    @Test
    fun `cache hit, source modification invalidation, concurrent single-flight, and cancellation work reliably`() {
        val (alacA, refPcmA) = generateAlacAndReferencePcm(
            fileName = "cache_target.m4a",
            sampleRate = 44100,
            channels = 2,
            bitDepth = 16,
            durationSec = "0.50"
        )

        // 1. Concurrent decode by 4 threads shares a single-flight lock and produces valid identical WAV
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 4).map {
                pool.submit(Callable {
                    AlacAudioDecoder.decodeAlacWithDiagnostics(
                        context = context,
                        sourcePath = alacA.absolutePath,
                        allowMediaCodec = false
                    )
                })
            }
            val results = futures.map { it.get() }
            assertTrue(results.all { it is AlacDecodeResult.Success })
            val successes = results.map { it as AlacDecodeResult.Success }
            assertEquals(1, successes.map { it.wavFile.absolutePath }.distinct().size)
            assertTrue("At least one concurrent waiter should hit committed cache", successes.any { it.fromCache })
            assertArrayEquals(refPcmA, successes.first().wavFile.readBytes().copyOfRange(44, successes.first().wavFile.length().toInt()))
        } finally {
            pool.shutdownNow()
        }

        // 2. Replacing source file with different audio invalidates cache key and decodes fresh PCM
        val (alacB, refPcmB) = generateAlacAndReferencePcm(
            fileName = "replacement_24bit.m4a",
            sampleRate = 48000,
            channels = 2,
            bitDepth = 24,
            durationSec = "0.40"
        )
        alacB.copyTo(alacA, overwrite = true)
        alacA.setLastModified(System.currentTimeMillis() + 5_000L)
        val afterModify = AlacAudioDecoder.decodeAlacWithDiagnostics(context, alacA.absolutePath, allowMediaCodec = false)
        assertTrue(afterModify is AlacDecodeResult.Success)
        val modSuccess = afterModify as AlacDecodeResult.Success
        assertFalse("Modified source must invalidate previous cache entry", modSuccess.fromCache)
        assertEquals(24, modSuccess.sourceBitDepth)
        assertEquals(48000, modSuccess.sampleRate)
        assertArrayEquals(refPcmB, modSuccess.wavFile.readBytes().copyOfRange(44, modSuccess.wavFile.length().toInt()))

        // 3. Mid-decode cancellation aborts cleanly and leaves zero .tmp files
        File(context.cacheDir, "alac_pcm").deleteRecursively()
        val checkCalls = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)
        val cancelRes = AlacAudioDecoder.decodeAlacWithDiagnostics(
            context = context,
            sourcePath = alacA.absolutePath,
            allowMediaCodec = false,
            isCancelled = {
                if (checkCalls.incrementAndGet() >= 3) cancelled.set(true)
                cancelled.get()
            }
        )
        assertTrue("Cancelled decode must return Failure", cancelRes is AlacDecodeResult.Failure)
        val leftover = File(context.cacheDir, "alac_pcm").listFiles().orEmpty()
        assertEquals("Cancelled decode left partial files: ${leftover.map { it.name }}", 0, leftover.size)
    }

    @Test
    fun `AudioPlayerFormatInspector preserves ALAC format and authentic 24-bit depth when playing decoded WAV`() {
        val (alac24, _) = generateAlacAndReferencePcm(
            fileName = "inspector_24bit_96k.m4a",
            sampleRate = 96000,
            channels = 2,
            bitDepth = 24,
            durationSec = "0.25"
        )
        val track = DownloadedTrack(
            id = 777L,
            title = "Hi-Res ALAC",
            artist = "Artist",
            album = "Album",
            durationSeconds = 1,
            localFilePath = alac24.absolutePath,
            format = "M4A",
            bitDepth = "",
            sampleRate = ""
        )
        val updated = AudioPlayerFormatInspector.inspectAndNotifyDac(
            context = context,
            track = track,
            sampleMime = "audio/raw",
            sampleRateHz = 96000,
            rawBitrate = -1,
            pcmEncoding = C.ENCODING_PCM_24BIT,
            formatChannelCount = 2,
            playerDurationMs = 250L
        )
        assertNotNull(updated)
        assertEquals("ALAC", updated!!.format)
        assertEquals("24-bit", updated.bitDepth)
        assertEquals("96.0 kHz", updated.sampleRate)
    }

    // ============================================================================================
    // Synthetic 20-bit & 32-bit ALAC Bitstream Builders (Apple ALAC Specification)
    // ============================================================================================

    private fun buildAlacCookie(
        frameLength: Int,
        bitDepth: Int,
        numChannels: Int,
        sampleRate: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(frameLength)
        bb.put(0.toByte()) // compatibleVersion
        bb.put(bitDepth.toByte())
        bb.put(40.toByte()) // pb
        bb.put(10.toByte()) // mb
        bb.put(14.toByte()) // kb
        bb.put(numChannels.toByte())
        bb.putShort(255.toShort()) // maxRun
        bb.putInt(0) // maxFrameBytes
        bb.putInt(0) // avgBitRate
        bb.putInt(sampleRate)
        return bb.array()
    }

    private fun buildUncompressedStereoAlacPacket(
        bitDepth: Int,
        left: IntArray,
        right: IntArray
    ): ByteArray {
        val bits = BitWriter()
        bits.writeBits(1, 3) // ID_CPE
        bits.writeBits(0, 4) // elementInstanceTag
        bits.writeBits(0, 12) // unusedHeader
        // headerByte: partialFrame=0 (1b), bytesShifted=0 (2b), escapeFlag=1 (1b) -> 0b0001
        bits.writeBits(0x1, 4)
        val mask = if (bitDepth == 32) -1 else (1 shl bitDepth) - 1
        for (i in left.indices) {
            bits.writeBits(left[i] and mask, bitDepth)
            bits.writeBits(right[i] and mask, bitDepth)
        }
        bits.writeBits(7, 3) // ID_END
        return bits.toByteArray()
    }

    private fun readSigned24LE(buf: ByteArray, offset: Int): Int {
        val v = (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16)
        return (v shl 8) shr 8
    }

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var currentByte = 0
        private var bitCount = 0

        fun writeBits(value: Int, numBits: Int) {
            for (i in (numBits - 1) downTo 0) {
                currentByte = (currentByte shl 1) or ((value ushr i) and 1)
                bitCount++
                if (bitCount == 8) {
                    out.write(currentByte)
                    currentByte = 0
                    bitCount = 0
                }
            }
        }

        fun toByteArray(): ByteArray {
            if (bitCount > 0) {
                out.write(currentByte shl (8 - bitCount))
                currentByte = 0
                bitCount = 0
            }
            return out.toByteArray()
        }
    }
}

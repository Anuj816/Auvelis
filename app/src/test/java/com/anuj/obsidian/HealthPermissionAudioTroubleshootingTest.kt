package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.diagnostics.buildAudioTroubleshootingSnapshot
import com.anuj.obsidian.audio.usb.DacClassification
import com.anuj.obsidian.audio.usb.UsbDacInfo
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
import com.anuj.obsidian.util.BluetoothAudioInfo
import com.anuj.obsidian.util.MusicAccessStatus
import com.anuj.obsidian.util.ObsidianPermissionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HealthPermissionAudioTroubleshootingTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LibraryIntegrityDoctorEngine.invalidateCache()
    }

    @Test
    fun `library health detects unavailable files missing artwork missing tags and duplicates`() {
        val validFile = File(context.cacheDir, "valid_master.flac").apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        val redundantFile = File(context.cacheDir, "redundant_copy.mp3").apply {
            writeBytes(ByteArray(1024) { 2 })
        }
        val missingFile = File(context.cacheDir, "deleted_track.flac").apply {
            if (exists()) delete()
        }

        val masterTrack = DownloadedTrack(
            id = 1L,
            title = "Midnight Echo",
            artist = "Velvet Pulse",
            album = "Nocturne",
            format = "FLAC",
            bitDepth = "24-bit",
            sampleRate = "96 kHz",
            bitrateKbps = 2400,
            durationSeconds = 215,
            fileSizeMb = 42.0f,
            albumArtUrl = "https://example.com/art.jpg",
            lyrics = "",
            isFavorite = false,
            loudnessLufs = -14.0f,
            truePeakDb = -1.0f,
            bpm = 118f,
            musicalKey = "8A",
            localFilePath = validFile.absolutePath
        )
        val duplicateMp3 = DownloadedTrack(
            id = 2L,
            title = "Midnight Echo (Official Audio)",
            artist = "Velvet Pulse",
            album = "Nocturne",
            format = "MP3",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            bitrateKbps = 320,
            durationSeconds = 216,
            fileSizeMb = 8.4f,
            albumArtUrl = "https://example.com/art.jpg",
            lyrics = "[00:05.00] Hello world",
            isFavorite = true,
            localFilePath = redundantFile.absolutePath
        )
        val brokenMissingMeta = DownloadedTrack(
            id = 3L,
            title = "Orphan Track",
            artist = "Unknown Artist",
            album = "",
            format = "FLAC",
            durationSeconds = 180,
            fileSizeMb = 12.0f,
            albumArtUrl = "",
            localFilePath = missingFile.absolutePath
        )

        val report = LibraryIntegrityDoctorEngine.auditLibraryHealth(
            tracks = listOf(masterTrack, duplicateMp3, brokenMissingMeta),
            context = context
        )

        assertEquals(3, report.totalTracks)
        assertEquals(1, report.tracksBrokenPathCount)
        assertEquals(listOf(3L), report.unavailableTracks.map { it.id })
        assertEquals(1, report.tracksMissingArtwork)
        assertEquals(listOf(3L), report.missingArtworkTracks.map { it.id })
        assertEquals(1, report.tracksMissingIdentityTags)
        assertEquals(listOf(3L), report.missingIdentityTagTracks.map { it.id })
        assertEquals(1, report.duplicateClusters.size)
        assertEquals(1L, report.duplicateClusters.first().referenceMaster.id)
        assertEquals(listOf(2L), report.duplicateClusters.first().redundantCopies.map { it.id })

        // Selective review-before-removal: unselected IDs produce empty plan
        val emptyPlan = LibraryIntegrityDoctorEngine.buildSelectedDuplicatePurgePlan(
            clusters = report.duplicateClusters,
            selectedCopyIds = emptySet()
        )
        assertTrue(emptyPlan.redundantTracksToDelete.isEmpty())

        // Selected copy ID is scheduled for deletion and upgrades master with favorite + lyrics
        val selectedPlan = LibraryIntegrityDoctorEngine.buildSelectedDuplicatePurgePlan(
            clusters = report.duplicateClusters,
            selectedCopyIds = setOf(2L)
        )
        assertEquals(listOf(2L), selectedPlan.redundantTracksToDelete.map { it.id })
        assertEquals(1, selectedPlan.upgradedMastersToSave.size)
        val upgradedMaster = selectedPlan.upgradedMastersToSave.first()
        assertEquals(1L, upgradedMaster.id)
        assertTrue(upgradedMaster.isFavorite)
        assertTrue(upgradedMaster.lyrics.contains("Hello world"))

        validFile.delete()
        redundantFile.delete()
    }

    @Test
    fun `permission recovery evaluates initial access revoked media revoked saf and ready states`() {
        assertEquals(
            MusicAccessStatus.NEEDS_INITIAL_ACCESS,
            ObsidianPermissionHelper.evaluateMusicAccessStatus(
                hasMediaPermission = false,
                wasMediaPermissionEverGranted = false,
                revokedSafFolderCount = 0,
                validSafFolderCount = 0,
                localTrackCount = 0
            )
        )
        assertEquals(
            MusicAccessStatus.MEDIA_PERMISSION_REVOKED,
            ObsidianPermissionHelper.evaluateMusicAccessStatus(
                hasMediaPermission = false,
                wasMediaPermissionEverGranted = true,
                revokedSafFolderCount = 0,
                validSafFolderCount = 0,
                localTrackCount = 12
            )
        )
        assertEquals(
            MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED,
            ObsidianPermissionHelper.evaluateMusicAccessStatus(
                hasMediaPermission = true,
                wasMediaPermissionEverGranted = true,
                revokedSafFolderCount = 1,
                validSafFolderCount = 0,
                localTrackCount = 12
            )
        )
        assertEquals(
            MusicAccessStatus.NO_LIBRARY_SCANNED,
            ObsidianPermissionHelper.evaluateMusicAccessStatus(
                hasMediaPermission = true,
                wasMediaPermissionEverGranted = true,
                revokedSafFolderCount = 0,
                validSafFolderCount = 0,
                localTrackCount = 0
            )
        )
        assertEquals(
            MusicAccessStatus.READY,
            ObsidianPermissionHelper.evaluateMusicAccessStatus(
                hasMediaPermission = true,
                wasMediaPermissionEverGranted = true,
                revokedSafFolderCount = 0,
                validSafFolderCount = 1,
                localTrackCount = 42
            )
        )

        // Verify persisted granted history flag works via application context
        assertFalse(ObsidianPermissionHelper.wasMediaPermissionEverGranted(context))
        ObsidianPermissionHelper.markMediaPermissionGranted(context)
        assertTrue(ObsidianPermissionHelper.wasMediaPermissionEverGranted(context))
    }

    @Test
    fun `audio troubleshooting snapshot reports route sample rate active effects and standard playback reset`() {
        val usbDac = UsbDacInfo(
            isConnected = true,
            deviceName = "FiiO KA13 USB DAC",
            classification = DacClassification.USB_DIRECT,
            hardwareSampleRate = 96000,
            actualSinkSampleRateHz = 96000,
            isBitPerfect = true,
            isApi34BitPerfectMixerActive = true,
            estimatedLatencyMs = 14.5f,
            audioUnderrunCount = 0
        )
        val activeDsp = ObsidianDspState(
            isMasterEnabled = true,
            isEqEnabled = true,
            eqGains = listOf(2.5f, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1.5f),
            isBassEnabled = true,
            bassGainDb = 4.0f,
            isTubeEnabled = true
        )
        val modifiedSettings = AppSettings(
            dualDeckAutoMixEnabled = true,
            dualDeckAAudioLowLatency = true,
            crossfadeDurationSec = 4.0f,
            skipSilenceEnabled = true,
            volumeNormalizationEnabled = true,
            dualDeckReplayGainMode = "TRACK"
        )

        val nonStandard = buildAudioTroubleshootingSnapshot(
            dacInfo = usbDac,
            btInfo = BluetoothAudioInfo(),
            obsidianDsp = activeDsp,
            dspState = DspState(isBitPerfectDac = true),
            settings = modifiedSettings,
            playbackSpeed = 1.25f,
            playbackPitch = 1.0f,
            currentTrackSampleRate = "96 kHz",
            currentTrackBitDepth = "24-bit"
        )

        assertEquals("FiiO KA13 USB DAC", nonStandard.outputRouteName)
        assertEquals("USB Direct DAC", nonStandard.outputRouteType)
        assertEquals("96 kHz", nonStandard.outputSampleRateLabel)
        assertEquals("96 kHz · 24-bit", nonStandard.sourceSampleRateLabel)
        assertEquals("Native sample rate match", nonStandard.resamplingNote)
        assertFalse(nonStandard.isStandardPlayback)
        assertTrue(nonStandard.activeEffects.any { it.name == "Graphic EQ" })
        assertTrue(nonStandard.activeEffects.any { it.name == "Dynamic Bass" })
        assertTrue(nonStandard.activeEffects.any { it.name == "Tube Warmth" })
        assertTrue(nonStandard.activeEffects.any { it.name == "Bit-Perfect USB Mode" })
        assertTrue(nonStandard.activeEffects.any { it.name == "Dual-Deck AutoMix" })
        assertTrue(nonStandard.activeEffects.any { it.name == "Playback Speed" })

        // Standard playback state after one-tap reset
        val standardSnapshot = buildAudioTroubleshootingSnapshot(
            dacInfo = UsbDacInfo(
                deviceName = "Internal Speaker",
                classification = DacClassification.SPEAKER,
                hardwareSampleRate = 48000,
                actualSinkSampleRateHz = 48000
            ),
            btInfo = BluetoothAudioInfo(),
            obsidianDsp = ObsidianDspState(isMasterEnabled = false),
            dspState = DspState(isBitPerfectDac = false),
            settings = AppSettings(
                dualDeckAutoMixEnabled = false,
                dualDeckAAudioLowLatency = false,
                crossfadeDurationSec = 0f,
                skipSilenceEnabled = false,
                volumeNormalizationEnabled = false,
                dualDeckReplayGainMode = "OFF"
            ),
            playbackSpeed = 1.0f,
            playbackPitch = 1.0f,
            currentTrackSampleRate = "44.1 kHz",
            currentTrackBitDepth = "16-bit"
        )

        assertTrue(standardSnapshot.isStandardPlayback)
        assertTrue(standardSnapshot.activeEffects.isEmpty())
        assertEquals("48 kHz", standardSnapshot.outputSampleRateLabel)
        assertTrue(standardSnapshot.resamplingNote.contains("Resampled"))
    }
}

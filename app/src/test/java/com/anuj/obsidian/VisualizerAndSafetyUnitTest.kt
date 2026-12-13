package com.anuj.obsidian

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.player.ObsidianNotificationDismissReceiver
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.util.AudioUriValidationResult
import com.anuj.obsidian.util.ExternalIntentValidator
import com.anuj.obsidian.util.ObsidianPermissionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisualizerAndSafetyUnitTest {

    @Test
    fun `permission helper classifies notification denial independently from media denial`() {
        val notifOnly = ObsidianPermissionHelper.classifyResults(
            mapOf(
                "android.permission.READ_MEDIA_AUDIO" to true,
                "android.permission.POST_NOTIFICATIONS" to false
            )
        )
        assertFalse(notifOnly.mediaDenied)
        assertTrue(notifOnly.notificationsDenied)
        assertFalse(notifOnly.recordAudioDenied)

        val mediaDenied = ObsidianPermissionHelper.classifyResults(
            mapOf(
                Manifest.permission.READ_EXTERNAL_STORAGE to false,
                Manifest.permission.RECORD_AUDIO to false
            )
        )
        assertTrue(mediaDenied.mediaDenied)
        assertFalse(mediaDenied.notificationsDenied)
        assertTrue(mediaDenied.recordAudioDenied)
    }

    @Test
    fun `external intent validator accepts app-owned audio files and rejects external file paths`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val cacheAudio = File(app.cacheDir, "sample_track.flac").apply { writeText("fLaC") }
        try {
            val validResult = ExternalIntentValidator.validate(
                context = app,
                uri = Uri.fromFile(cacheAudio),
                intentType = null
            )
            assertTrue(validResult is AudioUriValidationResult.Valid)

            val outsideResult = ExternalIntentValidator.validate(
                context = app,
                uri = Uri.fromFile(File("/etc/passwd")),
                intentType = "audio/mpeg"
            )
            assertTrue(outsideResult is AudioUriValidationResult.Rejected)

            val nonAudioContentResult = ExternalIntentValidator.validate(
                context = app,
                uri = Uri.parse("content://example.provider/doc/1"),
                intentType = "text/plain"
            )
            assertTrue(nonAudioContentResult is AudioUriValidationResult.Rejected)

            val audioContentResult = ExternalIntentValidator.validate(
                context = app,
                uri = Uri.parse("content://example.provider/audio/1"),
                intentType = "audio/flac"
            )
            assertTrue(audioContentResult is AudioUriValidationResult.Valid)
        } finally {
            cacheAudio.delete()
        }
    }

    @Test
    fun `notification dismiss receiver cancels notification and broadcasts scoped close action on stop`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val shadowApp = shadowOf(app)
        shadowApp.clearBroadcastIntents()

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)

        val receiver = ObsidianNotificationDismissReceiver()
        receiver.onReceive(app, Intent(ObsidianPlaybackService.ACTION_STOP))

        val broadcasts = shadowApp.broadcastIntents
        assertTrue(
            broadcasts.any {
                it.action == ObsidianPlaybackService.ACTION_CLOSE_APP &&
                    it.`package` == app.packageName
            }
        )
        assertEquals(0, shadowNm.size())
    }

    @Test
    fun `viewModel manages visualizer selector immersive opener and master fade recovery`() {
        val app = ApplicationProvider.getApplicationContext<ObsidianApplication>()
        val prefs = app.getSharedPreferences("obsidian_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val store = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                store,
                ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            )[ObsidianViewModel::class.java]

            assertFalse(vm.playerState.value.isVisualizerSelectorVisible)
            assertFalse(vm.playerState.value.isImmersiveVisualizerVisible)

            vm.showVisualizerSelector(true)
            assertTrue(vm.playerState.value.isVisualizerSelectorVisible)

            vm.showImmersiveVisualizer(true)
            assertTrue(vm.playerState.value.isImmersiveVisualizerVisible)

            val preset = VisualizerLibrary.presets.first()
            vm.selectVisualizerPreset(preset)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(preset.id, vm.settings.value.lastVisualizerPresetId)
            assertTrue(vm.settings.value.backgroundVisualizerEnabled)
            assertTrue(vm.settings.value.visualizerAlpha > 0.02f)

            vm.setVisualizerFadeOpacity(0f)
            assertEquals(0f, vm.visualizerFadeOpacity.value, 0.001f)

            vm.setVisualizerMasterEnabled(true)
            assertTrue(vm.visualizerFadeOpacity.value > 0.05f)
            assertTrue(vm.settings.value.visualizerMasterEnabled)

            // Verify Visualization Fade is OFF (DISABLED) by default and can be toggled ON and OFF
            assertEquals(
                com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED,
                vm.visualizerFadeMode.value
            )
            vm.setVisualizerFadeMode(com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.LIGHT_FADE)
            assertEquals(
                com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.LIGHT_FADE,
                vm.visualizerFadeMode.value
            )
            vm.setVisualizerFadeMode(com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED)
            assertEquals(
                com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED,
                vm.visualizerFadeMode.value
            )

            vm.showVisualizerSelector(false)
            vm.showImmersiveVisualizer(false)
            assertFalse(vm.playerState.value.isVisualizerSelectorVisible)
            assertFalse(vm.playerState.value.isImmersiveVisualizerVisible)
        } finally {
            store.clear()
            prefs.edit().clear().commit()
        }
    }
}

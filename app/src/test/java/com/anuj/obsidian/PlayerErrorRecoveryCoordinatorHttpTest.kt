package com.anuj.obsidian

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PlayerErrorRecoveryCoordinatorHttpTest {

    private fun playbackErrorWithStatus(code: Int): PlaybackException {
        val cause = HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            DataSpec.Builder().setUri("https://cdn.example.com/audio.flac").build(),
            ByteArray(0)
        )
        return PlaybackException(
            "HTTP error $code",
            cause,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )
    }

    @Test
    fun `http statuses keep their own identity and only 404 is a 404`() {
        val expectedCategories = mapOf(
            403 to DownloadErrorCategory.HTTP_403,
            404 to DownloadErrorCategory.HTTP_404,
            410 to DownloadErrorCategory.INVALID_MEDIA_URL,
            429 to DownloadErrorCategory.HTTP_429,
            500 to DownloadErrorCategory.HTTP_5XX
        )
        for ((code, expected) in expectedCategories) {
            val error = playbackErrorWithStatus(code)
            assertEquals("status extraction for $code", code, PlayerErrorRecoveryCoordinator.extractHttpStatusCode(error))
            assertEquals("isHttp404Error for $code", code == 404, PlayerErrorRecoveryCoordinator.isHttp404Error(error))
            assertEquals("classification for $code", expected, PlayerErrorRecoveryCoordinator.classifyPlaybackError(error))
            assertTrue(
                "HTTP $code should stay recoverable via stream fallback",
                PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(error)
            )
        }
    }

    @Test
    fun `401 is never reported as 403 or 404 and stays recoverable`() {
        val error = playbackErrorWithStatus(401)
        assertEquals(401, PlayerErrorRecoveryCoordinator.extractHttpStatusCode(error))
        assertNotEquals(DownloadErrorCategory.HTTP_403, PlayerErrorRecoveryCoordinator.classifyPlaybackError(error))
        assertFalse(PlayerErrorRecoveryCoordinator.isHttp404Error(error))
        assertTrue(PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(error))
    }

    @Test
    fun `bad http status without an extractable code stays generic and is not a 404`() {
        val error = PlaybackException(
            "Unexpected server rejection",
            null,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )
        assertNull(PlayerErrorRecoveryCoordinator.extractHttpStatusCode(error))
        assertFalse(PlayerErrorRecoveryCoordinator.isHttp404Error(error))
        assertTrue(
            "Generic HTTP errors must keep stream recovery",
            PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(error)
        )
        assertEquals(
            DownloadErrorCategory.EXTRACTION_FAILURE,
            PlayerErrorRecoveryCoordinator.classifyPlaybackError(error)
        )
        assertEquals(
            "Stream rejected by server (HTTP 403/404)",
            PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(error)
        )
    }

    @Test
    fun `403 with bad http status error code is not treated as 404`() {
        val error = playbackErrorWithStatus(403)
        assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, error.errorCode)
        assertFalse(PlayerErrorRecoveryCoordinator.isHttp404Error(error))
    }
}

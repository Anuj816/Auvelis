package com.anuj.obsidian

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression coverage for Party Link room PINs: hosting without a host PIN must mint one, and
 * that PIN must be enforced on stream requests like any explicitly configured PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PartyLinkHostPinTest {

    @After
    fun resetHostPin() {
        ObsidianPartyLinkManager.setHostPin("")
    }

    @Test
    fun generatedHostPinIsAlwaysFourDigits() {
        repeat(500) {
            val pin = ObsidianPartyLinkManager.generateHostPin()
            assertTrue("PIN '$pin' must be exactly 4 digits", pin.matches(Regex("\\d{4}")))
        }
    }

    @Test
    fun hostingWithoutHostPinGeneratesOneAndExposesIt() {
        ObsidianPartyLinkManager.setHostPin("")

        val pin = ObsidianPartyLinkManager.ensureHostPinForSession()

        assertTrue(pin.matches(Regex("\\d{4}")))
        assertEquals("Generated PIN must be exposed on the hostPin flow", pin, ObsidianPartyLinkManager.hostPin.value)
    }

    @Test
    fun explicitHostPinIsPreserved() {
        ObsidianPartyLinkManager.setHostPin("4829")

        assertEquals("4829", ObsidianPartyLinkManager.ensureHostPinForSession())
        assertEquals("4829", ObsidianPartyLinkManager.hostPin.value)
    }

    @Test
    fun generatedPinIsRequiredForStreamRequests() {
        val pin = ObsidianPartyLinkManager.ensureHostPinForSession()
        val token = "a1b2c3d4e5f60718293a4b5c"

        assertFalse(
            "Request without the room PIN must be rejected",
            ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token HTTP/1.1",
                expectedToken = token,
                requiredPin = pin
            )
        )
        assertFalse(
            "Request with a wrong PIN must be rejected",
            ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token&pin=0000 HTTP/1.1",
                expectedToken = token,
                requiredPin = pin.takeIf { it != "0000" } ?: "0001"
            )
        )
        assertTrue(
            "Request with the room PIN must be authorized",
            ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token&pin=$pin HTTP/1.1",
                expectedToken = token,
                requiredPin = pin
            )
        )
    }

    @Test
    fun beaconCarriesNoCredentials() {
        ObsidianPartyLinkManager.setHostPin("4829")
        val track = DownloadedTrack(
            id = 1L,
            title = "Track",
            artist = "Artist",
            album = "Album",
            durationSeconds = 180,
            localFilePath = "/tmp/track.flac"
        )

        val payload = ObsidianPartyLinkManager.buildBeaconPayload(
            hostId = "host",
            hostName = "Host",
            hostIp = "192.168.1.5",
            httpPort = 49453,
            track = track,
            positionMs = 0L,
            isPlaying = false,
            serverEpochMs = 123L
        )

        // Beacons are broadcast to the whole LAN: no PIN, no token, no stream URL.
        assertFalse("Beacon must not carry the room PIN", payload.contains("pin=4829"))
        assertFalse("Beacon must not carry a token", payload.contains("token"))
        assertFalse("Beacon must not carry a stream URL", payload.contains("streamUrl"))
        assertTrue("Beacon must still carry routing metadata", payload.contains("192.168.1.5"))
    }
}

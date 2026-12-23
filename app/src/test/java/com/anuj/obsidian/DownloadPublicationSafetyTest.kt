package com.anuj.obsidian

import com.anuj.obsidian.data.repository.DownloadRepository
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch

/**
 * Regression coverage for final-destination publication: a destination file is only ever visible
 * after the complete payload has been staged, verified and atomically renamed into place.
 */
class DownloadPublicationSafetyTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun publishFileAtomically_exposesOnlyVerifiedCompleteDestination() {
        val payload = ByteArray(8192) { (it % 251).toByte() }
        val source = temp.newFile("source.bin").apply { writeBytes(payload) }
        val outDir = temp.newFolder("out")
        val dest = File(outDir, "final.flac")

        assertTrue("Complete source must publish", DownloadRepository.publishFileAtomically(source, dest, payload.size.toLong()))
        assertArrayEquals("Published file must be byte-identical", payload, dest.readBytes())
        assertTrue(
            "Staging .part file must never survive a successful publish",
            outDir.listFiles().orEmpty().none { it.name.endsWith(".part") }
        )
    }

    @Test
    fun publishFileAtomically_neverPublishesIncompleteOrUnverifiablePayload() {
        val source = temp.newFile("source.bin").apply { writeBytes(ByteArray(8192)) }
        val outDir = temp.newFolder("out")
        val dest = File(outDir, "final.flac")

        // Expected size larger than the actual source: refuse and leave nothing behind.
        assertFalse(DownloadRepository.publishFileAtomically(source, dest, 16_384L))
        assertFalse("Incomplete payload must not be published", dest.exists())
        assertTrue(
            "Staging .part file must be cleaned up on failure",
            outDir.listFiles().orEmpty().none { it.name.endsWith(".part") }
        )

        // Missing source: refuse without creating a destination.
        val missing = File(outDir, "missing.bin")
        assertFalse(DownloadRepository.publishFileAtomically(missing, dest, 8192L))
        assertFalse(dest.exists())
    }

    @Test
    fun reserveUniqueTargetFile_neverHandsTheSameNameToConcurrentDownloads() {
        val outDir = temp.newFolder("out")
        val start = CountDownLatch(1)
        val reserved = Collections.synchronizedList(mutableListOf<File>())
        val threads = (1..8).map {
            Thread {
                start.await()
                reserved.add(DownloadRepository.reserveUniqueTargetFile(outDir, "Track.flac"))
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }

        assertEquals("Every concurrent download must get its own name", 8, reserved.map { it.name }.toSet().size)
        assertTrue("Reservations must exist on disk", reserved.all { it.exists() })
    }

    @Test
    fun reserveUniqueTargetFile_skipsNamesAlreadyPresentElsewhere() {
        val outDir = temp.newFolder("out")
        val publicDir = temp.newFolder("public")
        File(publicDir, "Track.flac").writeBytes(byteArrayOf(1))

        val reserved = DownloadRepository.reserveUniqueTargetFile(outDir, "Track.flac", listOf(publicDir))

        assertEquals("Track (1).flac", reserved.name)
    }

    @Test
    fun reserveUniqueTargetFile_releasesNameWhenReservationIsDeleted() {
        val outDir = temp.newFolder("out")
        val first = DownloadRepository.reserveUniqueTargetFile(outDir, "Track.flac")
        val second = DownloadRepository.reserveUniqueTargetFile(outDir, "Track.flac")
        assertNotEquals(first.name, second.name)

        assertTrue(first.delete())

        val reused = DownloadRepository.reserveUniqueTargetFile(outDir, "Track.flac")
        assertEquals(first.name, reused.name)
    }
}

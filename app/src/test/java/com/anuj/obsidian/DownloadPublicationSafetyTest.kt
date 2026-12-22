package com.anuj.obsidian

import com.anuj.obsidian.data.repository.DownloadRepository
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
}

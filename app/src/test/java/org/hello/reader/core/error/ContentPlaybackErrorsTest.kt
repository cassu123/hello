package org.hello.reader.core.error

import org.hello.reader.core.data.isReadableEpub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ContentPlaybackErrorsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `media3 error codes map to user-facing playback errors`() {
        assertEquals(AppError.Playback.SourceError, PlaybackErrors.fromPlaybackErrorCode(2005)) // IO_FILE_NOT_FOUND
        assertEquals(AppError.Playback.SourceError, PlaybackErrors.fromPlaybackErrorCode(2001)) // IO_NETWORK_CONNECTION_FAILED
        assertEquals(AppError.Playback.DecoderError, PlaybackErrors.fromPlaybackErrorCode(3001)) // PARSING_CONTAINER_MALFORMED
        assertEquals(AppError.Playback.DecoderError, PlaybackErrors.fromPlaybackErrorCode(4003)) // DECODING_FAILED
        assertEquals(AppError.Playback.Generic, PlaybackErrors.fromPlaybackErrorCode(5001)) // AUDIO_TRACK_INIT_FAILED
        assertEquals(AppError.Playback.Generic, PlaybackErrors.fromPlaybackErrorCode(1000)) // UNSPECIFIED
    }

    @Test
    fun `playback and content errors carry a recovery and no raw text`() {
        assertEquals(ErrorRecovery.NONE, AppError.Playback.DecoderError.recovery)
        assertEquals(ErrorRecovery.RETRY, AppError.Content.Unreadable.recovery)
        assertTrue(AppError.Content.OpenFailed.formatArgs.isEmpty())
    }

    private fun zip(name: String, vararg entries: Pair<String, String>): File =
        File(tmp.root, name).also { f ->
            ZipOutputStream(f.outputStream()).use { z ->
                for ((path, body) in entries) { z.putNextEntry(ZipEntry(path)); z.write(body.toByteArray()); z.closeEntry() }
            }
        }

    @Test
    fun `epub validity check`() {
        val container = """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>"""
        assertTrue(isReadableEpub(zip("ok.epub", "META-INF/container.xml" to container, "OEBPS/content.opf" to "<package/>")))
        assertTrue("an .opf without container.xml is accepted", isReadableEpub(zip("loose.epub", "book.opf" to "<package/>")))
        assertFalse("container points at a missing OPF and no .opf exists",
            isReadableEpub(zip("broken.epub", "META-INF/container.xml" to container, "x.html" to "<p/>")))
        assertFalse("a zip with no package document", isReadableEpub(zip("photos.epub", "a.jpg" to "x")))
        assertFalse("not a zip at all", isReadableEpub(File(tmp.root, "fake.epub").apply { writeText("I am a PDF") }))
    }
}

package org.hello.reader.regression

import org.hello.reader.core.error.AppError
import org.hello.reader.core.error.toStorageAppError
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.core.util.InsufficientSpaceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** B3 and B7: names and sizes that are ordinary must work; what isn't must fail out loud. */
class ArchiveLimitsRegressionTest {

    private val gb = 1024L * 1024L * 1024L
    private val mb = 1024L * 1024L

    private fun stream(bytes: Long) = object : InputStream() {
        private var left = bytes
        override fun read(): Int = if (left-- > 0) 0 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = minOf(len.toLong(), left).toInt()
            left -= n
            return n
        }
    }

    private val sink = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    @Test
    fun `a four gigabyte audiobook file is copied`() {
        assertEquals(4 * gb, ArchiveSecurity.copyEntry(stream(4 * gb), sink, compressedBytes = 4 * gb, freeBytes = 64 * gb))
    }

    @Test
    fun `an entry expanding like a bomb is refused`() {
        assertThrows(IOException::class.java) {
            ArchiveSecurity.copyEntry(stream(gb), sink, compressedBytes = mb, freeBytes = 64 * gb)
        }
    }

    @Test
    fun `running out of space says so`() {
        val error = assertThrows(InsufficientSpaceException::class.java) {
            ArchiveSecurity.copyEntry(stream(gb), sink, compressedBytes = gb, freeBytes = 500 * mb)
        }
        assertEquals(AppError.Storage.DiskFull, error.toStorageAppError())
        // As the download worker wraps it.
        val wrapped = IOException("Failed to unpack audio zip: ${error.message}", error)
        assertEquals(AppError.Storage.DiskFull, wrapped.toStorageAppError())
    }

    @Test
    fun `ordinary names are accepted and escapes are not`() {
        listOf("100% Wolf.mp3", "50% off/01.mp3", "Dune:Messiah/01.mp3", "Prologue: Dawn.mp3", "#1 Start.mp3", "?.mp3", "wait...what.mp3")
            .forEach { assertTrue(it, ArchiveSecurity.isSafeEntryName(it)) }
        listOf("", "/etc/passwd", "../x.mp3", "a/../../x.mp3", "a\\..\\..\\x.mp3", "bad\u0000.mp3")
            .forEach { assertFalse(it, ArchiveSecurity.isSafeEntryName(it)) }
    }

    @Test
    fun `an escaped hash is part of the file name`() {
        assertTrue(ArchiveSecurity.isSafeRelativeArchiveHref("%233.png"))
        assertFalse(ArchiveSecurity.isSafeRelativeArchiveHref("%2e%2e/%2e%2e/x", baseEntryPath = "O/ch.xhtml"))
    }
}

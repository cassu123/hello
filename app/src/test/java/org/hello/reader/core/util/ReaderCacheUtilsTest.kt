package org.hello.reader.core.util

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.hello.reader.regression.SettledTemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReaderCacheUtilsTest {

    @get:Rule
    val tempFolder = SettledTemporaryFolder()

    @Test
    fun `1000 generated temp names for the same target are all distinct`() {
        val target = File(tempFolder.root, "content_test_book.bin")
        val names = (1..1000).map {
            ReaderCacheUtils.tempFileFor(target).name
        }.toSet()

        assertEquals("All 1000 temp file names for the same target must be distinct", 1000, names.size)
        names.forEach { name ->
            assertTrue("Temp file name must start with target name", name.startsWith("content_test_book.bin."))
            assertTrue("Temp file name must end with .tmp", name.endsWith(".tmp"))
        }
    }

    @Test
    fun `sweepStaleTemps deletes 2h-old tmp, keeps 1m-old tmp, and keeps 2h-old non-tmp`() {
        val dir = tempFolder.newFolder("sweep_dir")
        val nowMs = 10_000_000L

        // 1. Stale .tmp file: 2 hours old (7,200,000 ms)
        val staleTmp = File(dir, "stale_file.bin.uuid1.tmp").apply {
            writeText("stale data")
            setLastModified(nowMs - 7_200_000L)
        }

        // 2. Fresh .tmp file: 1 minute old (60,000 ms)
        val freshTmp = File(dir, "fresh_file.bin.uuid2.tmp").apply {
            writeText("fresh data")
            setLastModified(nowMs - 60_000L)
        }

        // 3. Stale non-.tmp file: 2 hours old (7,200,000 ms)
        val staleNonTmp = File(dir, "content_regular.bin").apply {
            writeText("regular data")
            setLastModified(nowMs - 7_200_000L)
        }

        ReaderCacheUtils.sweepStaleTemps(dir = dir, maxAgeMs = 3_600_000L, nowMs = nowMs)

        assertFalse("Stale .tmp (2h old) must be deleted by sweep", staleTmp.exists())
        assertTrue("Fresh .tmp (1m old) must be kept by sweep", freshTmp.exists())
        assertTrue("Non-.tmp file (even if 2h old) must be kept by sweep", staleNonTmp.exists())
    }

    @Test
    fun `evictOldFiles invokes sweepStaleTemps and deletes orphaned tmp files`() {
        val dir = tempFolder.newFolder("evict_sweep_dir")
        val nowMs = System.currentTimeMillis()

        val staleTmp = File(dir, "content_book.bin.uuid.tmp").apply {
            writeText("stale")
            setLastModified(nowMs - 7_200_000L) // 2 hours old
        }
        val validFile = File(dir, "content_book.bin").apply {
            writeText("valid")
            setLastModified(nowMs)
        }

        ReaderCacheUtils.evictOldFiles(dir, prefix = "content_", maxFiles = 20)

        assertFalse("evictOldFiles must sweep stale .tmp file", staleTmp.exists())
        assertTrue("evictOldFiles must preserve valid file", validFile.exists())
    }

    @Test
    fun `atomicWrite creates target file and leaves no leftover tmp file`() {
        val target = File(tempFolder.root, "atomic_test.bin")
        val recordedTempFiles = mutableListOf<File>()

        ReaderCacheUtils.atomicWrite(target) { out ->
            // During write, inspect parent directory for .tmp files
            val tmp = tempFolder.root.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
            recordedTempFiles.addAll(tmp)
            out.write("hello atomic".toByteArray(Charsets.UTF_8))
        }

        assertTrue("Target file must exist after atomicWrite", target.exists())
        assertEquals("hello atomic", target.readText())
        assertEquals("Exactly one .tmp file should have existed during writeBlock", 1, recordedTempFiles.size)
        assertTrue(recordedTempFiles.first().name.startsWith("atomic_test.bin."))
        assertTrue(recordedTempFiles.first().name.endsWith(".tmp"))

        val leftoverTemps = tempFolder.root.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals("No leftover .tmp files should exist after atomicWrite completes", 0, leftoverTemps.size)
    }

    @Test
    fun `writeScope can be overridden and restored for testing`() {
        val originalScope = ReaderCacheUtils.writeScope
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            ReaderCacheUtils.writeScope = testScope
            assertEquals("writeScope should be overridable", testScope, ReaderCacheUtils.writeScope)
        } finally {
            ReaderCacheUtils.writeScope = originalScope
        }
    }
}

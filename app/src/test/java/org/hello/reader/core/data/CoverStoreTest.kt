package org.hello.reader.core.data

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.hello.reader.core.model.LocalLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `isSafeId accepts valid IDs including UUID, hex, and LocalLibrary prefix`() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val hexId = "0123456789abcdefABCDEF"
        val localId = "local_abc123"
        val localImportId = LocalLibrary.ID_PREFIX + "a1b2c3d4e5f6"
        val simpleId = "b1"
        val maxLenId = "a".repeat(128)

        assertTrue("Storyteller UUID should be accepted", CoverStore.isSafeId(uuid))
        assertTrue("Hex ID should be accepted", CoverStore.isSafeId(hexId))
        assertTrue("LocalLibrary prefixed ID should be accepted", CoverStore.isSafeId(localId))
        assertTrue("LocalBookImporter ID should be accepted", CoverStore.isSafeId(localImportId))
        assertTrue("Simple ID should be accepted", CoverStore.isSafeId(simpleId))
        assertTrue("128-char ID should be accepted", CoverStore.isSafeId(maxLenId))
    }

    @Test
    fun `isSafeId rejects blank, path navigation, separators, null bytes, and oversized IDs`() {
        assertFalse("Empty string must be rejected", CoverStore.isSafeId(""))
        assertFalse("Whitespace must be rejected", CoverStore.isSafeId("   "))
        assertFalse("Single dot must be rejected", CoverStore.isSafeId("."))
        assertFalse("Double dot must be rejected", CoverStore.isSafeId(".."))
        assertFalse("Parent path navigation must be rejected", CoverStore.isSafeId("../x"))
        assertFalse("Forward slash must be rejected", CoverStore.isSafeId("a/b"))
        assertFalse("Backward slash must be rejected", CoverStore.isSafeId("a\\b"))
        assertFalse("200-char ID must be rejected", CoverStore.isSafeId("a".repeat(200)))
        assertFalse("129-char ID must be rejected", CoverStore.isSafeId("a".repeat(129)))
        assertFalse("Null byte must be rejected", CoverStore.isSafeId("a\u0000b"))
        assertFalse("Whitespace in ID must be rejected", CoverStore.isSafeId("book id"))
        assertFalse("Dot-dot traversal must be rejected", CoverStore.isSafeId("../../etc/passwd"))
    }

    @Test
    fun `findCover returns null for unsafe IDs and when coversDir does not exist`() {
        val filesDir = tempFolder.newFolder("files_unsafe")
        assertNull("Unsafe ID with slash returns null", CoverStore.findCover(filesDir, "../x"))
        assertNull("Unsafe ID a/b returns null", CoverStore.findCover(filesDir, "a/b"))
        assertNull("Unsafe ID .. returns null", CoverStore.findCover(filesDir, ".."))
        assertNull("Empty ID returns null", CoverStore.findCover(filesDir, ""))
        assertNull("Non-existent covers dir returns null", CoverStore.findCover(File(filesDir, "missing"), "b1"))
    }

    @Test
    fun `findCover returns jpg before png in priority order`() {
        val filesDir = tempFolder.newFolder("files_priority")
        val coversDir = CoverStore.coversDir(filesDir).apply { mkdirs() }

        val pngFile = File(coversDir, "b1.png")
        pngFile.writeBytes("png-data".toByteArray())

        val foundPng = CoverStore.findCover(filesDir, "b1")
        assertNotNull("Should find png when jpg is absent", foundPng)
        assertEquals("b1.png", foundPng?.name)

        val jpgFile = File(coversDir, "b1.jpg")
        jpgFile.writeBytes("jpg-data".toByteArray())

        val foundJpg = CoverStore.findCover(filesDir, "b1")
        assertNotNull("Should find jpg when both exist", foundJpg)
        assertEquals("b1.jpg", foundJpg?.name)
    }

    @Test
    fun `findCover skips 0-byte file and resolves next valid extension`() {
        val filesDir = tempFolder.newFolder("files_empty_file")
        val coversDir = CoverStore.coversDir(filesDir).apply { mkdirs() }

        val emptyJpg = File(coversDir, "b2.jpg")
        emptyJpg.writeBytes(ByteArray(0))

        val validPng = File(coversDir, "b2.png")
        validPng.writeBytes("png-content".toByteArray())

        val found = CoverStore.findCover(filesDir, "b2")
        assertNotNull("Should skip 0-byte jpg and find valid png", found)
        assertEquals("b2.png", found?.name)
    }

    @Test
    fun `findCover treats dot-tmp files as non-covers`() {
        val filesDir = tempFolder.newFolder("files_tmp")
        val coversDir = CoverStore.coversDir(filesDir).apply { mkdirs() }

        val tmpFile = File(coversDir, "b3.tmp")
        tmpFile.writeBytes("tmp-content".toByteArray())
        val leftoverTmp = File(coversDir, "b3.jpg.12345.tmp")
        leftoverTmp.writeBytes("leftover-tmp".toByteArray())

        assertNull("dot-tmp file must not be returned", CoverStore.findCover(filesDir, "b3"))
    }

    @Test
    fun `writeBytes writes atomically and creates valid cover file`() {
        val filesDir = tempFolder.newFolder("files_write_bytes")
        val expectedBytes = byteArrayOf(10, 20, 30, 40)

        val result = CoverStore.writeBytes(filesDir, "safe-book", expectedBytes)
        assertNotNull("writeBytes must succeed for safe ID", result)

        val coversDir = CoverStore.coversDir(filesDir)
        val writtenFile = File(coversDir, "safe-book.jpg")
        assertTrue("Written file must exist", writtenFile.exists())
        assertEquals(expectedBytes.size.toLong(), writtenFile.length())
        assertEquals(expectedBytes.toList(), writtenFile.readBytes().toList())

        val found = CoverStore.findCover(filesDir, "safe-book")
        assertNotNull("findCover must find atomically written cover", found)
        assertEquals("safe-book.jpg", found?.name)
    }

    @Test
    fun `writeBytes returns null for unsafe book IDs`() {
        val filesDir = tempFolder.newFolder("files_unsafe_write")
        val bytes = byteArrayOf(1, 2)

        assertNull("writeBytes must return null for traversal ID", CoverStore.writeBytes(filesDir, "../escape", bytes))
        assertNull("writeBytes must return null for slash ID", CoverStore.writeBytes(filesDir, "a/b", bytes))
        assertNull("writeBytes must return null for empty ID", CoverStore.writeBytes(filesDir, "", bytes))
    }

    @Test
    fun `atomic write leaves no partial target when write block throws and leaves no tmp leftover`() {
        val filesDir = tempFolder.newFolder("files_throw")
        val bookId = "throw-book"

        val result = CoverStore.writeCoverAtomic(filesDir, "$bookId.jpg") { out ->
            out.write("partial".toByteArray())
            out.flush()
            throw IOException("Simulated write interruption")
        }

        assertNull("writeCoverAtomic must return null when write fails", result)

        val coversDir = CoverStore.coversDir(filesDir)
        val targetFile = File(coversDir, "$bookId.jpg")
        assertFalse("Partial target file must not exist", targetFile.exists())

        val tmpFiles = coversDir.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals("No temporary .tmp files should be left over after failure", 0, tmpFiles.size)
    }

    @Test
    fun `atomic write preserves existing target file when subsequent write throws and leaves no tmp leftover`() {
        val filesDir = tempFolder.newFolder("files_overwrite_throw")
        val bookId = "preserve-book"
        val initialBytes = "original-cover-content".toByteArray()

        val initialResult = CoverStore.writeBytes(filesDir, bookId, initialBytes)
        assertNotNull("Initial write should succeed", initialResult)

        val failedResult = CoverStore.writeCoverAtomic(filesDir, "$bookId.jpg") { out ->
            out.write("corrupted-data".toByteArray())
            out.flush()
            throw IOException("Simulated disk error during overwrite")
        }

        assertNull("Failing overwrite must return null", failedResult)

        val coversDir = CoverStore.coversDir(filesDir)
        val targetFile = File(coversDir, "$bookId.jpg")
        assertTrue("Original file must still exist", targetFile.exists())
        assertEquals("Original content length must be preserved", initialBytes.size.toLong(), targetFile.length())
        assertEquals("Original file content must be preserved", "original-cover-content", targetFile.readText())

        val tmpFiles = coversDir.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals("No temporary .tmp files should be left over after failed overwrite", 0, tmpFiles.size)
    }

    @Test
    fun `concurrent write test with multiple threads ends with complete file and no tmp leftover`() {
        val filesDir = tempFolder.newFolder("files_concurrent")
        val bookId = "concurrent-book"
        val payloadA = ByteArray(2048) { 'A'.code.toByte() }
        val payloadB = ByteArray(2048) { 'B'.code.toByte() }

        val readyLatch = CountDownLatch(2)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(2)

        var errorA: Throwable? = null
        var errorB: Throwable? = null

        val threadA = thread(start = true) {
            readyLatch.countDown()
            startLatch.await()
            try {
                CoverStore.writeBytes(filesDir, bookId, payloadA)
            } catch (t: Throwable) {
                errorA = t
            } finally {
                doneLatch.countDown()
            }
        }

        val threadB = thread(start = true) {
            readyLatch.countDown()
            startLatch.await()
            try {
                CoverStore.writeBytes(filesDir, bookId, payloadB)
            } catch (t: Throwable) {
                errorB = t
            } finally {
                doneLatch.countDown()
            }
        }

        readyLatch.await(5, TimeUnit.SECONDS)
        startLatch.countDown()
        assertTrue("Concurrent writes should complete within timeout", doneLatch.await(10, TimeUnit.SECONDS))
        threadA.join(1000)
        threadB.join(1000)

        assertNull("Thread A should not have thrown", errorA)
        assertNull("Thread B should not have thrown", errorB)

        val coversDir = CoverStore.coversDir(filesDir)
        val targetFile = File(coversDir, "$bookId.jpg")
        assertTrue("Target file must exist after concurrent write", targetFile.exists())
        assertEquals("Target file length must match payload size exactly", 2048L, targetFile.length())

        val writtenBytes = targetFile.readBytes()
        val isAllA = writtenBytes.all { it == 'A'.code.toByte() }
        val isAllB = writtenBytes.all { it == 'B'.code.toByte() }
        assertTrue("File contents must be fully payload A or fully payload B without corruption", isAllA || isAllB)

        val tmpFiles = coversDir.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals("No temporary .tmp files should be left over", 0, tmpFiles.size)
    }

    @Test
    fun `writeCoverAtomic sweeps stale tmp files in coversDir but keeps fresh tmp and covers`() {
        val filesDir = tempFolder.newFolder("files_sweep")
        val coversDir = CoverStore.coversDir(filesDir).apply { mkdirs() }
        val nowMs = System.currentTimeMillis()

        val staleTmp = File(coversDir, "b_old.jpg.uuid.tmp").apply {
            writeText("stale tmp cover")
            setLastModified(nowMs - 7_200_000L)
        }

        val freshTmp = File(coversDir, "b_fresh.jpg.uuid.tmp").apply {
            writeText("fresh tmp cover")
            setLastModified(nowMs - 60_000L)
        }

        val existingCover = File(coversDir, "b_existing.jpg").apply {
            writeText("existing cover")
            setLastModified(nowMs - 7_200_000L)
        }

        val written = CoverStore.writeBytes(filesDir, "b_new", byteArrayOf(1, 2, 3))
        assertNotNull(written)
        val target = checkNotNull(written)
        assertTrue(target.exists())

        assertFalse("Stale .tmp (2h old) in covers/ must be swept", staleTmp.exists())
        assertTrue("Fresh .tmp (1m old) in covers/ must be kept", freshTmp.exists())
        assertTrue("Existing cover in covers/ must never be evicted", existingCover.exists())
    }

    @Test
    fun `SU5 importCoverExtension whitelists image types and defaults to jpg`() {
        assertEquals("jpg", CoverStore.importCoverExtension("OEBPS/images/cover.JPG"))
        assertEquals("jpeg", CoverStore.importCoverExtension("cover.jpeg"))
        assertEquals("png", CoverStore.importCoverExtension("a/b/c.png"))
        assertEquals("webp", CoverStore.importCoverExtension("c.WebP"))
        for (bad in listOf("cover.svg", "cover.xhtml", "cover.html", "cover.exe", "cover", "dir.png/cover", "../../x.sh", "", null)) {
            assertEquals("for '$bad'", "jpg", CoverStore.importCoverExtension(bad))
        }
    }

    @Test
    fun `SU5 writeImportedCover writes atomically with whitelisted ext and rejects unsafe ids`() {
        val filesDir = tempFolder.newFolder("su5")
        val written = CoverStore.writeImportedCover(filesDir, "local_abc", "img/cover.svg", "SVGDATA".byteInputStream())
        assertNotNull(written)
        assertEquals("local_abc.jpg", written!!.name)
        assertEquals(File(filesDir, "covers").canonicalPath, written.parentFile!!.canonicalPath)
        assertEquals("SVGDATA", written.readText())
        assertTrue(File(filesDir, "covers").listFiles()!!.none { it.name.endsWith(".tmp") })
        assertNull(CoverStore.writeImportedCover(filesDir, "../evil", "c.png", "x".byteInputStream()))
    }
}

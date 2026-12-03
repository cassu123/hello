package org.hello.reader.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SafePathsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun isSafeId_accepts_valid_ids() {
        val accepts = listOf(
            "b1234567-89ab-cdef-0123-456789abcdef", // UUID
            "101",                                 // numeric
            "book-arr-1",                          // slug
            "local_0123456789ab",                  // local prefix
            "valid.id_123-ABC",                    // combination of all allowed characters
            "a".repeat(128),                       // boundary: exactly 128 chars
            "a",                                   // boundary: single char
            "_valid_underscore",
            "-valid-hyphen",
        )
        for (id in accepts) {
            assertTrue("Expected isSafeId('$id') to be true", SafePaths.isSafeId(id))
        }
    }

    @Test
    fun isSafeId_rejects_traversal_and_malicious_ids() {
        val rejects = listOf(
            "",                      // empty
            "   ",                   // whitespace
            ".",                     // single dot
            "..",                    // double dot
            "a/b",                   // forward slash
            "a\\b",                  // backslash
            "%2e%2e",                // percent-encoded (% not in regex)
            "a".repeat(129),         // boundary: 129 chars
            "evil\u0000id",          // NUL byte
            "．．",                  // fullwidth unicode dots
            "../",                   // trailing slash
            "test/",                 // trailing slash
            "/test",                 // leading slash
            "id with space",         // space
            "id:colon",              // colon
            "id?param",              // question mark
            "id*star",               // star
            "<script>",              // tag
        )
        for (id in rejects) {
            assertFalse("Expected isSafeId('$id') to be false", SafePaths.isSafeId(id))
        }
    }

    @Test
    fun resolveInside_returns_exact_file_for_valid_segments() {
        val base = tempFolder.root
        val resolved = SafePaths.resolveInside(base, "servers", "srv1", "books", "b1")
        assertNotNull(resolved)
        // Must match exact on-disk layout byte-for-byte
        assertEquals(File(base, "servers/srv1/books/b1").path, resolved!!.path)
    }

    @Test
    fun resolveInside_rejects_traversal_segments() {
        val base = tempFolder.root
        assertNull(SafePaths.resolveInside(base, ".."))
        assertNull(SafePaths.resolveInside(base, "."))
        assertNull(SafePaths.resolveInside(base, "servers", "../evil"))
        assertNull(SafePaths.resolveInside(base, "servers", "srv1", "books", "b1/sub"))
        assertNull(SafePaths.resolveInside(base, "servers", "srv1", "books", "b1\\sub"))
        assertNull(SafePaths.resolveInside(base, "servers", "srv1", "books", "%2e%2e"))
    }

    @Test
    fun resolveInside_catches_symlink_escape() {
        val base = tempFolder.newFolder("base")
        val outside = tempFolder.newFolder("outside")

        val symlinkInsideBase = File(base, "symlink_dir")
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlinkInsideBase.toPath(), outside.toPath())
        }.isSuccess

        assumeTrue("Filesystem must support symlinks for this test", symlinkCreated)

        // Resolving through the symlink points outside base -> must return null
        val resolved = SafePaths.resolveInside(base, "symlink_dir", "target")
        assertNull("Expected null when path escapes base via symlink", resolved)
    }

    @Test
    fun bookDirectory_layout_is_byte_for_byte_identical_for_valid_ids() {
        val filesDir = tempFolder.root
        val serverId = "srv_uuid_123"
        val bookId = "book_uuid_456"

        val resolved = org.hello.reader.core.download.BookDownloadWorker.bookDirectory(filesDir, serverId, bookId)
        assertNotNull(resolved)
        val expected = File(filesDir, "servers/$serverId/books/$bookId")
        assertEquals(expected.path, resolved!!.path)
    }

    @Test
    fun isInsideAppDirs_allows_only_strictly_inside_books_covers_servers() {
        val filesDir = tempFolder.newFolder("files")
        for (d in listOf("books", "covers", "servers")) File(filesDir, d).mkdirs()
        assertTrue(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "books/b1.epub")))
        assertTrue(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "covers/b1.jpg")))
        assertTrue(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "servers/s/books/b")))
        // the folders themselves, the root, siblings, traversal
        assertFalse(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "books")))
        assertFalse(SafePaths.isInsideAppDirs(filesDir, filesDir))
        assertFalse(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "datastore/settings.pb")))
        assertFalse(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "books/../datastore")))
        assertFalse(SafePaths.isInsideAppDirs(filesDir, File(filesDir, "booksX/evil")))
        assertFalse(SafePaths.isInsideAppDirs(filesDir, tempFolder.newFolder("elsewhere")))
    }

    @Test
    fun deleteInsideAppDirs_refuses_outside_and_symlink_escape_but_deletes_inside() {
        val filesDir = tempFolder.newFolder("files2")
        val books = File(filesDir, "books").apply { mkdirs() }
        val inside = File(books, "b1").apply { mkdirs(); File(this, "x.epub").writeText("x") }
        val outside = tempFolder.newFolder("precious").also { File(it, "keep.txt").writeText("k") }
        val prefs = File(filesDir, "datastore").apply { mkdirs(); File(this, "s.pb").writeText("s") }

        assertFalse(SafePaths.deleteInsideAppDirs(filesDir, outside.path))
        assertFalse(SafePaths.deleteInsideAppDirs(filesDir, prefs.path))
        assertFalse(SafePaths.deleteInsideAppDirs(filesDir, books.path))
        assertFalse(SafePaths.deleteInsideAppDirs(null, inside.path))
        assertFalse(SafePaths.deleteInsideAppDirs(filesDir, ""))
        assertTrue(File(outside, "keep.txt").exists())
        assertTrue(File(prefs, "s.pb").exists())

        val link = File(books, "link")
        val linked = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        if (linked) {
            assertFalse(SafePaths.deleteInsideAppDirs(filesDir, link.path))
            assertTrue(File(outside, "keep.txt").exists())
        }

        assertTrue(SafePaths.deleteInsideAppDirs(filesDir, inside.path))
        assertFalse(inside.exists())
        assertTrue(books.exists())
    }
}

package org.hello.reader.core.util

import android.net.Uri
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverUriPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var booksDir: File
    private lateinit var coversDir: File
    private lateinit var serversDir: File
    private lateinit var cacheDir: File
    private val ownAuthority = "org.hello.reader.fileprovider"

    @Before
    fun setUp() {
        filesDir = tempFolder.newFolder("files")
        booksDir = File(filesDir, "books").apply { mkdirs() }
        coversDir = File(filesDir, "covers").apply { mkdirs() }
        serversDir = File(filesDir, "servers").apply { mkdirs() }
        cacheDir = tempFolder.newFolder("cache")
    }

    // --- ALLOWED TABLE ---

    @Test
    fun `isAllowed accepts https and http URLs`() {
        assertTrue(CoverUriPolicy.isAllowed("https://storyteller.example.com/api/books/123/cover", filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed("http://storyteller.example.com/api/books/123/cover", filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed("HTTPS://STORYTELLER.EXAMPLE.COM/COVER.JPG", filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed(Uri.parse("https://storyteller.example.com/cover.jpg"), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed accepts file inside covers dir`() {
        val coverFile = File(coversDir, "book_cover.jpg").apply { writeText("img") }
        val uriStr = "file://${coverFile.absolutePath}"
        assertTrue(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed("file:${coverFile.absolutePath}", filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed accepts file inside books dir`() {
        val bookCover = File(booksDir, "book123/cover.jpg").apply { parentFile?.mkdirs(); writeText("img") }
        val uriStr = "file://${bookCover.absolutePath}"
        assertTrue(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed accepts file inside servers dir`() {
        val serverCover = File(serversDir, "s1/books/b1/cover.png").apply { parentFile?.mkdirs(); writeText("img") }
        val uriStr = "file://${serverCover.absolutePath}"
        assertTrue(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed accepts content URI with own authority`() {
        val contentUri = "content://$ownAuthority/covers/b1.jpg"
        assertTrue(CoverUriPolicy.isAllowed(contentUri, filesDir, ownAuthority))
        assertTrue(CoverUriPolicy.isAllowed(Uri.parse(contentUri), filesDir, ownAuthority))
    }

    // --- REJECTED TABLE ---

    @Test
    fun `isAllowed rejects file pointing to shared_prefs`() {
        val sharedPrefsFile = File(filesDir.parentFile, "shared_prefs/app_prefs.xml")
        val uriStr = "file://${sharedPrefsFile.absolutePath}"
        assertFalse(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("file:///data/data/org.hello.reader/shared_prefs/x.xml", filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects file in filesDir root`() {
        val rootFile = File(filesDir, "secret.txt").apply { writeText("secret") }
        val uriStr = "file://${rootFile.absolutePath}"
        assertFalse(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects file in cacheDir`() {
        val cachedFile = File(cacheDir, "cached_cover.jpg").apply { writeText("img") }
        val uriStr = "file://${cachedFile.absolutePath}"
        assertFalse(CoverUriPolicy.isAllowed(uriStr, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(uriStr), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects dot-dot traversal escaping covers dir`() {
        val traversalPath = "file://${coversDir.absolutePath}/../shared_prefs/auth.xml"
        assertFalse(CoverUriPolicy.isAllowed(traversalPath, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(traversalPath), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects symlink escaping allowed dirs`() {
        val secretTarget = File(tempFolder.newFolder("private"), "secret.txt").apply { writeText("PRIVATE") }
        val symlinkInCovers = File(coversDir, "symlink_escape")
        runCatching {
            Files.createSymbolicLink(symlinkInCovers.toPath(), secretTarget.toPath())
        }
        if (symlinkInCovers.exists()) {
            val symlinkUri = "file://${symlinkInCovers.absolutePath}"
            assertFalse(CoverUriPolicy.isAllowed(symlinkUri, filesDir, ownAuthority))
            assertFalse(CoverUriPolicy.isAllowed(Uri.parse(symlinkUri), filesDir, ownAuthority))
        }
    }

    @Test
    fun `isAllowed rejects content URI with other authority`() {
        val otherContent = "content://com.other.provider/images/cover.jpg"
        assertFalse(CoverUriPolicy.isAllowed(otherContent, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(otherContent), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects content URI with spoofed authority prefix`() {
        val spoofedContent = "content://${ownAuthority}.evil/covers/b1.jpg"
        assertFalse(CoverUriPolicy.isAllowed(spoofedContent, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse(spoofedContent), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects javascript scheme`() {
        assertFalse(CoverUriPolicy.isAllowed("javascript:alert(1)", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse("javascript:alert(1)"), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects data scheme`() {
        assertFalse(CoverUriPolicy.isAllowed("data:image/png;base64,iVBORw0KGgoAAAANSUhEUg==", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(Uri.parse("data:image/png;base64,..."), filesDir, ownAuthority))
    }

    @Test
    fun `isAllowed rejects empty, null, blank, and garbage inputs`() {
        assertFalse(CoverUriPolicy.isAllowed(null as String?, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed(null as Uri?, filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("   ", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("garbage://foo/bar", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("file://", filesDir, ownAuthority))
        assertFalse(CoverUriPolicy.isAllowed("content://", filesDir, ownAuthority))
    }
}

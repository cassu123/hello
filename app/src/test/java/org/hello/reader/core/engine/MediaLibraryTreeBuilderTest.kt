package org.hello.reader.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import java.io.File
import kotlinx.coroutines.test.runTest
import org.hello.reader.core.engine.audio.MediaLibraryTreeBuilder
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(UnstableApi::class)
class MediaLibraryTreeBuilderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val readaloudBook = Book(
        id = "b1",
        serverId = "s1",
        title = "Readaloud Novel",
        authors = listOf("Brandon Sanderson"),
        mediaType = BookMediaType.READALOUD,
    )

    private val audiobook = Book(
        id = "b2",
        serverId = "s1",
        title = "Audiobook Only",
        authors = listOf("Terry Pratchett", "Neil Gaiman"),
        mediaType = BookMediaType.AUDIO_ONLY,
    )

    private val ebookWithAudio = Book(
        id = "b3",
        serverId = "s1",
        title = "Hybrid Book",
        authors = listOf("Ursula K. Le Guin"),
        mediaType = BookMediaType.EBOOK_ONLY,
        hasAudiobook = true,
    )

    private val plainEbook = Book(
        id = "b4",
        serverId = "s1",
        title = "Text Only Book",
        authors = listOf("Frank Herbert"),
        mediaType = BookMediaType.EBOOK_ONLY,
    )

    @Test
    fun `buildRootItem constructs browsable root node`() {
        val root = MediaLibraryTreeBuilder.buildRootItem("Hello Reader")

        assertEquals(MediaLibraryTreeBuilder.ROOT_ID, root.mediaId)
        assertEquals(true, root.mediaMetadata.isBrowsable)
        assertEquals(false, root.mediaMetadata.isPlayable)
        assertEquals(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, root.mediaMetadata.mediaType)
        assertEquals("Hello Reader", root.mediaMetadata.title.toString())
    }

    @Test
    fun `buildCategoryItem constructs browsable category nodes`() {
        val continueItem = MediaLibraryTreeBuilder.buildCategoryItem(
            MediaLibraryTreeBuilder.CATEGORY_CONTINUE_LISTENING,
            "Continue listening",
        )
        assertNotNull(continueItem)
        assertEquals(MediaLibraryTreeBuilder.CATEGORY_CONTINUE_LISTENING, continueItem!!.mediaId)
        assertEquals(true, continueItem.mediaMetadata.isBrowsable)
        assertEquals(false, continueItem.mediaMetadata.isPlayable)
        assertEquals("Continue listening", continueItem.mediaMetadata.title.toString())

        val downloadedItem = MediaLibraryTreeBuilder.buildCategoryItem(
            MediaLibraryTreeBuilder.CATEGORY_DOWNLOADED,
            "Downloaded",
        )
        assertNotNull(downloadedItem)
        assertEquals(MediaLibraryTreeBuilder.CATEGORY_DOWNLOADED, downloadedItem!!.mediaId)

        val recentItem = MediaLibraryTreeBuilder.buildCategoryItem(
            MediaLibraryTreeBuilder.CATEGORY_RECENT,
            "Recent",
        )
        assertNotNull(recentItem)
        assertEquals(MediaLibraryTreeBuilder.CATEGORY_RECENT, recentItem!!.mediaId)

        val invalid = MediaLibraryTreeBuilder.buildCategoryItem("unknown_category", "Unknown")
        assertNull(invalid)
    }

    @Test
    fun `isAudioEligible correctly identifies books with audio capabilities`() {
        assertTrue(MediaLibraryTreeBuilder.isAudioEligible(readaloudBook))
        assertTrue(MediaLibraryTreeBuilder.isAudioEligible(audiobook))
        assertTrue(MediaLibraryTreeBuilder.isAudioEligible(ebookWithAudio))
        assertFalse(MediaLibraryTreeBuilder.isAudioEligible(plainEbook))
    }

    @Test
    fun `filterAudioBooks filters out plain text ebooks`() {
        val allBooks = listOf(readaloudBook, audiobook, ebookWithAudio, plainEbook)
        val filtered = MediaLibraryTreeBuilder.filterAudioBooks(allBooks)

        assertEquals(3, filtered.size)
        assertEquals(listOf("b1", "b2", "b3"), filtered.map { it.id })
    }

    @Test
    fun `buildBookItem constructs playable media item with correct metadata`() {
        val item = MediaLibraryTreeBuilder.buildBookItem(readaloudBook)

        assertEquals("book:b1", item.mediaId)
        assertEquals("Readaloud Novel", item.mediaMetadata.title.toString())
        assertEquals("Brandon Sanderson", item.mediaMetadata.artist.toString())
        assertEquals(false, item.mediaMetadata.isBrowsable)
        assertEquals(true, item.mediaMetadata.isPlayable)
        assertEquals(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, item.mediaMetadata.mediaType)
    }

    @Test
    fun `buildBookItem formats multiple authors as comma-separated list`() {
        val item = MediaLibraryTreeBuilder.buildBookItem(audiobook)

        assertEquals("Terry Pratchett, Neil Gaiman", item.mediaMetadata.artist.toString())
    }

    @Test
    fun `paginate returns first page correctly`() {
        val items = listOf("a", "b", "c", "d", "e")
        val result = MediaLibraryTreeBuilder.paginate(items, page = 0, pageSize = 2)
        assertEquals(listOf("a", "b"), result)
    }

    @Test
    fun `paginate returns middle page correctly`() {
        val items = listOf("a", "b", "c", "d", "e")
        val result = MediaLibraryTreeBuilder.paginate(items, page = 1, pageSize = 2)
        assertEquals(listOf("c", "d"), result)
    }

    @Test
    fun `paginate returns partial last page correctly`() {
        val items = listOf("a", "b", "c", "d", "e")
        val result = MediaLibraryTreeBuilder.paginate(items, page = 2, pageSize = 2)
        assertEquals(listOf("e"), result)
    }

    @Test
    fun `paginate returns empty when page is past end`() {
        val items = listOf("a", "b", "c", "d", "e")
        val result = MediaLibraryTreeBuilder.paginate(items, page = 3, pageSize = 2)
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `paginate handles Int MAX_VALUE pageSize without overflow`() {
        val items = listOf("a", "b", "c", "d", "e")
        val page0 = MediaLibraryTreeBuilder.paginate(items, page = 0, pageSize = Int.MAX_VALUE)
        assertEquals(items, page0)

        val page1 = MediaLibraryTreeBuilder.paginate(items, page = 1, pageSize = Int.MAX_VALUE)
        assertEquals(emptyList<String>(), page1)
    }

    @Test
    fun `paginate returns empty for empty list or invalid arguments`() {
        assertEquals(emptyList<String>(), MediaLibraryTreeBuilder.paginate(emptyList<String>(), page = 0, pageSize = 10))
        assertEquals(emptyList<String>(), MediaLibraryTreeBuilder.paginate(listOf("a", "b"), page = -1, pageSize = 10))
        assertEquals(emptyList<String>(), MediaLibraryTreeBuilder.paginate(listOf("a", "b"), page = 0, pageSize = 0))
        assertEquals(emptyList<String>(), MediaLibraryTreeBuilder.paginate(listOf("a", "b"), page = 0, pageSize = -5))
    }

    @Test
    fun `resolvePlaybackArtworkUri returns content URI when cached content URI is provided`() = runTest {
        var grantedPackage: String? = null
        var grantedUri: Uri? = null
        val filesDir = tempFolder.newFolder("files1")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun grantUriPermission(toPackage: String, uri: Uri, modeFlags: Int) {
                grantedPackage = toPackage
                grantedUri = uri
            }
        }
        val contentUri = "content://${MediaLibraryTreeBuilder.FILE_PROVIDER_AUTHORITY}/covers/b1.jpg"
        val resolved = MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(
            context = context,
            bookId = "b1",
            coverUrl = contentUri,
        )
        assertNotNull(resolved)
        assertEquals("content", resolved?.scheme)
        assertEquals(contentUri, resolved.toString())
        assertEquals(MediaLibraryTreeBuilder.ANDROID_AUTO_PACKAGE, grantedPackage)
        assertEquals(contentUri, grantedUri.toString())
    }

    @Test
    fun `resolvePlaybackArtworkUri returns file URI when local file URI is provided`() = runTest {
        val filesDir = tempFolder.newFolder("files2")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
        }
        val fileUri = "file:///data/user/0/song.hello.reader/files/covers/b1.jpg"
        val resolved = MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(
            context = context,
            bookId = "b1",
            coverUrl = fileUri,
        )
        assertNotNull(resolved)
        assertEquals("file", resolved?.scheme)
        assertEquals(fileUri, resolved.toString())
    }

    @Test
    fun `resolvePlaybackArtworkUri never returns http or https URL`() = runTest {
        val filesDir = tempFolder.newFolder("files3")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
        }
        val httpUrl = "https://storyteller.example.com/api/books/b1/cover"
        val resolved = MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(
            context = context,
            bookId = "b1",
            coverUrl = httpUrl,
            timeoutMs = 50L,
        )
        // Must never return the remote https URL
        assertNull(resolved)
    }

    @Test
    fun `resolvePlaybackArtworkUri returns null when cover is missing`() = runTest {
        val filesDir = tempFolder.newFolder("files4")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
        }
        val resolved = MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(
            context = context,
            bookId = "b_missing",
            coverUrl = null,
        )
        assertNull(resolved)
    }

    @Test
    fun `resolvePlaybackArtworkUri returns null on timeout`() = runTest {
        val filesDir = tempFolder.newFolder("files5")
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
        }
        val resolved = MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(
            context = context,
            bookId = "b1",
            coverUrl = "https://example.com/slow_cover.jpg",
            timeoutMs = 0L,
        )
        assertNull(resolved)
    }

    @Test
    fun `grantCoverUriPermission grants permission for content scheme safely and ignores non-content`() {
        var grantCount = 0
        val context = object : ContextWrapper(null) {
            override fun grantUriPermission(toPackage: String, uri: Uri, modeFlags: Int) {
                grantCount++
            }
        }
        val contentUri = Uri.parse("content://my.authority/file")
        val fileUri = Uri.parse("file:///path/file")

        MediaLibraryTreeBuilder.grantCoverUriPermission(context, contentUri, "com.target.app")
        assertEquals(1, grantCount)

        MediaLibraryTreeBuilder.grantCoverUriPermission(context, fileUri, "com.target.app")
        assertEquals(1, grantCount) // Non-content URI ignored
    }

    @Test
    fun `grantCoverUriPermission catches SecurityException without crashing`() {
        val failingContext = object : ContextWrapper(null) {
            override fun grantUriPermission(toPackage: String, uri: Uri, modeFlags: Int) {
                throw SecurityException("Permission denied")
            }
        }
        val contentUri = Uri.parse("content://my.authority/file")
        // Should not throw
        MediaLibraryTreeBuilder.grantCoverUriPermission(failingContext, contentUri, "com.target.app")
    }
}

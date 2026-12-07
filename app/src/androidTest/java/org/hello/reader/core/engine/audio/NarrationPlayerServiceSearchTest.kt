package org.hello.reader.core.engine.audio

import android.content.ComponentName
import android.content.Context
import android.media.browse.MediaBrowser
import androidx.media3.session.MediaBrowser as Media3Browser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.runBlocking
import org.hello.reader.app.HelloApplication
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.LocalLibrary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Item #1 (voice search): the real service, reached as Assistant and Auto reach it (the platform
 * MediaBrowser, which Media3 serves through its legacy stub), advertises search and answers it
 * from the active library only.
 */
@RunWith(AndroidJUnit4::class)
class NarrationPlayerServiceSearchTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val bookDao get() = (context as HelloApplication).container.database.bookDao()

    private val audioBook = Book(
        id = AUDIO_ID,
        serverId = LocalLibrary.SERVER_ID,
        userId = LocalLibrary.USER_ID,
        title = "Zebra Lanterns Voice Test",
        authors = listOf("Quentin Okafor"),
        mediaType = BookMediaType.AUDIO_ONLY,
    )

    // Same words in the title, but no audio: search must not offer it.
    private val ebook = Book(
        id = EBOOK_ID,
        serverId = LocalLibrary.SERVER_ID,
        userId = LocalLibrary.USER_ID,
        title = "Zebra Lanterns Voice Test Ebook",
        authors = listOf("Quentin Okafor"),
        mediaType = BookMediaType.EBOOK_ONLY,
    )

    private var browser: MediaBrowser? = null

    @Before
    fun seed() = runBlocking {
        bookDao.upsertBooks(
            listOf(
                BookEntity.fromDomain(audioBook, LocalLibrary.USER_ID),
                BookEntity.fromDomain(ebook, LocalLibrary.USER_ID),
            ),
        )
    }

    @After
    fun cleanUp() {
        instrumentation.runOnMainSync { runCatching { browser?.disconnect() } }
        runBlocking {
            bookDao.deleteLocalBook(AUDIO_ID)
            bookDao.deleteLocalBook(EBOOK_ID)
        }
    }

    private fun connect(): MediaBrowser {
        val connected = CountDownLatch(1)
        var failed = false
        instrumentation.runOnMainSync {
            browser = MediaBrowser(
                context,
                ComponentName(context, NarrationPlayerService::class.java),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() = connected.countDown()
                    override fun onConnectionFailed() {
                        failed = true
                        connected.countDown()
                    }
                },
                null,
            ).also { it.connect() }
        }
        assertTrue("MediaBrowser should connect within 10s", connected.await(10, TimeUnit.SECONDS))
        assertTrue("MediaBrowser connection should not fail", !failed)
        return browser!!
    }

    /**
     * The platform MediaBrowser has no search, so search goes through a Media3 browser. It reaches
     * the same onSearch/onGetSearchResult callbacks, as a trusted controller (this app's package).
     */
    private fun search(query: String): List<String> {
        val token = SessionToken(context, ComponentName(context, NarrationPlayerService::class.java))
        // Built on the main thread so its application looper is the main looper.
        var browserFuture: ListenableFuture<Media3Browser>? = null
        instrumentation.runOnMainSync { browserFuture = Media3Browser.Builder(context, token).buildAsync() }
        val media3 = browserFuture!!.get(10, TimeUnit.SECONDS)
        try {
            var searchFuture: ListenableFuture<LibraryResult<Void>>? = null
            instrumentation.runOnMainSync { searchFuture = media3.search(query, null) }
            val searched = searchFuture!!.get(10, TimeUnit.SECONDS)
            assertEquals("search '$query' result code", LibraryResult.RESULT_SUCCESS, searched.resultCode)

            var resultFuture: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>? = null
            instrumentation.runOnMainSync { resultFuture = media3.getSearchResult(query, 0, 50, null) }
            val result = resultFuture!!.get(10, TimeUnit.SECONDS)
            assertEquals("getSearchResult '$query' result code", LibraryResult.RESULT_SUCCESS, result.resultCode)
            return result.value.orEmpty().map { it.mediaId }
        } finally {
            instrumentation.runOnMainSync { media3.release() }
        }
    }

    @Test(timeout = 30_000)
    fun rootAdvertisesSearchSupport() {
        val extras = connect().extras
        assertNotNull("Root extras", extras)
        assertTrue(extras!!.getBoolean(NarrationPlayerService.EXTRAS_KEY_SEARCH_SUPPORTED, false))
    }

    @Test(timeout = 30_000)
    fun searchByTitleOrAuthor_returnsOnlyTheAudioBook() {
        val expected = listOf("${MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX}$AUDIO_ID")
        assertEquals(expected, search("zebra lanterns"))
        assertEquals(expected, search("Quentin Okafor"))
        assertEquals(expected, search("Zebra Lanterns Voice Test by Quentin Okafor"))
    }

    @Test(timeout = 30_000)
    fun searchWithNoMatch_returnsNothing() {
        assertEquals(emptyList<String>(), search("qqzx no such book"))
    }

    private companion object {
        const val AUDIO_ID = "local_voice_search_test_audio"
        const val EBOOK_ID = "local_voice_search_test_ebook"
    }
}

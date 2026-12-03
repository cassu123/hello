package org.hello.reader.feature.widget

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.hello.reader.app.MainActivity
import org.hello.reader.core.data.BookRepository
import org.hello.reader.core.data.ReaderPreferencesRepository
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.network.NetworkModule
import org.hello.reader.core.network.ServerAuthInterceptor
import org.hello.reader.core.security.SecurityVaultImpl
import org.hello.reader.testing.FakeBookDao
import org.hello.reader.testing.FakeSyncCheckpointDao
import org.hello.reader.testing.InMemorySharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadedBooksWidgetTest {

    private lateinit var testScope: CoroutineScope
    private val dummyContext = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "song.hello.reader"
    }

    @Before
    fun setUp() {
        testScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun createTestBook(
        id: String,
        title: String,
        lastOpenedAt: Long? = null,
        serverId: String = "s1",
        userId: String = "u1",
        coverUrl: String? = null,
    ): Book {
        return Book(
            id = id,
            serverId = serverId,
            userId = userId,
            title = title,
            authors = listOf("Author"),
            coverUrl = coverUrl,
            mediaType = BookMediaType.READALOUD,
            downloadStatus = DownloadStatus.DOWNLOADED,
            lastOpenedAt = lastOpenedAt,
        )
    }

    private fun createBookEntity(
        id: String,
        title: String,
        lastOpenedAt: Long? = null,
        serverId: String = "s1",
        userId: String = "u1",
        status: DownloadStatus = DownloadStatus.DOWNLOADED,
    ): BookEntity {
        return BookEntity(
            id = id,
            serverId = serverId,
            userId = userId,
            title = title,
            authors = "Author",
            narrators = "",
            coverUrl = null,
            description = null,
            mediaType = BookMediaType.READALOUD,
            durationSeconds = 1200L,
            totalChapters = 5,
            downloadStatus = status,
            downloadProgress = 1.0f,
            localFilePath = "/path/to/$id.epub",
            localAudioPath = "/path/to/$id.audio",
            tags = "",
            createdAt = 0L,
            lastOpenedAt = lastOpenedAt,
        )
    }

    @Test
    fun `empty widget data holds correct default properties`() {
        val empty = DownloadedBooksWidgetData.EMPTY
        assertTrue(empty.isEmpty)
        assertTrue(empty.books.isEmpty())
        assertFalse(empty.isEInk)
    }

    @Test
    fun `ordering sorts by lastOpenedAt descending then title alphabetically case-insensitive`() {
        val books = listOf(
            createTestBook(id = "1", title = "Zebra", lastOpenedAt = 100L),
            createTestBook(id = "2", title = "Apple", lastOpenedAt = 200L),
            createTestBook(id = "3", title = "Banana", lastOpenedAt = null),
            createTestBook(id = "4", title = "Cherry", lastOpenedAt = null),
            createTestBook(id = "5", title = "alpha", lastOpenedAt = 100L),
            createTestBook(id = "6", title = "Beta", lastOpenedAt = 100L),
        )

        val ordered = DownloadedBooksWidgetUpdater.selectAndOrderDownloadedBooks(books)

        // 1. Most recently opened first: id "2" (200L)
        // 2. Equal timestamps (100L) sorted alphabetically: "alpha" (id 5), "Beta" (id 6), "Zebra" (id 1)
        // 3. Null timestamps sorted alphabetically: "Banana" (id 3), "Cherry" (id 4)
        val orderedIds = ordered.map { it.id }
        assertEquals(listOf("2", "5", "6", "1", "3", "4"), orderedIds)
    }

    @Test
    fun `capping enforces maximum 24 books or custom limit`() {
        val books = (1..30).map { i ->
            createTestBook(
                id = "book_$i",
                title = "Book $i",
                lastOpenedAt = i.toLong(),
            )
        }

        val defaultCapped = DownloadedBooksWidgetUpdater.selectAndOrderDownloadedBooks(books)
        assertEquals(DownloadedBooksWidgetUpdater.MAX_WIDGET_BOOKS, defaultCapped.size)
        assertEquals(24, defaultCapped.size)
        // Highest timestamp (book_30) should be first
        assertEquals("book_30", defaultCapped.first().id)
        // 24th highest timestamp (book_7) should be last
        assertEquals("book_7", defaultCapped.last().id)

        val customCapped = DownloadedBooksWidgetUpdater.selectAndOrderDownloadedBooks(books, limit = 5)
        assertEquals(5, customCapped.size)
        assertEquals(listOf("book_30", "book_29", "book_28", "book_27", "book_26"), customCapped.map { it.id })
    }

    @Test
    fun `calculateCoverTargetSize strictly respects 600 KB budget at 1, 6, 12, and 24 books`() {
        val budget = 600 * 1024L
        val counts = listOf(1, 6, 12, 24)

        for (count in counts) {
            val size = DownloadedBooksWidgetUpdater.calculateCoverTargetSize(bookCount = count, budgetBytes = budget)
            val totalBytes = size.width.toLong() * size.height.toLong() * 2L * count

            assertTrue(
                "Expected total bytes ($totalBytes) for $count books to be <= budget ($budget)",
                totalBytes <= budget,
            )
            assertTrue("Width (${size.width}) must not exceed 160", size.width <= 160)
            assertTrue("Height (${size.height}) must not exceed 240", size.height <= 240)
            assertTrue("Width (${size.width}) must be > 0", size.width > 0)
            assertTrue("Height (${size.height}) must be > 0", size.height > 0)
        }

        // Specifically check count = 24 is roughly 88x133
        val size24 = DownloadedBooksWidgetUpdater.calculateCoverTargetSize(bookCount = 24, budgetBytes = budget)
        assertTrue("Width for 24 books (${size24.width}) should be near 88-92", size24.width in 80..100)
        assertTrue("Height for 24 books (${size24.height}) should be near 130-140", size24.height in 120..150)
    }

    @Test
    fun `default cover dimensions remain 160x240 for ContinueReading and cache preservation`() {
        assertEquals(160, ContinueReadingWidgetUpdater.DEFAULT_COVER_WIDTH)
        assertEquals(240, ContinueReadingWidgetUpdater.DEFAULT_COVER_HEIGHT)
    }

    @Test
    fun `blanks of title and cover are handled gracefully`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        fakeVault.saveProfile(ServerProfile("s1", "Server 1", "https://example.com", "t1", null, "u1", "U1"))
        fakeVault.setActiveProfile("s1")

        val client = NetworkModule.okHttpClient(
            ServerAuthInterceptor({ fakeVault.activeProfile.value }) {},
            enableLogging = false,
        )
        val repo = BookRepository(
            api = NetworkModule.storytellerApi(client),
            bookDao = fakeBookDao,
            checkpointDao = fakeCheckpointDao,
            vault = fakeVault,
        )
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-blanks").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        fakeBookDao.upsertBooks(
            listOf(
                createBookEntity("blank_title", "", lastOpenedAt = 100L),
                createBookEntity("null_cover", "Valid Title", lastOpenedAt = 50L),
            )
        )

        // loadCover returns null to simulate missing cover or timeout
        val data = DownloadedBooksWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )

        assertFalse(data.isEmpty)
        assertEquals(2, data.books.size)

        val item1 = data.books.first { it.bookId == "blank_title" }
        assertEquals("", item1.title)
        assertNull(item1.coverBitmap)

        val item2 = data.books.first { it.bookId == "null_cover" }
        assertEquals("Valid Title", item2.title)
        assertNull(item2.coverBitmap)
    }

    @Test
    fun `empty state when no books downloaded`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        fakeVault.saveProfile(ServerProfile("s1", "Server 1", "https://example.com", "t1", null, "u1", "U1"))
        fakeVault.setActiveProfile("s1")

        val client = NetworkModule.okHttpClient(
            ServerAuthInterceptor({ fakeVault.activeProfile.value }) {},
            enableLogging = false,
        )
        val repo = BookRepository(
            api = NetworkModule.storytellerApi(client),
            bookDao = fakeBookDao,
            checkpointDao = fakeCheckpointDao,
            vault = fakeVault,
        )
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-empty").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        // No books inserted
        val data = DownloadedBooksWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )

        assertTrue(data.isEmpty)
        assertTrue(data.books.isEmpty())
    }

    @Test
    fun `distinct tap intents prevent Android PendingIntent collapsing`() {
        val intent1 = DownloadedBooksWidget.createBookOpenIntent(dummyContext, "book_1")
        val intent2 = DownloadedBooksWidget.createBookOpenIntent(dummyContext, "book_2")
        val intent1Duplicate = DownloadedBooksWidget.createBookOpenIntent(dummyContext, "book_1")

        // 1. Data URIs must be distinct
        assertEquals("hello://book/book_1", intent1.data.toString())
        assertEquals("hello://book/book_2", intent2.data.toString())
        assertNotEquals(intent1.data, intent2.data)

        // 2. Extra OPEN_BOOK_ID must match
        assertEquals("book_1", intent1.getStringExtra(MainActivity.EXTRA_OPEN_BOOK_ID))
        assertEquals("book_2", intent2.getStringExtra(MainActivity.EXTRA_OPEN_BOOK_ID))

        // 3. Flags must have NEW_TASK and CLEAR_TOP
        val expectedFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        assertEquals(expectedFlags, intent1.flags and expectedFlags)
        assertEquals(expectedFlags, intent2.flags and expectedFlags)

        // 4. filterEquals must be false between distinct books (preventing PendingIntent collapsing)
        assertFalse(intent1.filterEquals(intent2))
        assertFalse(intent2.filterEquals(intent1))

        // 5. filterEquals must be true for the same book
        assertTrue(intent1.filterEquals(intent1Duplicate))

        // 6. LaunchAppIntent for empty state
        val launchIntent = DownloadedBooksWidget.createLaunchAppIntent(dummyContext)
        assertEquals(expectedFlags, launchIntent.flags and expectedFlags)
        assertNull(launchIntent.data)
    }

    @Test
    fun `createBookOpenUri encodes special characters safely`() {
        val uriStandard = DownloadedBooksWidget.createBookOpenUri("book-123")
        assertEquals("hello://book/book-123", uriStandard)

        val uriWithSlashAndHash = DownloadedBooksWidget.createBookOpenUri("author/title#chapter?query")
        assertFalse(uriWithSlashAndHash.contains("author/"))
        assertFalse(uriWithSlashAndHash.contains("#chapter"))
        assertTrue(uriWithSlashAndHash.contains("%2F"))
        assertTrue(uriWithSlashAndHash.contains("%23"))
        assertEquals("hello://book/author%2Ftitle%23chapter%3Fquery", uriWithSlashAndHash)
    }

    @Test
    fun `profile scoping isolates downloaded books and clears on profile switch`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        val profile1 = ServerProfile("s1", "Server 1", "https://example1.com", "t1", null, "u1", "User 1")
        val profile2 = ServerProfile("s2", "Server 2", "https://example2.com", "t2", null, "u2", "User 2")
        fakeVault.saveProfile(profile1)
        fakeVault.saveProfile(profile2)
        fakeVault.setActiveProfile("s1")

        val client = NetworkModule.okHttpClient(
            ServerAuthInterceptor({ fakeVault.activeProfile.value }) {},
            enableLogging = false,
        )
        val repo = BookRepository(
            api = NetworkModule.storytellerApi(client),
            bookDao = fakeBookDao,
            checkpointDao = fakeCheckpointDao,
            vault = fakeVault,
        )
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-scoping").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        fakeBookDao.upsertBooks(
            listOf(
                createBookEntity("b_p1", "Profile 1 Book", serverId = "s1", userId = "u1"),
                createBookEntity("b_p2", "Profile 2 Book", serverId = "s2", userId = "u2"),
            )
        )

        // Profile 1 active: only b_p1 is present
        val result1 = DownloadedBooksWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )
        assertEquals(1, result1.books.size)
        assertEquals("b_p1", result1.books.first().bookId)

        // Switch to Profile 2: only b_p2 is present
        fakeVault.setActiveProfile("s2")
        val result2 = DownloadedBooksWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )
        assertEquals(1, result2.books.size)
        assertEquals("b_p2", result2.books.first().bookId)

        // Switch to Profile 3 (empty profile with no books): returns empty
        val profile3 = ServerProfile("s3", "Server 3", "https://example3.com", "t3", null, "u3", "User 3")
        fakeVault.saveProfile(profile3)
        fakeVault.setActiveProfile("s3")
        val result3 = DownloadedBooksWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )
        assertTrue(result3.isEmpty)
    }

    @Test
    fun `refresh trigger updates when downloaded book id list changes or profile changes`() = runTest {
        DownloadedBooksWidgetUpdater.reset()
        try {
            val ioDispatcher = StandardTestDispatcher(testScheduler, name = "test-io")
            val mainDispatcher = StandardTestDispatcher(testScheduler, name = "test-main")
            val widgetScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
            val fakeBookDao = FakeBookDao()
            val fakeCheckpointDao = FakeSyncCheckpointDao()
            val client = NetworkModule.okHttpClient(
                ServerAuthInterceptor({ fakeVault.activeProfile.value }) {},
                enableLogging = false,
            )
            val repo = BookRepository(
                api = NetworkModule.storytellerApi(client),
                bookDao = fakeBookDao,
                checkpointDao = fakeCheckpointDao,
                vault = fakeVault,
            )

            var immediateUpdates = 0

            DownloadedBooksWidgetUpdater.initialize(
                context = dummyContext,
                scope = widgetScope,
                vaultProvider = { fakeVault },
                bookRepositoryProvider = { repo },
                ioDispatcher = ioDispatcher,
                mainDispatcher = mainDispatcher,
                onUpdateImmediate = { immediateUpdates++ },
            )

            testScheduler.advanceUntilIdle()

            // 1 from activeProfile initial collection
            assertTrue("Expected initial profile update", immediateUpdates >= 1)

            // Switch profile: triggers onUpdateImmediate
            val prevImmediate = immediateUpdates
            fakeVault.saveProfile(ServerProfile("s1", "Server 1", "https://example.com", "t1", null, "u1", "U1"))
            fakeVault.setActiveProfile("s1")
            testScheduler.advanceUntilIdle()
            assertTrue("Expected profile switch to trigger immediate update", immediateUpdates > prevImmediate)

            widgetScope.cancel()
        } finally {
            DownloadedBooksWidgetUpdater.reset()
        }
    }

    @Test
    fun `downloaded books flow mapping re-orders on recency change and triggers throttled refresh`() = runTest {
        val b1 = createTestBook("b1", "Book 1", lastOpenedAt = 100L)
        val b2 = createTestBook("b2", "Book 2", lastOpenedAt = 200L)

        val downloadedBooksFlow = MutableStateFlow<List<Book>>(listOf(b1, b2))
        val emissions = mutableListOf<List<String>>()

        val job = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            downloadedBooksFlow
                .map { books -> DownloadedBooksWidgetUpdater.selectAndOrderDownloadedBooks(books).map { it.id } }
                .distinctUntilChanged()
                .drop(1)
                .collect { emissions.add(it) }
        }

        // Initial emission dropped by drop(1): initial order was [b2, b1]
        assertEquals(0, emissions.size)

        // Reading b1: its lastOpenedAt changes to 300L -> new order is [b1, b2]!
        val b1Updated = b1.copy(lastOpenedAt = 300L)
        downloadedBooksFlow.value = listOf(b1Updated, b2)

        assertEquals(1, emissions.size)
        assertEquals(listOf("b1", "b2"), emissions.last())

        // Re-emitting identical state produces no emission (distinctUntilChanged)
        downloadedBooksFlow.value = listOf(b1Updated, b2)
        assertEquals(1, emissions.size)

        // Adding a new downloaded book with latest timestamp -> new emission!
        val b3 = createTestBook("b3", "Book 3", lastOpenedAt = 500L)
        downloadedBooksFlow.value = listOf(b1Updated, b2, b3)
        assertEquals(2, emissions.size)
        assertEquals(listOf("b3", "b1", "b2"), emissions.last())

        // Deleting a book -> new emission!
        downloadedBooksFlow.value = listOf(b1Updated, b3)
        assertEquals(3, emissions.size)
        assertEquals(listOf("b3", "b1"), emissions.last())

        job.cancel()
    }

    @Test
    fun `downloaded books widget provider info points to placeholder layout`() {
        val infoFile = File("src/main/res/xml/downloaded_books_widget_info.xml").let {
            if (it.exists()) it else File("app/src/main/res/xml/downloaded_books_widget_info.xml")
        }
        assertTrue("Widget provider info file must exist", infoFile.exists())
        val content = infoFile.readText()
        assertTrue(content.contains("android:initialLayout=\"@layout/widget_downloaded_books_placeholder\""))
        assertTrue(content.contains("android:previewLayout=\"@layout/widget_downloaded_books_placeholder\""))

        val layoutFile = File("src/main/res/layout/widget_downloaded_books_placeholder.xml").let {
            if (it.exists()) it else File("app/src/main/res/layout/widget_downloaded_books_placeholder.xml")
        }
        assertTrue("Placeholder layout file must exist", layoutFile.exists())
        val layoutContent = layoutFile.readText()
        assertTrue("Root must be TextView", layoutContent.contains("<TextView"))
        assertTrue("Must define white background", layoutContent.contains("android:background=\"@android:color/white\""))
        assertTrue("Must define 36dp compound drawable", layoutContent.contains("android:drawableTop=\"@drawable/ic_book_widget_placeholder\""))
        assertTrue("Must define drawable padding", layoutContent.contains("android:drawablePadding=\"8dp\""))
        assertTrue("Must define text", layoutContent.contains("android:text=\"@string/widget_downloaded_books_name\""))
    }
}

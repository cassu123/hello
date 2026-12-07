package org.hello.reader.feature.widget

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.hello.reader.core.data.BookRepository
import org.hello.reader.core.data.ReaderPreferencesRepository
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.engine.audio.AudioPlaybackController
import org.hello.reader.core.engine.audio.PlaybackSession
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.network.NetworkModule
import org.hello.reader.core.network.ServerAuthInterceptor
import org.hello.reader.core.security.SecurityVaultImpl
import org.hello.reader.testing.FakeBookDao
import org.hello.reader.testing.FakeSyncCheckpointDao
import org.hello.reader.testing.InMemorySharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContinueReadingWidgetTest {

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        testScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private class TestAudioController : AudioPlaybackController {
        var playing = false
        var position = 0L
        override var hasLoadedMedia = false
        override fun prepareFile(
            audioFile: File,
            title: String,
            artist: String?,
            artworkUri: String?,
            initialPositionMs: Long,
            playbackSpeed: Float,
        ) {
            hasLoadedMedia = true
            position = initialPositionMs
        }
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(positionMs: Long) { position = positionMs }
        override fun setSpeed(speed: Float) = Unit
        override fun setVolume(volume: Float) = Unit
        override fun currentPositionMs(): Long = position
        override fun isPlaybackRequested(): Boolean = playing
        override fun stop() {
            playing = false
            hasLoadedMedia = false
        }
        override fun release() = Unit
    }

    @Test
    fun `empty widget data holds correct default properties`() {
        val empty = ContinueReadingWidgetData.EMPTY
        assertTrue(empty.isEmpty)
        assertNull(empty.bookId)
        assertEquals("", empty.title)
        assertEquals("", empty.author)
        assertNull(empty.coverBitmap)
        assertEquals(0f, empty.progressPercent, 0.001f)
        assertFalse(empty.hasAudio)
        assertFalse(empty.isPlaying)
        assertFalse(empty.isEInk)
    }

    @Test
    fun `saveCheckpoint triggers onCheckpointSaved callback for widget update`() = runTest {
        var savedCheckpoint: SyncCheckpoint? = null

        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        val client = NetworkModule.okHttpClient(
            ServerAuthInterceptor({ fakeVault.activeProfile.value }) {},
            enableLogging = false,
        )

        val repo = BookRepository(
            api = NetworkModule.storytellerApi(client),
            bookDao = fakeBookDao,
            checkpointDao = fakeCheckpointDao,
            vault = fakeVault,
            onCheckpointSaved = { savedCheckpoint = it },
        )

        val cp = SyncCheckpoint(
            bookId = "book_abc",
            serverId = "local",
            userId = "local",
            readingCfi = null,
            chapterIndex = 1,
            chapterTitle = "Prologue",
            audioPositionMs = 120_000L,
            totalDurationMs = 600_000L,
            progressPercent = 20f,
            activeSentenceId = "p_1",
        )

        repo.saveCheckpoint(cp)

        assertNotNull(savedCheckpoint)
        assertEquals("book_abc", savedCheckpoint!!.bookId)
        assertEquals(20f, savedCheckpoint!!.progressPercent, 0.001f)
    }

    @Test
    fun `data loader returns EMPTY when no profile is active and no local books are in progress`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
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
        val audio = TestAudioController()
        val session = PlaybackSession({ audio }, { }, testScope)
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-empty").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        val result = ContinueReadingWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            checkpointDao = fakeCheckpointDao,
            playbackSession = session,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )

        assertTrue(result.isEmpty)
        assertNull(result.bookId)
    }

    @Test
    fun `data loader returns 0f fallback progress when book is downloaded but has no checkpoint`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        val profile = ServerProfile("s1", "Server 1", "https://example.com", "token", null, "u1", "User 1")
        fakeVault.saveProfile(profile)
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
        val audio = TestAudioController()
        val session = PlaybackSession({ audio }, { }, testScope)
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-fallback").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        val book = BookEntity(
            id = "book_downloaded",
            serverId = "s1",
            userId = "u1",
            title = "Downloaded Book",
            authors = "Author Name",
            narrators = "",
            coverUrl = null,
            description = null,
            mediaType = BookMediaType.READALOUD,
            durationSeconds = 1200L,
            totalChapters = 5,
            downloadStatus = DownloadStatus.DOWNLOADED,
            downloadProgress = 1.0f,
            localFilePath = "/path/to/book.epub",
            localAudioPath = "/path/to/audio",
            tags = "",
            createdAt = 0L,
            lastOpenedAt = 1000L,
        )
        fakeBookDao.upsertBooks(listOf(book))

        val result = ContinueReadingWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            checkpointDao = fakeCheckpointDao,
            playbackSession = session,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )

        assertFalse(result.isEmpty)
        assertEquals("book_downloaded", result.bookId)
        // Verified: Fallback must be 0f, not 100f (1.0f * 100)
        assertEquals(0f, result.progressPercent, 0.001f)
    }

    @Test
    fun `profile switch isolates continue reading and clears widget when switched to empty profile`() = runTest {
        val fakeCheckpointDao = FakeSyncCheckpointDao()
        val fakeBookDao = FakeBookDao()
        val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
        val profile1 = ServerProfile("s1", "Server 1", "https://example1.com", "token1", null, "u1", "User 1")
        val profile2 = ServerProfile("s2", "Server 2", "https://example2.com", "token2", null, "u2", "User 2")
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
        val audio = TestAudioController()
        val session = PlaybackSession({ audio }, { }, testScope)
        val tmpDir = java.nio.file.Files.createTempDirectory("widget-test-profiles").toFile()
        val prefs = ReaderPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = testScope) { File(tmpDir, "prefs.preferences_pb") },
        )

        val bookProfile1 = BookEntity(
            id = "b_p1",
            serverId = "s1",
            userId = "u1",
            title = "Profile 1 Book",
            authors = "Author 1",
            narrators = "",
            coverUrl = null,
            description = null,
            mediaType = BookMediaType.READALOUD,
            durationSeconds = 1200L,
            totalChapters = 5,
            downloadStatus = DownloadStatus.DOWNLOADED,
            downloadProgress = 1.0f,
            localFilePath = "/path/to/book.epub",
            localAudioPath = "/path/to/audio",
            tags = "",
            createdAt = 0L,
            lastOpenedAt = 1000L,
        )
        fakeBookDao.upsertBooks(listOf(bookProfile1))

        // Profile 1 active: book shows
        val result1 = ContinueReadingWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            checkpointDao = fakeCheckpointDao,
            playbackSession = session,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )
        assertFalse(result1.isEmpty)
        assertEquals("b_p1", result1.bookId)

        // Switch to Profile 2 (which has no books)
        fakeVault.setActiveProfile("s2")
        val result2 = ContinueReadingWidgetUpdater.loadWidgetDataFromRepositories(
            bookRepository = repo,
            checkpointDao = fakeCheckpointDao,
            playbackSession = session,
            readerPreferencesRepository = prefs,
            loadCover = { null },
        )
        assertTrue(result2.isEmpty)
        assertNull(result2.bookId)
    }

    @Test
    fun `initialize runs vault init off Main, collects on Main, and preserves pre-init requestUpdate`() = runTest {
        ContinueReadingWidgetUpdater.reset()
        try {
            val ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler, name = "test-io")
            val mainDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler, name = "test-main")
            val widgetScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            val fakeVault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined)
            val audio = TestAudioController()
            val session = PlaybackSession({ audio }, { }, widgetScope)
            val skipLengths = kotlinx.coroutines.flow.MutableStateFlow(org.hello.reader.core.model.PlaybackSkipLengths.DEFAULT)

            var vaultInitialized = false
            var updatesCount = 0
            var nowPlayingUpdates = 0

            val dummyContext = object : android.content.ContextWrapper(null) {
                override fun getApplicationContext(): android.content.Context = this
            }

            try {
                ContinueReadingWidgetUpdater.initialize(
                    context = dummyContext,
                    scope = widgetScope,
                    vaultProvider = {
                        vaultInitialized = true
                        fakeVault
                    },
                    playbackSessionProvider = { session },
                    skipLengthsProvider = { skipLengths },
                    ioDispatcher = ioDispatcher,
                    mainDispatcher = mainDispatcher,
                    onUpdateImmediate = { updatesCount++ },
                    onUpdateNowPlaying = { nowPlayingUpdates++ },
                )

                // Before ioDispatcher runs, vault has not been touched on caller thread
                assertFalse("vaultInitialized should be false before scheduler advances", vaultInitialized)

                // Request a widget update before init finishes
                ContinueReadingWidgetUpdater.requestUpdate(dummyContext)

                // Advance scheduler so ioDispatcher initializes vault and mainDispatcher collects flows
                testScheduler.advanceUntilIdle()

                assertTrue("vaultInitialized should be true after scheduler advances", vaultInitialized)
                // 1 from pre-init requestUpdate + initial flow emissions on Main
                assertTrue("Expected pre-init update and initial flow updates to execute (got $updatesCount)", updatesCount >= 2)

                val beforeSwitch = updatesCount
                fakeVault.saveProfile(ServerProfile("s1", "Server 1", "https://example.com", "t1", null, "u1", "U1"))
                fakeVault.setActiveProfile("s1")
                testScheduler.advanceUntilIdle()
                assertTrue("Expected activeProfile change on Main to trigger widget update", updatesCount > beforeSwitch)

                val beforeSetting = updatesCount
                assertEquals(0, nowPlayingUpdates)
                skipLengths.value = org.hello.reader.core.model.PlaybackSkipLengths.fromSeconds(45, 30)
                testScheduler.advanceUntilIdle()
                assertEquals(1, nowPlayingUpdates)
                assertEquals(beforeSetting, updatesCount)
            } finally {
                widgetScope.cancel()
            }
        } finally {
            ContinueReadingWidgetUpdater.reset()
        }
    }

    @Test
    fun `loadCoverBitmap returns null for unsafe book id with no cover url`() = runTest {
        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = File(System.getProperty("java.io.tmpdir"), "test-files")
        }
        val unsafeBook = org.hello.reader.core.model.Book(
            id = "../unsafe",
            serverId = "s1",
            userId = "u1",
            title = "Unsafe Book",
            authors = listOf("Author"),
            coverUrl = null,
            mediaType = org.hello.reader.core.model.BookMediaType.READALOUD,
            downloadStatus = org.hello.reader.core.model.DownloadStatus.DOWNLOADED,
        )
        val bitmap = ContinueReadingWidgetUpdater.loadCoverBitmap(dummyContext, unsafeBook)
        assertNull(bitmap)
    }

    @Test
    fun `loadCoverBitmap returns null and skips file read when file URI is outside allowed dirs`() = runTest {
        val filesDir = File(System.getProperty("java.io.tmpdir"), "test-files-policy-${System.currentTimeMillis()}").apply { mkdirs() }
        val sharedPrefsDir = File(filesDir.parentFile, "shared_prefs").apply { mkdirs() }
        val sensitiveFile = File(sharedPrefsDir, "auth.xml").apply { writeText("<secret>KEY</secret>") }

        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = filesDir
            override fun getPackageName(): String = "song.hello.reader"
        }

        val bookWithDisallowedCover = org.hello.reader.core.model.Book(
            id = "b_disallowed_cover",
            serverId = "s1",
            userId = "u1",
            title = "Disallowed Book",
            authors = listOf("Author"),
            coverUrl = "file://${sensitiveFile.absolutePath}",
            mediaType = org.hello.reader.core.model.BookMediaType.READALOUD,
            downloadStatus = org.hello.reader.core.model.DownloadStatus.DOWNLOADED,
        )

        val bitmap = ContinueReadingWidgetUpdater.loadCoverBitmap(dummyContext, bookWithDisallowedCover)
        assertNull("Must not read bitmap from disallowed file path outside covers/books/servers", bitmap)
    }

    @Test
    fun `loadCoverBitmap propagates CancellationException when cancelled during image load`() = runTest {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val suspendingLoader = object : coil.ImageLoader {
            override val defaults = coil.request.DefaultRequestOptions()
            override val components = coil.ComponentRegistry()
            override val memoryCache: coil.memory.MemoryCache? = null
            override val diskCache: coil.disk.DiskCache? = null
            override fun enqueue(request: coil.request.ImageRequest): coil.request.Disposable = error("unused")
            override suspend fun execute(request: coil.request.ImageRequest): coil.request.ImageResult {
                entered.complete(Unit)
                return kotlinx.coroutines.suspendCancellableCoroutine<coil.request.ImageResult> {
                    // Suspends until cancelled
                }
            }
            override fun shutdown() {}
            override fun newBuilder(): coil.ImageLoader.Builder = error("unused")
        }

        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getBaseContext(): android.content.Context? = null
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = File(System.getProperty("java.io.tmpdir"), "test-files-cancel")
        }
        val book = org.hello.reader.core.model.Book(
            id = "b_cancel_widget",
            serverId = "s1",
            userId = "u1",
            title = "Cancel Book",
            authors = listOf("Author"),
            coverUrl = "https://example.com/cover.jpg",
            mediaType = org.hello.reader.core.model.BookMediaType.READALOUD,
            downloadStatus = org.hello.reader.core.model.DownloadStatus.DOWNLOADED,
        )

        var returnedBitmap: android.graphics.Bitmap? = null
        var cancellationPropagated = false

        val unconfinedDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
        val job = launch(unconfinedDispatcher) {
            try {
                returnedBitmap = ContinueReadingWidgetUpdater.loadCoverBitmap(
                    context = dummyContext,
                    book = book,
                    imageLoader = suspendingLoader,
                    ioDispatcher = unconfinedDispatcher,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancellationPropagated = true
                throw e
            }
        }

        assertTrue("suspendingLoader must have been entered", entered.isCompleted)
        assertTrue("Job should be active and suspended in execute", job.isActive)

        job.cancel()
        job.join()

        assertTrue("Job must be cancelled", job.isCancelled)
        assertTrue("CancellationException must propagate out of loadCoverBitmap", cancellationPropagated)
        assertNull("loadCoverBitmap must not return a value on cancellation", returnedBitmap)

        // Mutation test sensitivity: verify CancellationException thrown during image load is not swallowed by runCatching
        val cancelException = kotlinx.coroutines.CancellationException("Image download cancelled")
        val throwingLoader = object : coil.ImageLoader {
            override val defaults = coil.request.DefaultRequestOptions()
            override val components = coil.ComponentRegistry()
            override val memoryCache: coil.memory.MemoryCache? = null
            override val diskCache: coil.disk.DiskCache? = null
            override fun enqueue(request: coil.request.ImageRequest): coil.request.Disposable = error("unused")
            override suspend fun execute(request: coil.request.ImageRequest): coil.request.ImageResult {
                throw cancelException
            }
            override fun shutdown() {}
            override fun newBuilder(): coil.ImageLoader.Builder = error("unused")
        }
        val thrown = runCatching {
            ContinueReadingWidgetUpdater.loadCoverBitmap(
                context = dummyContext,
                book = book,
                imageLoader = throwingLoader,
                ioDispatcher = unconfinedDispatcher,
            )
        }.exceptionOrNull()
        assertTrue(
            "CancellationException thrown during image load must not be swallowed into null",
            thrown is kotlinx.coroutines.CancellationException
        )
    }
}

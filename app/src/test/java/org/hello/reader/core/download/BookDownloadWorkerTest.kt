package org.hello.reader.core.download

import androidx.work.ListenableWorker.Result
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.error.AppError
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.network.NetworkModule
import org.hello.reader.core.network.ServerAuthInterceptor
import org.hello.reader.testing.FakeBookDao
import org.hello.reader.testing.FakeBookDownloadDao
import org.hello.reader.testing.profile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookDownloadWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var bookDao: FakeBookDao
    private lateinit var downloadDao: FakeBookDownloadDao

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        bookDao = FakeBookDao()
        downloadDao = FakeBookDownloadDao()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun executeDownload_fails_with_UNSAFE_IDENTIFIER_and_creates_no_directory_for_traversal_id() = runTest {
        val filesDir = tempFolder.newFolder("files")
        val serverId = "srv-1"
        val userId = "user-1"
        val unsafeBookId = "../../traversal"

        val book = BookEntity(
            id = unsafeBookId,
            serverId = serverId,
            userId = userId,
            title = "Malicious Book",
            authors = "Author",
            narrators = "",
            tags = "",
            coverUrl = null,
            description = null,
            localFilePath = null,
            localAudioPath = null,
            createdAt = 100L,
            lastOpenedAt = 100L,
            durationSeconds = 0L,
            totalChapters = 1,
            downloadStatus = DownloadStatus.NOT_DOWNLOADED,
            downloadProgress = 0f,
            mediaType = BookMediaType.EBOOK_ONLY,
        )
        bookDao.upsertBooks(listOf(book))

        val jobProfile = profile(serverId, baseUrl = server.url("/").toString().removeSuffix("/"))
        val client = NetworkModule.okHttpClient(
            ServerAuthInterceptor({ jobProfile }) {},
            enableLogging = false,
        )
        val api = NetworkModule.storytellerApi(client)

        val result = BookDownloadWorker.executeDownload(
            bookId = unsafeBookId,
            serverId = serverId,
            userId = userId,
            requestedMediaType = BookMediaType.EBOOK_ONLY,
            filesDir = filesDir,
            bookDao = bookDao,
            downloadDao = downloadDao,
            api = api,
            jobProfile = jobProfile,
        )

        assertTrue("Expected failure result", result is Result.Failure)
        val failureResult = result as Result.Failure
        assertEquals(
            BookDownloadWorker.ERROR_UNSAFE_IDENTIFIER,
            failureResult.outputData.getString(BookDownloadWorker.KEY_ERROR),
        )
        assertEquals(
            AppError.Storage.UnsafeIdentifier.recovery.name,
            failureResult.outputData.getString(BookDownloadWorker.KEY_ERROR_RECOVERY),
        )

        // Verify no directory was created under filesDir
        val createdFiles = filesDir.listFiles()
        assertTrue("filesDir should remain completely empty", createdFiles == null || createdFiles.isEmpty())

        // Verify status was marked as FAILED in the database
        val updatedBook = bookDao.getBookById(unsafeBookId, serverId, userId)
        assertEquals(DownloadStatus.FAILED, updatedBook?.downloadStatus)
    }

    @Test
    fun executeDownload_missing_book_fails_with_Generic_error_code() = runTest {
        val filesDir = tempFolder.newFolder("files_missing")
        val jobProfile = profile("srv-1", baseUrl = server.url("/").toString().removeSuffix("/"))
        val client = NetworkModule.okHttpClient(ServerAuthInterceptor({ jobProfile }) {}, enableLogging = false)
        val api = NetworkModule.storytellerApi(client)

        val result = BookDownloadWorker.executeDownload(
            bookId = "nonexistent",
            serverId = "srv-1",
            userId = "user-1",
            requestedMediaType = BookMediaType.EBOOK_ONLY,
            filesDir = filesDir,
            bookDao = bookDao,
            downloadDao = downloadDao,
            api = api,
            jobProfile = jobProfile,
        )

        assertTrue(result is Result.Failure)
        val failure = result as Result.Failure
        assertEquals(BookDownloadWorker.ERROR_GENERIC, failure.outputData.getString(BookDownloadWorker.KEY_ERROR))
    }

    @Test
    fun executeDownload_candidate_failure_fails_with_stable_error_code_and_retry_recovery() = runTest {
        val filesDir = tempFolder.newFolder("files_cand_fail")
        val serverId = "srv-1"
        val userId = "user-1"
        val bookId = "b1"

        val book = BookEntity(
            id = bookId,
            serverId = serverId,
            userId = userId,
            title = "Failing Download Book",
            authors = "Author",
            narrators = "",
            tags = "",
            coverUrl = null,
            description = null,
            localFilePath = null,
            localAudioPath = null,
            createdAt = 100L,
            lastOpenedAt = 100L,
            durationSeconds = 0L,
            totalChapters = 1,
            downloadStatus = DownloadStatus.NOT_DOWNLOADED,
            downloadProgress = 0f,
            mediaType = BookMediaType.EBOOK_ONLY,
        )
        bookDao.upsertBooks(listOf(book))

        val jobProfile = profile(serverId, baseUrl = server.url("/").toString().removeSuffix("/"))
        val client = NetworkModule.okHttpClient(ServerAuthInterceptor({ jobProfile }) {}, enableLogging = false)
        val api = NetworkModule.storytellerApi(client)

        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404)) // details
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(500)) // download candidate

        val result = BookDownloadWorker.executeDownload(
            bookId = bookId,
            serverId = serverId,
            userId = userId,
            requestedMediaType = BookMediaType.EBOOK_ONLY,
            filesDir = filesDir,
            bookDao = bookDao,
            downloadDao = downloadDao,
            api = api,
            jobProfile = jobProfile,
        )

        assertTrue(result is Result.Failure)
        val failure = result as Result.Failure
        assertEquals(BookDownloadWorker.ERROR_GENERIC, failure.outputData.getString(BookDownloadWorker.KEY_ERROR))
        assertEquals(org.hello.reader.core.error.ErrorRecovery.RETRY.name, failure.outputData.getString(BookDownloadWorker.KEY_ERROR_RECOVERY))
        assertEquals(DownloadStatus.FAILED, bookDao.getBookById(bookId, serverId, userId)?.downloadStatus)
    }

    @Test
    fun buildDownloadRequest_is_expedited_with_connected_network_and_tags() {
        val request = BookDownloadWorker.buildDownloadRequest(
            serverId = "srv-1",
            userId = "user-1",
            bookId = "book-42",
            requestedMediaType = BookMediaType.READALOUD.name,
        )

        assertTrue("Download work must be expedited so backgrounding does not stall it", request.workSpec.expedited)
        assertEquals(
            androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST,
            request.workSpec.outOfQuotaPolicy,
        )
        assertEquals(androidx.work.NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)
        assertTrue(BookDownloadWorker.TAG_DOWNLOAD in request.tags)
        assertTrue("srv-1" in request.tags)
        assertTrue("book-42" in request.tags)
        assertEquals("book-42", request.workSpec.input.getString(BookDownloadWorker.KEY_BOOK_ID))
        assertEquals("srv-1", request.workSpec.input.getString(BookDownloadWorker.KEY_SERVER_ID))
        assertEquals("user-1", request.workSpec.input.getString(BookDownloadWorker.KEY_USER_ID))
        assertEquals(BookMediaType.READALOUD.name, request.workSpec.input.getString(BookDownloadWorker.KEY_REQUESTED_MEDIA_TYPE))
    }

    @Test
    fun executeDownload_tracks_per_format_DOWNLOADING_progress_and_finalizes_to_DOWNLOADED() = runTest {
        val filesDir = tempFolder.newFolder("files_progress")
        val serverId = "srv-1"
        val userId = "user-1"
        val bookId = "b_prog"

        bookDao.upsertBooks(
            listOf(
                BookEntity(
                    id = bookId,
                    serverId = serverId,
                    userId = userId,
                    title = "Progress Book",
                    authors = "Author",
                    narrators = "",
                    tags = "",
                    coverUrl = null,
                    description = null,
                    localFilePath = null,
                    localAudioPath = null,
                    createdAt = 100L,
                    lastOpenedAt = null,
                    durationSeconds = 0L,
                    totalChapters = 1,
                    downloadStatus = DownloadStatus.QUEUED,
                    downloadProgress = 0f,
                    mediaType = BookMediaType.EBOOK_ONLY,
                ),
            ),
        )

        val epubBytes = java.io.ByteArrayOutputStream().apply {
            java.util.zip.ZipOutputStream(this).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
                zip.write("application/epub+zip".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
                zip.write("<container/>".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("OEBPS/ch1.xhtml"))
                zip.write(ByteArray(16_384) { 'a'.code.toByte() })
                zip.closeEntry()
            }
        }.toByteArray()

        val jobProfile = profile(serverId, baseUrl = server.url("/").toString().removeSuffix("/"))
        val client = NetworkModule.okHttpClient(ServerAuthInterceptor({ jobProfile }) {}, enableLogging = false)
        val api = NetworkModule.storytellerApi(client)

        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404)) // details
        server.enqueue(
            okhttp3.mockwebserver.MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/epub+zip")
                .setBody(okio.Buffer().write(epubBytes)),
        )

        var sawDownloadingInDao = false
        val result = BookDownloadWorker.executeDownload(
            bookId = bookId,
            serverId = serverId,
            userId = userId,
            requestedMediaType = BookMediaType.EBOOK_ONLY,
            filesDir = filesDir,
            bookDao = bookDao,
            downloadDao = downloadDao,
            api = api,
            jobProfile = jobProfile,
            onProgressReport = {
                val row = downloadDao.getDownload(bookId, serverId, userId, BookMediaType.EBOOK_ONLY)
                if (row?.downloadStatus == DownloadStatus.DOWNLOADING) {
                    sawDownloadingInDao = true
                }
            },
        )

        assertTrue("Expected success result", result is Result.Success)
        assertTrue("Per-format book_downloads row should reflect DOWNLOADING during transfer", sawDownloadingInDao)
        val finalRow = downloadDao.getDownload(bookId, serverId, userId, BookMediaType.EBOOK_ONLY)
        assertEquals(DownloadStatus.DOWNLOADED, finalRow?.downloadStatus)
        assertEquals(1.0f, finalRow?.downloadProgress ?: 0f, 0.001f)
    }
}

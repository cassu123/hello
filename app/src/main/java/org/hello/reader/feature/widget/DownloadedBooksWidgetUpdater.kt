package org.hello.reader.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.glance.appwidget.updateAll
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.app.HelloApplication
import org.hello.reader.core.data.BookRepository
import org.hello.reader.core.data.ReaderPreferencesRepository
import org.hello.reader.core.model.Book
import org.hello.reader.core.security.SecurityVault
import org.hello.reader.core.util.DeviceProfile

data class DownloadedBookItem(
    val bookId: String,
    val title: String,
    val coverBitmap: Bitmap?,
)

data class CoverTargetSize(
    val width: Int,
    val height: Int,
) {
    val byteCount: Long get() = width.toLong() * height.toLong() * 2L
}

data class DownloadedBooksWidgetData(
    val books: List<DownloadedBookItem>,
    val isEInk: Boolean,
) {
    val isEmpty: Boolean get() = books.isEmpty()

    companion object {
        val EMPTY = DownloadedBooksWidgetData(books = emptyList(), isEInk = false)
    }
}

/**
 * Manages data loading and throttled update requests for [DownloadedBooksWidget].
 */
object DownloadedBooksWidgetUpdater {

    const val MAX_WIDGET_BOOKS = 24
    const val COVER_TIMEOUT_MS = 2_000L
    const val MAX_PAYLOAD_BUDGET_BYTES = 600 * 1024L // 600 KB total payload budget
    private const val THROTTLE_MS = 3_000L

    private val lastUpdateMs = AtomicLong(0L)
    @Volatile
    private var pendingJob: Job? = null
    private val updateLock = Any()
    private val updaterScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var initialized = false
    private val initCompleted = AtomicBoolean(false)
    private val updateRequestedBeforeInit = AtomicBoolean(false)

    internal fun reset() {
        initialized = false
        initCompleted.set(false)
        updateRequestedBeforeInit.set(false)
        lastUpdateMs.set(0L)
        synchronized(updateLock) {
            pendingJob?.cancel()
            pendingJob = null
        }
    }

    /**
     * Pure testable function to sort and cap downloaded books:
     * - Most recently opened first ([Book.lastOpenedAt] descending, nulls treated as 0L)
     * - Then alphabetically by title (case-insensitive)
     * - Capped at [limit] (default 24)
     */
    fun selectAndOrderDownloadedBooks(
        books: List<Book>,
        limit: Int = MAX_WIDGET_BOOKS,
    ): List<Book> {
        return books
            .sortedWith(
                compareByDescending<Book> { it.lastOpenedAt ?: 0L }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            .take(limit)
    }

    /**
     * Pure function that calculates target cover pixel dimensions given the number of books,
     * maintaining a 2:3 aspect ratio at RGB_565 (2 bytes/pixel) and strictly staying under [budgetBytes].
     * Capped at [maxWidth] x [maxHeight] (default 160x240).
     */
    fun calculateCoverTargetSize(
        bookCount: Int,
        budgetBytes: Long = MAX_PAYLOAD_BUDGET_BYTES,
        maxWidth: Int = ContinueReadingWidgetUpdater.DEFAULT_COVER_WIDTH,
        maxHeight: Int = ContinueReadingWidgetUpdater.DEFAULT_COVER_HEIGHT,
    ): CoverTargetSize {
        if (bookCount <= 0) return CoverTargetSize(maxWidth, maxHeight)
        val bytesPerPixel = 2L
        val maxPixelsTotal = budgetBytes / bytesPerPixel
        val maxPixelsPerBook = maxPixelsTotal / bookCount
        // 2:3 ratio -> height = width * 1.5, area = 1.5 * width^2
        val calcWidth = kotlin.math.sqrt(maxPixelsPerBook / 1.5).toInt()
        var width = calcWidth.coerceIn(1, maxWidth)
        var height = ((width * 3) / 2).coerceIn(1, maxHeight)
        while (width > 1 && (width.toLong() * height.toLong() * bytesPerPixel * bookCount) > budgetBytes) {
            width--
            height = ((width * 3) / 2).coerceIn(1, maxHeight)
        }
        return CoverTargetSize(width, height)
    }

    /**
     * Scales an input [Bitmap] to the target dimensions in RGB_565 format.
     */
    fun scaleBitmapToRgb565(
        bitmap: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap {
        if (bitmap.width == targetWidth && bitmap.height == targetHeight && bitmap.config == Bitmap.Config.RGB_565) {
            return bitmap
        }
        return runCatching {
            val scaled = bitmap.scale(targetWidth, targetHeight, filter = true)
            if (scaled.config == Bitmap.Config.RGB_565) {
                scaled
            } else {
                val converted = createBitmap(targetWidth, targetHeight, Bitmap.Config.RGB_565)
                val canvas = Canvas(converted)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(scaled, 0f, 0f, paint)
                if (scaled != bitmap) {
                    scaled.recycle()
                }
                converted
            }
        }.getOrDefault(bitmap)
    }

    /**
     * Observes server profile switches and downloaded books list changes,
     * ensuring the widget updates immediately when the active profile changes,
     * and updates (throttled) when books are downloaded, deleted, or re-ordered by recency.
     * Evaluates [vaultProvider] and [bookRepositoryProvider] on [ioDispatcher] off the main thread,
     * collects flows on [mainDispatcher], and replays any update requested before init finished.
     */
    fun initialize(
        context: Context,
        scope: CoroutineScope = updaterScope,
        vaultProvider: () -> SecurityVault,
        bookRepositoryProvider: () -> BookRepository,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        onUpdateImmediate: suspend (Context) -> Unit = { updateImmediately(it) },
    ) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext ?: context
        scope.launch(ioDispatcher) {
            try {
                val vault = vaultProvider()
                val bookRepository = bookRepositoryProvider()
                initCompleted.set(true)
                if (updateRequestedBeforeInit.getAndSet(false)) {
                    onUpdateImmediate(appContext)
                }
                withContext(mainDispatcher) {
                    launch {
                        vault.activeProfile
                            .distinctUntilChangedBy { it?.id to it?.userId }
                            .collect {
                                onUpdateImmediate(appContext)
                            }
                    }
                    launch {
                        bookRepository.observeDownloadedBooks()
                            .map { books -> selectAndOrderDownloadedBooks(books).map { it.id } }
                            .distinctUntilChanged()
                            .drop(1)
                            .collect {
                                requestUpdate(appContext)
                            }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Loads downloaded books scoped to the active server profile (or local books).
     * Calculates optimal cover dimensions under the 600 KB payload budget,
     * and loads cover bitmaps in parallel with a 2-second timeout per cover.
     */
    suspend fun loadWidgetData(context: Context): DownloadedBooksWidgetData {
        val app = context.applicationContext as? HelloApplication ?: return DownloadedBooksWidgetData.EMPTY
        val container = app.container

        return loadWidgetDataFromRepositories(
            bookRepository = container.bookRepository,
            readerPreferencesRepository = container.readerPreferencesRepository,
            loadCover = { book, targetSize ->
                withTimeoutOrNull(COVER_TIMEOUT_MS) {
                    ContinueReadingWidgetUpdater.loadCoverBitmap(
                        context,
                        book,
                        targetWidth = targetSize.width,
                        targetHeight = targetSize.height,
                    )
                }
            },
            isEInkDevice = DeviceProfile.isCurrentDeviceEInk,
        )
    }

    suspend fun loadWidgetDataFromRepositories(
        bookRepository: BookRepository,
        readerPreferencesRepository: ReaderPreferencesRepository,
        loadCover: suspend (Book, CoverTargetSize) -> Bitmap?,
        isEInkDevice: Boolean = false,
        limit: Int = MAX_WIDGET_BOOKS,
    ): DownloadedBooksWidgetData = coroutineScope {
        val downloadedBooks = try {
            bookRepository.observeDownloadedBooks().first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

        val orderedBooks = selectAndOrderDownloadedBooks(downloadedBooks, limit)
        val targetSize = calculateCoverTargetSize(orderedBooks.size)

        val settings = try {
            readerPreferencesRepository.settings.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val isEInk = isEInkDevice || (settings?.eInkOptimized == true)

        val bookItems = orderedBooks.map { book ->
            async {
                val rawCover = try {
                    loadCover(book, targetSize)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val scaledCover = if (rawCover != null) {
                    scaleBitmapToRgb565(rawCover, targetSize.width, targetSize.height)
                } else null
                val processedCover = if (isEInk && scaledCover != null) {
                    runCatching { scaledCover.toGrayscale() }.getOrDefault(scaledCover)
                } else {
                    scaledCover
                }
                DownloadedBookItem(
                    bookId = book.id,
                    title = book.title,
                    coverBitmap = processedCover,
                )
            }
        }.awaitAll()

        DownloadedBooksWidgetData(
            books = bookItems,
            isEInk = isEInk,
        )
    }

    suspend fun loadWidgetDataFromRepositories(
        bookRepository: BookRepository,
        readerPreferencesRepository: ReaderPreferencesRepository,
        loadCover: suspend (Book) -> Bitmap?,
        isEInkDevice: Boolean = false,
        limit: Int = MAX_WIDGET_BOOKS,
    ): DownloadedBooksWidgetData = loadWidgetDataFromRepositories(
        bookRepository = bookRepository,
        readerPreferencesRepository = readerPreferencesRepository,
        loadCover = { book, _ -> loadCover(book) },
        isEInkDevice = isEInkDevice,
        limit = limit,
    )

    /**
     * Requests an update of all active DownloadedBooks widgets, throttled to at most once every [THROTTLE_MS].
     */
    fun requestUpdate(context: Context) {
        if (!initCompleted.get()) {
            updateRequestedBeforeInit.set(true)
            return
        }
        val appContext = context.applicationContext ?: context
        val now = System.currentTimeMillis()
        val elapsed = now - lastUpdateMs.get()
        if (elapsed >= THROTTLE_MS) {
            lastUpdateMs.set(now)
            synchronized(updateLock) {
                pendingJob?.cancel()
                pendingJob = updaterScope.launch {
                    updateAll(appContext)
                }
            }
        } else {
            synchronized(updateLock) {
                if (pendingJob?.isActive == true) return
                pendingJob = updaterScope.launch {
                    delay(THROTTLE_MS - elapsed)
                    lastUpdateMs.set(System.currentTimeMillis())
                    updateAll(appContext)
                }
            }
        }
    }

    suspend fun updateImmediately(context: Context) {
        lastUpdateMs.set(System.currentTimeMillis())
        synchronized(updateLock) {
            pendingJob?.cancel()
        }
        updateAll(context.applicationContext ?: context)
    }

    private suspend fun updateAll(context: Context) {
        try {
            DownloadedBooksWidget().updateAll(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Widget host might be unavailable or uninstalled; ignore
        }
    }

    private fun Bitmap.toGrayscale(): Bitmap {
        val gray = createBitmap(width, height, Bitmap.Config.RGB_565)
        val canvas = Canvas(gray)
        val paint = Paint()
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(this, 0f, 0f, paint)
        return gray
    }
}

package org.hello.reader.core.engine.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import coil.imageLoader
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.BuildConfig
import org.hello.reader.R
import org.hello.reader.core.data.CoverStore
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.util.CoverUriPolicy

/**
 * Pure helper for building the Media3 [androidx.media3.session.MediaLibraryService] browse tree
 * for Android Auto and MediaBrowser controllers.
 *
 * Structure:
 * - `"root"` -> `["continue_listening", "downloaded", "recent"]`
 * - Each category -> filtered list of audio-eligible books ([BookMediaType.READALOUD],
 *   [BookMediaType.AUDIO_ONLY], or books with `hasReadaloud`/`hasAudiobook`).
 * - Book item artwork is served via [FileProvider] content URIs (`org.hello.reader.fileprovider`),
 *   preventing Android Auto head units from failing on private authenticated HTTPS URLs.
 */
@OptIn(UnstableApi::class)
object MediaLibraryTreeBuilder {

    const val ROOT_ID = "root"
    const val CATEGORY_CONTINUE_LISTENING = "continue_listening"
    const val CATEGORY_DOWNLOADED = "downloaded"
    const val CATEGORY_RECENT = "recent"
    const val MEDIA_ID_BOOK_PREFIX = "book:"
    const val FILE_PROVIDER_AUTHORITY = "${BuildConfig.APPLICATION_ID}.fileprovider"
    const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
    const val MAX_RECENT_ITEMS = 25

    /**
     * Checks if a book is eligible for audio listening in Android Auto / media browse.
     */
    fun isAudioEligible(book: Book): Boolean =
        book.mediaType == BookMediaType.READALOUD ||
            book.mediaType == BookMediaType.AUDIO_ONLY ||
            book.hasReadaloud ||
            book.hasAudiobook

    /**
     * Filters a list of books to only those with audio capability.
     */
    fun filterAudioBooks(books: List<Book>): List<Book> =
        books.filter(::isAudioEligible)

    /**
     * Paginates a list of items using zero-indexed [page] and positive [pageSize].
     * Out-of-range pages return an empty list. Guards against integer overflow if
     * [pageSize] is [Int.MAX_VALUE].
     */
    fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
        val fromIndexLong = page.toLong() * pageSize.toLong()
        if (fromIndexLong >= items.size) return emptyList()
        val fromIndex = fromIndexLong.toInt()
        val toIndex = (fromIndexLong + pageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(fromIndex, toIndex)
    }

    /**
     * Resolves a local content URI for the book cover via [FileProvider], or null if
     * no local cover exists. HTTPS URLs are avoided for Android Auto compatibility.
     */
    fun resolveCoverUri(context: Context, bookId: String, coverUrl: String? = null): Uri? {
        val file = CoverStore.findCover(context, bookId)
        if (file != null) {
            val contentUri = runCatching {
                FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, file)
            }.getOrNull()
            if (contentUri != null) return contentUri
        }
        if (coverUrl != null && (coverUrl.startsWith("content://") || coverUrl.startsWith("file://"))) {
            if (CoverUriPolicy.isAllowed(coverUrl, context)) {
                return runCatching { coverUrl.toUri() }.getOrNull()
            }
        }
        return null
    }

    /**
     * Ensures cover artwork is cached locally on disk in filesDir/covers/ so it can be served
     * securely via FileProvider content URIs to Android Auto without HTTPS auth issues.
     */
    suspend fun ensureCoverCached(
        context: Context,
        bookId: String,
        coverUrl: String?,
        imageLoader: coil.ImageLoader? = null,
    ): Uri? {
        val existing = resolveCoverUri(context, bookId, coverUrl)
        if (existing != null) return existing
        if (coverUrl.isNullOrBlank() || (!coverUrl.startsWith("http://") && !coverUrl.startsWith("https://")) ||
            !CoverUriPolicy.isAllowed(coverUrl, context)
        ) {
            return null
        }
        return try {
            val loader = imageLoader ?: context.imageLoader
            val request = coil.request.ImageRequest.Builder(context)
                .data(coverUrl)
                .size(320, 480)
                .allowHardware(false)
                .build()
            val result = loader.execute(request)
            if (result is coil.request.SuccessResult) {
                val bitmap = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                if (bitmap != null) {
                    val targetFile = CoverStore.writeJpeg(context, bookId, bitmap, quality = 90)
                    if (targetFile != null) {
                        FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, targetFile)
                    } else null
                } else null
            } else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Grants read URI permission on [uri] to [targetPackage] in a safe [runCatching] block.
     * Only content URIs that satisfy [CoverUriPolicy] require and accept permission grants.
     */
    fun grantCoverUriPermission(context: Context, uri: Uri, targetPackage: String) {
        if (uri.scheme == "content" && CoverUriPolicy.isAllowed(uri, context)) {
            runCatching {
                context.grantUriPermission(targetPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /**
     * Resolves a local content or file URI for playback artwork, never returning an HTTP(S) URL.
     *
     * Bounded by [timeoutMs] (default 2s) on [Dispatchers.IO] so playback is not delayed by slow network.
     * On timeout or missing cover, returns null.
     * Automatically grants read URI permission to Android Auto ([ANDROID_AUTO_PACKAGE]) when a content
     * URI is returned.
     */
    suspend fun resolvePlaybackArtworkUri(
        context: Context,
        bookId: String,
        coverUrl: String?,
        timeoutMs: Long = 2000L,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Uri? = withContext(ioDispatcher) {
        val resolved = withTimeoutOrNull(timeoutMs) {
            resolveCoverUri(context, bookId, coverUrl) ?: ensureCoverCached(context, bookId, coverUrl)
        }
        val safeUri = if (resolved != null && resolved.scheme != "http" && resolved.scheme != "https" &&
            CoverUriPolicy.isAllowed(resolved, context)
        ) {
            resolved
        } else {
            null
        }
        if (safeUri != null && safeUri.scheme == "content") {
            grantCoverUriPermission(context, safeUri, ANDROID_AUTO_PACKAGE)
        }
        safeUri
    }

    /**
     * Resolves a local content or file URI for playback artwork without touching the network.
     *
     * Only checks local storage via [resolveCoverUri]. Automatically grants read URI permission
     * to Android Auto ([ANDROID_AUTO_PACKAGE]) when a content URI is returned.
     * Returns null if no local cover file exists or if the URI is HTTP(S).
     */
    fun resolveLocalPlaybackArtworkUri(
        context: Context,
        bookId: String,
        coverUrl: String?,
    ): Uri? {
        val resolved = resolveCoverUri(context, bookId, coverUrl)
        val safeUri = if (resolved != null && resolved.scheme != "http" && resolved.scheme != "https" &&
            CoverUriPolicy.isAllowed(resolved, context)
        ) {
            resolved
        } else {
            null
        }
        if (safeUri != null && safeUri.scheme == "content") {
            grantCoverUriPermission(context, safeUri, ANDROID_AUTO_PACKAGE)
        }
        return safeUri
    }

    /**
     * Builds the root media item for the library service.
     */
    fun buildRootItem(title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()

    fun buildRootItem(context: Context): MediaItem =
        buildRootItem(context.getString(R.string.auto_root_title))

    /**
     * Builds a category media item (`continue_listening`, `downloaded`, or `recent`).
     */
    fun buildCategoryItem(categoryId: String, title: String): MediaItem? {
        if (categoryId !in listOf(CATEGORY_CONTINUE_LISTENING, CATEGORY_DOWNLOADED, CATEGORY_RECENT)) {
            return null
        }
        return MediaItem.Builder()
            .setMediaId(categoryId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()
    }

    fun buildCategoryItem(context: Context, categoryId: String): MediaItem? {
        val titleRes = when (categoryId) {
            CATEGORY_CONTINUE_LISTENING -> R.string.auto_continue_listening
            CATEGORY_DOWNLOADED -> R.string.auto_downloaded
            CATEGORY_RECENT -> R.string.auto_recent
            else -> return null
        }
        return buildCategoryItem(categoryId, context.getString(titleRes))
    }

    /**
     * Builds all root category items in standard display order.
     */
    fun buildCategoryItems(context: Context): List<MediaItem> =
        listOf(
            CATEGORY_CONTINUE_LISTENING,
            CATEGORY_DOWNLOADED,
            CATEGORY_RECENT,
        ).mapNotNull { buildCategoryItem(context, it) }

    /**
     * Builds a playable [MediaItem] representing a book for Android Auto.
     */
    fun buildBookItem(
        book: Book,
        coverUri: Uri? = null,
    ): MediaItem {
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(book.title)
            .setArtist(book.authors.joinToString(", ").ifBlank { null })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)

        if (coverUri != null) {
            metadataBuilder.setArtworkUri(coverUri)
        }

        return MediaItem.Builder()
            .setMediaId("$MEDIA_ID_BOOK_PREFIX${book.id}")
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    fun buildBookItem(
        context: Context,
        book: Book,
        coverUri: Uri? = resolveCoverUri(context, book.id, book.coverUrl),
    ): MediaItem = buildBookItem(book, coverUri)
}

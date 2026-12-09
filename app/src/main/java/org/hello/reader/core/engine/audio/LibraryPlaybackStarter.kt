package org.hello.reader.core.engine.audio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.app.AppContainer
import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.util.CoverUriPolicy

data class PreparedLibraryPlayback(
    val book: Book,
    val handoff: BackgroundHandoff,
    val tracks: List<AudioTrackItem>,
    val startMs: Long,
    val coverUri: Uri?,
    val mediaItems: List<MediaItem>,
    val startIndex: Int,
    val startPositionMs: Long,
)

object LibraryPlaybackStarter {

    suspend fun preparePlayback(
        context: Context,
        container: AppContainer,
        bookId: String,
        callingPackage: String? = null,
        syncTimeoutMs: Long = 3000L,
    ): PreparedLibraryPlayback? = withContext(Dispatchers.IO) {
        val books = container.bookRepository.observeLibrary().first()
        val book = books.find { it.id == bookId }
            ?: container.bookRepository.observeContinueReading().first().find { it.id == bookId }
            ?: return@withContext null

        if (!MediaLibraryTreeBuilder.isAudioEligible(book)) return@withContext null

        val downloads = container.database.bookDownloadDao().getDownloadsForBook(bookId, book.serverId, book.userId)
        val readaloudDownload = downloads.firstOrNull { it.format == BookMediaType.READALOUD && it.downloadStatus == DownloadStatus.DOWNLOADED }
        val audioDownload = downloads.firstOrNull { it.format == BookMediaType.AUDIO_ONLY && it.downloadStatus == DownloadStatus.DOWNLOADED }

        val hasReadaloud = readaloudDownload != null || (book.mediaType == BookMediaType.READALOUD && book.localFilePath != null)
        val resolvedTextPath = readaloudDownload?.localPath ?: book.localFilePath
        val resolvedAudioPath = if (hasReadaloud) {
            null
        } else {
            audioDownload?.localPath ?: book.localAudioPath?.takeIf { !it.endsWith(".epub", ignoreCase = true) }
        }

        val content = try {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                BookContentLoader.loadBookContent(book, resolvedTextPath, resolvedAudioPath, cacheDir = context.cacheDir)
            }
        } catch (e: org.hello.reader.core.util.InsufficientSpaceException) {
            // Widget, notification and car have nowhere to explain it; opening the book does.
            org.hello.reader.core.util.AppLog.w("LibraryPlaybackStarter", "No space to unpack the book", e)
            null
        } catch (e: org.hello.reader.core.util.BookContentException) {
            org.hello.reader.core.util.AppLog.w("LibraryPlaybackStarter", "The book can't be opened", e)
            null
        } ?: return@withContext null

        if (content.audioTracks.isEmpty()) return@withContext null

        val localCheckpoint = container.database.syncCheckpointDao().getCheckpoint(bookId, book.serverId, book.userId)?.toDomain()
        val remoteCheckpoint = if (syncTimeoutMs > 0L) {
            withTimeoutOrNull(syncTimeoutMs) {
                try {
                    container.bookRepository.syncBookPosition(bookId).getOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        } else {
            null
        }
        val effectiveCheckpoint = remoteCheckpoint ?: localCheckpoint
        val startPosMs = BookContentLoader.resolveCheckpointAudioPosition(effectiveCheckpoint, content)
        val tracksTotalMs = content.audioTracks.lastOrNull()?.let { it.startOffsetMs + it.durationMs } ?: 0L
        val smilMaxMs = content.smilNodes.maxOfOrNull { it.clipEndMs } ?: 0L
        val resolvedTotalMs = maxOf(
            effectiveCheckpoint?.totalDurationMs ?: 0L,
            book.durationSeconds * 1000L,
            tracksTotalMs,
            smilMaxMs,
        )

        val rawCoverUri = MediaLibraryTreeBuilder.ensureCoverCached(context, book.id, book.coverUrl)
        val coverUri = rawCoverUri?.takeIf { CoverUriPolicy.isAllowed(it, context) }
        if (coverUri != null && coverUri.scheme == "content") {
            MediaLibraryTreeBuilder.grantCoverUriPermission(context, coverUri, MediaLibraryTreeBuilder.ANDROID_AUTO_PACKAGE)
            if (callingPackage != null) {
                MediaLibraryTreeBuilder.grantCoverUriPermission(context, coverUri, callingPackage)
            }
        }

        val (initialIndex, initialLocalPos) = resolveTrackPosition(startPosMs, content.audioTracks)

        val finalCheckpoint = (effectiveCheckpoint ?: SyncCheckpoint(
            bookId = book.id,
            serverId = book.serverId,
            userId = book.userId,
            readingCfi = null,
            chapterIndex = 0,
            chapterTitle = content.chapters[0]?.title,
            audioPositionMs = startPosMs,
            totalDurationMs = resolvedTotalMs,
            progressPercent = 0f,
            activeSentenceId = content.smilNodes.firstOrNull()?.fragmentId,
            updatedAt = System.currentTimeMillis(),
            isDirty = false,
        )).let { cp ->
            if (resolvedTotalMs > cp.totalDurationMs) cp.copy(totalDurationMs = resolvedTotalMs) else cp
        }

        val settings = container.readerPreferencesRepository.settings.first()
        val speed = settings.playbackSpeed

        val handoff = BackgroundHandoff(
            book = book,
            checkpoint = finalCheckpoint,
            smilNodes = content.smilNodes,
            chapters = content.chapters,
            speed = speed,
            audioTracks = content.audioTracks,
        )

        val mediaItems = content.audioTracks.mapIndexed { idx, track ->
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(book.title)
                .setArtist(book.authors.joinToString(", ").ifBlank { null })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                .setTrackNumber(idx + 1)

            if (coverUri != null) {
                metadataBuilder.setArtworkUri(coverUri)
            }

            MediaItem.Builder()
                .setMediaId("${PlaybackSession.mediaIdPrefix(book.id)}$idx")
                .setUri(Uri.fromFile(track.file))
                .setMediaMetadata(metadataBuilder.build())
                .build()
        }

        PreparedLibraryPlayback(
            book = book,
            handoff = handoff,
            tracks = content.audioTracks,
            startMs = startPosMs,
            coverUri = coverUri,
            mediaItems = mediaItems,
            startIndex = initialIndex,
            startPositionMs = initialLocalPos,
        )
    }

    private fun resolveTrackPosition(positionMs: Long, tracks: List<AudioTrackItem>): Pair<Int, Long> {
        if (tracks.isEmpty()) return Pair(0, 0L)
        var cumulativeMs = 0L
        for ((idx, track) in tracks.withIndex()) {
            val trackEndMs = cumulativeMs + track.durationMs
            if (positionMs in cumulativeMs until trackEndMs) {
                return Pair(idx, (positionMs - cumulativeMs).coerceAtLeast(0L))
            }
            cumulativeMs = trackEndMs
        }
        return Pair(tracks.lastIndex, (positionMs - (cumulativeMs - tracks.last().durationMs)).coerceAtLeast(0L))
    }
}

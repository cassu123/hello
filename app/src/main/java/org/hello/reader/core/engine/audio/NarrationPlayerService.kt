package org.hello.reader.core.engine.audio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.R
import org.hello.reader.app.HelloApplication
import org.hello.reader.app.MainActivity
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.CoverUriPolicy

/**
 * Android Auto and lock-screen MediaLibraryService.
 * Exposes the library browse tree for in-car browsing and responds to transport controls.
 *
 * Media items are mapped directly to local/cached media files, with cover artwork
 * served via FileProvider content URIs so Android Auto head units can display covers
 * without failing on authenticated Storyteller server URLs.
 *
 * The notification, lock screen and Auto show seconds-based skip buttons beside Play/Pause
 * (see [NotificationSkipLayout]), using the reader's skip lengths. Chapter jumps are overflow
 * buttons. Player previous/next (headset and car keys) still map to [PlaybackSession] chapter
 * navigation via [ForwardingPlayer], and player seekBack/seekForward map to [PlaybackSession.skipBy].
 */
@OptIn(UnstableApi::class)
class NarrationPlayerService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var pausedTimestampMs: Long? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Skip lengths follow ReaderSettings (the same values the reader's skip buttons use). Read and
    // written on the main thread only: settings collection runs on serviceScope (Main), and Media3
    // calls the session player and callback on the application (main) looper.
    private var skipLengths = PlaybackSkipLengths.DEFAULT
    private var mediaButtons: List<CommandButton> = emptyList()

    private fun buildMediaButtons(): List<CommandButton> =
        NotificationSkipLayout.specs(skipLengths.backSeconds, skipLengths.forwardSeconds).map { spec ->
            val (command, label) = when (spec.kind) {
                NotificationSkipLayout.Kind.SKIP_BACK -> COMMAND_SKIP_BACK to
                    resources.getQuantityString(R.plurals.skip_back_seconds, spec.seconds ?: 0, spec.seconds ?: 0)
                NotificationSkipLayout.Kind.SKIP_FORWARD -> COMMAND_SKIP_FORWARD to
                    resources.getQuantityString(R.plurals.skip_forward_seconds, spec.seconds ?: 0, spec.seconds ?: 0)
                NotificationSkipLayout.Kind.PREVIOUS_CHAPTER -> COMMAND_PREV_CHAPTER to getString(R.string.previous_chapter)
                NotificationSkipLayout.Kind.NEXT_CHAPTER -> COMMAND_NEXT_CHAPTER to getString(R.string.next_chapter)
            }
            // No custom icon: Media3 supplies the drawable that matches the icon constant, so a
            // 15 s skip shows "15", and Auto/System UI can use their native icon.
            CommandButton.Builder(spec.icon)
                .setSlots(spec.slot)
                .setDisplayName(label)
                .setSessionCommand(command)
                .setEnabled(true)
                .build()
        }

    private fun applySkipLengths(lengths: PlaybackSkipLengths) {
        if (lengths == skipLengths) return
        skipLengths = lengths
        mediaButtons = buildMediaButtons()
        mediaLibrarySession?.setMediaButtonPreferences(mediaButtons)
    }

    /** Skip by [deltaMs] through [PlaybackSession] (multi-track aware), or on [fallback] without one. */
    private fun skipBy(deltaMs: Long, fallback: Player) {
        val playbackSession = (application as? HelloApplication)?.container?.playbackSession
        if (playbackSession != null) {
            playbackSession.skipBy(deltaMs)
        } else {
            fallback.seekTo((fallback.currentPosition + deltaMs).coerceAtLeast(0L))
        }
    }

    private fun isTrusted(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        MediaControllerTrust.isTrusted(
            ownPackage = packageName,
            controllerPackage = controller.packageName,
            isMediaNotification = session.isMediaNotificationController(controller),
            isAutomotive = session.isAutomotiveController(controller),
            isAutoCompanion = session.isAutoCompanionController(controller),
            isSystemTrusted = controller.isTrusted,
        )

    /**
     * Root params with search turned on, so Android Auto shows its search button and Assistant
     * knows it can search. The caller's offline/recent/suggested flags are kept.
     */
    private fun rootParams(params: LibraryParams?): LibraryParams {
        val extras = android.os.Bundle(params?.extras ?: android.os.Bundle.EMPTY)
        extras.putBoolean(EXTRAS_KEY_SEARCH_SUPPORTED, true)
        return LibraryParams.Builder()
            .setOffline(params?.isOffline ?: false)
            .setRecent(params?.isRecent ?: false)
            .setSuggested(params?.isSuggested ?: false)
            .setExtras(extras)
            .build()
    }

    private val callback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!isTrusted(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            return Futures.immediateFuture(
                LibraryResult.ofItem(MediaLibraryTreeBuilder.buildRootItem(this@NarrationPlayerService), rootParams(params)),
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            if (!isTrusted(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            val voiceQuery = VoiceSearch.query(query)
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch {
                try {
                    // Results aren't cached: onGetSearchResult searches again with the query it gets.
                    val count = searchLibrary(voiceQuery).size
                    session.notifySearchResultChanged(browser, query, count, params)
                    future.set(LibraryResult.ofVoid(params))
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!isTrusted(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            val voiceQuery = VoiceSearch.query(query)
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                try {
                    val matches = searchLibrary(voiceQuery)
                    val pagedBooks = MediaLibraryTreeBuilder.paginate(matches, page, pageSize)
                    val items = resolveBookMediaItems(browser.packageName, pagedBooks)
                    future.set(LibraryResult.ofItemList(items, params))
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
            return future
        }

        /** An empty search lists nothing (it only means "play something" when sent as a play request). */
        private suspend fun searchLibrary(query: VoiceQuery): List<Book> {
            if (query.isEmpty) return emptyList()
            val container = (application as? HelloApplication)?.container ?: return emptyList()
            return VoiceSearchPlayback.search(container, query)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!isTrusted(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            if (mediaId == MediaLibraryTreeBuilder.ROOT_ID) {
                return Futures.immediateFuture(
                    LibraryResult.ofItem(MediaLibraryTreeBuilder.buildRootItem(this@NarrationPlayerService), null),
                )
            }
            val category = MediaLibraryTreeBuilder.buildCategoryItem(this@NarrationPlayerService, mediaId)
            if (category != null) {
                return Futures.immediateFuture(LibraryResult.ofItem(category, null))
            }
            if (mediaId.startsWith(MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX)) {
                val bookId = mediaId.removePrefix(MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX)
                val future = SettableFuture.create<LibraryResult<MediaItem>>()
                serviceScope.launch {
                    try {
                        val app = application as? HelloApplication
                        val book = withContext(Dispatchers.IO) {
                            app?.container?.bookRepository?.observeLibrary()?.first()?.find { it.id == bookId }
                        }
                        if (book != null && MediaLibraryTreeBuilder.isAudioEligible(book)) {
                            val item = resolveBookMediaItem(browser.packageName, book)
                            future.set(LibraryResult.ofItem(item, null))
                        } else {
                            future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                        }
                    } catch (e: Throwable) {
                        future.setException(e)
                    }
                }
                return future
            }
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        }

        private suspend fun resolveBookMediaItem(packageName: String, book: Book): MediaItem {
            val coverUri = try {
                withTimeoutOrNull(COVER_RESOLVE_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        MediaLibraryTreeBuilder.ensureCoverCached(this@NarrationPlayerService, book.id, book.coverUrl)
                    }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }

            val safeCoverUri = if (coverUri != null && coverUri.scheme == "content" &&
                CoverUriPolicy.isAllowed(coverUri, this@NarrationPlayerService)
            ) {
                MediaLibraryTreeBuilder.grantCoverUriPermission(this@NarrationPlayerService, coverUri, MediaLibraryTreeBuilder.ANDROID_AUTO_PACKAGE)
                val granted = runCatching {
                    grantUriPermission(packageName, coverUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.isSuccess
                if (granted) coverUri else null
            } else if (coverUri != null && CoverUriPolicy.isAllowed(coverUri, this@NarrationPlayerService)) {
                coverUri
            } else {
                null
            }

            return MediaLibraryTreeBuilder.buildBookItem(book, safeCoverUri)
        }

        private suspend fun resolveBookMediaItems(
            packageName: String,
            books: List<Book>,
        ): List<MediaItem> = coroutineScope {
            books.map { book ->
                async { resolveBookMediaItem(packageName, book) }
            }.awaitAll()
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!isTrusted(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                try {
                    val app = application as? HelloApplication
                    val container = app?.container
                    when (parentId) {
                        MediaLibraryTreeBuilder.ROOT_ID -> {
                            val items = MediaLibraryTreeBuilder.buildCategoryItems(this@NarrationPlayerService)
                            val paged = MediaLibraryTreeBuilder.paginate(items, page, pageSize)
                            future.set(LibraryResult.ofItemList(paged, params))
                        }
                        MediaLibraryTreeBuilder.CATEGORY_CONTINUE_LISTENING -> {
                            val books = withContext(Dispatchers.IO) {
                                container?.bookRepository?.observeContinueReading()?.first().orEmpty()
                            }
                            val audioBooks = MediaLibraryTreeBuilder.filterAudioBooks(books)
                            val pagedBooks = MediaLibraryTreeBuilder.paginate(audioBooks, page, pageSize)
                            val items = resolveBookMediaItems(browser.packageName, pagedBooks)
                            future.set(LibraryResult.ofItemList(items, params))
                        }
                        MediaLibraryTreeBuilder.CATEGORY_DOWNLOADED -> {
                            val books = withContext(Dispatchers.IO) {
                                container?.bookRepository?.observeDownloadedBooks()?.first().orEmpty()
                            }
                            val audioBooks = MediaLibraryTreeBuilder.filterAudioBooks(books)
                            val pagedBooks = MediaLibraryTreeBuilder.paginate(audioBooks, page, pageSize)
                            val items = resolveBookMediaItems(browser.packageName, pagedBooks)
                            future.set(LibraryResult.ofItemList(items, params))
                        }
                        MediaLibraryTreeBuilder.CATEGORY_RECENT -> {
                            val books = withContext(Dispatchers.IO) {
                                container?.bookRepository?.observeLibrary()?.first().orEmpty()
                            }
                            val audioBooks = MediaLibraryTreeBuilder.filterAudioBooks(books)
                                .take(MediaLibraryTreeBuilder.MAX_RECENT_ITEMS)
                            val pagedBooks = MediaLibraryTreeBuilder.paginate(audioBooks, page, pageSize)
                            val items = resolveBookMediaItems(browser.packageName, pagedBooks)
                            future.set(LibraryResult.ofItemList(items, params))
                        }
                        else -> {
                            future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                        }
                    }
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
            return future
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // SU3/SU6: full library + cover access only for trusted controllers; any other app
            // gets transport controls only (play/pause/seek/skip), no browsing.
            val sessionCommands = if (isTrusted(session, controller)) buildSessionCommands() else buildUntrustedSessionCommands()

            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .build()

            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(playerCommands)
                .setMediaButtonPreferences(mediaButtons)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: android.os.Bundle,
        ): ListenableFuture<SessionResult> {
            val app = application as? HelloApplication
            val playbackSession = app?.container?.playbackSession
            when (customCommand.customAction) {
                ACTION_SKIP_BACK -> skipBy(-skipLengths.backMs, session.player)
                ACTION_SKIP_FORWARD -> skipBy(skipLengths.forwardMs, session.player)
                ACTION_PREV_CHAPTER -> playbackSession?.skipToPreviousChapter() ?: run {
                    val p = session.player
                    p.seekTo((p.currentPosition - 30_000L).coerceAtLeast(0L))
                }
                ACTION_NEXT_CHAPTER -> playbackSession?.skipToNextChapter() ?: run {
                    val p = session.player
                    p.seekTo(p.currentPosition + 30_000L)
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val target = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
            val request = MediaControllerTrust.classify(
                mediaId = target?.mediaId,
                searchQuery = target?.requestMetadata?.searchQuery,
                trusted = isTrusted(session, controller),
            )
            if (request is MediaControllerTrust.MediaRequest.Refused) {
                return Futures.immediateFailedFuture(SecurityException("Choosing what plays isn't available to this controller"))
            }
            if (request is MediaControllerTrust.MediaRequest.Search) {
                return playFromSearch(session, controller, request.query, target?.requestMetadata?.extras)
            }
            if (request is MediaControllerTrust.MediaRequest.Book) {
                val bookId = request.bookId
                val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                serviceScope.launch {
                    try {
                        val app = application as? HelloApplication
                        val container = app?.container
                        if (container != null) {
                            val prepared = LibraryPlaybackStarter.preparePlayback(
                                context = this@NarrationPlayerService,
                                container = container,
                                bookId = bookId,
                                callingPackage = controller.packageName,
                            )
                            if (prepared != null) {
                                withContext(Dispatchers.Main) {
                                    container.playbackSession.adoptBackgroundPlayback(
                                        handoff = prepared.handoff,
                                        tracks = prepared.tracks,
                                        startMs = prepared.startMs,
                                    )
                                }
                                future.set(
                                    MediaSession.MediaItemsWithStartPosition(
                                        prepared.mediaItems,
                                        prepared.startIndex,
                                        prepared.startPositionMs,
                                    ),
                                )
                                return@launch
                            }
                        }
                        future.set(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
                    } catch (e: Throwable) {
                        future.setException(e)
                    }
                }
                return future
            }
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
        }

        /**
         * "Okay Google, play <book> on Hello", and the car's or Assistant's play-from-search. Media3
         * routes the platform's playFromSearch/prepareFromSearch here as one item with an empty media
         * id and a search query. Only trusted controllers get here ([MediaControllerTrust.classify]):
         * anyone else could otherwise find out which books are in the library by asking for them.
         */
        private fun playFromSearch(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            rawQuery: String,
            extras: android.os.Bundle?,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val query = VoiceSearchPlayback.queryFrom(rawQuery, extras)
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val container = (application as? HelloApplication)?.container
                    val prepared = container?.let {
                        VoiceSearchPlayback.preparePlayback(
                            context = this@NarrationPlayerService,
                            container = it,
                            query = query,
                            callingPackage = controller.packageName,
                        )
                    }
                    if (container == null || prepared == null) {
                        session.sendError(
                            controller,
                            SessionError(SessionError.ERROR_BAD_VALUE, getString(R.string.voice_search_no_match)),
                        )
                        future.setException(NoSuchElementException("No playable book matches the search"))
                        return@launch
                    }
                    container.playbackSession.adoptBackgroundPlayback(
                        handoff = prepared.handoff,
                        tracks = prepared.tracks,
                        startMs = prepared.startMs,
                    )
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            prepared.mediaItems,
                            prepared.startIndex,
                            prepared.startPositionMs,
                        ),
                    )
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
            return future
        }

        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val app = application as? HelloApplication
                    val container = app?.container
                    val continueBook = withContext(Dispatchers.IO) {
                        container?.bookRepository?.observeContinueReading()?.first()?.firstOrNull {
                            MediaLibraryTreeBuilder.isAudioEligible(it)
                        }
                    }
                    if (continueBook != null && container != null) {
                        val prepared = LibraryPlaybackStarter.preparePlayback(
                            context = this@NarrationPlayerService,
                            container = container,
                            bookId = continueBook.id,
                            callingPackage = controller.packageName,
                        )
                        if (prepared != null) {
                            withContext(Dispatchers.Main) {
                                container.playbackSession.adoptBackgroundPlayback(
                                    handoff = prepared.handoff,
                                    tracks = prepared.tracks,
                                    startMs = prepared.startMs,
                                )
                            }
                            future.set(
                                MediaSession.MediaItemsWithStartPosition(
                                    prepared.mediaItems,
                                    prepared.startIndex,
                                    prepared.startPositionMs,
                                ),
                            )
                            return@launch
                        }
                    }
                    future.set(MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L))
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
            return future
        }
    }

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val basePlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        basePlayer.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val now = System.currentTimeMillis()
                    if (isPlaying) {
                        val pausedAt = pausedTimestampMs
                        pausedTimestampMs = null
                        if (pausedAt != null) {
                            val rewound = SmartRewindPolicy.applySmartRewind(
                                currentPositionMs = basePlayer.currentPosition,
                                pauseDurationMs = (now - pausedAt).coerceAtLeast(0L),
                            )
                            if (rewound != basePlayer.currentPosition) {
                                basePlayer.seekTo(rewound)
                            }
                        }
                    } else if (basePlayer.playbackState == Player.STATE_READY) {
                        pausedTimestampMs = now
                    }
                }
            },
        )

        val player = object : ForwardingPlayer(basePlayer) {
            override fun seekToPrevious() {
                val app = application as? HelloApplication
                app?.container?.playbackSession?.skipToPreviousChapter() ?: super.seekToPrevious()
            }

            override fun seekToPreviousMediaItem() {
                seekToPrevious()
            }

            override fun seekToNext() {
                val app = application as? HelloApplication
                app?.container?.playbackSession?.skipToNextChapter() ?: super.seekToNext()
            }

            override fun seekToNextMediaItem() {
                seekToNext()
            }

            // Controllers that use the player's own seek-back/forward (Auto, Wear, some headsets)
            // get the same lengths and the same multi-track-aware path as the skip buttons.
            override fun seekBack() {
                skipBy(-skipLengths.backMs, basePlayer)
            }

            override fun seekForward() {
                skipBy(skipLengths.forwardMs, basePlayer)
            }

            override fun getSeekBackIncrement(): Long = skipLengths.backMs

            override fun getSeekForwardIncrement(): Long = skipLengths.forwardMs

            override fun isCommandAvailable(command: @Player.Command Int): Boolean {
                if (command == Player.COMMAND_SEEK_TO_NEXT ||
                    command == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ||
                    command == Player.COMMAND_SEEK_TO_PREVIOUS ||
                    command == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                ) {
                    return true
                }
                return super.isCommandAvailable(command)
            }

            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }
        }

        val sessionActivityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionActivityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaButtons = buildMediaButtons()
        mediaLibrarySession = MediaLibrarySession.Builder(this, player, callback)
            .setSessionActivity(sessionActivityPendingIntent)
            .setMediaButtonPreferences(mediaButtons)
            .build()

        val preferences = (application as? HelloApplication)?.container?.readerPreferencesRepository
        if (preferences != null) {
            serviceScope.launch {
                preferences.playbackSkipLengths
                    .catch { e ->
                        // Keep the current (default) lengths; the buttons still work.
                        AppLog.w(TAG, "Couldn't read skip lengths from reader settings", e)
                    }
                    .collect(::applySkipLengths)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = application as? HelloApplication
        val container = app?.container
        val session = container?.playbackSession
        val shutdownGeneration = session?.currentGeneration()
        serviceScope.launch {
            if (container != null) {
                val settings = container.readerPreferencesRepository.settings.first()
                if (settings.keepPlayingAfterAppClose) {
                    return@launch
                }
            }
            // If playback was restarted while waiting for settings, do not tear down the new session.
            if (session != null && shutdownGeneration != null && !session.isGenerationCurrent(shutdownGeneration)) {
                return@launch
            }
            var shouldStopService = true
            try {
                if (session != null) {
                    val completedWithoutSupersede = withTimeoutOrNull(1500L) {
                        session.persistAndStop(
                            timeoutMs = 1500L,
                            expectedGeneration = shutdownGeneration,
                            onBeforePersist = {
                                mediaLibrarySession?.player?.pause()
                                stopForeground(STOP_FOREGROUND_REMOVE)
                            },
                        )
                    }
                    shouldStopService = completedWithoutSupersede
                        ?: (shutdownGeneration == null || session.isGenerationCurrent(shutdownGeneration))
                }
            } finally {
                if (shouldStopService &&
                    (session == null || shutdownGeneration == null || session.isGenerationCurrent(shutdownGeneration))
                ) {
                    mediaLibrarySession?.player?.pause()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        val container = (application as? HelloApplication)?.container
        val snapshot = container?.playbackSession?.snapshotAndStop()
        if (container != null && snapshot != null) {
            container.applicationScope.launch {
                container.playbackSession.persistCheckpoint(snapshot)
            }
        }
        mediaLibrarySession?.run {
            player.pause()
            player.release()
            release()
        }
        mediaLibrarySession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NarrationPlayerService"
        const val COVER_RESOLVE_TIMEOUT_MS = 2000L

        /** androidx.media's BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED; Media3 has no constant for it. */
        const val EXTRAS_KEY_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"

        const val ACTION_SKIP_BACK = "org.hello.reader.action.SKIP_BACK"
        const val ACTION_SKIP_FORWARD = "org.hello.reader.action.SKIP_FORWARD"
        const val ACTION_PREV_CHAPTER = "org.hello.reader.action.PREV_CHAPTER"
        const val ACTION_NEXT_CHAPTER = "org.hello.reader.action.NEXT_CHAPTER"

        val COMMAND_SKIP_BACK = SessionCommand(ACTION_SKIP_BACK, android.os.Bundle.EMPTY)
        val COMMAND_SKIP_FORWARD = SessionCommand(ACTION_SKIP_FORWARD, android.os.Bundle.EMPTY)
        val COMMAND_PREV_CHAPTER = SessionCommand(ACTION_PREV_CHAPTER, android.os.Bundle.EMPTY)
        val COMMAND_NEXT_CHAPTER = SessionCommand(ACTION_NEXT_CHAPTER, android.os.Bundle.EMPTY)

        /** Untrusted controllers: transport + our skip buttons, no library browsing commands. */
        fun buildUntrustedSessionCommands(): SessionCommands =
            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(COMMAND_SKIP_BACK)
                .add(COMMAND_SKIP_FORWARD)
                .add(COMMAND_PREV_CHAPTER)
                .add(COMMAND_NEXT_CHAPTER)
                .build()

        fun buildSessionCommands(): SessionCommands =
            MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(COMMAND_SKIP_BACK)
                .add(COMMAND_SKIP_FORWARD)
                .add(COMMAND_PREV_CHAPTER)
                .add(COMMAND_NEXT_CHAPTER)
                .build()
    }
}

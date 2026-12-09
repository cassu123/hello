package org.hello.reader.core.engine.audio

import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.engine.smil.SmilSyncEngine
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.SyncCheckpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.core.util.AppLog

/** What the mini player shows. */
data class NowPlaying(
    val book: Book,
    val chapterTitle: String?,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val speed: Float,
) {
    /** 0..1 */
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** Position of a book whose audio was still loaded when the reader reopened it. */
data class LivePlayback(val positionMs: Long?, val isPlaying: Boolean)

/** Everything needed to keep a book playing, and its position saved, once the reader has closed. */
data class BackgroundHandoff(
    val book: Book,
    /** The reader's last checkpoint, already in the right server/user scope. */
    val checkpoint: SyncCheckpoint,
    val smilNodes: List<SmilParNode>,
    val chapters: BookChapters,
    val speed: Float,
    val audioTracks: List<AudioTrackItem> = emptyList(),
)

/** The reader that is currently driving playback. */
interface PlaybackOwner {
    /** The sleep timer ran out while this reader was open. */
    fun pauseFromSession()
    fun togglePlayPause() {}
    fun previousChapter() {}
    fun nextChapter() {}
    fun skipBy(deltaMs: Long) {}
    /** Snapshot of the open reader's current handoff for task-removal persistence. */
    fun currentHandoff(): BackgroundHandoff? = null
}

/**
 * App-lifetime owner of narration playback, so audio outlives the reader screen.
 *
 * While a reader is open it drives [controller] itself and [publish]es what is playing. When it
 * closes mid-playback it [detach]es with a [BackgroundHandoff]; the session then follows the
 * player, keeps [nowPlaying] current for the mini player, takes the mini player's commands and
 * saves the position every [SAVE_INTERVAL_MS] and on every pause. Reopening that book [attach]es
 * to the live audio instead of reloading it; opening another book stops it.
 *
 * The sleep timer lives here too, so it keeps counting after the reader closes.
 * Call everything from the main thread (Media3 controllers are main-thread only).
 */
class PlaybackSession(
    controllerFactory: () -> AudioPlaybackController,
    private val saveCheckpoint: suspend (SyncCheckpoint) -> Unit,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val controller: AudioPlaybackController by lazy(controllerFactory)

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying.asStateFlow()

    private var owner: PlaybackOwner? = null
    private var loadedBook: Book? = null
    private var awaitingMediaSwitchSince: Long? = null
    private var background: Background? = null
    private var tickerJob: Job? = null
    private var lastHandoffTemplate: BackgroundHandoff? = null
    @Volatile
    private var sessionGeneration: Long = 0L

    fun currentGeneration(): Long = sessionGeneration

    fun isGenerationCurrent(generation: Long): Boolean = sessionGeneration == generation

    /**
     * Starts playback from an external client (Android Auto, media browser, widget) with no active reader.
     * Prepares the audio tracks, seeks to [startMs], starts playback and enters background tracking.
     */
    fun startFromLibrary(
        handoff: BackgroundHandoff,
        tracks: List<AudioTrackItem>,
        startMs: Long,
        artworkUri: String? = null,
    ) {
        sessionGeneration++
        owner?.pauseFromSession()
        // The player still holds the previous book here, so its live position is accurate.
        saveReplacedBackground(handoff.book, refreshFromPlayer = true)
        owner = null
        loadedBook = handoff.book
        awaitingMediaSwitchSince = null
        lastHandoffTemplate = handoff
        controller.prepareTracks(
            tracks = tracks,
            title = handoff.book.title,
            artist = handoff.book.authors.joinToString().ifBlank { null },
            artworkUri = artworkUri,
            initialPositionMs = startMs,
            playbackSpeed = handoff.speed,
            bookId = handoff.book.id,
        )
        controller.seekTo(startMs)
        controller.play()
        startBackground(handoff, startPositionMs = startMs)
    }

    /**
     * Starts library playback and suspends until the media controller connects and applies setup/play.
     * On failure or timeout, rolls back the uncommitted start state so a later tap retries cleanly.
     */
    suspend fun startFromLibraryAndAwait(
        handoff: BackgroundHandoff,
        tracks: List<AudioTrackItem>,
        startMs: Long,
        artworkUri: String? = null,
        timeoutMs: Long = 5_000L,
    ): Boolean {
        startFromLibrary(handoff, tracks, startMs, artworkUri)
        val requestGeneration = sessionGeneration
        val ready = controller.awaitReady(timeoutMs)
        if (!ready) {
            if (sessionGeneration == requestGeneration) {
                stopTicker()
                background = null
                loadedBook = null
                awaitingMediaSwitchSince = null
                _nowPlaying.value = null
                lastHandoffTemplate = null
                controller.stop()
            }
            return false
        }
        return sessionGeneration == requestGeneration
    }

    /**
     * Adopts playback when Media3 has already set media items directly on ExoPlayer (e.g. from
     * [NarrationPlayerService.onSetMediaItems] or [NarrationPlayerService.onPlaybackResumption]).
     * Pauses any active reader, adopts the tracks in the controller, and starts background tracking
     * without calling prepareTracks again.
     */
    fun adoptBackgroundPlayback(
        handoff: BackgroundHandoff,
        tracks: List<AudioTrackItem>,
        startMs: Long,
    ) {
        sessionGeneration++
        owner?.pauseFromSession()
        // Media3 may already hold the new items, so keep the last ticked position for the old book.
        saveReplacedBackground(handoff.book, refreshFromPlayer = false)
        owner = null
        loadedBook = handoff.book
        awaitingMediaSwitchSince = clock()
        lastHandoffTemplate = handoff
        controller.adoptTracks(tracks)
        controller.setSpeed(handoff.speed)
        startBackground(
            handoff,
            startPositionMs = startMs,
        )
    }

    /** Saves the background book being replaced, so its last seconds aren't lost. */
    private fun saveReplacedBackground(newBook: Book, refreshFromPlayer: Boolean) {
        val previous = background ?: return
        if (previous.handoff.book.sameCopyAs(newBook)) return
        if (refreshFromPlayer) previous.positionMs = livePositionMs() ?: previous.positionMs
        save(previous)
    }

    private val sleepTimer = SleepTimerManager(
        setPlayerVolume = { controller.setVolume(it) },
        onTimerExpired = ::pauseForSleep,
        scope = scope,
    )

    /** Countdown of a minutes-based sleep timer, or null. */
    val sleepTimerRemainingMs: StateFlow<Long?> = sleepTimer.remainingMs

    private val _sleepAtMs = MutableStateFlow<Long?>(null)

    /** Audio position at which playback pauses for "end of chapter", or null. */
    val sleepAtMs: StateFlow<Long?> = _sleepAtMs.asStateFlow()

    private class Background(
        val handoff: BackgroundHandoff,
        val engine: SmilSyncEngine,
        var positionMs: Long,
        var wasPlaying: Boolean,
        var lastSavedAt: Long,
        var lastSavedPositionMs: Long,
    )

    // --- Reader side ----------------------------------------------------------------------------

    /**
     * A reader opened [book] and takes over playback. Returns the live position when that book's
     * audio is still loaded (the reader must not reload it); otherwise stops whatever else was playing.
     */
    fun attach(book: Book, newOwner: PlaybackOwner): LivePlayback? {
        sessionGeneration++
        owner = newOwner
        val previous = background
        val sameBookLoaded = loadedBook?.sameCopyAs(book) == true && controller.hasLoadedMedia
        if (sameBookLoaded && previous != null && controller.isPlaybackRequested() == false) {
            // The reader can reopen before the ticker observes a pause from the notification.
            tick(previous)
        }
        stopTicker()
        background = null
        if (sameBookLoaded) {
            val playerReady = canReadPlayer(book)
            return LivePlayback(
                positionMs = (if (playerReady) controller.currentPositionMs() else null) ?: previous?.positionMs,
                isPlaying = (if (playerReady) controller.isPlaybackRequested() else null) ?: previous?.wasPlaying ?: false,
            )
        }
        if (previous != null) {
            previous.positionMs = livePositionMs() ?: previous.positionMs
            save(previous)
        }
        if (loadedBook != null) {
            controller.stop()
            cancelSleepTimer()
        }
        loadedBook = null
        awaitingMediaSwitchSince = null
        _nowPlaying.value = null
        lastHandoffTemplate = null
        return null
    }

    /** The reader loaded [book]'s audio into [controller]. */
    fun markLoaded(owner: PlaybackOwner, book: Book) {
        if (owner === this.owner) {
            loadedBook = book
            awaitingMediaSwitchSince = null
        }
    }

    /** Samples the player only while it holds media for this reader. */
    fun currentPositionMs(owner: PlaybackOwner): Long? =
        if (owner === this.owner) livePositionMs() else null

    private fun Book.sameCopyAs(other: Book): Boolean =
        id == other.id && serverId == other.serverId && userId == other.userId

    /** The open reader's current playback, or null when it has none. */
    fun publish(owner: PlaybackOwner, nowPlaying: NowPlaying?) {
        if (owner !== this.owner) return
        _nowPlaying.value = nowPlaying
        nowPlaying?.let { checkSleepAt(it.positionMs, it.isPlaying) }
    }

    /**
     * The reader closed. With a [handoff] and audio still playing, playback continues in the
     * background; otherwise it stops. Ignored if another reader has attached since.
     */
    fun detach(owner: PlaybackOwner, handoff: BackgroundHandoff?) {
        if (owner !== this.owner) return
        this.owner = null
        if (handoff != null) lastHandoffTemplate = handoff
        if (handoff != null && loadedBook?.sameCopyAs(handoff.book) == true && controller.hasLoadedMedia) {
            startBackground(handoff)
        } else {
            stopPlayback()
        }
    }

    /**
     * Synchronously snapshots the current checkpoint (whether actively playing in [background],
     * driven by an open reader with [loadedBook], or paused with [lastHandoffTemplate]), stops
     * playback without detaching an open reader, and returns the checkpoint so the caller can
     * persist it after releasing the player.
     */
    fun snapshotAndStop(expectedGeneration: Long? = null): SyncCheckpoint? {
        if (expectedGeneration != null && expectedGeneration != sessionGeneration) return null
        val bg = background
        val hasSessionState = (bg != null || loadedBook != null || lastHandoffTemplate != null)
        if (!hasSessionState) return null
        val handoff = bg?.handoff ?: owner?.currentHandoff() ?: lastHandoffTemplate
        val cp = if (handoff != null) {
            val position = livePositionMs() ?: bg?.positionMs ?: handoff.checkpoint.audioPositionMs
            val engine = bg?.engine ?: SmilSyncEngine(handoff.smilNodes)
            checkpointAt(handoff, engine, position)
        } else {
            null
        }
        owner?.pauseFromSession()
        stopTicker()
        background = null
        controller.stop()
        loadedBook = null
        awaitingMediaSwitchSince = null
        _nowPlaying.value = null
        lastHandoffTemplate = null
        cancelSleepTimer()
        return cp
    }

    suspend fun persistCheckpoint(checkpoint: SyncCheckpoint, timeoutMs: Long = 1500L) {
        withTimeoutOrNull(timeoutMs) {
            try {
                saveCheckpoint(checkpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Retried/surfaced in E5 (see e1-inventory.md): a lost checkpoint loses the position.
                AppLog.e(TAG_PLAYBACK_SESSION, "Failed to persist playback checkpoint", e)
                null
            }
        }
    }

    /**
     * Persists the current background position immediately (suspending until saveCheckpoint finishes
     * or timeout) and stops playback. Used when the task is removed from Recents.
     *
     * Returns `true` when shutdown completed without a newer playback session starting while the
     * checkpoint write was suspended.
     */
    suspend fun persistAndStop(
        timeoutMs: Long = 1500L,
        expectedGeneration: Long? = null,
        onBeforePersist: (() -> Unit)? = null,
        onStillCurrentAfterPersist: (() -> Unit)? = null,
    ): Boolean {
        val generation = expectedGeneration ?: sessionGeneration
        if (generation != sessionGeneration) return false
        val cp = snapshotAndStop(expectedGeneration = generation)
        onBeforePersist?.invoke()
        if (cp != null) {
            persistCheckpoint(cp, timeoutMs)
        }
        val stillCurrent = (generation == sessionGeneration)
        if (stillCurrent) {
            onStillCurrentAfterPersist?.invoke()
        }
        return stillCurrent
    }

    // --- Mini player ----------------------------------------------------------------------------

    fun hasActivePlayback(): Boolean =
        background != null ||
            (owner != null && ((loadedBook != null && controller.hasLoadedMedia) || _nowPlaying.value != null))

    fun togglePlayPause() {
        val current = owner
        if (current != null) {
            sessionGeneration++
            current.togglePlayPause()
            return
        }
        val bg = background ?: return
        sessionGeneration++
        if (controller.isPlaybackRequested() == true) controller.pause() else controller.play()
        tick(bg)
    }

    fun skipBy(deltaMs: Long) {
        val current = owner
        if (current != null) {
            current.skipBy(deltaMs)
            return
        }
        val bg = background
        if (bg != null) {
            val currentPos = livePositionMs() ?: bg.positionMs
            val knownTotal = bg.handoff.checkpoint.totalDurationMs
            val upperBound = if (knownTotal > 0L) maxOf(knownTotal, currentPos) else Long.MAX_VALUE
            val target = (currentPos + deltaMs).coerceIn(0L, upperBound)
            controller.seekTo(target)
            bg.positionMs = target
            tick(bg)
            return
        }
        val pos = controller.currentPositionMs() ?: 0L
        controller.seekTo((pos + deltaMs).coerceAtLeast(0L))
    }

    fun skipToPreviousChapter() {
        val current = owner
        if (current != null) {
            current.previousChapter()
            return
        }
        val bg = background
        if (bg != null && bg.handoff.chapters.hasTiming) {
            val currentPos = livePositionMs() ?: bg.positionMs
            val currentIndex = bg.handoff.chapters.indexAt(currentPos) ?: 0
            val currentChapter = bg.handoff.chapters[currentIndex]
            val startMs = currentChapter?.startMs ?: 0L
            val previous = bg.handoff.chapters.previousTimed(currentIndex)
            val restart = currentPos - startMs > 3_000L || previous == null
            val targetMs = if (restart) startMs else previous?.startMs ?: startMs
            controller.seekTo(targetMs)
            bg.positionMs = targetMs
            tick(bg)
            return
        }
        val pos = controller.currentPositionMs() ?: 0L
        controller.seekTo((pos - 30_000L).coerceAtLeast(0L))
    }

    fun skipToNextChapter() {
        val current = owner
        if (current != null) {
            current.nextChapter()
            return
        }
        val bg = background
        if (bg != null && bg.handoff.chapters.hasTiming) {
            val currentPos = livePositionMs() ?: bg.positionMs
            val currentIndex = bg.handoff.chapters.indexAt(currentPos) ?: 0
            val nextChapter = bg.handoff.chapters.nextTimed(currentIndex)
            if (nextChapter?.startMs != null) {
                val targetMs = nextChapter.startMs
                controller.seekTo(targetMs)
                bg.positionMs = targetMs
                tick(bg)
                return
            }
        }
        val pos = controller.currentPositionMs() ?: 0L
        controller.seekTo(pos + 30_000L)
    }

    /** Stops background playback (the mini player's close button). */
    fun stop() {
        if (background == null) return
        stopPlayback()
    }

    // --- Sleep timer ----------------------------------------------------------------------------

    fun startSleepTimer(minutes: Int) {
        _sleepAtMs.value = null
        if (minutes <= 0) sleepTimer.cancel() else sleepTimer.startTimer(minutes * 60_000L)
    }

    /** Pauses once narration reaches [positionMs], the end of the current chapter. */
    fun sleepAt(positionMs: Long) {
        sleepTimer.cancel()
        _sleepAtMs.value = positionMs
    }

    fun cancelSleepTimer() {
        sleepTimer.cancel()
        _sleepAtMs.value = null
    }

    // --- Internals ------------------------------------------------------------------------------

    private fun startBackground(
        handoff: BackgroundHandoff,
        startPositionMs: Long? = null,
    ) {
        stopTicker()
        val initialPosition = startPositionMs ?: handoff.checkpoint.audioPositionMs
        val bg = Background(
            handoff = handoff,
            engine = SmilSyncEngine(handoff.smilNodes),
            positionMs = initialPosition,
            wasPlaying = canReadPlayer(handoff.book) && controller.isPlaybackRequested() == true,
            lastSavedAt = clock(),
            lastSavedPositionMs = initialPosition,
        )
        background = bg
        tick(bg)
        tickerJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                tick(bg)
            }
        }
    }

    /** Follows the player (which the notification and headset can also control). */
    private fun tick(bg: Background) {
        if (background !== bg) return
        if (!canReadPlayer(bg.handoff.book)) {
            // Media3 can continue reporting the previous book while replacing the media items.
            publishNowPlaying(bg, bg.wasPlaying)
            return
        }
        bg.positionMs = controller.currentPositionMs() ?: bg.positionMs
        var playing = controller.isPlaybackRequested() ?: false
        val total = bg.handoff.checkpoint.totalDurationMs
        if (playing && total > 0L && bg.positionMs >= total) {
            controller.pause()
            playing = false
        }
        publishNowPlaying(bg, playing)
        val now = clock()
        if (playing != bg.wasPlaying || (!playing && bg.positionMs != bg.lastSavedPositionMs) ||
            (playing && now - bg.lastSavedAt >= SAVE_INTERVAL_MS)
        ) {
            bg.lastSavedAt = now
            bg.lastSavedPositionMs = bg.positionMs
            save(bg)
        }
        bg.wasPlaying = playing
        checkSleepAt(bg.positionMs, playing)
    }

    private fun canReadPlayer(book: Book): Boolean {
        val mediaId = controller.currentMediaId()
        if (mediaId != null) {
            val prefix = mediaIdPrefix(book.id)
            if (!mediaId.startsWith(prefix) || mediaId.removePrefix(prefix).toIntOrNull() == null) return false
        }
        // Older controllers can omit the media ID. Give a pending switch time to complete.
        val switchSince = awaitingMediaSwitchSince
        if (mediaId == null && switchSince != null && clock() - switchSince < MEDIA_SWITCH_TIMEOUT_MS) return false
        awaitingMediaSwitchSince = null
        return true
    }

    private fun livePositionMs(): Long? = loadedBook
        ?.takeIf(::canReadPlayer)
        ?.let { controller.currentPositionMs() }

    private fun publishNowPlaying(bg: Background, playing: Boolean) {
        val total = bg.handoff.checkpoint.totalDurationMs
        val chapter = bg.handoff.chapters.indexAt(bg.positionMs)?.let(bg.handoff.chapters::get)
        _nowPlaying.value = NowPlaying(
            book = bg.handoff.book,
            chapterTitle = chapter?.title ?: bg.handoff.checkpoint.chapterTitle,
            positionMs = bg.positionMs,
            durationMs = total,
            isPlaying = playing,
            speed = bg.handoff.speed,
        )
    }

    private fun checkSleepAt(positionMs: Long, playing: Boolean) {
        val at = _sleepAtMs.value ?: return
        if (playing && positionMs >= at) {
            _sleepAtMs.value = null
            pauseForSleep()
        }
    }

    private fun pauseForSleep() {
        val current = owner
        if (current != null) {
            current.pauseFromSession()
        } else {
            controller.pause()
            background?.let(::tick)
        }
    }

    private fun checkpointAt(handoff: BackgroundHandoff, engine: SmilSyncEngine, position: Long): SyncCheckpoint {
        val template = handoff.checkpoint
        val total = template.totalDurationMs
        val chapter = handoff.chapters.indexAt(position)?.let(handoff.chapters::get)
        val checkpoint = template.copy(
            audioPositionMs = position,
            progressPercent = if (total > 0L) (position * 100f / total).coerceIn(0f, 100f) else template.progressPercent,
            chapterIndex = chapter?.index ?: template.chapterIndex,
            chapterTitle = chapter?.title ?: template.chapterTitle,
            updatedAt = clock(),
            isDirty = true,
        )
        if (handoff.smilNodes.isEmpty()) {
            return BookContentLoader.withAudioTrackLocator(checkpoint, handoff.audioTracks)
        }
        val node = engine.lookupSmilNode(position) ?: return checkpoint
        return checkpoint.copy(
            readingCfi = node.textHref,
            activeSentenceId = node.fragmentId,
            chapterProgression = template.chapterProgression.takeIf {
                template.readingCfi == node.textHref && template.activeSentenceId == node.fragmentId
            },
        )
    }

    private fun save(bg: Background) {
        val checkpoint = checkpointAt(bg.handoff, bg.engine, bg.positionMs)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                saveCheckpoint(checkpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Retried/surfaced in E5 (see e1-inventory.md): a lost checkpoint loses the position.
                AppLog.e(TAG_PLAYBACK_SESSION, "Failed to save background playback checkpoint", e)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun stopPlayback() {
        background?.let { bg ->
            bg.positionMs = livePositionMs() ?: bg.positionMs
            save(bg)
        }
        stopTicker()
        background = null
        controller.stop()
        loadedBook = null
        awaitingMediaSwitchSince = null
        _nowPlaying.value = null
        lastHandoffTemplate = null
        cancelSleepTimer()
    }

    companion object {
        const val TICK_MS = 500L
        const val SAVE_INTERVAL_MS = 15_000L
        const val MEDIA_SWITCH_TIMEOUT_MS = 5_000L

        /** Prefix of the media IDs of [bookId]'s tracks, as set by [LibraryPlaybackStarter]. */
        fun mediaIdPrefix(bookId: String): String = "track_${bookId}_"
    }
}

private const val TAG_PLAYBACK_SESSION = "PlaybackSession"

package org.hello.reader.core.engine.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.util.AppLog

/**
 * Abstraction over Media3 [MediaController] / [NarrationPlayerService] so [org.hello.reader.feature.reader.ReaderViewModel]
 * can drive real background audio narration on device while remaining 100% unit-testable on the JVM.
 */
interface AudioPlaybackController {
    val hasLoadedMedia: Boolean
    fun prepareFile(
        audioFile: File,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
    )
    fun prepareFile(
        audioFile: File,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
        bookId: String?,
    ) {
        prepareFile(audioFile, title, artist, artworkUri, initialPositionMs, playbackSpeed)
    }
    fun prepareTracks(
        tracks: List<AudioTrackItem>,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
        bookId: String? = null,
    ) {
        val first = tracks.firstOrNull() ?: return
        prepareFile(first.file, title, artist, artworkUri, initialPositionMs, playbackSpeed, bookId)
    }
    fun adoptTracks(tracks: List<AudioTrackItem>) {}
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)
    fun setVolume(volume: Float)
    fun currentPositionMs(): Long?

    /** The media ID of the item the player is on, or null when unknown. */
    fun currentMediaId(): String? = null

    /**
     * Whether the player intends to play (Media3 `playWhenReady`), or null when unknown.
     * Turns false when playback is paused from the notification, lock screen or a headset.
     */
    fun isPlaybackRequested(): Boolean?

    /**
     * Updates artwork on every media item in the current playlist without interrupting playback.
     * If [expectedBookId] is non-null and the player has switched to another book, the update is skipped.
     */
    fun updateArtwork(artworkUri: Uri, expectedBookId: String? = null) {}

    /** Stops playback and unloads the media, keeping the session connection for the next book. */
    fun stop()
    fun release()

    /** Suspends until the underlying player session is connected and pending setup/play commands have run. */
    suspend fun awaitReady(timeoutMs: Long = 5_000L): Boolean = true

    /**
     * Registers a listener invoked when the player's playback-requested state (`playWhenReady`)
     * changes, including external toggles from the notification, lock screen, or headset.
     */
    fun setOnPlaybackRequestedChanged(listener: ((Boolean) -> Unit)?) {}
}

/**
 * Connects to [NarrationPlayerService] via Media3 [MediaController] for lock-screen,
 * notification, Bluetooth/headset, and background narration playback.
 */
class Media3AudioPlaybackController(context: Context) : AudioPlaybackController {

    private val appContext = context.applicationContext
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var connectionDeferred: CompletableDeferred<Boolean>? = null
    private var pendingSetup: (() -> Unit)? = null
    private var pendingSeekMs: Long? = null
    private var pendingPlay: Boolean = false
    private var activeTracks: List<AudioTrackItem> = emptyList()
    private var playbackRequestedListener: ((Boolean) -> Unit)? = null

    override var hasLoadedMedia: Boolean = false
        private set

    init {
        connectSession()
    }

    private fun connectedController(): MediaController? {
        val current = controller ?: return null
        if (!current.isConnected) {
            controller = null
            controllerFuture = null
            return null
        }
        return current
    }

    private fun clearPendingCommands() {
        pendingSetup = null
        pendingSeekMs = null
        pendingPlay = false
    }

    private fun clearLoadedAndPending() {
        hasLoadedMedia = false
        activeTracks = emptyList()
        clearPendingCommands()
    }

    private fun connectSession() {
        if (connectedController() != null || controllerFuture != null) return
        connectionDeferred?.takeIf { !it.isCompleted }?.complete(false)
        val deferred = CompletableDeferred<Boolean>().also { connectionDeferred = it }
        runCatching {
            val token = SessionToken(appContext, ComponentName(appContext, NarrationPlayerService::class.java))
            val future = MediaController.Builder(appContext, token)
                .setListener(object : MediaController.Listener {
                    override fun onDisconnected(controller: MediaController) {
                        if (this@Media3AudioPlaybackController.controller === controller) {
                            this@Media3AudioPlaybackController.controller = null
                            this@Media3AudioPlaybackController.controllerFuture = null
                            clearLoadedAndPending()
                            connectionDeferred?.complete(false)
                            connectionDeferred = null
                        }
                    }
                })
                .buildAsync()
            controllerFuture = future
            future.addListener(
                {
                    if (controllerFuture !== future) {
                        deferred.complete(false)
                        return@addListener
                    }
                    runCatching {
                        val built = future.get()
                        if (!built.isConnected) {
                            controller = null
                            controllerFuture = null
                            clearLoadedAndPending()
                            deferred.complete(false)
                            return@runCatching
                        }
                        controller = built.also { c ->
                            c.addListener(object : androidx.media3.common.Player.Listener {
                                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                                    playbackRequestedListener?.invoke(playWhenReady)
                                }

                                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                                    AppLog.e(TAG_AUDIO_CONTROLLER, "Player error ${error.errorCodeName}", error)
                                    org.hello.reader.core.error.PlaybackErrors.report(
                                        org.hello.reader.core.error.PlaybackErrors.from(error),
                                    )
                                }
                            })
                        }
                        pendingSetup?.invoke()
                        pendingSetup = null
                        pendingSeekMs?.let { seekPos ->
                            pendingSeekMs = null
                            val (idx, local) = resolveTrackPosition(seekPos)
                            controller?.seekTo(idx, local)
                        }
                        if (pendingPlay) {
                            pendingPlay = false
                            controller?.play()
                        }
                        if (hasLoadedMedia && built.playWhenReady) {
                            playbackRequestedListener?.invoke(true)
                        }
                        deferred.complete(true)
                    }.onFailure {
                        controller = null
                        controllerFuture = null
                        clearLoadedAndPending()
                        deferred.complete(false)
                        AppLog.e(TAG_AUDIO_CONTROLLER, "MediaController setup/play failed", it)
                        org.hello.reader.core.error.PlaybackErrors.report(org.hello.reader.core.error.AppError.Playback.StartFailed)
                    }
                },
                ContextCompat.getMainExecutor(appContext),
            )
        }.onFailure {
            controllerFuture = null
            clearLoadedAndPending()
            deferred.complete(false)
            AppLog.e(TAG_AUDIO_CONTROLLER, "Failed to connect to NarrationPlayerService", it)
            org.hello.reader.core.error.PlaybackErrors.report(org.hello.reader.core.error.AppError.Playback.StartFailed)
        }
    }

    override suspend fun awaitReady(timeoutMs: Long): Boolean = withContext(Dispatchers.Main) {
        if (connectedController() != null) return@withContext true
        connectSession()
        val deferred = connectionDeferred ?: return@withContext connectedController() != null
        val ready = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (ready == true && connectedController() != null) {
            return@withContext true
        }
        // Clean up failed or timed-out pending start state so late completions cannot start
        // playback unexpectedly and subsequent retries open a fresh connection cleanly.
        clearLoadedAndPending()
        val staleFuture = controllerFuture
        controllerFuture = null
        if (connectionDeferred === deferred) {
            connectionDeferred = null
        }
        if (!deferred.isCompleted) {
            deferred.complete(false)
        }
        staleFuture?.let { MediaController.releaseFuture(it) }
        false
    }

    override fun adoptTracks(tracks: List<AudioTrackItem>) {
        val validTracks = tracks.filter { it.file.isFile }
        hasLoadedMedia = validTracks.isNotEmpty()
        activeTracks = validTracks
    }

    override fun prepareTracks(
        tracks: List<AudioTrackItem>,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
        bookId: String?,
    ) {
        val validTracks = tracks.filter { it.file.isFile }
        if (validTracks.isEmpty()) {
            hasLoadedMedia = false
            activeTracks = emptyList()
            return
        }
        hasLoadedMedia = true
        activeTracks = validTracks
        pendingSeekMs = null
        val setupBlock: () -> Unit = {
            connectedController()?.let { player ->
                val metadata = MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .apply {
                        if (!artworkUri.isNullOrBlank()) {
                            setArtworkUri(artworkUri.toUri())
                        }
                    }
                    .build()
                val items = validTracks.mapIndexed { index, track ->
                    MediaItem.Builder()
                        .apply {
                            if (!bookId.isNullOrBlank()) {
                                setMediaId("${PlaybackSession.mediaIdPrefix(bookId)}$index")
                            }
                        }
                        .setUri(Uri.fromFile(track.file))
                        .setMediaMetadata(metadata)
                        .build()
                }
                val (initialIndex, initialLocalPos) = resolveTrackPosition(initialPositionMs)
                player.setMediaItems(items, initialIndex, initialLocalPos)
                player.playbackParameters = PlaybackParameters(playbackSpeed.coerceIn(0.5f, 3.5f), 1.0f)
                player.prepare()
            }
        }
        if (connectedController() != null) {
            setupBlock()
        } else {
            pendingSetup = setupBlock
            connectSession()
        }
    }

    override fun prepareFile(
        audioFile: File,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
    ) {
        prepareFile(
            audioFile = audioFile,
            title = title,
            artist = artist,
            artworkUri = artworkUri,
            initialPositionMs = initialPositionMs,
            playbackSpeed = playbackSpeed,
            bookId = null,
        )
    }

    override fun prepareFile(
        audioFile: File,
        title: String,
        artist: String?,
        artworkUri: String?,
        initialPositionMs: Long,
        playbackSpeed: Float,
        bookId: String?,
    ) {
        prepareTracks(
            tracks = listOf(AudioTrackItem(audioFile, audioFile.name, 0L, 0L)),
            title = title,
            artist = artist,
            artworkUri = artworkUri,
            initialPositionMs = initialPositionMs,
            playbackSpeed = playbackSpeed,
            bookId = bookId,
        )
    }

    private fun resolveTrackPosition(globalPos: Long): Pair<Int, Long> {
        val tracks = activeTracks
        if (tracks.isEmpty()) return 0 to globalPos.coerceAtLeast(0L)
        val clamped = globalPos.coerceAtLeast(0L)
        val index = tracks.indexOfLast { it.startOffsetMs <= clamped }.coerceAtLeast(0)
        val track = tracks[index]
        val localPos = (clamped - track.startOffsetMs).coerceAtLeast(0L)
        return index to localPos
    }

    override fun play() {
        if (!hasLoadedMedia) return
        val c = connectedController()
        if (c != null) {
            c.play()
        } else {
            pendingPlay = true
            connectSession()
        }
    }

    override fun pause() {
        pendingPlay = false
        if (!hasLoadedMedia) return
        connectedController()?.pause()
    }

    override fun seekTo(positionMs: Long) {
        if (!hasLoadedMedia) return
        val player = connectedController()
        if (player == null) {
            pendingSeekMs = positionMs
            connectSession()
            return
        }
        val (index, localPos) = resolveTrackPosition(positionMs)
        player.seekTo(index, localPos)
    }

    override fun setSpeed(speed: Float) {
        connectedController()?.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 3.5f), 1.0f)
    }

    override fun setVolume(volume: Float) {
        connectedController()?.volume = volume.coerceIn(0f, 1f)
    }

    override fun currentPositionMs(): Long? {
        val player = connectedController() ?: return null
        if (!hasLoadedMedia || player.currentMediaItem == null) return null
        val localPos = player.currentPosition.coerceAtLeast(0L)
        val tracks = activeTracks
        if (tracks.isEmpty()) return localPos
        val itemIndex = player.currentMediaItemIndex
        val track = tracks.getOrNull(itemIndex) ?: tracks.firstOrNull() ?: return localPos
        return track.startOffsetMs + localPos
    }

    override fun currentMediaId(): String? = connectedController()?.currentMediaItem?.mediaId

    override fun isPlaybackRequested(): Boolean? {
        if (!hasLoadedMedia) return null
        return connectedController()?.playWhenReady ?: if (pendingPlay) true else null
    }

    override fun setOnPlaybackRequestedChanged(listener: ((Boolean) -> Unit)?) {
        playbackRequestedListener = listener
    }

    override fun updateArtwork(artworkUri: Uri, expectedBookId: String?) {
        val player = connectedController() ?: return
        if (expectedBookId != null) {
            val currentId = player.currentMediaItem?.mediaId
            val expectedPrefix = PlaybackSession.mediaIdPrefix(expectedBookId)
            if (currentId != null && !currentId.startsWith(expectedPrefix)) {
                return
            }
        }
        val count = player.mediaItemCount
        if (count <= 0) return

        for (i in 0 until count) {
            val item = player.getMediaItemAt(i)
            val updatedMetadata = item.mediaMetadata.buildUpon()
                .setArtworkUri(artworkUri)
                .build()
            val updatedItem = item.buildUpon()
                .setMediaMetadata(updatedMetadata)
                .build()
            player.replaceMediaItem(i, updatedItem)
        }
    }

    override fun stop() {
        clearLoadedAndPending()
        connectedController()?.run {
            stop()
            clearMediaItems()
        }
    }

    override fun release() {
        playbackRequestedListener = null
        clearLoadedAndPending()
        connectionDeferred?.complete(false)
        connectionDeferred = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
    }
}

private const val TAG_AUDIO_CONTROLLER = "AudioPlaybackCtl"

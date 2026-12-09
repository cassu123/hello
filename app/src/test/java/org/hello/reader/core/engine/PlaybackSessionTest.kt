package org.hello.reader.core.engine

import org.hello.reader.core.engine.audio.AudioPlaybackController
import org.hello.reader.core.engine.audio.BackgroundHandoff
import org.hello.reader.core.engine.audio.PlaybackOwner
import org.hello.reader.core.engine.audio.PlaybackSession
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.SyncCheckpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionTest {

    private class FakeAudio : AudioPlaybackController {
        var playing = false
        var position = 0L
        var stopped = false
        var lastVolume = 1f
        var lastSpeed: Float? = null
        var mediaId: String? = null
        var reportsPosition = true
        override var hasLoadedMedia = true
        override fun prepareFile(audioFile: File, title: String, artist: String?, artworkUri: String?, initialPositionMs: Long, playbackSpeed: Float) = Unit
        override fun prepareFile(audioFile: File, title: String, artist: String?, artworkUri: String?, initialPositionMs: Long, playbackSpeed: Float, bookId: String?) {
            if (!bookId.isNullOrBlank()) {
                mediaId = "${PlaybackSession.mediaIdPrefix(bookId)}0"
            }
        }
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seekTo(positionMs: Long) { position = positionMs }
        override fun setSpeed(speed: Float) { lastSpeed = speed }
        override fun setVolume(volume: Float) { lastVolume = volume }
        override fun currentPositionMs(): Long? = position.takeIf { reportsPosition }
        override fun currentMediaId(): String? = mediaId
        override fun isPlaybackRequested(): Boolean = playing
        override fun stop() {
            playing = false
            stopped = true
        }
        override fun release() = Unit
    }

    private class Reader : PlaybackOwner {
        var pausedBySession = false
        var handoff: BackgroundHandoff? = null
        override fun pauseFromSession() { pausedBySession = true }
        override fun currentHandoff(): BackgroundHandoff? = handoff
    }

    private val book = Book(id = "b1", serverId = "s1", title = "Book", authors = listOf("A"), mediaType = BookMediaType.READALOUD)
    private val chapters = BookChapters.build(
        listOf(
            ChapterParagraph("p1", "1.xhtml", "One", 0, 60_000),
            ChapterParagraph("p2", "2.xhtml", "Two", 60_000, 120_000),
        ),
        timed = true,
    )
    private val handoff = BackgroundHandoff(
        book = book,
        checkpoint = SyncCheckpoint(
            bookId = "b1", serverId = "s1", userId = "u1", readingCfi = null, chapterIndex = 0, chapterTitle = "One",
            audioPositionMs = 10_000, totalDurationMs = 120_000, progressPercent = 8f, activeSentenceId = "p1",
        ),
        smilNodes = listOf(
            SmilParNode("a", "1.xhtml", "p1", "audio.mp3", 0, 60_000),
            SmilParNode("b", "2.xhtml", "p2", "audio.mp3", 60_000, 120_000),
        ),
        chapters = chapters,
        speed = 1.25f,
    )

    private fun sessionTest(body: suspend TestScope.(PlaybackSession, FakeAudio, MutableList<SyncCheckpoint>) -> Unit) = runTest {
        val audio = FakeAudio()
        val saved = mutableListOf<SyncCheckpoint>()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, { saved += it }, scope, clock = { testScheduler.currentTime })
        try {
            body(session, audio, saved)
        } finally {
            scope.cancel()
        }
    }

    /** A reader opens the book, loads its audio, starts playing and closes. */
    private fun PlaybackSession.playThenClose(audio: FakeAudio, reader: Reader = Reader()) {
        attach(book, reader)
        markLoaded(reader, book)
        audio.play()
        audio.position = 10_000
        detach(reader, handoff)
    }

    @Test
    fun `closing the reader mid-playback keeps playing and saves the position as it goes`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        assertEquals(10_000L, session.nowPlaying.value?.positionMs)
        assertEquals(1.25f, session.nowPlaying.value?.speed)

        audio.position = 70_000
        advanceTimeBy(PlaybackSession.SAVE_INTERVAL_MS + PlaybackSession.TICK_MS)
        runCurrent()

        assertEquals("Two", session.nowPlaying.value?.chapterTitle)
        val last = saved.last()
        assertEquals(70_000L, last.audioPositionMs)
        assertEquals(1, last.chapterIndex)
        assertEquals("2.xhtml", last.readingCfi)
        assertEquals("p2", last.activeSentenceId)
        assertTrue(last.isDirty)
    }

    @Test
    fun `the mini player pauses, resumes, skips and closes`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)

        session.togglePlayPause()
        assertFalse(audio.playing)
        assertFalse(session.nowPlaying.value!!.isPlaying)
        runCurrent()
        assertEquals(10_000L, saved.last().audioPositionMs) // pausing saves

        session.skipBy(30_000)
        assertEquals(40_000L, audio.position)

        session.togglePlayPause()
        assertTrue(audio.playing)

        session.stop()
        assertTrue(audio.stopped)
        assertNull(session.nowPlaying.value)
    }

    @Test
    fun `B2 notification previous and next step over a chapter with no narration`() = sessionTest { session, audio, _ ->
        val withPicture = BookChapters.build(
            listOf(
                ChapterParagraph("p1", "1.xhtml", "One", 0, 60_000),
                ChapterParagraph("plate", "plate.xhtml", "Plate", 0, 0),
                ChapterParagraph("p2", "2.xhtml", "Two", 60_000, 120_000),
            ),
            timed = true,
        )
        val reader = Reader()
        session.attach(book, reader)
        session.markLoaded(reader, book)
        audio.play()
        audio.position = 10_000
        session.detach(reader, handoff.copy(chapters = withPicture))

        session.skipToNextChapter()
        assertEquals(60_000L, audio.position)
        session.skipToPreviousChapter()
        assertEquals(0L, audio.position)
    }

    @Test
    fun `pausing from the notification shows up in the mini player`() = sessionTest { session, audio, _ ->
        session.playThenClose(audio)
        audio.playing = false
        advanceTimeBy(PlaybackSession.TICK_MS + 1)
        assertFalse(session.nowPlaying.value!!.isPlaying)
    }

    @Test
    fun `reopening right after an outside pause saves the current audiobook track`() = sessionTest { session, audio, saved ->
        val audiobook = book.copy(mediaType = BookMediaType.AUDIO_ONLY)
        val tracks = listOf(
            AudioTrackItem(File("first.mp3"), "first.mp3", 0L, 60_000L),
            AudioTrackItem(File("second.mp3"), "second.mp3", 60_000L, 60_000L),
        )
        val audioHandoff = handoff.copy(
            book = audiobook,
            checkpoint = handoff.checkpoint.copy(readingCfi = "first.mp3", activeSentenceId = "t=10.000"),
            smilNodes = emptyList(),
            chapters = BookChapters.buildFromTracks(tracks),
            audioTracks = tracks,
        )
        session.startFromLibrary(audioHandoff, tracks, startMs = 10_000L)

        audio.position = 72_500L
        audio.pause()
        val resumed = session.attach(audiobook, Reader())

        assertEquals(72_500L, resumed?.positionMs)
        assertEquals(false, resumed?.isPlaying)
        val checkpoint = saved.single()
        assertEquals(72_500L, checkpoint.audioPositionMs)
        assertEquals("second.mp3", checkpoint.readingCfi)
        assertEquals("t=12.500", checkpoint.activeSentenceId)
    }

    @Test
    fun `service teardown after stopping playback cannot save the old starting position`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 72_500L
        audio.pause()
        session.stop()

        assertEquals(72_500L, saved.single().audioPositionMs)
        assertNull(session.snapshotAndStop())
    }

    @Test
    fun `reopening the same book attaches to the live audio, another book stops it`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 15_000

        val live = session.attach(book, Reader())
        assertNotNull(live)
        assertEquals(15_000L, live?.positionMs)
        assertEquals(true, live?.isPlaying)
        assertFalse(audio.stopped)

        session.detach(Reader(), handoff) // a stale reader closing late is ignored
        assertFalse(audio.stopped)

        val other = session.attach(bookB, Reader())
        assertNull(other)
        assertTrue(audio.stopped)
        assertNull(session.nowPlaying.value)
        assertTrue(saved.isEmpty() || saved.last().bookId == "b1")
    }

    @Test
    fun `the same book id on a different account cannot inherit the live position`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 75_000L

        assertNull(session.attach(book.copy(userId = "another-account"), Reader()))

        assertTrue(audio.stopped)
        assertEquals(75_000L, saved.single().audioPositionMs)
        assertEquals("u1", saved.single().userId)
    }

    @Test
    fun `attaching with an unavailable controller clock leaves the position unknown`() = sessionTest { session, audio, _ ->
        val first = Reader()
        session.attach(book, first)
        session.markLoaded(first, book)
        audio.reportsPosition = false

        val live = session.attach(book, Reader())

        assertNotNull(live)
        assertNull(live?.positionMs)
    }

    @Test
    fun `startFromLibrary prepares controller, seeks, plays and starts background tracking`() = sessionTest { session, audio, saved ->
        val trackFile = File("track1.mp3")
        val tracks = listOf(
            org.hello.reader.core.engine.smil.AudioTrackItem(trackFile, "track1.mp3", 0L, 120_000L),
        )

        session.startFromLibrary(handoff, tracks, 45_000L, artworkUri = "content://covers/b1.jpg")

        assertTrue(audio.playing)
        assertEquals(45_000L, audio.position)
        assertEquals(45_000L, session.nowPlaying.value?.positionMs)
        assertEquals("Book", session.nowPlaying.value?.book?.title)

        // Ticker advances and persists
        audio.position = 50_000L
        advanceTimeBy(PlaybackSession.SAVE_INTERVAL_MS + PlaybackSession.TICK_MS)
        runCurrent()

        assertTrue(saved.isNotEmpty())
        assertEquals(50_000L, saved.last().audioPositionMs)
    }

    @Test
    fun `adopting another book saves the replaced background book and applies the new speed`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 20_000
        advanceTimeBy(PlaybackSession.TICK_MS * 2)
        runCurrent()
        saved.clear() // well inside SAVE_INTERVAL_MS, so b1 at 20s hasn't been saved yet

        val bookB = book.copy(id = "b2", title = "Other")
        val handoffB = handoff.copy(
            book = bookB,
            checkpoint = handoff.checkpoint.copy(bookId = "b2", audioPositionMs = 0),
            speed = 1.75f,
        )
        val tracks = listOf(org.hello.reader.core.engine.smil.AudioTrackItem(File("b2.mp3"), "b2.mp3", 0L, 120_000L))
        session.adoptBackgroundPlayback(handoffB, tracks, startMs = 30_000L)
        runCurrent()

        val savedA = saved.single { it.bookId == "b1" }
        assertEquals(20_000L, savedA.audioPositionMs)
        assertEquals(1.75f, audio.lastSpeed)
        assertEquals("b2", session.nowPlaying.value?.book?.id)
    }

    private val bookB = book.copy(id = "b2", title = "Other")
    private val handoffB = handoff.copy(
        book = bookB,
        checkpoint = handoff.checkpoint.copy(bookId = "b2", audioPositionMs = 0),
    )
    private val tracksB = listOf(org.hello.reader.core.engine.smil.AudioTrackItem(File("b2.mp3"), "b2.mp3", 0L, 120_000L))

    /** Book A plays in the background, then is paused there (e.g. from the notification). */
    private suspend fun TestScope.pauseBookAInBackground(session: PlaybackSession, audio: FakeAudio) {
        audio.mediaId = PlaybackSession.mediaIdPrefix("b1") + "0"
        session.playThenClose(audio)
        audio.position = 90_000
        audio.pause()
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()
    }

    @Test
    fun `adopting a book never saves it at the old book's position while the player switches`() = sessionTest { session, audio, saved ->
        pauseBookAInBackground(session, audio)
        saved.clear()

        // Media3 hasn't swapped the items in yet: the player is still on book A, paused at 90s.
        session.adoptBackgroundPlayback(handoffB, tracksB, startMs = 30_000L)
        advanceTimeBy(PlaybackSession.MEDIA_SWITCH_TIMEOUT_MS + PlaybackSession.TICK_MS)
        runCurrent()

        assertTrue(saved.none { it.bookId == "b2" })
        assertEquals("b2", session.nowPlaying.value?.book?.id)
        assertEquals(30_000L, session.nowPlaying.value?.positionMs)
    }

    @Test
    fun `attaching during the media switch preserves the requested position until the correct track arrives`() = sessionTest { session, audio, _ ->
        pauseBookAInBackground(session, audio)
        session.adoptBackgroundPlayback(handoffB, tracksB, startMs = 30_000L)
        val reader = Reader()

        assertEquals(30_000L, session.attach(bookB, reader)?.positionMs)
        assertNull(session.currentPositionMs(reader))

        audio.mediaId = PlaybackSession.mediaIdPrefix("b2") + "0"
        audio.position = 31_000L
        assertEquals(31_000L, session.currentPositionMs(reader))
    }

    @Test
    fun `once the player is on the adopted book its position is followed and saved`() = sessionTest { session, audio, saved ->
        pauseBookAInBackground(session, audio)
        session.adoptBackgroundPlayback(handoffB, tracksB, startMs = 30_000L)
        runCurrent()

        audio.mediaId = PlaybackSession.mediaIdPrefix("b2") + "0"
        audio.position = 31_000
        audio.play()
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()
        assertEquals(31_000L, session.nowPlaying.value?.positionMs)

        audio.pause()
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()
        assertEquals(31_000L, saved.last { it.bookId == "b2" }.audioPositionMs)
    }

    @Test
    fun `a player that never reports the adopted book is followed after the timeout`() = sessionTest { session, audio, _ ->
        session.adoptBackgroundPlayback(handoffB, tracksB, startMs = 30_000L)
        audio.position = 45_000
        advanceTimeBy(PlaybackSession.MEDIA_SWITCH_TIMEOUT_MS + PlaybackSession.TICK_MS)
        runCurrent()
        assertEquals(45_000L, session.nowPlaying.value?.positionMs)
    }

    @Test
    fun `the sleep timer keeps running after the reader closes`() = sessionTest { session, audio, _ ->
        session.playThenClose(audio)
        session.startSleepTimer(minutes = 1)
        advanceTimeBy(61_000)
        runCurrent()
        assertFalse(audio.playing)
        assertEquals(1f, audio.lastVolume) // volume restored after the fade
    }

    @Test
    fun `end-of-chapter sleep asks the open reader to pause`() = sessionTest { session, _, _ ->
        val reader = Reader()
        session.attach(book, reader)
        session.sleepAt(60_000)
        session.publish(reader, org.hello.reader.core.engine.audio.NowPlaying(book, "One", 59_000, 120_000, true, 1f))
        assertFalse(reader.pausedBySession)
        session.publish(reader, org.hello.reader.core.engine.audio.NowPlaying(book, "One", 60_100, 120_000, true, 1f))
        assertTrue(reader.pausedBySession)
        assertNull(session.sleepAtMs.value)
    }

    @Test
    fun `persistAndStop saves the background position and stops playback`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 75_000
        session.persistAndStop()
        assertTrue(audio.stopped)
        assertNull(session.nowPlaying.value)
        val last = saved.last()
        assertEquals(75_000L, last.audioPositionMs)
        assertEquals(1, last.chapterIndex)
        assertEquals("p2", last.activeSentenceId)
    }

    @Test
    fun `persistAndStop saves position using lastHandoffTemplate when playback was paused before app close`() = sessionTest { session, audio, saved ->
        val reader = Reader()
        session.attach(book, reader)
        session.markLoaded(reader, book)
        audio.playing = false
        audio.position = 85_000
        session.detach(reader, handoff)
        session.persistAndStop()
        assertTrue(audio.stopped)
        val last = saved.last()
        assertEquals(85_000L, last.audioPositionMs)
        assertEquals(1, last.chapterIndex)
        assertEquals("p2", last.activeSentenceId)
    }

    @Test
    fun `reader-started session with track media IDs is not treated as a switched background book`() = sessionTest { session, audio, saved ->
        val reader = Reader()
        session.attach(book, reader)
        val tracks = listOf(org.hello.reader.core.engine.smil.AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        audio.prepareTracks(tracks, book.title, "A", null, 10_000L, 1.25f, bookId = "b1")
        assertEquals("${PlaybackSession.mediaIdPrefix("b1")}0", audio.mediaId)
        session.markLoaded(reader, book)
        audio.play()
        audio.position = 25_000L

        // Reader closes mid-playback; session enters background without awaiting media switch
        session.detach(reader, handoff)
        assertEquals(25_000L, session.nowPlaying.value?.positionMs)

        // Position changes and pause immediately persist without waiting for MEDIA_SWITCH_TIMEOUT_MS
        audio.position = 72_000L
        audio.pause()
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()

        assertEquals(72_000L, session.nowPlaying.value?.positionMs)
        assertEquals(72_000L, saved.last { it.bookId == "b1" }.audioPositionMs)
    }

    @Test
    fun `snapshotAndStop captures position before player release when service is destroyed while paused`() = sessionTest { session, audio, saved ->
        session.playThenClose(audio)
        audio.position = 88_000L
        audio.pause()
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()
        saved.clear()

        // Advance position while paused (e.g. seek before service destroy), snapshot before player release
        audio.position = 95_000L
        val snapshot = session.snapshotAndStop()
        assertNotNull(snapshot)
        assertEquals(95_000L, snapshot!!.audioPositionMs)
        assertEquals(1, snapshot.chapterIndex)
        assertEquals("p2", snapshot.activeSentenceId)

        // Simulate player.release() zeroing position after snapshot, then persist on application scope
        audio.position = 0L
        session.persistCheckpoint(snapshot)
        assertEquals(95_000L, saved.single().audioPositionMs)
    }

    @Test
    fun `detach while paused keeps nowPlaying loaded and active for mini player`() = sessionTest { session, audio, saved ->
        val reader = Reader()
        session.attach(book, reader)
        session.markLoaded(reader, book)
        audio.playing = false
        audio.position = 45_000L
        session.detach(reader, handoff)

        val playing = session.nowPlaying.value
        assertNotNull(playing)
        assertEquals("b1", playing?.book?.id)
        assertFalse(playing!!.isPlaying)
        assertEquals(45_000L, playing.positionMs)

        // togglePlayPause starts playback
        session.togglePlayPause()
        assertTrue(audio.playing)
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()
        assertTrue(session.nowPlaying.value!!.isPlaying)

        // skipBy moves position
        session.skipBy(30_000L)
        assertEquals(75_000L, audio.position)

        // stop clears nowPlaying and stops controller
        session.stop()
        assertNull(session.nowPlaying.value)
        assertTrue(audio.stopped)
    }

    private class PendingConnectFakeAudio : AudioPlaybackController {
        var failNextConnect = false
        var nextConnectGate: CompletableDeferred<Boolean>? = null
        var connected = false
        var playing = false
        var position = 0L
        var mediaId: String? = null
        var lastSpeed: Float? = null
        private var pendingSetup: (() -> Unit)? = null
        private var pendingSeekMs: Long? = null
        private var pendingPlay = false

        override var hasLoadedMedia = false
            private set

        override fun prepareFile(audioFile: File, title: String, artist: String?, artworkUri: String?, initialPositionMs: Long, playbackSpeed: Float) = Unit

        override fun prepareTracks(
            tracks: List<AudioTrackItem>,
            title: String,
            artist: String?,
            artworkUri: String?,
            initialPositionMs: Long,
            playbackSpeed: Float,
            bookId: String?,
        ) {
            hasLoadedMedia = tracks.isNotEmpty()
            pendingSeekMs = null
            val setup: () -> Unit = {
                lastSpeed = playbackSpeed
                position = initialPositionMs
                if (!bookId.isNullOrBlank()) {
                    mediaId = "${PlaybackSession.mediaIdPrefix(bookId)}0"
                }
            }
            if (connected) setup() else pendingSetup = setup
        }

        override fun play() {
            if (!hasLoadedMedia) return
            if (connected) playing = true else pendingPlay = true
        }

        override fun pause() {
            pendingPlay = false
            if (connected) playing = false
        }

        override fun seekTo(positionMs: Long) {
            if (!hasLoadedMedia) return
            if (connected) position = positionMs else pendingSeekMs = positionMs
        }

        override fun setSpeed(speed: Float) { lastSpeed = speed }
        override fun setVolume(volume: Float) = Unit
        override fun currentPositionMs(): Long? = if (connected && hasLoadedMedia) position else null
        override fun currentMediaId(): String? = if (connected) mediaId else null
        override fun isPlaybackRequested(): Boolean? = if (!hasLoadedMedia) null else if (connected) playing else if (pendingPlay) true else null

        private fun completeConnect() {
            connected = true
            pendingSetup?.invoke()
            pendingSetup = null
            pendingSeekMs?.let {
                position = it
                pendingSeekMs = null
            }
            if (pendingPlay) {
                pendingPlay = false
                playing = true
            }
        }

        fun deliverLateConnectionCallback() {
            completeConnect()
        }

        private fun failConnect() {
            connected = false
            hasLoadedMedia = false
            pendingSetup = null
            pendingSeekMs = null
            pendingPlay = false
        }

        override suspend fun awaitReady(timeoutMs: Long): Boolean {
            if (connected) return true
            val gate = nextConnectGate
            if (gate != null) {
                val ok = withTimeoutOrNull(timeoutMs) { gate.await() }
                if (ok == true) {
                    completeConnect()
                    return true
                }
                if (ok == false) failConnect()
                return false
            }
            if (failNextConnect) {
                failConnect()
                return false
            }
            completeConnect()
            return true
        }

        override fun stop() {
            playing = false
            hasLoadedMedia = false
            pendingSetup = null
            pendingSeekMs = null
            pendingPlay = false
        }

        override fun release() {
            stop()
            connected = false
        }
    }

    @Test
    fun `snapshotAndStop captures open reader handoff while keeping open reader attached`() = sessionTest { session, audio, _ ->
        val reader = Reader()
        reader.handoff = handoff
        session.attach(book, reader)
        session.markLoaded(reader, book)
        audio.position = 72_000L

        val snapshot = session.snapshotAndStop()
        assertNotNull(snapshot)
        assertEquals(72_000L, snapshot!!.audioPositionMs)
        assertTrue(reader.pausedBySession)
        // S1: controller media was stopped so widget Play must not delegate to empty media,
        // while the open reader remains attached for subsequent publish/detach calls.
        assertFalse(session.hasActivePlayback())
        assertNull(session.currentPositionMs(reader))
        assertNull(session.snapshotAndStop())

        // S1: Open reader remains attached and can still publish updates and detach cleanly.
        val update = org.hello.reader.core.engine.audio.NowPlaying(book, "Two", 72_000, 120_000, false, 1f)
        session.publish(reader, update)
        assertEquals(update, session.nowPlaying.value)
        session.detach(reader, handoff)
        assertFalse(session.hasActivePlayback())
    }

    @Test
    fun `skipBy backward with zero or stale totalDurationMs never clamps past current position`() = sessionTest { session, audio, _ ->
        val zeroTotalHandoff = handoff.copy(
            checkpoint = handoff.checkpoint.copy(audioPositionMs = 95_000L, totalDurationMs = 0L),
        )
        val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        session.startFromLibrary(zeroTotalHandoff, tracks, startMs = 95_000L)
        audio.position = 95_000L
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()

        session.skipBy(-15_000L)
        assertEquals(80_000L, audio.position)
        assertEquals(80_000L, session.nowPlaying.value?.positionMs)
    }

    @Test
    fun `skipBy backward with stale positive totalDurationMs smaller than live position does not clamp down`() = sessionTest { session, audio, _ ->
        val stalePositiveTotalHandoff = handoff.copy(
            checkpoint = handoff.checkpoint.copy(audioPositionMs = 55_000L, totalDurationMs = 60_000L),
        )
        val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        session.startFromLibrary(stalePositiveTotalHandoff, tracks, startMs = 55_000L)
        audio.position = 95_000L
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()

        session.skipBy(-15_000L)
        assertEquals(80_000L, audio.position)
        assertEquals(80_000L, session.nowPlaying.value?.positionMs)
    }

    @Test
    fun `skipBy forward with unknown totalDurationMs is not clamped to current position`() = sessionTest { session, audio, _ ->
        val zeroTotalHandoff = handoff.copy(
            checkpoint = handoff.checkpoint.copy(audioPositionMs = 50_000L, totalDurationMs = 0L),
        )
        val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        session.startFromLibrary(zeroTotalHandoff, tracks, startMs = 50_000L)
        audio.position = 50_000L
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()

        session.skipBy(30_000L)
        assertEquals(80_000L, audio.position)
        assertEquals(80_000L, session.nowPlaying.value?.positionMs)
    }

    @Test
    fun `skipBy samples live player position instead of stale background tick position`() = sessionTest { session, audio, _ ->
        val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        session.startFromLibrary(handoff, tracks, startMs = 50_000L)
        audio.position = 50_000L
        advanceTimeBy(PlaybackSession.TICK_MS)
        runCurrent()

        // Player advances before the next tick runs; skipBy must offset from live 62s, not stale 50s.
        audio.position = 62_000L
        session.skipBy(-15_000L)
        assertEquals(47_000L, audio.position)
    }

    @Test
    fun `startFromLibraryAndAwait awaits controller readiness`() = sessionTest { session, audio, _ ->
        val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
        val ready = session.startFromLibraryAndAwait(handoff, tracks, startMs = 30_000L)
        assertTrue(ready)
        assertTrue(audio.playing)
        assertEquals(30_000L, audio.position)
    }

    @Test
    fun `startFromLibraryAndAwait cleans up on failed connection so widget retry succeeds`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            audio.failNextConnect = true

            val firstReady = session.startFromLibraryAndAwait(handoff, tracks, startMs = 30_000L)
            assertFalse(firstReady)
            assertFalse(session.hasActivePlayback())
            assertNull(session.nowPlaying.value)
            assertFalse(audio.hasLoadedMedia)
            assertFalse(audio.playing)

            // Retry once service connection recovers: starts cleanly and plays at checkpoint.
            audio.failNextConnect = false
            val retryReady = session.startFromLibraryAndAwait(handoff, tracks, startMs = 30_000L)
            assertTrue(retryReady)
            assertTrue(session.hasActivePlayback())
            assertTrue(audio.playing)
            assertEquals(30_000L, audio.position)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `startFromLibraryAndAwait waits for delayed connection and plays when ready`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            val connectGate = CompletableDeferred<Boolean>()
            audio.nextConnectGate = connectGate

            val attempt = async {
                session.startFromLibraryAndAwait(handoff, tracks, startMs = 42_000L, timeoutMs = 5_000L)
            }
            runCurrent()
            assertFalse(attempt.isCompleted)
            assertFalse(audio.playing)

            connectGate.complete(true)
            assertTrue(attempt.await())
            assertTrue(audio.playing)
            assertEquals(42_000L, audio.position)
            assertTrue(session.hasActivePlayback())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `startFromLibraryAndAwait timeout cancels pending start so late connect cannot play and retry succeeds`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            val slowGate = CompletableDeferred<Boolean>()
            audio.nextConnectGate = slowGate

            val timedOutAttempt = async {
                session.startFromLibraryAndAwait(handoff, tracks, startMs = 42_000L, timeoutMs = 1_000L)
            }
            advanceTimeBy(1_001L)
            runCurrent()
            assertFalse(timedOutAttempt.await())
            assertFalse(session.hasActivePlayback())
            assertFalse(audio.hasLoadedMedia)
            assertFalse(audio.playing)

            // Late completion of the timed-out connection must not trigger playback unexpectedly.
            slowGate.complete(true)
            audio.deliverLateConnectionCallback()
            runCurrent()
            assertFalse(audio.playing)
            assertFalse(session.hasActivePlayback())

            // A subsequent widget retry starts and plays normally.
            audio.connected = false
            audio.nextConnectGate = null
            val retryReady = session.startFromLibraryAndAwait(handoff, tracks, startMs = 42_000L)
            assertTrue(retryReady)
            assertTrue(audio.playing)
            assertEquals(42_000L, audio.position)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `widget start during suspended persistAndStop checkpoint write is not killed by cleanup`() = runTest {
        val audio = PendingConnectFakeAudio()
        val saved = mutableListOf<SyncCheckpoint>()
        val writeGate = CompletableDeferred<Unit>()
        var blockFirstWrite = true
        val scope = TestScope(testScheduler)
        val session = PlaybackSession(
            controllerFactory = { audio },
            saveCheckpoint = { cp ->
                if (blockFirstWrite && cp.bookId == "b1") {
                    blockFirstWrite = false
                    writeGate.await()
                }
                saved += cp
            },
            scope = scope,
            clock = { testScheduler.currentTime },
        )
        try {
            val tracksA = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            assertTrue(session.startFromLibraryAndAwait(handoff, tracksA, startMs = 10_000L))
            audio.position = 75_000L
            advanceTimeBy(PlaybackSession.TICK_MS)
            runCurrent()

            val shutdownGen = session.currentGeneration()
            var beforePersistPaused = false
            var postPersistKilledService = false
            val shutdown = async {
                session.persistAndStop(
                    expectedGeneration = shutdownGen,
                    onBeforePersist = {
                        beforePersistPaused = true
                        audio.pause()
                    },
                    onStillCurrentAfterPersist = {
                        postPersistKilledService = true
                        audio.pause()
                        audio.stop()
                    },
                )
            }
            runCurrent()
            assertTrue(beforePersistPaused)
            assertFalse(shutdown.isCompleted)

            // Widget Play arrives while persistAndStop is suspended writing b1's checkpoint.
            assertTrue(session.startFromLibraryAndAwait(handoffB, tracksB, startMs = 20_000L))
            assertTrue(audio.playing)
            assertEquals("b2", session.nowPlaying.value?.book?.id)

            // Old checkpoint write completes; task-removal cleanup must NOT kill b2 playback.
            writeGate.complete(Unit)
            assertFalse(shutdown.await())
            assertFalse(postPersistKilledService)
            assertTrue(audio.playing)
            assertTrue(session.hasActivePlayback())
            assertEquals("b2", session.nowPlaying.value?.book?.id)
            assertTrue(saved.any { it.bookId == "b1" && it.audioPositionMs == 75_000L })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `persistAndStop invokes post-persist shutdown when no newer playback started`() = runTest {
        val audio = PendingConnectFakeAudio()
        val writeGate = CompletableDeferred<Unit>()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession(
            controllerFactory = { audio },
            saveCheckpoint = { writeGate.await() },
            scope = scope,
            clock = { testScheduler.currentTime },
        )
        try {
            val tracksA = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            assertTrue(session.startFromLibraryAndAwait(handoff, tracksA, startMs = 10_000L))

            val shutdownGen = session.currentGeneration()
            var postPersistKilledService = false
            val shutdown = async {
                session.persistAndStop(
                    expectedGeneration = shutdownGen,
                    onStillCurrentAfterPersist = {
                        postPersistKilledService = true
                        audio.pause()
                        audio.stop()
                    },
                )
            }
            runCurrent()
            assertFalse(shutdown.isCompleted)

            writeGate.complete(Unit)
            assertTrue(shutdown.await())
            assertTrue(postPersistKilledService)
            assertFalse(audio.playing)
            assertFalse(session.hasActivePlayback())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `widget falls back to startFromLibrary after snapshotAndStop clears media while reader is still open`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            var toggleCalls = 0
            val reader = object : PlaybackOwner {
                var paused = false
                override fun pauseFromSession() { paused = true }
                override fun togglePlayPause() {
                    toggleCalls++
                    audio.play()
                }
                override fun currentHandoff(): BackgroundHandoff = handoff
            }
            val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            session.attach(book, reader)
            audio.prepareTracks(tracks, book.title, "A", null, 72_000L, 1f, book.id)
            assertTrue(session.awaitControllerReadyForTest())
            session.markLoaded(reader, book)

            // Service onDestroy calls snapshotAndStop() before reader onCleared/detach runs.
            val snapshot = session.snapshotAndStop()
            assertEquals(72_000L, snapshot?.audioPositionMs)
            assertTrue(reader.paused)
            assertFalse(audio.hasLoadedMedia)

            // Widget Play arrives before detach: hasActivePlayback() must be false so widget
            // falls back to startFromLibraryAndAwait instead of no-op'ing via reader.togglePlayPause().
            assertFalse(session.hasActivePlayback())
            assertEquals(0, toggleCalls)
            assertTrue(session.startFromLibraryAndAwait(handoff, tracks, startMs = 72_000L))
            assertTrue(audio.playing)
            assertEquals(72_000L, audio.position)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `widget toggles open paused reader when reader media is still loaded`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            var toggleCalls = 0
            val reader = object : PlaybackOwner {
                override fun pauseFromSession() = Unit
                override fun togglePlayPause() {
                    toggleCalls++
                    audio.play()
                }
                override fun currentHandoff(): BackgroundHandoff = handoff
            }
            val tracks = listOf(AudioTrackItem(File("b1.mp3"), "b1.mp3", 0L, 120_000L))
            session.attach(book, reader)
            audio.prepareTracks(tracks, book.title, "A", null, 30_000L, 1f, book.id)
            assertTrue(session.awaitControllerReadyForTest())
            session.markLoaded(reader, book)
            audio.pause()

            assertTrue(session.hasActivePlayback())
            session.togglePlayPause()
            assertEquals(1, toggleCalls)
            assertTrue(audio.playing)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `hasActivePlayback is false when open reader has no loaded audio media`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            val ebook = book.copy(id = "ebook-1", mediaType = BookMediaType.EBOOK_ONLY)
            val reader = Reader()
            session.attach(ebook, reader)

            assertFalse(audio.hasLoadedMedia)
            assertFalse(session.hasActivePlayback())

            // Even if markLoaded were set without controller media loaded, widget must fall back.
            session.markLoaded(reader, ebook)
            assertFalse(session.hasActivePlayback())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `hasActivePlayback is true when attached owner publishes NowPlaying and clears on snapshotAndStop`() = runTest {
        val audio = PendingConnectFakeAudio()
        val scope = TestScope(testScheduler)
        val session = PlaybackSession({ audio }, {}, scope, clock = { testScheduler.currentTime })
        try {
            var skipDelta: Long? = null
            val reader = object : PlaybackOwner {
                override fun pauseFromSession() = Unit
                override fun skipBy(deltaMs: Long) { skipDelta = deltaMs }
            }
            session.attach(book, reader)
            session.publish(reader, org.hello.reader.core.engine.audio.NowPlaying(book, "Chapter 1", 45_000L, 180_000L, false, 1f))

            assertTrue(session.hasActivePlayback())
            session.skipBy(-15_000L)
            assertEquals(-15_000L, skipDelta)

            session.publish(reader, null)
            assertFalse(session.hasActivePlayback())
        } finally {
            scope.cancel()
        }
    }

    private suspend fun PlaybackSession.awaitControllerReadyForTest(): Boolean = controller.awaitReady(5_000L)
}

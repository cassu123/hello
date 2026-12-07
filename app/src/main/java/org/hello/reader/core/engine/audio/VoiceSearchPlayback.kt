package org.hello.reader.core.engine.audio

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.hello.reader.app.AppContainer
import org.hello.reader.core.model.Book

/**
 * Turns a voice search ("Okay Google, play <book> on Hello") into a book of the active library.
 * Shared by [NarrationPlayerService] (Media3 search and play-from-search) and the in-app
 * `MEDIA_PLAY_FROM_SEARCH` fallback in [org.hello.reader.app.MainActivity].
 */
object VoiceSearchPlayback {

    /** Ranked matches are tried in order until one can play (e.g. it's downloaded). */
    const val MAX_PLAY_ATTEMPTS = 3

    // MediaStore.EXTRA_MEDIA_TITLE / EXTRA_MEDIA_ARTIST. Assistant's structured hints.
    private const val EXTRA_MEDIA_TITLE = "android.intent.extra.title"
    private const val EXTRA_MEDIA_ARTIST = "android.intent.extra.artist"

    /**
     * Builds a [VoiceQuery] from the raw query and extras another app sent. A malformed extras
     * bundle (it can hold classes this app can't unparcel) is ignored, not trusted or rethrown.
     */
    fun queryFrom(rawQuery: String?, extras: Bundle?): VoiceQuery {
        val title = runCatching { extras?.getString(EXTRA_MEDIA_TITLE) }.getOrNull()
        val author = runCatching { extras?.getString(EXTRA_MEDIA_ARTIST) }.getOrNull()
        return VoiceSearch.query(rawQuery, title, author)
    }

    /**
     * Finds the active library's books that match [query], best first. Only the signed-in
     * profile's books and imported local books are searched. If the profile changes while the
     * books are read, nothing is returned.
     */
    suspend fun search(container: AppContainer, query: VoiceQuery): List<Book> = withContext(Dispatchers.IO) {
        val profileBefore = container.vault.activeProfile.value
        val repository = container.bookRepository
        val continueReading = repository.observeContinueReading().first()
        val library = repository.observeLibrary().first()
        val profileAfter = container.vault.activeProfile.value
        if (profileBefore?.id != profileAfter?.id || profileBefore?.userId != profileAfter?.userId) {
            return@withContext emptyList()
        }
        val candidates = VoiceSearch.candidates(
            continueReading = continueReading,
            library = library,
            activeServerId = profileAfter?.id,
            activeUserId = profileAfter?.userId,
        )
        VoiceSearch.rank(query, candidates, continueReading.mapTo(HashSet(), VoiceSearch::key))
    }

    /**
     * Prepares playback of the best match that can play now, or null if none can. Up to
     * [MAX_PLAY_ATTEMPTS] matches are tried, so a book that isn't downloaded doesn't block one
     * that is.
     */
    suspend fun preparePlayback(
        context: Context,
        container: AppContainer,
        query: VoiceQuery,
        callingPackage: String?,
    ): PreparedLibraryPlayback? = prepareFirstPlayable(context, container, search(container, query), callingPackage)

    /**
     * In-app `MEDIA_PLAY_FROM_SEARCH`: plays the best match in the background (the mini player
     * shows it). If that book is already loaded, it just resumes instead of reloading from the
     * last saved position. Returns false when nothing matching can play.
     */
    suspend fun playInApp(context: Context, container: AppContainer, query: VoiceQuery): Boolean {
        val matches = search(container, query)
        val best = matches.firstOrNull() ?: return false
        val playbackSession = container.playbackSession
        val resumed = withContext(Dispatchers.Main) {
            val current = playbackSession.nowPlaying.value
            if (playbackSession.hasActivePlayback() && current != null &&
                current.book.id == best.id && current.book.serverId == best.serverId
            ) {
                if (!current.isPlaying) playbackSession.togglePlayPause()
                true
            } else {
                false
            }
        }
        if (resumed) return true
        val prepared = prepareFirstPlayable(context, container, matches, callingPackage = null) ?: return false
        withContext(Dispatchers.Main) {
            playbackSession.startFromLibrary(
                handoff = prepared.handoff,
                tracks = prepared.tracks,
                startMs = prepared.startMs,
                artworkUri = prepared.coverUri?.toString(),
            )
        }
        return true
    }

    private suspend fun prepareFirstPlayable(
        context: Context,
        container: AppContainer,
        matches: List<Book>,
        callingPackage: String?,
    ): PreparedLibraryPlayback? {
        for (book in matches.take(MAX_PLAY_ATTEMPTS)) {
            val prepared = LibraryPlaybackStarter.preparePlayback(
                context = context,
                container = container,
                bookId = book.id,
                callingPackage = callingPackage,
            )
            if (prepared != null) return prepared
        }
        return null
    }
}

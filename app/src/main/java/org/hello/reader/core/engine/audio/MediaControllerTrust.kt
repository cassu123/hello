package org.hello.reader.core.engine.audio

/**
 * SU6 trust tiers for media controllers (pure, JVM-testable).
 *
 * Trusted = this app, the system media notification, Android Auto / Automotive (Media3's own
 * detection, not hard-coded package names), or a controller the platform marks trusted
 * (system/privileged apps such as Bluetooth, which hold MEDIA_CONTENT_CONTROL).
 * Everyone else is untrusted: transport controls only, no library browsing or cover grants.
 */
object MediaControllerTrust {
    fun isTrusted(
        ownPackage: String,
        controllerPackage: String,
        isMediaNotification: Boolean,
        isAutomotive: Boolean,
        isAutoCompanion: Boolean,
        isSystemTrusted: Boolean,
    ): Boolean = controllerPackage == ownPackage || isMediaNotification || isAutomotive || isAutoCompanion || isSystemTrusted

    /** What a controller's setMediaItems request asks for, after the trust check. */
    sealed interface MediaRequest {
        /** Play-from-search: the item has an empty media id and a search query. */
        data class Search(val query: String) : MediaRequest

        /** A library book, by the id after [MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX]. */
        data class Book(val bookId: String) : MediaRequest

        /** Search or a library book from an untrusted controller. */
        data object Refused : MediaRequest

        /** Anything else: the items are handed to the player unchanged. */
        data object PassThrough : MediaRequest
    }

    /**
     * Routes a setMediaItems request. Choosing what plays (a search or a library book) needs a
     * trusted controller; without this, any app that knew or guessed a book id could start it,
     * though it can't browse the library to find one. [mediaId]/[searchQuery] are the start item's.
     */
    fun classify(mediaId: String?, searchQuery: String?, trusted: Boolean): MediaRequest {
        val request = when {
            mediaId == null -> return MediaRequest.PassThrough
            mediaId.isEmpty() && searchQuery != null -> MediaRequest.Search(searchQuery)
            mediaId.startsWith(MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX) ->
                MediaRequest.Book(mediaId.removePrefix(MediaLibraryTreeBuilder.MEDIA_ID_BOOK_PREFIX))
            else -> return MediaRequest.PassThrough
        }
        return if (trusted) request else MediaRequest.Refused
    }
}

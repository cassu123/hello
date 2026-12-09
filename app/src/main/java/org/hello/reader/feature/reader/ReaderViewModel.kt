package org.hello.reader.feature.reader

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import org.hello.reader.app.HelloApplication
import org.hello.reader.core.data.AnnotationRepository
import org.hello.reader.core.data.BookRepository
import org.hello.reader.core.data.ReaderPreferencesRepository
import org.hello.reader.core.engine.BookContentLoader
import org.hello.reader.core.engine.LoadedBookContent
import org.hello.reader.core.engine.audio.AudioPlaybackController
import org.hello.reader.core.engine.audio.BackgroundHandoff
import org.hello.reader.core.engine.audio.NowPlaying
import org.hello.reader.core.engine.audio.PlaybackOwner
import org.hello.reader.core.engine.audio.PlaybackSession
import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.reader.ReaderStateMachine
import org.hello.reader.core.engine.reader.SyncedPlaybackState
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.BookChapter
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.NarrationAnchors
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.model.AnnotationType
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookAnnotation
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.HighlightColor
import org.hello.reader.core.model.LocalLibrary
import org.hello.reader.core.model.PreferredReaderMode
import org.hello.reader.core.model.ReadingStatusItem
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.model.isLocal
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.SyncConflict
import org.hello.reader.core.network.DictionaryEntry
import org.hello.reader.core.network.DictionaryResult
import org.hello.reader.core.security.SecurityVault
import org.hello.reader.core.util.NaturalFileOrder
import org.hello.reader.core.util.ReaderPerfTracker
import org.hello.reader.feature.library.DownloadScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.combine

data class ReaderScrollTarget(
    val elementId: String,
    val pauseAutoFollow: Boolean = false,
    val narrationProgress: Float = 0f,
)

data class NarrationTarget(val elementId: String, val progress: Float)

data class ReaderSentenceItem(
    val elementId: String,
    val textHref: String,
    val text: String,
    val clipBeginMs: Long,
    val clipEndMs: Long,
    val isChapterStart: Boolean = false,
    val chapterTitle: String? = null,
    val rawHtmlId: String? = null,
    val imagePath: String? = null,
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val isFullPageImage: Boolean = false,
    val imageAlt: String? = null,
    val footnoteText: String? = null,
    val footnoteLabel: String? = null,
    /** Other ids highlights, bookmarks and positions for this paragraph may have been saved under. */
    val aliases: List<String> = emptyList(),
    /** What 1.6 showed here, by saved id, where the text has changed since. */
    val savedTexts: Map<String, String> = emptyMap(),
    /** The [aliases] that were footnotes, now opened by this paragraph's note button. */
    val noteIds: List<String> = emptyList(),
) {
    val hasImage: Boolean get() = !imagePath.isNullOrBlank()
    val hasContent: Boolean get() = text.isNotBlank() || hasImage

    /** A picture with no words may take the whole page; with words, they have to be shown too. */
    val fillsPage: Boolean get() = isFullPageImage && hasImage && text.isBlank()
}

/** UI state for an open EPUB 3 footnote / endnote bottom sheet. */
data class FootnoteUiState(
    val label: String,
    val text: String,
)

sealed interface DictionaryUiState {
    val word: String

    data class Loading(override val word: String) : DictionaryUiState
    data class Loaded(override val word: String, val entry: DictionaryEntry) : DictionaryUiState
    data class NotFound(override val word: String) : DictionaryUiState
    data class Failed(override val word: String, val message: String) : DictionaryUiState
}

data class ResumedAudioNotice(
    val chapterTitle: String?,
    val chapterIndex: Int,
    val positionMs: Long,
)

class ReaderViewModel(
    private val bookId: String,
    private val bookRepository: BookRepository,
    private val preferencesRepository: ReaderPreferencesRepository,
    private val vault: SecurityVault,
    private val annotationRepository: AnnotationRepository,
    /** Free Dictionary lookup; a function so tests don't hit the network. */
    private val lookupWord: suspend (String) -> DictionaryResult,
    /** App-wide playback, so narration can carry on after the reader closes. */
    private val playback: PlaybackSession,
    private val stateMachine: ReaderStateMachine = ReaderStateMachine(),
    /**
     * Outlives this ViewModel: the final checkpoint is written from [onCleared],
     * after [viewModelScope] has already been cancelled.
     */
    private val persistenceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val downloadScheduler: DownloadScheduler? = null,
    private val cacheDir: File? = null,
    private val resolveArtwork: (suspend (bookId: String, coverUrl: String?, timeoutMs: Long) -> Uri?)? = null,
    private val resolveLocalArtwork: ((bookId: String, coverUrl: String?) -> Uri?)? = null,
    /** Explicit Read/Listen choice on route entry; null resolves from the book's remembered mode. */
    private val initialAudioOnlyView: Boolean? = null,
    /** Monotonic, for timing page turns. */
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : ViewModel() {

    /**
     * The user's chosen speed. [ReaderStateMachine] rebuilds its synced state on
     * some transitions (tap-to-speak, enabling narration) at the default speed,
     * so it is re-applied after each of them.
     */
    private var preferredSpeed: Float = ReaderStateMachine.DEFAULT_SPEED

    private val audioController: AudioPlaybackController get() = playback.controller

    private val owner = object : PlaybackOwner {
        override fun pauseFromSession() = pause()
        override fun togglePlayPause() = this@ReaderViewModel.togglePlayPause()
        override fun previousChapter() = this@ReaderViewModel.previousChapter()
        override fun nextChapter() = this@ReaderViewModel.nextChapter()
        override fun skipBy(deltaMs: Long) = this@ReaderViewModel.skipByMs(deltaMs)
        override fun currentHandoff(): BackgroundHandoff? {
            val book = currentBook() ?: return null
            val mode = stateMachine.state.value
            if (mode !is ReaderMode.ReadaloudSynced && mode !is ReaderMode.ListeningOnly) return null
            syncLiveAudioPositionToStateMachine()
            val checkpoint = currentCheckpoint() ?: return null
            return BackgroundHandoff(book, checkpoint, loadedSmilNodes, _chapters.value, preferredSpeed, loadedAudioTracks)
        }
    }

    val readerMode: StateFlow<ReaderMode> = stateMachine.state

    val settings: StateFlow<ReaderSettings> = preferencesRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderSettings())

    private val _sentences = MutableStateFlow<List<ReaderSentenceItem>>(emptyList())
    val sentences: StateFlow<List<ReaderSentenceItem>> = _sentences.asStateFlow()

    private val _pageProgressionDirection = MutableStateFlow("ltr")
    val pageProgressionDirection: StateFlow<String> = _pageProgressionDirection.asStateFlow()

    private val _isFixedLayoutOrComic = MutableStateFlow(false)
    val isFixedLayoutOrComic: StateFlow<Boolean> = _isFixedLayoutOrComic.asStateFlow()

    private val _chapters = MutableStateFlow(BookChapters.EMPTY)

    /** Table of contents, with narration timing when the book's audio lines up with it. */
    val chapters: StateFlow<BookChapters> = _chapters.asStateFlow()

    /** Word counts behind the reader's percent and time-left line. */
    internal val textIndex: StateFlow<TextPositionIndex?> = combine(_sentences, _chapters) { sentences, chapters ->
        if (sentences.isEmpty()) null else TextPositionIndex(sentences, chapters)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Silent reading speed for the time-left estimates, learned as the user reads. */
    val readingWordsPerMinute: StateFlow<Float> = preferencesRepository.readingWordsPerMinute
        .map { saved ->
            (saved ?: ReadingSpeedTracker.DEFAULT_WPM).coerceIn(ReadingSpeedTracker.MIN_WPM, ReadingSpeedTracker.MAX_WPM)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadingSpeedTracker.DEFAULT_WPM)

    private val speedTracker = ReadingSpeedTracker(nowMs)

    /** Call when reading is interrupted or resumes, so the break isn't counted as reading time. */
    fun restartReadingClock() = speedTracker.restartClock()

    private val _readingAnchor = MutableStateFlow<String?>(null)
    private var lastVisibleElementId: String? = null

    /**
     * Paragraph the text should show while reading silently: the saved position on open and where
     * narration stopped. Scrolling doesn't change it, so the text never chases its own position.
     */
    val readingAnchor: StateFlow<String?> = _readingAnchor.asStateFlow()

    private val _resumedElementId = MutableStateFlow<String?>(null)

    /** The element ID of the remote resumed sentence/paragraph for a transient "where you left off" highlight. */
    val resumedElementId: StateFlow<String?> = _resumedElementId.asStateFlow()

    private val _resumedAudioNotice = MutableStateFlow<ResumedAudioNotice?>(null)

    /** Transient toast/notice for audiobook-only remote resume. */
    val resumedAudioNotice: StateFlow<ResumedAudioNotice?> = _resumedAudioNotice.asStateFlow()

    private val _isFollowingNarration = MutableStateFlow(true)

    /**
     * True while the reader viewport automatically turns pages to follow the active audio narration.
     * Set to false when the user turns a page or scrolls away while audio is playing, keeping that
     * page fixed while audio continues out of view.
     */
    val isFollowingNarration: StateFlow<Boolean> = _isFollowingNarration.asStateFlow()

    fun setFollowingNarration(following: Boolean) {
        _isFollowingNarration.value = following
    }

    fun clearResumeHighlight() {
        _resumedElementId.value = null
        _resumedAudioNotice.value = null
    }

    val sleepTimerRemainingMs: StateFlow<Long?> = playback.sleepTimerRemainingMs

    /** True while "end of chapter" is set on the sleep timer. */
    val sleepAtChapterEnd: StateFlow<Boolean> = playback.sleepAtMs
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val activeConflict: StateFlow<SyncConflict?> = bookRepository.observePositionConflict(bookId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _shouldOpenAudioOnlyView = MutableStateFlow(initialAudioOnlyView == true)
    val shouldOpenAudioOnlyView: StateFlow<Boolean> = _shouldOpenAudioOnlyView.asStateFlow()

    /** Highlights and bookmarks for this book, for painting the text and the annotations sheet. */
    val annotations: StateFlow<List<BookAnnotation>> = combine(
        annotationRepository.observeAnnotations(bookId),
        _sentences.map { if (it.isEmpty()) null else AnnotationAnchors(it) },
    ) { saved, anchors -> if (anchors == null) saved else saved.map(anchors::place) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _selection = MutableStateFlow<ReaderSelection?>(null)
    val selection: StateFlow<ReaderSelection?> = _selection.asStateFlow()

    private val _dictionary = MutableStateFlow<DictionaryUiState?>(null)
    val dictionary: StateFlow<DictionaryUiState?> = _dictionary.asStateFlow()
    private var lookupJob: Job? = null

    private val _activeFootnote = MutableStateFlow<FootnoteUiState?>(null)
    val activeFootnote: StateFlow<FootnoteUiState?> = _activeFootnote.asStateFlow()

    /** Opens the EPUB 3 footnote / endnote popover for [sentence] when attached. */
    fun showFootnote(sentence: ReaderSentenceItem) {
        val text = sentence.footnoteText?.trim()?.takeIf { it.isNotEmpty() } ?: return
        _activeFootnote.value = FootnoteUiState(label = sentence.footnoteLabel?.trim().orEmpty(), text = text)
    }

    /** Closes any open footnote popover. */
    fun dismissFootnote() {
        _activeFootnote.value = null
    }

    private val _scrollRequests = MutableSharedFlow<ReaderScrollTarget>(extraBufferCapacity = 1)

    /** Targets the UI should bring into view (jump-to from annotations, active narration, or search). */
    val scrollRequests: SharedFlow<ReaderScrollTarget> = _scrollRequests.asSharedFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<BookSearchState>(BookSearchState.Idle)
    val searchResults: StateFlow<BookSearchState> = _searchResults.asStateFlow()
    private var cachedSearchSentencesSource: List<ReaderSentenceItem>? = null
    private var cachedSearchSentences: List<SearchableSentence> = emptyList()

    private suspend fun getOrCreateSearchableSentences(sentences: List<ReaderSentenceItem>): List<SearchableSentence> {
        if (cachedSearchSentencesSource === sentences && cachedSearchSentences.isNotEmpty()) {
            return cachedSearchSentences
        }
        return withContext(Dispatchers.Default) {
            val prepared = BookSearchMatcher.prepareSentences(sentences)
            cachedSearchSentencesSource = sentences
            cachedSearchSentences = prepared
            prepared
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSearchQuery() {
        _searchQuery.value = ""
    }

    fun jumpToSearchResult(elementId: String) {
        _resumedElementId.value = elementId
        _scrollRequests.tryEmit(ReaderScrollTarget(elementId = elementId, pauseAutoFollow = true))
    }

    private val _sessionLoaded = MutableStateFlow(false)

    /** True once content is loaded and the position has been reconciled with the server. */
    val sessionLoaded: StateFlow<Boolean> = _sessionLoaded.asStateFlow()

    private val _sessionError = MutableStateFlow<org.hello.reader.core.error.AppError?>(null)

    /** Surfaces a human-readable error when the book session cannot be loaded. */
    val sessionError: StateFlow<org.hello.reader.core.error.AppError?> = _sessionError.asStateFlow()

    private var playbackTickerJob: Job? = null
    private var sessionJob: Job? = null
    private var readingSaveJob: Job? = null
    private var periodicSyncJob: Job? = null
    private var loadedSmilNodes: List<SmilParNode> = emptyList()
    private var narrationAnchors = NarrationAnchors(emptyList(), emptyList())
    private var loadedAudioTracks: List<AudioTrackItem> = emptyList()
    private var loadedAudioFile: File? = null
    private var loadedArtworkUriString: String? = null
    private var loadedContent: LoadedBookContent? = null
    private var currentPreferredMode: PreferredReaderMode? = null
    private var interactionGeneration: Long = 0L
    private var hasDirtyUserPosition: Boolean = false
    private var lastSavedFingerprint: CheckpointFingerprint? = null
    private var wasStoppedInBackground: Boolean = false
    private var hasPromotedToReadingThisSession = false

    private data class CheckpointFingerprint(
        val bookId: String,
        val readingCfi: String?,
        val activeSentenceId: String?,
        val audioPositionMs: Long,
        val chapterIndex: Int,
        val progressPercent: Float,
    )

    private fun SyncCheckpoint.fingerprint() = CheckpointFingerprint(
        bookId = bookId,
        readingCfi = readingCfi,
        activeSentenceId = activeSentenceId,
        audioPositionMs = audioPositionMs,
        chapterIndex = chapterIndex,
        progressPercent = progressPercent,
    )

    init {
        openBookSession()
        viewModelScope.launch {
            stateMachine.state.collect { mode ->
                syncChapter(mode)
                playback.publish(owner, nowPlayingOf(mode))
            }
        }
        viewModelScope.launch {
            bookRepository.observeLibrary().collect { books ->
                val book = books.firstOrNull { it.id == bookId } ?: return@collect
                val currentMode = stateMachine.state.value
                if (currentMode is ReaderMode.NotDownloaded) {
                    val hasLocal = !book.localFilePath.isNullOrBlank() || !book.localAudioPath.isNullOrBlank()
                    if (book.downloadStatus == DownloadStatus.DOWNLOADED && hasLocal) {
                        openBookSession()
                    } else {
                        stateMachine.setNotDownloaded(book)
                    }
                }
            }
        }
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            _searchQuery
                .debounce(250)
                .distinctUntilChanged()
                .collectLatest { query ->
                    val trimmed = query.trim()
                    if (trimmed.isEmpty()) {
                        _searchResults.value = BookSearchState.Idle
                        return@collectLatest
                    }
                    _searchResults.value = BookSearchState.Searching
                    val chapters = _chapters.value
                    val currentSentences = _sentences.value
                    val searchable = getOrCreateSearchableSentences(currentSentences)
                    val results = withContext(Dispatchers.Default) {
                        BookSearchMatcher.search(
                            searchableSentences = searchable,
                            chapters = chapters,
                            query = trimmed,
                            coroutineContext = coroutineContext,
                        )
                    }
                    val totalMatches = results.sumOf { it.results.size }
                    _searchResults.value = if (totalMatches > 0) {
                        BookSearchState.Results(trimmed, totalMatches, results)
                    } else {
                        BookSearchState.Empty(trimmed)
                    }
                }
        }
    }

    fun downloadBook(format: BookMediaType? = null) {
        // Run on persistenceScope so tapping Download and immediately leaving the screen
        // never cancels the coroutine before WorkManager receives the download request.
        persistenceScope.launch {
            val books = bookRepository.observeLibrary().first()
            val book = books.firstOrNull { it.id == bookId } ?: return@launch
            bookRepository.markDownloadQueued(book, format)
            downloadScheduler?.enqueue(book, format)
        }
    }

    fun cancelDownload() {
        persistenceScope.launch {
            val books = bookRepository.observeLibrary().first()
            val book = books.firstOrNull { it.id == bookId } ?: return@launch
            downloadScheduler?.cancel(book)
            bookRepository.markDownloadCancelled(book)
        }
    }

    private fun openBookSession() {
        // Opening writes lastOpenedAt, which re-emits the library; one open at a time.
        if (sessionJob?.isActive == true) return
        lastVisibleElementId = null
        ReaderPerfTracker.onSessionOpen()
        sessionJob = viewModelScope.launch {
            try {
                bookRepository.markBookOpened(bookId)
                val books = bookRepository.observeLibrary().first()
                val book = books.firstOrNull { it.id == bookId }
                if (book == null) {
                    _sessionError.value = org.hello.reader.core.error.AppError.Content.BookNotFound
                    _sessionLoaded.value = true
                    return@launch
                }
                // Still playing from an earlier visit (mini player): carry on rather than reload.
                val live = playback.attach(book, owner)
                val localCheckpoint = bookRepository.getSavedCheckpoint(book)

                val downloads = bookRepository.observeDownloadsForBook(bookId).firstOrNull() ?: emptyList()
                val downloadedMap = downloads.filter { it.downloadStatus == DownloadStatus.DOWNLOADED }.associateBy { it.format }

                val readaloudDownload = downloadedMap[BookMediaType.READALOUD]
                val ebookDownload = downloadedMap[BookMediaType.EBOOK_ONLY]
                val audioDownload = downloadedMap[BookMediaType.AUDIO_ONLY]

                val resolvedEpubPath = readaloudDownload?.localPath
                    ?: ebookDownload?.localPath
                    ?: book.localFilePath

                // When a readaloud download exists (or book is a readaloud), open it with audioPath = null
                // so embedded SMIL audio from the EPUB is extracted and used.
                // Use the AUDIO_ONLY path only for audio-only listening, when no readaloud is downloaded.
                // `book.hasReadaloud` only says the server offers one, so it must not count here.
                val hasReadaloud = readaloudDownload != null || (book.mediaType == BookMediaType.READALOUD && book.localFilePath != null)
                val effectiveMediaType = if (hasReadaloud) BookMediaType.READALOUD else book.mediaType
                val currentBook = if (effectiveMediaType != book.mediaType) {
                    book.copy(mediaType = effectiveMediaType).also { healed ->
                        launch {
                            bookRepository.updateBookMediaType(healed, effectiveMediaType)
                        }
                    }
                } else {
                    book
                }
                val resolvedAudioPath = if (hasReadaloud) {
                    null
                } else {
                    audioDownload?.localPath
                        ?: currentBook.localAudioPath?.takeIf { !it.endsWith(".epub", ignoreCase = true) }
                }

                // Unzipping copies every narration track out of the EPUB; keep it off the main thread and interruptible on cancel.
                val content = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    BookContentLoader.loadBookContent(currentBook, resolvedEpubPath, resolvedAudioPath, cacheDir)
                }
                if (content == null) {
                    val hasLocal = !resolvedEpubPath.isNullOrBlank() || !resolvedAudioPath.isNullOrBlank()
                    if (currentBook.downloadStatus != DownloadStatus.DOWNLOADED || !hasLocal) {
                        stateMachine.setNotDownloaded(currentBook)
                        _sessionLoaded.value = true
                        return@launch
                    } else {
                        _sessionError.value = org.hello.reader.core.error.AppError.Content.Unreadable
                        _sessionLoaded.value = true
                        return@launch
                    }
                }
                loadedContent = content
                loadedSmilNodes = content.smilNodes
                loadedAudioTracks = content.audioTracks
                loadedAudioFile = content.audioFile
                narrationAnchors = NarrationAnchors(content.sentences.map { it.elementId to it.textHref }, content.smilNodes)
                stateMachine.narrationFallback = { narrationAnchors.nodeFor(it) }
                _sentences.value = content.sentences
                _pageProgressionDirection.value = content.pageProgressionDirection
                _isFixedLayoutOrComic.value = content.isFixedLayoutOrComic
                cachedSearchSentencesSource = null
                cachedSearchSentences = emptyList()
                _chapters.value = if (content.sentences.isNotEmpty()) {
                    BookChapters.build(
                        paragraphs = content.sentences.map {
                            ChapterParagraph(
                                elementId = it.elementId,
                                textHref = it.textHref,
                                text = it.text,
                                clipBeginMs = it.clipBeginMs,
                                clipEndMs = it.clipEndMs,
                                isChapterStart = it.isChapterStart,
                                chapterTitle = it.chapterTitle,
                            )
                        },
                        tocTitles = content.tocTitles,
                        timed = (content.audioFile != null || content.audioTracks.isNotEmpty()) && currentBook.mediaType != BookMediaType.EBOOK_ONLY,
                    )
                } else if (content.audioTracks.isNotEmpty()) {
                    BookChapters.buildFromTracks(content.audioTracks, currentBook.title)
                } else {
                    BookChapters.EMPTY
                }

                val savedSettings = preferencesRepository.settings.first()
                preferredSpeed = ReaderStateMachine.snapSpeed(savedSettings.playbackSpeed)
                val savedMode = preferencesRepository.getBookMode(currentBook.id, currentBook.serverId, currentBook.userId)
                val resolvedMode = resolveEffectivePreferredMode(currentBook, savedMode, initialAudioOnlyView)
                currentPreferredMode = resolvedMode
                _shouldOpenAudioOnlyView.value = resolvedMode == PreferredReaderMode.LISTENING
                if (initialAudioOnlyView != null && currentBook.mediaType == BookMediaType.READALOUD) {
                    // Finish saving the explicit choice before the route marks it as handled.
                    persistPreferredMode(currentBook, resolvedMode).join()
                }

                val resolvedLocal = resolveCheckpoint(localCheckpoint, content)
                val resolvedCoverUri = withContext(Dispatchers.IO) {
                    resolveLocalArtwork?.invoke(currentBook.id, currentBook.coverUrl)
                }
                val artworkUriString = resolvedCoverUri?.toString()
                loadedArtworkUriString = artworkUriString

                if (live == null) {
                    prepareAudioIfAvailable(
                        book = currentBook,
                        initialPositionMs = resolvedLocal?.audioPositionMs ?: 0L,
                        playbackSpeed = savedSettings.playbackSpeed,
                    )
                }

                stateMachine.openBook(
                    book = currentBook,
                    checkpoint = resolvedLocal,
                    smilNodes = content.smilNodes,
                    preferAudioOnOpen = currentBook.mediaType != BookMediaType.EBOOK_ONLY &&
                        (resolvedMode != PreferredReaderMode.READING || live?.isPlaying == true),
                )
                stateMachine.setPlaybackSpeed(savedSettings.playbackSpeed)
                _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
                lastSavedFingerprint = if (currentBook.isLocal && resolvedLocal == null) {
                    null
                } else {
                    currentCheckpoint()?.fingerprint()
                }
                hasDirtyUserPosition = false
                audioController.setOnPlaybackRequestedChanged(::onExternalPlaybackRequestedChanged)

                // After openBook: the retry's same-book check reads the state machine.
                if (resolvedCoverUri == null && !currentBook.coverUrl.isNullOrBlank() && resolveArtwork != null) {
                    val loadingBookId = currentBook.id
                    val coverUrl = currentBook.coverUrl
                    viewModelScope.launch(Dispatchers.IO) {
                        val lateUri = resolveArtwork.invoke(loadingBookId, coverUrl, LATE_ARTWORK_TIMEOUT_MS)
                        if (lateUri != null) {
                            withContext(Dispatchers.Main) {
                                if (bookId == loadingBookId && currentBook()?.id == loadingBookId) {
                                    audioController.updateArtwork(lateUri, expectedBookId = loadingBookId)
                                }
                            }
                        }
                    }
                }

                if (live != null) {
                    // Sample again after loading the content, while the player still owns this book.
                    val livePosition = playback.currentPositionMs(owner) ?: live.positionMs
                    if (livePosition != null) updateLiveAudioPosition(livePosition)
                    if (resolvedMode == PreferredReaderMode.READING && live.isPlaying) {
                        audioController.pause()
                        stateMachine.disableSynchronizedNarration()
                        _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
                        if (_readingAnchor.value != null) {
                            persistCurrentCheckpoint()
                        } else {
                            // The live position can be between SMIL clips. Keep the saved text anchor.
                            stateMachine.openBook(currentBook, resolvedLocal, loadedSmilNodes, preferAudioOnOpen = false)
                            _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
                            hasDirtyUserPosition = false
                        }
                    } else if (live.isPlaying || audioController.isPlaybackRequested() == true) {
                        stateMachine.onPlay()
                        startPlaybackTicker()
                        promoteToReadingIfNeeded()
                    }
                    startPeriodicSync()
                    _sessionLoaded.value = true
                    return@launch
                }
                if (audioController.isPlaybackRequested() == true) {
                    onExternalPlaybackRequestedChanged(true)
                }

                val genBeforeSync = interactionGeneration
                val synced = bookRepository.syncBookPosition(bookId).getOrNull()
                val resolvedSynced = resolveCheckpoint(synced?.takeIf { it.belongsTo(currentBook) }, content)
                val conflictPending = bookRepository.observePositionConflict(bookId).first() != null
                if (!conflictPending && interactionGeneration == genBeforeSync && resolvedSynced != null &&
                    resolvedSynced.fingerprint() != resolvedLocal?.fingerprint()
                ) {
                    applySyncedCheckpoint(currentBook, resolvedSynced)
                    lastSavedFingerprint = currentCheckpoint()?.fingerprint()
                    hasDirtyUserPosition = false
                }
                startPeriodicSync()
                _sessionLoaded.value = true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                org.hello.reader.core.util.AppLog.w("ReaderViewModel", "Opening book failed", e)
                _sessionError.value = org.hello.reader.core.error.ErrorMapper.fromBookThrowable(e)
                    ?: org.hello.reader.core.error.AppError.Content.OpenFailed
                _sessionLoaded.value = true
            }
        }
    }

    /** Re-runs the open sequence after a failure (e.g. the server was unreachable or the file was missing). */
    fun retryOpen() {
        if (_sessionError.value == null) return
        _sessionError.value = null
        _sessionLoaded.value = false
        openBookSession()
    }

    fun togglePlayPause() {
        interactionGeneration++
        when (val mode = stateMachine.state.value) {
            is ReaderMode.ReadaloudSynced -> {
                if (mode.playbackState == SyncedPlaybackState.PLAYING) pause() else play()
            }
            is ReaderMode.ListeningOnly -> {
                if (mode.isPlaying) pause() else play()
            }
            is ReaderMode.ReadingOnly -> {
                if (mode.book.mediaType == BookMediaType.READALOUD) {
                    hasDirtyUserPosition = true
                    stateMachine.enableSynchronizedNarration()
                    persistPreferredMode(
                        mode.book,
                        if (_shouldOpenAudioOnlyView.value) PreferredReaderMode.LISTENING else PreferredReaderMode.READ_ALONG,
                    )
                    val posMs = (stateMachine.state.value as? ReaderMode.ReadaloudSynced)?.audioPositionMs ?: 0L
                    audioController.seekTo(posMs)
                    audioController.play()
                    startPlaybackTicker()
                    promoteToReadingIfNeeded()
                }
            }
            else -> Unit
        }
    }

    fun play() {
        interactionGeneration++
        hasDirtyUserPosition = true
        // NarrationPlayerService applies smart rewind when playback resumes, so the player is not
        // seeked here as well (that rewound twice); the ticker picks up the rewound position.
        stateMachine.onPlay()
        audioController.play()
        startPlaybackTicker()
        promoteToReadingIfNeeded()
    }

    fun pause() {
        interactionGeneration++
        playbackTickerJob?.cancel()
        playbackTickerJob = null
        syncLiveAudioPositionToStateMachine()
        stateMachine.onPause()
        audioController.pause()
        if (hasDirtyUserPosition) {
            persistCurrentCheckpoint()
        }
    }

    fun setAudioOnlyView(enabled: Boolean) {
        interactionGeneration++
        _shouldOpenAudioOnlyView.value = enabled
        val book = currentBook() ?: return
        if (book.mediaType != BookMediaType.READALOUD) return
        val narrationMode = stateMachine.state.value
        // A paused player can return to text-only reading without leaving the page tied to the audio bookmark.
        // The audio-only view has no paging, so keep the anchor at the audio highlight.
        if (!enabled && narrationMode is ReaderMode.ReadaloudSynced &&
            narrationMode.playbackState == SyncedPlaybackState.PAUSED
        ) {
            stateMachine.disableSynchronizedNarration()
            _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
        }
        val mode = when {
            enabled -> PreferredReaderMode.LISTENING
            stateMachine.state.value is ReaderMode.ReadingOnly -> PreferredReaderMode.READING
            else -> PreferredReaderMode.READ_ALONG
        }
        persistPreferredMode(book, mode)
    }

    fun toggleSynchronizedNarration() {
        interactionGeneration++
        when (val mode = stateMachine.state.value) {
            is ReaderMode.ReadingOnly -> {
                hasDirtyUserPosition = true
                stateMachine.enableSynchronizedNarration()
                stateMachine.setPlaybackSpeed(preferredSpeed)
                persistPreferredMode(
                    mode.book,
                    if (_shouldOpenAudioOnlyView.value) PreferredReaderMode.LISTENING else PreferredReaderMode.READ_ALONG,
                )
                val posMs = (stateMachine.state.value as? ReaderMode.ReadaloudSynced)?.audioPositionMs ?: 0L
                audioController.seekTo(posMs)
                audioController.play()
                startPlaybackTicker()
                promoteToReadingIfNeeded()
            }
            is ReaderMode.ReadaloudSynced -> {
                hasDirtyUserPosition = true
                playbackTickerJob?.cancel()
                playbackTickerJob = null
                syncLiveAudioPositionToStateMachine()
                audioController.pause()
                stateMachine.disableSynchronizedNarration()
                val visible = lastVisibleElementId
                if (!_isFollowingNarration.value && visible != null) {
                    val percent = progressPercentForElement(visible) ?: mode.progressPercent
                    stateMachine.onReadingPositionChanged(visible, percent)
                    syncChapter(stateMachine.state.value)
                }
                _shouldOpenAudioOnlyView.value = false
                persistPreferredMode(mode.book, PreferredReaderMode.READING)
                _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
                persistCurrentCheckpoint()
            }
            else -> Unit
        }
    }

    fun onSentenceTapped(sentence: ReaderSentenceItem) {
        interactionGeneration++
        setFollowingNarration(true)
        val node = stateMachine.onSentenceTapped(sentence.elementId, sentence.textHref)
        if (node != null) {
            hasDirtyUserPosition = true
            currentBook()?.takeIf { it.mediaType == BookMediaType.READALOUD }?.let { book ->
                persistPreferredMode(
                    book,
                    if (_shouldOpenAudioOnlyView.value) PreferredReaderMode.LISTENING else PreferredReaderMode.READ_ALONG,
                )
            }
            stateMachine.setPlaybackSpeed(preferredSpeed)
            audioController.seekTo(node.clipBeginMs)
            audioController.play()
            startPlaybackTicker()
            persistCurrentCheckpoint()
        }
    }

    fun seekToMs(positionMs: Long) {
        interactionGeneration++
        hasDirtyUserPosition = true
        val clamped = positionMs.coerceAtLeast(0L)
        audioController.seekTo(clamped)
        stateMachine.onAudioPositionChanged(clamped)
        syncChapter(stateMachine.state.value)
        persistCurrentCheckpoint()
    }

    fun skipByMs(deltaMs: Long) {
        val mode = stateMachine.state.value
        val modePosMs = when (mode) {
            is ReaderMode.ReadaloudSynced -> mode.audioPositionMs
            is ReaderMode.ListeningOnly -> mode.audioPositionMs
            else -> return
        }
        val totalMs = when (mode) {
            is ReaderMode.ReadaloudSynced -> mode.totalDurationMs
            is ReaderMode.ListeningOnly -> mode.totalDurationMs
            else -> 0L
        }
        val currentMs = playback.currentPositionMs(owner) ?: modePosMs
        val tracksTotalMs = loadedAudioTracks.lastOrNull()?.let { it.startOffsetMs + it.durationMs } ?: 0L
        val upperBound = maxOf(totalMs, tracksTotalMs, currentMs).takeIf { it > 0L } ?: Long.MAX_VALUE
        interactionGeneration++
        hasDirtyUserPosition = true
        val target = (currentMs + deltaMs).coerceIn(0L, upperBound)
        audioController.seekTo(target)
        stateMachine.onAudioPositionChanged(target)
        syncChapter(stateMachine.state.value)
        persistCurrentCheckpoint()
    }

    fun setPlaybackSpeed(speed: Float) {
        val snapped = ReaderStateMachine.snapSpeed(speed)
        preferredSpeed = snapped
        stateMachine.setPlaybackSpeed(snapped)
        audioController.setSpeed(snapped)
        viewModelScope.launch {
            preferencesRepository.updateSettings { it.copy(playbackSpeed = snapped) }
        }
    }

    fun startSleepTimer(minutes: Int) = playback.startSleepTimer(minutes)

    /** Pauses when narration reaches the end of the current chapter; no-op without chapter timing. */
    fun sleepAtEndOfChapter() {
        syncLiveAudioPositionToStateMachine()
        syncChapter(stateMachine.state.value)
        val end = currentChapterIndex()?.let { _chapters.value[it]?.endMs } ?: return
        playback.sleepAt(end)
    }

    fun cancelSleepTimer() = playback.cancelSleepTimer()

    /** Carries the location inside a sentence even when playback is briefly between highlights. */
    fun narrationTarget(mode: ReaderMode): NarrationTarget? {
        if (mode !is ReaderMode.ReadaloudSynced) return null
        val clip = mode.highlight ?: stateMachine.nearbyNarrationClip(mode.audioPositionMs) ?: return null
        val progress = when {
            mode.audioPositionMs >= clip.clipEndMs -> 1f
            mode.audioPositionMs <= clip.clipBeginMs -> 0f
            else -> (mode.audioPositionMs - clip.clipBeginMs).toFloat() / (clip.clipEndMs - clip.clipBeginMs)
        }
        return NarrationTarget(clip.elementId, progress)
    }

    /**
     * Navigates the reader viewport/page directly to where audio narration is currently reading,
     * without changing, pausing, or seeking the audio playback.
     */
    fun jumpToActiveNarration() {
        val target = narrationTarget(readerMode.value) ?: return
        setFollowingNarration(true)
        _scrollRequests.tryEmit(ReaderScrollTarget(target.elementId, narrationProgress = target.progress))
    }

    // --- Chapters -----------------------------------------------------------------------------

    /** Narration seeks to the chapter (staying paused if paused); silent reading scrolls to it. */
    fun goToChapter(index: Int) {
        val chapter = _chapters.value[index] ?: return
        val start = narrationStartOf(chapter)
        setFollowingNarration(true)
        when (stateMachine.state.value) {
            is ReaderMode.ReadaloudSynced, is ReaderMode.ListeningOnly -> {
                if (start != null) {
                    seekToMs(start)
                } else {
                    // Nothing is narrated here: turn the page, and leave the audio where it is.
                    setFollowingNarration(false)
                }
                // Turn to the chapter even when the reader had paged away and narration isn't being followed.
                _scrollRequests.tryEmit(ReaderScrollTarget(chapter.firstElementId, pauseAutoFollow = start == null))
            }
            is ReaderMode.ReadingOnly -> _scrollRequests.tryEmit(ReaderScrollTarget(chapter.firstElementId, pauseAutoFollow = false))
            else -> Unit
        }
    }

    /** Like a CD player: back to the start of this chapter, or to the previous one if already near its start. */
    fun previousChapter() {
        syncLiveAudioPositionToStateMachine()
        syncChapter(stateMachine.state.value)
        val index = currentChapterIndex() ?: return
        val chapter = _chapters.value[index] ?: return
        val position = audioPositionMs()
        val start = chapter.startMs
        val restart = position != null && start != null && position - start > RESTART_CHAPTER_THRESHOLD_MS
        val previous = (index - 1 downTo 0).firstOrNull(::canStepTo)
        goToChapter(if (restart || previous == null) index else previous)
    }

    fun nextChapter() {
        syncLiveAudioPositionToStateMachine()
        syncChapter(stateMachine.state.value)
        val index = currentChapterIndex() ?: return
        (index + 1 until _chapters.value.size).firstOrNull(::canStepTo)?.let(::goToChapter)
    }

    /** While listening, previous and next step over chapters with nothing to hear. */
    private fun canStepTo(index: Int): Boolean {
        val mode = stateMachine.state.value
        if (mode !is ReaderMode.ReadaloudSynced && mode !is ReaderMode.ListeningOnly) return true
        return _chapters.value[index]?.let(::narrationStartOf) != null
    }

    /** Where [chapter]'s narration starts, or null if none of it is narrated. */
    private fun narrationStartOf(chapter: BookChapter): Long? = chapter.startMs
        ?: _sentences.value.firstOrNull {
            narrationAnchors.isNarrated(it.elementId) && _chapters.value.indexOfElement(it.elementId) == chapter.index
        }?.clipBeginMs

    /** First paragraph on screen while reading; saved (debounced) as the reading position. */
    private fun learnReadingSpeed(elementId: String) {
        val mode = stateMachine.state.value
        if (mode is ReaderMode.ReadaloudSynced && mode.playbackState == SyncedPlaybackState.PLAYING) {
            speedTracker.restartClock() // Narration is turning the pages.
            return
        }
        val index = textIndex.value ?: return
        val paragraph = index.paragraphOf(elementId) ?: return
        val learned = speedTracker.onMoved(index, paragraph, readingWordsPerMinute.value) ?: return
        viewModelScope.launch { preferencesRepository.saveReadingWordsPerMinute(learned) }
    }

    private fun progressPercentForElement(elementId: String): Float? {
        val items = _sentences.value
        val index = items.indexOfFirst { it.elementId == elementId }
        if (index < 0) return null
        return if (items.size <= 1) 0f else index * 100f / (items.size - 1)
    }

    fun onVisibleElementChanged(elementId: String?) {
        if (elementId == null) return
        lastVisibleElementId = elementId
        learnReadingSpeed(elementId)
        if (stateMachine.state.value !is ReaderMode.ReadingOnly) return
        val percent = progressPercentForElement(elementId) ?: return
        val prev = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId
        stateMachine.onReadingPositionChanged(elementId, percent)
        if (elementId != prev || hasDirtyUserPosition) {
            interactionGeneration++
            hasDirtyUserPosition = true
            readingSaveJob?.cancel()
            readingSaveJob = viewModelScope.launch {
                delay(READING_SAVE_DEBOUNCE_MS)
                persistCurrentCheckpoint()
            }
        }
    }

    private fun currentChapterIndex(): Int? = when (val mode = stateMachine.state.value) {
        is ReaderMode.ReadaloudSynced -> mode.chapterIndex
        is ReaderMode.ListeningOnly -> mode.chapterIndex
        is ReaderMode.ReadingOnly -> mode.chapterIndex
        else -> null
    }?.takeIf { _chapters.value.size > 0 }?.coerceIn(0, _chapters.value.size - 1)

    private fun audioPositionMs(): Long? = when (val mode = stateMachine.state.value) {
        is ReaderMode.ReadaloudSynced -> mode.audioPositionMs
        is ReaderMode.ListeningOnly -> mode.audioPositionMs
        else -> null
    }

    /** Keeps the mode's chapter in step with the position: narration time first, else the paragraph. */
    private fun syncChapter(mode: ReaderMode) {
        val chapters = _chapters.value
        if (chapters.size == 0) return
        val index = when (mode) {
            is ReaderMode.ReadaloudSynced ->
                chapters.indexAt(mode.audioPositionMs) ?: chapters.indexOfElement(mode.highlight?.elementId)
            is ReaderMode.ListeningOnly -> chapters.indexAt(mode.audioPositionMs)
            is ReaderMode.ReadingOnly -> chapters.indexOfElement(mode.activeSentenceId)
            else -> null
        } ?: return
        stateMachine.onChapterChanged(index, chapters[index]?.title)
    }

    private fun nowPlayingOf(mode: ReaderMode): NowPlaying? {
        if (!audioController.hasLoadedMedia) return null
        return when (mode) {
            is ReaderMode.ReadaloudSynced -> NowPlaying(
                book = mode.book,
                chapterTitle = mode.chapterTitle,
                positionMs = mode.audioPositionMs,
                durationMs = mode.totalDurationMs,
                isPlaying = mode.playbackState == SyncedPlaybackState.PLAYING,
                speed = mode.playbackSpeed,
            )
            is ReaderMode.ListeningOnly -> NowPlaying(
                book = mode.book,
                chapterTitle = mode.chapterTitle,
                positionMs = mode.audioPositionMs,
                durationMs = mode.totalDurationMs,
                isPlaying = mode.isPlaying,
                speed = mode.playbackSpeed,
            )
            else -> null
        }
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch {
            preferencesRepository.updateSettings(transform)
        }
    }

    fun resolveConflict(useRemote: Boolean) {
        val choiceGeneration = ++interactionGeneration
        viewModelScope.launch {
            val book = currentBook() ?: return@launch
            val active = vault.activeProfile.value ?: return@launch
            if (book.serverId != active.id || book.userId != active.userId) return@launch
            val stored = bookRepository.resolveConflict(bookId, useRemote)?.takeIf { it.belongsTo(book) } ?: return@launch
            if (!useRemote || interactionGeneration != choiceGeneration) return@launch
            val resolved = loadedContent?.let { resolveCheckpoint(stored, it) }
                ?: stored.activeSentenceId
                    ?.let { AnnotationAnchors(_sentences.value).currentId(it) }
                    ?.let { stored.copy(activeSentenceId = it) }
                ?: stored
            applySyncedCheckpoint(book, resolved)
            lastSavedFingerprint = currentCheckpoint()?.fingerprint()
            hasDirtyUserPosition = false
        }
    }

    private fun applySyncedCheckpoint(book: Book, checkpoint: SyncCheckpoint) {
        val wasPlaying = isCurrentlyPlaying()
        stateMachine.openBook(
            book = book,
            checkpoint = checkpoint,
            smilNodes = loadedSmilNodes,
            preferAudioOnOpen = book.mediaType != BookMediaType.EBOOK_ONLY &&
                currentPreferredMode != PreferredReaderMode.READING,
        )
        // Not savedSettings: the user may have changed speed while the sync was in flight.
        stateMachine.setPlaybackSpeed(preferredSpeed)
        val syncedAudioMs = when (val mode = stateMachine.state.value) {
            is ReaderMode.ReadaloudSynced -> mode.audioPositionMs
            is ReaderMode.ListeningOnly -> mode.audioPositionMs
            else -> checkpoint.audioPositionMs
        }
        audioController.seekTo(syncedAudioMs)
        if (wasPlaying) {
            stateMachine.onPlay()
            startPlaybackTicker()
        }
        _readingAnchor.value = (stateMachine.state.value as? ReaderMode.ReadingOnly)?.activeSentenceId

        if (book.mediaType == BookMediaType.AUDIO_ONLY) {
            _resumedAudioNotice.value = ResumedAudioNotice(
                chapterTitle = checkpoint.chapterTitle,
                chapterIndex = checkpoint.chapterIndex,
                positionMs = checkpoint.audioPositionMs,
            )
        } else {
            _resumedElementId.value = checkpoint.activeSentenceId
                ?: _readingAnchor.value
                ?: checkpoint.readingCfi
        }
    }

    private fun startPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = viewModelScope.launch {
            val tickMs = 200L
            while (isActive) {
                delay(tickMs)
                // Paused from the notification, lock screen or a headset.
                if (audioController.isPlaybackRequested() == false) {
                    stateMachine.onPause()
                    persistCurrentCheckpoint()
                    break
                }
                val hardwarePosMs = playback.currentPositionMs(owner)
                when (val mode = stateMachine.state.value) {
                    is ReaderMode.ReadaloudSynced -> {
                        if (mode.playbackState != SyncedPlaybackState.PLAYING) break
                        promoteToReadingIfNeeded()
                        val advance = (tickMs * mode.playbackSpeed).toLong()
                        val next = hardwarePosMs ?: (mode.audioPositionMs + advance).coerceAtMost(mode.totalDurationMs)
                        if (next != mode.audioPositionMs) {
                            hasDirtyUserPosition = true
                        }
                        stateMachine.onAudioPositionChanged(next)
                        val currentActiveId = (stateMachine.state.value as? ReaderMode.ReadaloudSynced)?.highlight?.elementId
                        if (_resumedElementId.value != null && currentActiveId != null && currentActiveId != _resumedElementId.value) {
                            clearResumeHighlight()
                        }
                        if (next >= mode.totalDurationMs && mode.totalDurationMs > 0L) {
                            pause()
                            break
                        }
                    }
                    is ReaderMode.ListeningOnly -> {
                        if (!mode.isPlaying) break
                        promoteToReadingIfNeeded()
                        val advance = (tickMs * mode.playbackSpeed).toLong()
                        val next = hardwarePosMs ?: (mode.audioPositionMs + advance).coerceAtMost(mode.totalDurationMs)
                        if (next != mode.audioPositionMs) {
                            hasDirtyUserPosition = true
                        }
                        stateMachine.onAudioPositionChanged(next)
                        if (_resumedAudioNotice.value != null) {
                            clearResumeHighlight()
                        }
                        if (next >= mode.totalDurationMs && mode.totalDurationMs > 0L) {
                            pause()
                            break
                        }
                    }
                    else -> break
                }
            }
        }
    }

    /**
     * Playing narration marks a To read book as Reading right away. Silent reading is left to the
     * server, which promotes the book when the position syncs (the first paragraph reported on
     * screen is not a reliable sign that a page was turned, so it can't tell opening from reading).
     */
    private fun promoteToReadingIfNeeded() {
        if (hasPromotedToReadingThisSession) return
        val book = currentBook() ?: return
        if (!book.isToRead) return
        hasPromotedToReadingThisSession = true

        viewModelScope.launch {
            val statuses = bookRepository.getReadingStatuses()
            val readingStatus = statuses.firstOrNull {
                it.name.equals("reading", ignoreCase = true) || it.uuid.equals("reading", ignoreCase = true)
            } ?: ReadingStatusItem.DEFAULT_STATUSES.first { it.name == "reading" }

            bookRepository.updateBookReadingStatus(book.id, readingStatus)
        }
    }

    fun onLifecyclePause() {
        readingSaveJob?.cancel()
        readingSaveJob = null
        syncLiveAudioPositionToStateMachine()
        if (hasDirtyUserPosition) {
            persistCurrentCheckpoint()
        }
    }

    fun onLifecycleStop() {
        wasStoppedInBackground = true
        onLifecyclePause()
    }

    fun onLifecycleResume() {
        restartReadingClock()
        val book = currentBook()
        if (book != null && !audioController.hasLoadedMedia &&
            (loadedAudioTracks.isNotEmpty() || loadedAudioFile != null)
        ) {
            prepareAudioIfAvailable(
                book = book,
                initialPositionMs = audioPositionMs() ?: 0L,
                playbackSpeed = preferredSpeed,
            )
        } else {
            when (audioController.isPlaybackRequested()) {
                true -> onExternalPlaybackRequestedChanged(true)
                false -> onExternalPlaybackRequestedChanged(false)
                null -> Unit
            }
        }
        if (wasStoppedInBackground) {
            wasStoppedInBackground = false
            syncOnForegroundResume()
        }
    }

    private fun syncOnForegroundResume() {
        viewModelScope.launch {
            sessionJob?.join()
            val book = currentBook() ?: return@launch
            if (book.isLocal || isCurrentlyPlaying()) return@launch
            val genBeforeSync = interactionGeneration
            val savedCheckpoint = bookRepository.getSavedCheckpoint(book)
            val synced = bookRepository.syncBookPosition(bookId).getOrNull()
                ?.takeIf { it.belongsTo(book) } ?: return@launch
            val conflictPending = bookRepository.observePositionConflict(bookId).first() != null
            if (conflictPending || hasDirtyUserPosition || isCurrentlyPlaying() || interactionGeneration != genBeforeSync) return@launch
            if (synced.fingerprint() != savedCheckpoint?.fingerprint()) {
                val resolvedSynced = loadedContent?.let { resolveCheckpoint(synced, it) } ?: synced
                applySyncedCheckpoint(book, resolvedSynced)
                lastSavedFingerprint = currentCheckpoint()?.fingerprint()
                hasDirtyUserPosition = false
            }
        }
    }

    private fun onExternalPlaybackRequestedChanged(requested: Boolean) {
        val mode = stateMachine.state.value
        if (mode !is ReaderMode.ReadaloudSynced && mode !is ReaderMode.ListeningOnly) return
        if (!audioController.hasLoadedMedia) return
        if (requested) {
            if (!isCurrentlyPlaying() || playbackTickerJob?.isActive != true) {
                interactionGeneration++
                syncLiveAudioPositionToStateMachine()
                stateMachine.onPlay()
                syncChapter(stateMachine.state.value)
                startPlaybackTicker()
                promoteToReadingIfNeeded()
            }
        } else if (isCurrentlyPlaying()) {
            interactionGeneration++
            playbackTickerJob?.cancel()
            playbackTickerJob = null
            syncLiveAudioPositionToStateMachine()
            stateMachine.onPause()
            persistCurrentCheckpoint()
        }
    }

    private fun isCurrentlyPlaying(): Boolean = when (val mode = stateMachine.state.value) {
        is ReaderMode.ReadaloudSynced -> mode.playbackState == SyncedPlaybackState.PLAYING
        is ReaderMode.ListeningOnly -> mode.isPlaying
        else -> false
    }

    private fun syncLiveAudioPositionToStateMachine() {
        val mode = stateMachine.state.value
        if ((mode is ReaderMode.ReadaloudSynced || mode is ReaderMode.ListeningOnly) && audioController.hasLoadedMedia) {
            playback.currentPositionMs(owner)?.let(::updateLiveAudioPosition)
        }
    }

    private fun updateLiveAudioPosition(positionMs: Long) {
        val currentPosition = audioPositionMs() ?: return
        if (positionMs != currentPosition) {
            hasDirtyUserPosition = true
            stateMachine.onAudioPositionChanged(positionMs)
        }
    }

    private fun prepareAudioIfAvailable(
        book: Book,
        initialPositionMs: Long,
        playbackSpeed: Float,
    ) {
        if (loadedAudioTracks.isNotEmpty()) {
            audioController.prepareTracks(
                tracks = loadedAudioTracks,
                title = book.title,
                artist = book.authors.joinToString().ifBlank { null },
                artworkUri = loadedArtworkUriString,
                initialPositionMs = initialPositionMs,
                playbackSpeed = playbackSpeed,
                bookId = book.id,
            )
            playback.markLoaded(owner, book)
        } else if (loadedAudioFile != null) {
            audioController.prepareFile(
                audioFile = loadedAudioFile!!,
                title = book.title,
                artist = book.authors.joinToString().ifBlank { null },
                artworkUri = loadedArtworkUriString,
                initialPositionMs = initialPositionMs,
                playbackSpeed = playbackSpeed,
                bookId = book.id,
            )
            playback.markLoaded(owner, book)
        }
    }

    private fun resolveEffectivePreferredMode(
        book: Book,
        savedMode: PreferredReaderMode?,
        explicitAudioOnlyView: Boolean?,
    ): PreferredReaderMode = when (book.mediaType) {
        BookMediaType.AUDIO_ONLY -> PreferredReaderMode.LISTENING
        BookMediaType.EBOOK_ONLY -> PreferredReaderMode.READING
        BookMediaType.READALOUD -> when (explicitAudioOnlyView) {
            true -> PreferredReaderMode.LISTENING
            false -> PreferredReaderMode.READING
            null -> savedMode ?: PreferredReaderMode.READ_ALONG
        }
    }

    private fun persistPreferredMode(book: Book, mode: PreferredReaderMode): Job {
        currentPreferredMode = mode
        val serverId = if (book.isLocal) LocalLibrary.SERVER_ID else book.serverId
        val userId = if (book.isLocal) LocalLibrary.USER_ID else book.userId
        return persistenceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            preferencesRepository.setBookMode(book.id, serverId, userId, mode)
        }
    }

    private fun persistCurrentCheckpoint() {
        syncLiveAudioPositionToStateMachine()
        currentCheckpoint()?.let(::persistCheckpoint)
    }

    private fun persistCheckpoint(checkpoint: SyncCheckpoint) {
        val fingerprint = checkpoint.fingerprint()
        hasDirtyUserPosition = false
        if (fingerprint == lastSavedFingerprint) return
        lastSavedFingerprint = fingerprint
        // Register writes in the order they were captured before handing off to the application scope.
        persistenceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            bookRepository.saveCheckpoint(checkpoint)
        }
    }

    private fun startPeriodicSync() {
        periodicSyncJob?.cancel()
        periodicSyncJob = viewModelScope.launch {
            while (isActive) {
                delay(PERIODIC_SYNC_INTERVAL_MS)
                if (hasDirtyUserPosition) {
                    persistCurrentCheckpoint()
                }
            }
        }
    }

    /**
     * Imported books are saved in the local library's scope whatever server is active
     * (or none); server books in their server's scope.
     */
    private fun currentCheckpoint(): SyncCheckpoint? {
        val book = currentBook() ?: return null
        val base = if (book.isLocal) {
            stateMachine.toSyncCheckpoint(LocalLibrary.SERVER_ID, LocalLibrary.USER_ID)
        } else {
            stateMachine.toSyncCheckpoint(book.serverId, book.userId)
        } ?: return null

        return when (stateMachine.state.value) {
            is ReaderMode.ListeningOnly -> BookContentLoader.withAudioTrackLocator(base, loadedAudioTracks)
            is ReaderMode.ReadingOnly, is ReaderMode.ReadaloudSynced -> {
                val sentence = _sentences.value.firstOrNull { it.elementId == base.activeSentenceId }
                val targetHref = sentence?.textHref ?: base.readingCfi
                val fragment = sentence?.rawHtmlId ?: base.activeSentenceId
                val chapterSentences = if (targetHref != null) _sentences.value.filter { it.textHref == targetHref } else emptyList()
                val sentenceIdx = if (chapterSentences.isNotEmpty() && sentence != null) chapterSentences.indexOf(sentence) else -1
                val chapterProg = if (chapterSentences.isNotEmpty() && sentenceIdx >= 0) {
                    (sentenceIdx.toFloat() / chapterSentences.size.toFloat()).coerceIn(0f, 1f)
                } else null
                base.copy(
                    readingCfi = targetHref,
                    activeSentenceId = fragment,
                    chapterProgression = chapterProg,
                )
            }
            else -> base
        }
    }

    private fun SyncCheckpoint.belongsTo(book: Book): Boolean =
        bookId == book.id && serverId == book.serverId && userId == book.userId

    private fun resolveCheckpoint(checkpoint: SyncCheckpoint?, content: LoadedBookContent): SyncCheckpoint? {
        if (checkpoint == null) return null
        val resolvedAudioMs: Long = BookContentLoader.resolveCheckpointAudioPosition(checkpoint, content)
        val resolvedSentenceId = when {
            checkpoint.activeSentenceId?.startsWith("t=") == true -> null
            checkpoint.activeSentenceId != null -> {
                val byHrefAndRaw = if (checkpoint.readingCfi != null) {
                    content.sentences.firstOrNull {
                        it.textHref == checkpoint.readingCfi && it.rawHtmlId != null && it.rawHtmlId == checkpoint.activeSentenceId
                    }
                } else null

                byHrefAndRaw?.elementId
                    ?: content.sentences.firstOrNull {
                        it.textHref == checkpoint.readingCfi && checkpoint.activeSentenceId in it.aliases
                    }?.elementId
                    ?: content.sentences.firstOrNull {
                        (it.rawHtmlId != null && it.rawHtmlId == checkpoint.activeSentenceId) || it.elementId == checkpoint.activeSentenceId
                    }?.elementId
                    ?: content.sentences.firstOrNull { checkpoint.activeSentenceId in it.aliases }?.elementId
                    ?: checkpoint.activeSentenceId
            }
            else -> null
        }

        return checkpoint.copy(
            audioPositionMs = resolvedAudioMs,
            activeSentenceId = resolvedSentenceId,
        )
    }

    // --- Selection -------------------------------------------------------------------------

    fun startSelection(sentence: ReaderSentenceItem, offset: Int) {
        val word = ReaderTextLogic.wordRangeAt(sentence.text, offset)
        _selection.value = word?.let { ReaderSelection(sentence, anchor = it, range = it) }
    }

    /** Drag extension stays within the paragraph the selection started in. */
    fun extendSelection(sentence: ReaderSentenceItem, offset: Int) {
        val current = _selection.value ?: return
        if (current.sentence.elementId != sentence.elementId) return
        _selection.value = current.copy(range = ReaderTextLogic.extendSelection(sentence.text, current.anchor, offset))
    }

    fun clearSelection() {
        _selection.value = null
    }

    // --- Highlights, notes, bookmarks ---------------------------------------------------------

    /** Saves the current selection as a highlight (with an optional note) and clears the selection. */
    fun highlightSelection(color: HighlightColor, note: String? = null) {
        val selection = _selection.value ?: return
        _selection.value = null
        val (chapterIndex, chapterTitle) = currentChapter()
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            // Re-highlighting exactly the same span updates it in place (keeping its note and date)
            // rather than stacking a duplicate.
            val existing = annotations.value.firstOrNull { it.isHighlightOf(selection) }
            if (existing != null) {
                annotationRepository.updateAnnotation(existing.id) {
                    it.copy(color = color, note = cleanNote ?: it.note)
                }
                return@launch
            }
            annotationRepository.addHighlight(
                bookId = bookId,
                selectedText = selection.text,
                note = cleanNote,
                color = color,
                textHref = selection.sentence.textHref,
                elementId = selection.sentence.elementId,
                startOffset = selection.range.start,
                endOffset = selection.range.end,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
            )
        }
    }

    /** A blank note removes the note but keeps the highlight. */
    fun editNote(annotation: BookAnnotation, note: String) {
        viewModelScope.launch {
            annotationRepository.updateNote(annotation.id, note.trim().takeIf { it.isNotEmpty() })
        }
    }

    fun deleteAnnotation(annotation: BookAnnotation) {
        viewModelScope.launch { annotationRepository.deleteAnnotation(annotation.id) }
    }

    fun isBookmarked(elementId: String): Boolean =
        annotations.value.any { it.type == AnnotationType.BOOKMARK && it.elementId == elementId }

    fun toggleBookmark(sentence: ReaderSentenceItem) {
        val (chapterIndex, chapterTitle) = currentChapter()
        viewModelScope.launch {
            val existing = annotations.value.filter { it.type == AnnotationType.BOOKMARK && it.elementId == sentence.elementId }
            if (existing.isNotEmpty()) {
                existing.forEach { annotationRepository.deleteAnnotation(it.id) }
            } else {
                annotationRepository.addBookmark(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapterTitle,
                    textHref = sentence.textHref,
                    elementId = sentence.elementId,
                )
            }
        }
    }

    fun jumpTo(annotation: BookAnnotation) {
        annotation.elementId?.let { _scrollRequests.tryEmit(ReaderScrollTarget(it, pauseAutoFollow = true)) }
    }

    /** Markdown export of every highlight, note and bookmark, or null before the book has loaded. */
    fun exportMarkdown(): String? {
        val book = currentBook() ?: return null
        return annotationRepository.exportToMarkdown(
            bookTitle = book.title,
            bookAuthor = book.authors.joinToString().ifBlank { null },
            annotations = annotations.value,
        )
    }

    // --- Dictionary ---------------------------------------------------------------------------

    /** Looks up only on explicit request; a new lookup replaces any one in flight. */
    fun define(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        _selection.value = null
        lookupJob?.cancel()
        _dictionary.value = DictionaryUiState.Loading(trimmed)
        lookupJob = viewModelScope.launch {
            _dictionary.value = when (val result = lookupWord(trimmed)) {
                is DictionaryResult.Success -> DictionaryUiState.Loaded(trimmed, result.entry)
                is DictionaryResult.NotFound -> DictionaryUiState.NotFound(trimmed)
                is DictionaryResult.NetworkError -> DictionaryUiState.Failed(trimmed, result.message)
            }
        }
    }

    fun dismissDictionary() {
        lookupJob?.cancel()
        _dictionary.value = null
    }

    private fun currentBook(): Book? = when (val mode = stateMachine.state.value) {
        is ReaderMode.ReadaloudSynced -> mode.book
        is ReaderMode.ReadingOnly -> mode.book
        is ReaderMode.ListeningOnly -> mode.book
        is ReaderMode.NotDownloaded -> mode.book
        else -> null
    }

    private fun currentChapter(): Pair<Int, String?> = when (val mode = stateMachine.state.value) {
        is ReaderMode.ReadaloudSynced -> mode.chapterIndex to mode.chapterTitle
        is ReaderMode.ReadingOnly -> mode.chapterIndex to mode.chapterTitle
        is ReaderMode.ListeningOnly -> mode.chapterIndex to mode.chapterTitle
        else -> 0 to null
    }

    private fun BookAnnotation.isHighlightOf(selection: ReaderSelection): Boolean =
        type == AnnotationType.HIGHLIGHT &&
            elementId == selection.sentence.elementId &&
            startOffset == selection.range.start &&
            endOffset == selection.range.end

    override fun onCleared() {
        audioController.setOnPlaybackRequestedChanged(null)
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        readingSaveJob?.cancel()
        readingSaveJob = null
        syncLiveAudioPositionToStateMachine()
        // viewModelScope is already cancelled here; capture now and write on the outliving scope.
        val checkpoint = currentCheckpoint()
        if (checkpoint != null &&
            (hasDirtyUserPosition || (checkpoint.serverId == LocalLibrary.SERVER_ID && lastSavedFingerprint == null))
        ) {
            persistCheckpoint(checkpoint)
        }
        // A text-only session has its own anchor. An idle audio controller cannot supply its position.
        val book = currentBook()
        val canHandOffAudio = stateMachine.state.value is ReaderMode.ReadaloudSynced ||
            stateMachine.state.value is ReaderMode.ListeningOnly
        playback.detach(
            owner,
            if (canHandOffAudio && book != null && checkpoint != null) {
                BackgroundHandoff(book, checkpoint, loadedSmilNodes, _chapters.value, preferredSpeed, loadedAudioTracks)
            } else {
                null
            },
        )
        super.onCleared()
    }

    companion object {
        const val LATE_ARTWORK_TIMEOUT_MS = 30_000L

        /** "Previous chapter" restarts the current one when more than this far into it. */
        private const val RESTART_CHAPTER_THRESHOLD_MS = 3_000L
        private const val READING_SAVE_DEBOUNCE_MS = 2_000L
        private const val PERIODIC_SYNC_INTERVAL_MS = 30_000L

        fun factory(bookId: String, initialAudioOnlyView: Boolean? = null): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as HelloApplication
                val container = app.container
                return ReaderViewModel(
                    bookId = bookId,
                    bookRepository = container.bookRepository,
                    preferencesRepository = container.readerPreferencesRepository,
                    vault = container.vault,
                    annotationRepository = container.annotationRepository,
                    lookupWord = container.dictionaryService::lookup,
                    playback = container.playbackSession,
                    persistenceScope = container.applicationScope,
                    downloadScheduler = container.downloadScheduler,
                    cacheDir = app.cacheDir,
                    resolveArtwork = { bId, coverUrl, timeoutMs ->
                        org.hello.reader.core.engine.audio.MediaLibraryTreeBuilder.resolvePlaybackArtworkUri(app, bId, coverUrl, timeoutMs)
                    },
                    resolveLocalArtwork = { bId, coverUrl ->
                        org.hello.reader.core.engine.audio.MediaLibraryTreeBuilder.resolveLocalPlaybackArtworkUri(app, bId, coverUrl)
                    },
                    initialAudioOnlyView = initialAudioOnlyView,
                ) as T
            }
        }
    }
}

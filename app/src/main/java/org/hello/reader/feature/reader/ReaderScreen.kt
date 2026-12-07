package org.hello.reader.feature.reader

import org.hello.reader.core.error.ErrorRecovery
import org.hello.reader.core.error.text
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.hello.reader.core.util.findActivity
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import org.hello.reader.core.engine.reader.ReaderMode
import org.hello.reader.core.engine.reader.SyncedPlaybackState
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.model.AnnotationType
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookAnnotation
import org.hello.reader.core.model.AudioProgressScope
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.ComicReadingMode
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.EInkImageFilterMode
import org.hello.reader.core.model.HighlightColor
import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.ReaderProgressDisplay
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.core.model.SyncConflict
import org.hello.reader.core.model.isLocal
import org.hello.reader.core.util.DeviceProfile
import org.hello.reader.core.util.HardwareKeyDispatcher
import org.hello.reader.feature.library.COVER_ASPECT
import org.hello.reader.feature.library.CoverImage
import org.hello.reader.feature.library.DownloadFormatSheet
import org.hello.reader.feature.library.LibraryFormatters
import org.hello.reader.feature.library.SyncConflictDialog
import org.hello.reader.feature.settings.ReaderSettingsSheet
import org.hello.reader.ui.components.SystemBarBackground
import org.hello.reader.ui.theme.Spacing
import org.hello.reader.ui.theme.buildColorScheme
import org.hello.reader.ui.theme.parseColorOrNull
import org.hello.reader.ui.theme.toThemeSeed
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import org.hello.reader.R
import org.hello.reader.ui.components.Labels
import org.hello.reader.ui.components.rememberLabels

/**
 * Hybrid reader: EPUB text with synchronized narration, highlights, notes,
 * bookmarks and dictionary lookups. Audio-only books show a Now playing screen.
 *
 * The whole reader (chrome and sheets) is themed from the page colors, whatever the app theme.
 *
 * Gestures on the text: tap toggles the reader chrome (in paginated mode the
 * left/right fifths of the screen turn the page instead); double tap starts
 * narration at that sentence; long press selects a word (drag to extend) and
 * opens the selection menu.
 */
@Composable
fun ReaderScreen(
    bookId: String,
    initialAudioOnlyView: Boolean? = null,
    onBack: () -> Unit,
    onEntryModeHandled: () -> Unit = {},
    viewModel: ReaderViewModel = viewModel(
        key = "reader-$bookId",
        factory = ReaderViewModel.factory(bookId, initialAudioOnlyView),
    ),
) {
    val settings by viewModel.settings.collectAsState()
    val isSystemDark = isSystemInDarkTheme()
    val resolvedSettings = remember(settings, isSystemDark) {
        settings.withDayNightResolved(isSystemDark)
    }
    val seed = remember(resolvedSettings) { resolvedSettings.toThemeSeed() }
    val pageScheme = remember(seed) { buildColorScheme(seed) }
    MaterialTheme(colorScheme = pageScheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        ReaderContent(
            viewModel = viewModel,
            settings = resolvedSettings,
            initialAudioOnlyView = initialAudioOnlyView,
            onEntryModeHandled = onEntryModeHandled,
            onBack = onBack,
        )
    }
}

internal const val AUTO_HIDE_CHROME_DELAY_MS = 5_000L

/**
 * Pure helper determining whether the reader chrome should automatically hide.
 *
 * Rules:
 * - Controls hide after 5s during playback in [ReaderMode.ReadaloudSynced].
 * - Never hides when paused, in audio-only view, or when mode is not [ReaderMode.ReadaloudSynced].
 * - Never hides when any sheet or dialog is open (settings, notebook, search, format, conflict, dictionary).
 * - Never hides when text selection is active.
 * - Never hides while a chrome dropdown menu (speed/sleep) is open or scrubber is dragging.
 * - Never hides when touch exploration (screen reader/TalkBack) is enabled.
 */
internal fun shouldAutoHideChrome(
    chromeVisible: Boolean,
    isAudioPlaying: Boolean,
    isAudioOnly: Boolean,
    isReadaloudSynced: Boolean,
    showSettingsSheet: Boolean = false,
    showNotebook: Boolean = false,
    showSearchSheet: Boolean = false,
    showDownloadFormatSheet: Boolean = false,
    hasActiveConflict: Boolean = false,
    hasDictionary: Boolean = false,
    hasFootnote: Boolean = false,
    hasTextSelection: Boolean = false,
    isMenuOrDragActive: Boolean = false,
    isTouchExplorationEnabled: Boolean = false,
): Boolean {
    if (!chromeVisible) return false
    if (!isAudioPlaying) return false
    if (isAudioOnly) return false
    if (!isReadaloudSynced) return false
    if (showSettingsSheet) return false
    if (showNotebook) return false
    if (showSearchSheet) return false
    if (showDownloadFormatSheet) return false
    if (hasActiveConflict) return false
    if (hasDictionary) return false
    if (hasFootnote) return false
    if (hasTextSelection) return false
    if (isMenuOrDragActive) return false
    if (isTouchExplorationEnabled) return false
    return true
}

/**
 * Drives the auto-hide chrome countdown.
 *
 * When [shouldAutoHide] is true, starts a countdown of [delayMs] milliseconds.
 * Any interaction emitted on [interactions] restarts the countdown. When the delay completes,
 * [onHide] is invoked.
 */
internal suspend fun autoHideChromeCountdown(
    shouldAutoHide: Boolean,
    interactions: Flow<Unit>,
    delayMs: Long = AUTO_HIDE_CHROME_DELAY_MS,
    onHide: () -> Unit,
) {
    if (!shouldAutoHide) return
    interactions
        .onStart { emit(Unit) }
        .collectLatest {
            delay(delayMs)
            onHide()
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderContent(
    viewModel: ReaderViewModel,
    settings: ReaderSettings,
    initialAudioOnlyView: Boolean? = null,
    onEntryModeHandled: () -> Unit,
    onBack: () -> Unit,
) {
    val mode by viewModel.readerMode.collectAsState()
    val sessionLoaded by viewModel.sessionLoaded.collectAsState()
    val sentences by viewModel.sentences.collectAsState()
    val sleepRemainingMs by viewModel.sleepTimerRemainingMs.collectAsState()
    val conflict by viewModel.activeConflict.collectAsState()
    val annotations by viewModel.annotations.collectAsState()
    val selection by viewModel.selection.collectAsState()
    val dictionary by viewModel.dictionary.collectAsState()
    val activeFootnote by viewModel.activeFootnote.collectAsState()
    val sessionError by viewModel.sessionError.collectAsState()
    val chapters by viewModel.chapters.collectAsState()
    val readingAnchor by viewModel.readingAnchor.collectAsState()
    val sleepAtChapterEnd by viewModel.sleepAtChapterEnd.collectAsState()
    val resumedElementId by viewModel.resumedElementId.collectAsState()
    val resumedAudioNotice by viewModel.resumedAudioNotice.collectAsState()
    val isFollowingNarration by viewModel.isFollowingNarration.collectAsState()
    val pageProgressionDirection by viewModel.pageProgressionDirection.collectAsState()
    val isFixedLayoutOrComic by viewModel.isFixedLayoutOrComic.collectAsState()

    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showNotebook by rememberSaveable { mutableStateOf(false) }
    var showSearchSheet by rememberSaveable { mutableStateOf(false) }
    var dismissedConflict by remember { mutableStateOf<SyncConflict?>(null) }
    var selectionAnchor by remember { mutableStateOf<Rect?>(null) }
    var visibleElementId by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var pagesSinceRefresh by rememberSaveable { mutableIntStateOf(0) }
    var currentPageHasImage by remember { mutableStateOf(false) }
    var flashPhase by remember { mutableStateOf<FullRefreshPhase?>(null) }
    var isActiveElementVisible by remember { mutableStateOf(true) }
    var spreadGutter by remember { mutableStateOf<Dp?>(null) }

    val context = LocalContext.current
    val interactions = remember {
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }
    var isChromeControlActive by remember { mutableStateOf(false) }

    var isTouchExplorationEnabled by remember {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        mutableStateOf(am?.isTouchExplorationEnabled == true)
    }
    DisposableEffect(context) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
            isTouchExplorationEnabled = enabled
        }
        am?.addTouchExplorationStateChangeListener(listener)
        onDispose {
            am?.removeTouchExplorationStateChangeListener(listener)
        }
    }

    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(R.string.copied)
    val labels = rememberLabels()
    val rootView = LocalView.current

    val triggerFullRefresh: () -> Unit = {
        scope.launch {
            flashPhase = FullRefreshPhase.BLACK
            rootView.postInvalidate()
            withFrameNanos { }
            delay(FULL_REFRESH_PHASE_MS)
            flashPhase = FullRefreshPhase.WHITE
            rootView.postInvalidate()
            withFrameNanos { }
            delay(FULL_REFRESH_PHASE_MS)
            flashPhase = null
            rootView.postInvalidate()
        }
    }

    val colors = MaterialTheme.colorScheme
    val bgColor = colors.background
    val fgColor = colors.onBackground
    val narrationColor = parseColorOrNull(settings.effectiveHighlightHex) ?: colors.primaryContainer
    val isDarkPage = bgColor.luminance() < 0.4f
    SystemBarBackground(bgColor)

    val currentBook = when (val m = mode) {
        is ReaderMode.ReadaloudSynced -> m.book
        is ReaderMode.ReadingOnly -> m.book
        is ReaderMode.ListeningOnly -> m.book
        is ReaderMode.NotDownloaded -> m.book
        else -> null
    }
    val showAudioOnlyView by viewModel.shouldOpenAudioOnlyView.collectAsState()
    var showDownloadFormatSheet by rememberSaveable { mutableStateOf(false) }
    val isListeningOnly = mode is ReaderMode.ListeningOnly
    val isAudioOnly = isListeningOnly || (mode is ReaderMode.ReadaloudSynced && showAudioOnlyView)
    ImmersiveMode(enabled = !chromeVisible && !isAudioOnly)
    ReaderBrightnessController(settings = settings)
    ReaderKeepScreenOn(enabled = settings.keepScreenOn)

    // Synced narration highlight. Silent reading has no active narration highlight.
    val activeElementId = when (val m = mode) {
        is ReaderMode.ReadaloudSynced -> m.highlight?.elementId
        else -> null
    }
    val currentChapter = when (val m = mode) {
        is ReaderMode.ReadaloudSynced -> m.chapterIndex
        is ReaderMode.ReadingOnly -> m.chapterIndex
        is ReaderMode.ListeningOnly -> m.chapterIndex
        else -> null
    }?.takeIf { chapters.size > 0 }

    val decorations = remember(annotations, selection, isDarkPage, colors.primary) {
        ParagraphDecorations(
            marks = highlightMarks(annotations, isDarkPage),
            bookmarked = annotations.filter { it.type == AnnotationType.BOOKMARK }.mapNotNull { it.elementId }.toSet(),
            selection = selection,
            selectionColor = colors.primary.copy(alpha = if (isDarkPage) 0.40f else 0.24f),
        )
    }

    val foldableInfo = rememberFoldableLayoutInfo()

    val gestures = remember(viewModel) {
        object : ReaderTextGestures {
            override fun onTap(positionInWindow: Offset) {
                if (viewModel.selection.value != null) {
                    viewModel.clearSelection()
                    selectionAnchor = null
                    return
                }
                chromeVisible = !chromeVisible
            }

            override fun onDoubleTap(sentence: ReaderSentenceItem) = viewModel.onSentenceTapped(sentence)

            override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {
                selectionAnchor = null
                viewModel.startSelection(sentence, offset)
            }

            override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) =
                viewModel.extendSelection(sentence, offset)

            override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {
                selectionAnchor = anchorInWindow
            }

            override fun onFootnoteClick(sentence: ReaderSentenceItem) = viewModel.showFootnote(sentence)
        }
    }

    val activeConflict = conflict
    val showSyncConflict = sessionLoaded && activeConflict != null && activeConflict != dismissedConflict
    if (showSyncConflict) {
        SyncConflictDialog(
            conflict = activeConflict,
            bookTitle = currentBook?.title,
            onKeepLocal = { viewModel.resolveConflict(useRemote = false) },
            onUseRemote = { viewModel.resolveConflict(useRemote = true) },
            onDismiss = { dismissedConflict = activeConflict },
        )
    }

    val textIndex by viewModel.textIndex.collectAsState()
    val wordsPerMinute by viewModel.readingWordsPerMinute.collectAsState()
    val progress = readerProgress(
        mode = mode,
        layout = settings.layoutMode,
        page = page,
        pageCount = pageCount,
        chapters = chapters,
        index = textIndex,
        visibleElementId = visibleElementId,
        isFollowingNarration = isFollowingNarration,
        wordsPerMinute = wordsPerMinute,
    )
    val status = readerStatus(mode, progress, settings.progressDisplay, labels)
    val cycleProgress: () -> Unit = {
        viewModel.updateSettings { it.copy(progressDisplay = progress.displayAfter(it.progressDisplay)) }
    }
    val audio = audioControlsFor(mode, sleepRemainingMs, sleepAtChapterEnd, chapters, settings, viewModel)
        ?.let { controls -> if (chapters.isNavigable) controls.copy(onOpenChapters = { showNotebook = true }) else controls }

    val isAudioPlaying = audio?.isPlaying == true

    val shouldAutoHide = shouldAutoHideChrome(
        chromeVisible = chromeVisible,
        isAudioPlaying = isAudioPlaying,
        isAudioOnly = isAudioOnly,
        isReadaloudSynced = mode is ReaderMode.ReadaloudSynced,
        showSettingsSheet = showSettingsSheet,
        showNotebook = showNotebook,
        showSearchSheet = showSearchSheet,
        showDownloadFormatSheet = showDownloadFormatSheet,
        hasActiveConflict = showSyncConflict,
        hasDictionary = dictionary != null,
        hasFootnote = activeFootnote != null,
        hasTextSelection = selection != null,
        isMenuOrDragActive = isChromeControlActive,
        isTouchExplorationEnabled = isTouchExplorationEnabled,
    )

    // E4: playback failures always come with a message (instead of Play doing nothing).
    LaunchedEffect(Unit) {
        org.hello.reader.core.error.PlaybackErrors.errors.collect { err ->
            snackbar.showSnackbar(context.getString(err.messageRes))
        }
    }
    LaunchedEffect(shouldAutoHide) {
        autoHideChromeCountdown(
            shouldAutoHide = shouldAutoHide,
            interactions = interactions,
            onHide = { chromeVisible = false },
        )
    }

    var autoPlayAttempted by rememberSaveable { mutableStateOf(false) }
    val sessionIsOpen = sessionLoaded && (mode is ReaderMode.ReadingOnly ||
        mode is ReaderMode.ReadaloudSynced || mode is ReaderMode.ListeningOnly)
    LaunchedEffect(sessionIsOpen, initialAudioOnlyView) {
        if (sessionIsOpen && initialAudioOnlyView != null) onEntryModeHandled()
    }
    LaunchedEffect(sessionIsOpen, initialAudioOnlyView, showSyncConflict) {
        if (initialAudioOnlyView == true && sessionIsOpen && !showSyncConflict && !autoPlayAttempted) {
            autoPlayAttempted = true
            if (audio?.isPlaying == false) {
                viewModel.play()
            }
        }
    }
    val hasActiveOverlay = showSettingsSheet ||
        showNotebook ||
        showDownloadFormatSheet ||
        showSyncConflict ||
        dictionary != null ||
        activeFootnote != null
    val isPagedMode = settings.layoutMode == ReadingLayoutMode.PAGED
    val isComicBook = remember(isFixedLayoutOrComic, sentences) {
        isComicBookContent(isFixedLayoutOrComic, sentences)
    }
    val isComicGuidedActive = isComicBook &&
        settings.comicReadingMode == ComicReadingMode.GUIDED_PANELS &&
        isPagedMode &&
        !isAudioOnly
    val pageIsCovered = hasActiveOverlay || showSearchSheet || selection != null
    LaunchedEffect(pageIsCovered, isAudioPlaying) { viewModel.restartReadingClock() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.onLifecyclePause() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onLifecycleStop() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onLifecycleResume() }

    LaunchedEffect(resumedAudioNotice) {
        val notice = resumedAudioNotice
        if (notice != null) {
            val chapter = notice.chapterTitle ?: context.getString(R.string.chapter_number, notice.chapterIndex + 1)
            val time = LibraryFormatters.position(notice.positionMs)
            val text = context.getString(R.string.resumed_at_audio_notice, chapter, time)
            snackbar.showSnackbar(text)
            viewModel.clearResumeHighlight()
        }
    }

    DisposableEffect(Unit) {
        HardwareKeyDispatcher.isReaderActive = true
        onDispose {
            HardwareKeyDispatcher.isReaderActive = false
            HardwareKeyDispatcher.isRtl = false
        }
    }

    SideEffect {
        HardwareKeyDispatcher.volumeKeysTurnPages = settings.volumeButtonsTurnPages
        HardwareKeyDispatcher.isAudioPlaying = isAudioPlaying
        HardwareKeyDispatcher.isAudioOnlyMode = isAudioOnly
        HardwareKeyDispatcher.isOverlayOpen = hasActiveOverlay
        HardwareKeyDispatcher.isChromeVisible = chromeVisible
        HardwareKeyDispatcher.isPagedMode = isPagedMode
    }

    val renderCanvas: @Composable (Modifier, String?) -> Unit = { canvasModifier, forcedActiveElementId ->
        ReaderCanvas(
            sentences = sentences,
            layoutMode = settings.layoutMode,
            style = readerTextStyle(settings, fgColor, rememberReaderFont(settings).family),
            paragraphSpacingPx = with(LocalDensity.current) { (12f * settings.paragraphSpacingEm).dp.toPx() },
            horizontalMarginPx = with(LocalDensity.current) { settings.marginHorizontalDp.dp.toPx() },
            activeElementId = forcedActiveElementId,
            initialAnchorElementId = readingAnchor,
            activeColor = narrationColor,
            decorations = decorations,
            gestures = gestures,
            scrollRequests = viewModel.scrollRequests,
            onVisibleElementChanged = { visibleElementId = it },
            onReadingPositionChanged = viewModel::onVisibleElementChanged,
            onPageChanged = { current, total ->
                if (current != page) {
                    val delta = kotlin.math.abs(current - page)
                    page = current
                    pageCount = total
                    val interval = if (currentPageHasImage) {
                        DeviceProfile.recommendedImageRefreshInterval(
                            configuredInterval = settings.fullRefreshIntervalPages,
                            isColorEInk = DeviceProfile.isCurrentDeviceColorEInk ||
                                settings.eInkImageFilterMode == EInkImageFilterMode.VIVID_COLOR,
                            isEInk = settings.eInkOptimized || DeviceProfile.isCurrentDeviceEInk,
                        )
                    } else {
                        settings.fullRefreshIntervalPages
                    }
                    if (interval > 0) {
                        pagesSinceRefresh += delta
                        if (pagesSinceRefresh >= interval) {
                            pagesSinceRefresh = 0
                            triggerFullRefresh()
                        }
                    }
                } else {
                    pageCount = total
                }
            },
            pageTurnAnimation = settings.pageTurnAnimation,
            eInkOptimized = settings.eInkOptimized,
            eInkImageFilterMode = settings.eInkImageFilterMode,
            twoPageViewMode = settings.twoPageViewMode,
            resumedElementId = resumedElementId,
            onClearResumeHighlight = viewModel::clearResumeHighlight,
            onActiveElementVisible = { isActiveElementVisible = it },
            onSpreadGutterChanged = { spreadGutter = it },
            isFollowingNarration = isFollowingNarration,
            onFollowingNarrationChanged = viewModel::setFollowingNarration,
            narrationProgress = {
                val m = mode as? ReaderMode.ReadaloudSynced
                val h = m?.highlight
                if (h != null && h.clipEndMs > h.clipBeginMs) {
                    ((m.audioPositionMs - h.clipBeginMs).toFloat() / (h.clipEndMs - h.clipBeginMs).toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
            },
            fontFamilyName = settings.fontFamily.name,
            customFontUri = settings.customFontUri,
            pageProgressionDirection = pageProgressionDirection,
            onCurrentPageHasImageChanged = { currentPageHasImage = it },
            comicReadingMode = settings.comicReadingMode,
            chromeVisible = chromeVisible,
            isComicBook = isComicBook,
            modifier = canvasModifier,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press || event.type == PointerEventType.Release) {
                            interactions.tryEmit(Unit)
                        }
                    }
                }
            }
            .bottomBandTap(
                enabled = !chromeVisible && !isAudioOnly && !isComicGuidedActive && selection == null && !foldableInfo.isTabletop &&
                    (mode is ReaderMode.ReadingOnly || mode is ReaderMode.ReadaloudSynced),
                // The footer plus the empty system bar area under it.
                height = PageBottomPadding + WindowInsets.systemBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding(),
                onTap = cycleProgress,
            ),
    ) {
        // The spine of a two-page spread runs the full height of the screen, through the system bar
        // areas the pages leave empty; the pages draw the same spine over their own area.
        val gutter = spreadGutter
        val showsSpread = mode is ReaderMode.ReadingOnly || (mode is ReaderMode.ReadaloudSynced && !showAudioOnlyView)
        if (gutter != null && showsSpread && !foldableInfo.isTabletop) {
            SpreadCreaseSpine(
                foldable = foldableInfo,
                gutterDp = gutter,
                isDark = bgColor.luminance() < 0.5f,
                isEInk = settings.eInkOptimized || DeviceProfile.isCurrentDeviceEInk,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Insets that ignore visibility keep the text from reflowing when the chrome hides the system bars.
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
            val error = sessionError
            when (val m = mode) {
                is ReaderMode.Idle, is ReaderMode.Loading -> if (error != null) {
                    OpenBookError(
                        detail = error.text(),
                        recovery = error.recovery,
                        onRetry = viewModel::retryOpen,
                        onBack = onBack,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center), color = colors.primary)
                }
                is ReaderMode.NotDownloaded -> {
                    NotDownloadedContent(
                        book = m.book,
                        onDownload = {
                            if (m.book.isLocal) {
                                viewModel.downloadBook()
                            } else {
                                val available = m.book.availableFormats()
                                if (available.size > 1) {
                                    showDownloadFormatSheet = true
                                } else {
                                    viewModel.downloadBook(available.firstOrNull() ?: m.book.mediaType)
                                }
                            }
                        },
                        onCancel = viewModel::cancelDownload,
                        onBack = onBack,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                is ReaderMode.ListeningOnly -> audio?.let { controls ->
                    NowPlayingContent(
                        mode = m,
                        controls = controls,
                        modifier = Modifier.padding(top = ReaderTopBarHeight),
                    )
                }
                is ReaderMode.ReadaloudSynced -> {
                    if (showAudioOnlyView) {
                        audio?.let { controls ->
                            NowPlayingContent(
                                book = m.book,
                                chapterIndex = m.chapterIndex,
                                chapterTitle = m.chapterTitle,
                                controls = controls,
                                onSwitchToReading = { viewModel.setAudioOnlyView(false) },
                                modifier = Modifier.padding(top = ReaderTopBarHeight),
                            )
                        }
                    } else if (foldableInfo.isTabletop) {
                        TabletopSplitLayout(
                            foldingFeature = foldableInfo.foldingFeature,
                            topContent = {
                                Box(Modifier.fillMaxSize()) {
                                    renderCanvas(Modifier.fillMaxSize(), activeElementId)
                                    val isPagedAwayFromNarration = mode is ReaderMode.ReadaloudSynced && activeElementId != null && !isActiveElementVisible
                                    val showTabletopPill = (chromeVisible || !isFollowingNarration || settings.alwaysShowBackToReadingPosition) &&
                                        isPagedAwayFromNarration
                                    if (settings.eInkOptimized) {
                                        if (showTabletopPill) {
                                            BackToReadingPill(
                                                onClick = viewModel::jumpToActiveNarration,
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .padding(bottom = Spacing.M),
                                            )
                                        }
                                    } else {
                                        AnimatedVisibility(
                                            visible = showTabletopPill,
                                            enter = fadeIn() + slideInVertically { it },
                                            exit = fadeOut() + slideOutVertically { it },
                                            modifier = Modifier.align(Alignment.BottomCenter),
                                        ) {
                                            BackToReadingPill(
                                                onClick = viewModel::jumpToActiveNarration,
                                                modifier = Modifier.padding(bottom = Spacing.M),
                                            )
                                        }
                                    }
                                }
                            },
                            bottomContent = {
                                TabletopAudioControls(
                                    status = status,
                                    onCycleProgress = cycleProgress,
                                    audio = audio,
                                    bookTitle = currentBook?.title,
                                    chapterTitle = status.chapter,
                                    onListen = null,
                                    onToggleAudioOnlyView = { viewModel.setAudioOnlyView(true) },
                                    modifier = Modifier.fillMaxSize(),
                                    onControlActiveChanged = { isChromeControlActive = it },
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = if (chromeVisible) ReaderTopBarHeight else 0.dp),
                        )
                    } else {
                        renderCanvas(Modifier.fillMaxSize(), activeElementId)
                        AnimatedVisibility(
                            visible = !chromeVisible && !isComicGuidedActive,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            QuietFooter(status, overText = !isPagedMode, onCycleProgress = cycleProgress)
                        }
                    }
                }
                is ReaderMode.ReadingOnly -> {
                    if (foldableInfo.isTabletop) {
                        TabletopSplitLayout(
                            foldingFeature = foldableInfo.foldingFeature,
                            topContent = { renderCanvas(Modifier.fillMaxSize(), null) },
                            bottomContent = {
                                TabletopAudioControls(
                                    status = status,
                                    onCycleProgress = cycleProgress,
                                    audio = audio,
                                    bookTitle = currentBook?.title,
                                    chapterTitle = status.chapter,
                                    onListen = if (currentBook?.mediaType == BookMediaType.READALOUD) {
                                        viewModel::toggleSynchronizedNarration
                                    } else null,
                                    onToggleAudioOnlyView = null,
                                    modifier = Modifier.fillMaxSize(),
                                    onControlActiveChanged = { isChromeControlActive = it },
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = if (chromeVisible) ReaderTopBarHeight else 0.dp),
                        )
                    } else {
                        renderCanvas(Modifier.fillMaxSize(), null)
                        AnimatedVisibility(
                            visible = !chromeVisible && !isComicGuidedActive,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            QuietFooter(status, overText = !isPagedMode, onCycleProgress = cycleProgress)
                        }
                    }
                }
            }
        }

        if (!chromeVisible && !status.isHidden && !isAudioOnly && !foldableInfo.isTabletop && mode !is ReaderMode.Loading && mode !is ReaderMode.Idle) {
            QuietProgressLine(status.progress, Modifier.align(Alignment.BottomStart))
        }

        val showFloatingPill = !chromeVisible && !isAudioOnly && !foldableInfo.isTabletop &&
            (!isFollowingNarration || settings.alwaysShowBackToReadingPosition) &&
            mode is ReaderMode.ReadaloudSynced &&
            activeElementId != null && !isActiveElementVisible

        // Measured from the same bottom as the footer's tap band, which hidden bars don't move, so the
        // band never takes the pill's taps.
        val floatingPillBottomPadding = WindowInsets.systemBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() +
            PageBottomPadding + Spacing.XS

        if (settings.eInkOptimized) {
            if (showFloatingPill) {
                BackToReadingPill(
                    onClick = viewModel::jumpToActiveNarration,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = floatingPillBottomPadding),
                )
            }
        } else {
            AnimatedVisibility(
                visible = showFloatingPill,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                BackToReadingPill(
                    onClick = viewModel::jumpToActiveNarration,
                    modifier = Modifier.padding(bottom = floatingPillBottomPadding),
                )
            }
        }

        AnimatedVisibility(
            visible = chromeVisible || isAudioOnly,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val isReadaloud = currentBook?.mediaType == BookMediaType.READALOUD
            ReaderTopBar(
                title = currentBook?.title ?: stringResource(R.string.loading),
                subtitle = status.chapter,
                listening = if (isReadaloud) null else if (currentBook?.mediaType == BookMediaType.AUDIO_ONLY) true else null,
                isBookmarked = visibleElementId?.let { id -> decorations.bookmarked.contains(id) } == true,
                canBookmark = visibleElementId != null && !isAudioOnly,
                showTextTools = !isAudioOnly,
                onBack = onBack,
                onToggleListening = viewModel::toggleSynchronizedNarration,
                onToggleBookmark = {
                    sentences.firstOrNull { it.elementId == visibleElementId }?.let(viewModel::toggleBookmark)
                },
                onOpenNotebook = { showNotebook = true },
                onOpenSettings = { showSettingsSheet = true },
                onOpenSearch = { showSearchSheet = true },
                onToggleAudioOnlyView = if (isReadaloud) {
                    { viewModel.setAudioOnlyView(!showAudioOnlyView) }
                } else null,
                isAudioOnlyView = showAudioOnlyView,
                isComicGuidedMode = if (isComicBook && isPagedMode && !isAudioOnly) {
                    settings.comicReadingMode == ComicReadingMode.GUIDED_PANELS
                } else null,
                onToggleComicGuidedMode = {
                    viewModel.updateSettings { it.toggleComicReadingMode() }
                },
            )
        }

        if (!isAudioOnly && !foldableInfo.isTabletop) {
            AnimatedVisibility(
                visible = chromeVisible && (mode is ReaderMode.ReadingOnly || mode is ReaderMode.ReadaloudSynced),
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                val m = mode
                Column(
                    modifier = Modifier.navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val showChromePill = m is ReaderMode.ReadaloudSynced && activeElementId != null && !isActiveElementVisible
                    if (settings.eInkOptimized) {
                        if (showChromePill) {
                            BackToReadingPill(
                                onClick = viewModel::jumpToActiveNarration,
                                modifier = Modifier.padding(bottom = Spacing.S),
                            )
                        }
                    } else {
                        AnimatedVisibility(
                            visible = showChromePill,
                            enter = fadeIn() + slideInVertically { it },
                            exit = fadeOut() + slideOutVertically { it },
                        ) {
                            BackToReadingPill(
                                onClick = viewModel::jumpToActiveNarration,
                                modifier = Modifier.padding(bottom = Spacing.S),
                            )
                        }
                    }
                    if (m is ReaderMode.ReadaloudSynced && audio != null && currentBook != null) {
                        ReaderMiniPlayerCard(
                            book = currentBook,
                            status = status,
                            onCycleProgress = cycleProgress,
                            audio = audio,
                            onOpenAudioOnlyView = { viewModel.setAudioOnlyView(true) },
                            isEInk = settings.eInkOptimized || org.hello.reader.core.util.DeviceProfile.isCurrentDeviceEInk,
                            onControlActiveChanged = { isChromeControlActive = it },
                        )
                    } else {
                        ReaderToolbar(
                            status = status,
                            onCycleProgress = cycleProgress,
                            audio = audio,
                            onListen = if (m is ReaderMode.ReadingOnly && m.book.mediaType == BookMediaType.READALOUD) {
                                viewModel::toggleSynchronizedNarration
                            } else {
                                null
                            },
                            onToggleAudioOnlyView = if (m is ReaderMode.ReadaloudSynced) {
                                { viewModel.setAudioOnlyView(true) }
                            } else null,
                            onControlActiveChanged = { isChromeControlActive = it },
                        )
                    }
                }
            }
        }

        if (showDownloadFormatSheet && mode is ReaderMode.NotDownloaded) {
            DownloadFormatSheet(
                book = (mode as ReaderMode.NotDownloaded).book,
                onSelectFormat = { format ->
                    viewModel.downloadBook(format)
                    showDownloadFormatSheet = false
                },
                onDismiss = { showDownloadFormatSheet = false },
            )
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())

        flashPhase?.let { phase ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (phase == FullRefreshPhase.BLACK) Color.Black else Color.White),
            )
        }
    }

    val currentSelection = selection
    val anchor = selectionAnchor
    if (currentSelection != null && anchor != null) {
        SelectionMenu(
            selection = currentSelection,
            anchorInWindow = anchor,
            canPlayHere = currentBook?.mediaType == BookMediaType.READALOUD,
            actions = object : SelectionActions {
                override fun onDefine(word: String) {
                    selectionAnchor = null
                    viewModel.define(word)
                }

                override fun onHighlight(color: HighlightColor) {
                    selectionAnchor = null
                    viewModel.highlightSelection(color)
                }

                override fun onAddNote(note: String) {
                    selectionAnchor = null
                    viewModel.highlightSelection(HighlightColor.YELLOW, note)
                }

                override fun onBookmark() {
                    selectionAnchor = null
                    viewModel.toggleBookmark(currentSelection.sentence)
                    viewModel.clearSelection()
                }

                override fun onCopy(text: String) {
                    selectionAnchor = null
                    clipboard.setText(AnnotatedString(text))
                    viewModel.clearSelection()
                    // Android 13+ shows its own clipboard confirmation.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        scope.launch { snackbar.showSnackbar(copiedMessage) }
                    }
                }

                override fun onPlayHere() {
                    selectionAnchor = null
                    val sentence = currentSelection.sentence
                    viewModel.clearSelection()
                    // Also switches a read-only readaloud into synchronized narration.
                    viewModel.onSentenceTapped(sentence)
                }

                override fun onDismiss() {
                    selectionAnchor = null
                    viewModel.clearSelection()
                }
            },
        )
    }

    dictionary?.let { state ->
        DictionaryBottomSheet(state = state, onRetry = viewModel::define, onDismiss = viewModel::dismissDictionary)
    }

    activeFootnote?.let { state ->
        FootnoteBottomSheet(state = state, onDismiss = viewModel::dismissFootnote)
    }

    if (showNotebook) {
        AnnotationsSheet(
            annotations = annotations,
            paragraphOrder = remember(sentences) { sentences.withIndex().associate { it.value.elementId to it.index } },
            onJumpTo = { annotation ->
                showNotebook = false
                viewModel.jumpTo(annotation)
            },
            onEditNote = viewModel::editNote,
            onDelete = viewModel::deleteAnnotation,
            onExport = {
                val markdown = viewModel.exportMarkdown() ?: return@AnnotationsSheet
                context.shareMarkdown(currentBook?.title ?: context.getString(R.string.export_notes_untitled), markdown)
            },
            onDismiss = { showNotebook = false },
            chapters = chapters,
            currentChapter = currentChapter,
            onGoToChapter = { index ->
                showNotebook = false
                viewModel.goToChapter(index)
            },
        )
    }

    if (showSettingsSheet) {
        ReaderSettingsSheet(
            settings = settings,
            onUpdateSettings = viewModel::updateSettings,
            onDismiss = { showSettingsSheet = false },
        )
    }

    if (showSearchSheet) {
        val searchQuery by viewModel.searchQuery.collectAsState()
        val searchState by viewModel.searchResults.collectAsState()
        BookSearchSheet(
            query = searchQuery,
            searchState = searchState,
            onQueryChange = viewModel::updateSearchQuery,
            onClearQuery = viewModel::clearSearchQuery,
            onSelectResult = { elementId ->
                showSearchSheet = false
                viewModel.jumpToSearchResult(elementId)
            },
            onDismiss = {
                showSearchSheet = false
                viewModel.clearSearchQuery()
            },
        )
    }
}

/** Audio state and actions for the toolbar and Now playing, or null when the mode has no audio running. */
private fun audioControlsFor(
    mode: ReaderMode,
    sleepRemainingMs: Long?,
    sleepAtChapterEnd: Boolean,
    chapters: BookChapters,
    settings: ReaderSettings,
    viewModel: ReaderViewModel,
): AudioControls? {
    val (playing, position, duration, speed) = when (mode) {
        is ReaderMode.ReadaloudSynced -> AudioSnapshot(
            mode.playbackState == SyncedPlaybackState.PLAYING, mode.audioPositionMs, mode.totalDurationMs, mode.playbackSpeed,
        )
        is ReaderMode.ListeningOnly -> AudioSnapshot(mode.isPlaying, mode.audioPositionMs, mode.totalDurationMs, mode.playbackSpeed)
        else -> return null
    }
    val chapterBounds = chapterAudioBounds(chapters, mode)
    val skipLengths = PlaybackSkipLengths.from(settings)
    return AudioControls(
        isPlaying = playing,
        positionMs = position,
        durationMs = duration,
        speed = speed,
        sleepRemainingMs = sleepRemainingMs,
        skipBackSeconds = skipLengths.backSeconds,
        skipForwardSeconds = skipLengths.forwardSeconds,
        onTogglePlayPause = viewModel::togglePlayPause,
        onSeekTo = viewModel::seekToMs,
        onSkipBy = viewModel::skipByMs,
        onSpeedChange = viewModel::setPlaybackSpeed,
        onStartSleepTimer = viewModel::startSleepTimer,
        onCancelSleepTimer = viewModel::cancelSleepTimer,
        chapterTicks = chapters.tickFractions(duration),
        chapterRemainingMs = chapterRemainingMs(chapters, mode),
        chapterStartMs = chapterBounds?.first,
        chapterEndMs = chapterBounds?.last,
        audioProgressScope = settings.audioProgressScope,
        onToggleAudioProgressScope = {
            viewModel.updateSettings {
                it.copy(
                    audioProgressScope = if (it.audioProgressScope == AudioProgressScope.CHAPTER) {
                        AudioProgressScope.BOOK
                    } else {
                        AudioProgressScope.CHAPTER
                    },
                )
            }
        },
        onPreviousChapter = if (chapters.hasTiming && chapters.isNavigable) viewModel::previousChapter else null,
        onNextChapter = if (chapters.hasTiming && chapters.isNavigable) viewModel::nextChapter else null,
        sleepAtChapterEnd = sleepAtChapterEnd,
        onSleepAtChapterEnd = if (chapters.hasTiming) viewModel::sleepAtEndOfChapter else null,
    )
}

/** Timed bounds (`startMs..endMs`) of the chapter containing [mode]'s audio position, or null. */
internal fun chapterAudioBounds(chapters: BookChapters, mode: ReaderMode): LongRange? {
    val position = when (mode) {
        is ReaderMode.ReadaloudSynced -> mode.audioPositionMs
        is ReaderMode.ListeningOnly -> mode.audioPositionMs
        else -> return null
    }
    val index = chapters.indexAt(position) ?: return null
    val start = chapters[index]?.startMs ?: return null
    val end = chapters.nextTimed(index)?.startMs ?: chapters[index]?.endMs ?: return null
    if (end <= start) return null
    return start..end
}

/** Narration left before the next chapter starts (or the current one's last sentence ends). */
internal fun chapterRemainingMs(chapters: BookChapters, mode: ReaderMode): Long? {
    val position = when (mode) {
        is ReaderMode.ReadaloudSynced -> mode.audioPositionMs
        is ReaderMode.ListeningOnly -> mode.audioPositionMs
        else -> return null
    }
    val index = chapters.indexAt(position) ?: return null
    val end = chapters.nextTimed(index)?.startMs ?: chapters[index]?.endMs ?: return null
    return (end - position).coerceAtLeast(0L)
}

private data class AudioSnapshot(val playing: Boolean, val position: Long, val duration: Long, val speed: Float)

/** Progress and labels shared by the toolbar, the quiet footer and the top bar subtitle. */
internal data class ReaderStatus(
    val chapter: String,
    /** 0..1 */
    val progress: Float,
    /** The line the user picked by tapping, e.g. "12m left in chapter". Empty when they picked Nothing. */
    val label: String,
    val isHidden: Boolean,
)

internal fun readerStatus(
    mode: ReaderMode,
    progress: ReaderProgress,
    choice: ReaderProgressDisplay,
    labels: Labels,
): ReaderStatus = when (mode) {
    is ReaderMode.ReadaloudSynced, is ReaderMode.ReadingOnly, is ReaderMode.ListeningOnly -> ReaderStatus(
        chapter = labels.chapter(progress.chapterIndex, progress.chapterTitle),
        progress = progress.bookFraction.coerceIn(0f, 1f),
        label = progress.label(choice, labels),
        isHidden = progress.displayFor(choice) == ReaderProgressDisplay.NOTHING,
    )
    else -> ReaderStatus(chapter = "", progress = 0f, label = "", isHidden = false)
}

/** Saved highlights per paragraph. Pastel highlight colors are toned down on dark pages to keep text legible. */
internal fun highlightMarks(annotations: List<BookAnnotation>, darkPage: Boolean): Map<String, List<TextMark>> =
    annotations
        .filter { it.type == AnnotationType.HIGHLIGHT && it.elementId != null && it.endOffset > it.startOffset }
        .groupBy { it.elementId!! }
        .mapValues { (_, list) ->
            list.map { annotation ->
                val base = parseColorOrNull(annotation.color.hex) ?: Color.Yellow
                TextMark(
                    CharSpan(annotation.startOffset, annotation.endOffset),
                    if (darkPage) base.copy(alpha = 0.35f) else base,
                )
            }
        }

/** `boldWeight` 0..3 maps to Regular, Medium, SemiBold, Bold. */
internal fun readerTextStyle(settings: ReaderSettings, color: Color, fontFamily: androidx.compose.ui.text.font.FontFamily): TextStyle {
    val fontSize = (18f * (settings.fontScalePercent / 100f)).sp
    return TextStyle(
        color = color,
        fontFamily = fontFamily,
        fontSize = fontSize,
        lineHeight = (fontSize.value * settings.lineHeightMultiplier).sp,
        letterSpacing = settings.letterSpacingEm.em,
        fontWeight = FontWeight(400 + 100 * settings.boldWeight.coerceIn(0, 3)),
        textAlign = if (settings.textJustified) TextAlign.Justify else TextAlign.Start,
        hyphens = if (settings.textJustified) Hyphens.Auto else Hyphens.None,
        // LineBreak.Simple is used always (even when text is justified):
        // LineBreak.Paragraph optimizes line breaks globally across the whole paragraph.
        // During pagination, we measure the full paragraph, but render each page's fragment independently.
        // If LineBreak.Paragraph is used, rendering a fragment substring alone can choose different break points
        // than the whole-paragraph measurement, adding an extra line that overflows and gets vertically clipped.
        // LineBreak.Simple uses greedy breaking, which is strictly stable for prefixes and line-aligned suffixes.
        lineBreak = LineBreak.Simple,
    )
}

/** Hides the status and navigation bars while [enabled]; swiping from an edge reveals them briefly. */
@Composable
private fun ImmersiveMode(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled, view) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/**
 * Overrides window brightness while the reader is displayed, restoring system default on exit.
 * On E-ink devices, frontlight brightness is system-managed and not overridden.
 */
@Composable
private fun ReaderBrightnessController(settings: ReaderSettings) {
    val view = LocalView.current
    val isEInk = org.hello.reader.core.util.DeviceProfile.isCurrentDeviceEInk || settings.eInkOptimized
    DisposableEffect(settings.brightnessFollowSystem, settings.brightnessPercent, isEInk, view) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose { }
        if (!isEInk) {
            val lp = window.attributes
            val targetBrightness = if (settings.brightnessFollowSystem) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                (settings.brightnessPercent.coerceIn(1, 100) / 100f).coerceIn(0.01f, 1f)
            }
            if (lp.screenBrightness != targetBrightness) {
                lp.screenBrightness = targetBrightness
                window.attributes = lp
            }
        }
        onDispose {
            val lp = window.attributes
            if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }
}

/**
 * Keeps the screen awake while the reader is displayed if enabled, restoring default timeout on exit.
 */
@Composable
private fun ReaderKeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled, view) {
        view.keepScreenOn = enabled
        onDispose {
            view.keepScreenOn = false
        }
    }
}

private fun Context.shareMarkdown(title: String, markdown: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_SUBJECT, getString(R.string.export_notes_subject, title))
        putExtra(Intent.EXTRA_TEXT, markdown)
    }
    startActivity(Intent.createChooser(send, getString(R.string.export_notes)))
}

@Composable
private fun OpenBookError(
    detail: String,
    recovery: ErrorRecovery,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.Gutter),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.S),
    ) {
        Text(stringResource(R.string.reader_open_failed_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        // "Download it again" is only advice where that could help; otherwise the reason is the advice.
        val mayFixItself = recovery == ErrorRecovery.RETRY
        Text(
            if (mayFixItself) stringResource(R.string.reader_open_failed_body) else detail,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // The technical reason, small, for bug reports.
        if (mayFixItself) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Row(
            Modifier.padding(top = Spacing.XS),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            OutlinedButton(onClick = onBack, modifier = Modifier.height(48.dp)) { Text(stringResource(R.string.back_to_library)) }
            if (recovery != ErrorRecovery.NONE) {
                Button(onClick = onRetry, modifier = Modifier.height(48.dp)) { Text(stringResource(R.string.try_again)) }
            }
        }
    }
}

@Composable
private fun NotDownloadedContent(
    book: Book,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.Gutter),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.S),
    ) {
        CoverImage(
            book = book,
            shape = RoundedCornerShape(6.dp),
            titleSize = 16.sp,
            modifier = Modifier
                .width(120.dp)
                .aspectRatio(COVER_ASPECT)
                .shadow(8.dp, RoundedCornerShape(6.dp), clip = false),
        )
        Text(
            book.title,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.XS),
        )
        val authors = book.authors.joinToString().ifBlank { null }
        if (authors != null) {
            Text(
                authors,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        val isDownloading = book.downloadStatus == DownloadStatus.DOWNLOADING
        val isQueued = book.downloadStatus == DownloadStatus.QUEUED
        if (isDownloading) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.L, vertical = Spacing.XS),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.XS),
            ) {
                LinearProgressIndicator(
                    progress = { book.downloadProgress },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                )
                Text(
                    stringResource(R.string.reader_downloading_progress, (book.downloadProgress * 100).toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (isQueued) {
            Text(
                stringResource(R.string.reader_download_queued),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                stringResource(R.string.reader_not_downloaded_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        Row(
            Modifier.padding(top = Spacing.XS),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            OutlinedButton(onClick = onBack, modifier = Modifier.height(48.dp)) {
                Text(stringResource(R.string.back_to_library))
            }
            if (isDownloading || isQueued) {
                Button(onClick = onCancel, modifier = Modifier.height(48.dp)) {
                    Text(stringResource(R.string.reader_cancel_download_action))
                }
            } else {
                Button(onClick = onDownload, modifier = Modifier.height(48.dp)) {
                    Text(stringResource(R.string.reader_download_action))
                }
            }
        }
    }
}

internal data class TabletopSplitHeightsPx(
    val topHeightPx: Int,
    val hingeHeightPx: Int,
)

internal fun computeTabletopSplitHeightsPx(
    foldTopInWindow: Int,
    foldBottomInWindow: Int,
    layoutWindowY: Int,
    totalHeightPx: Int,
): TabletopSplitHeightsPx? {
    val localFoldTop = foldTopInWindow - layoutWindowY
    val localFoldBottom = foldBottomInWindow - layoutWindowY
    if (localFoldTop <= 0 || localFoldBottom >= totalHeightPx || localFoldBottom < localFoldTop) {
        return null
    }
    return TabletopSplitHeightsPx(
        topHeightPx = localFoldTop,
        hingeHeightPx = (localFoldBottom - localFoldTop).coerceAtLeast(0),
    )
}

@Composable
internal fun TabletopSplitLayout(
    foldingFeature: androidx.window.layout.FoldingFeature?,
    topContent: @Composable () -> Unit,
    bottomContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    var layoutWindowY by remember { mutableIntStateOf(0) }
    BoxWithConstraints(
        modifier.onGloballyPositioned { coords ->
            layoutWindowY = coords.positionInWindow().y.roundToInt()
        },
    ) {
        val totalHeightPx = constraints.maxHeight
        val density = LocalDensity.current
        val fold = foldingFeature
        val split = if (fold != null) {
            computeTabletopSplitHeightsPx(
                foldTopInWindow = fold.bounds.top,
                foldBottomInWindow = fold.bounds.bottom,
                layoutWindowY = layoutWindowY,
                totalHeightPx = totalHeightPx,
            )
        } else {
            null
        }
        if (split != null) {
            val topHeightDp = with(density) { split.topHeightPx.toDp() }
            val hingeHeightDp = with(density) { split.hingeHeightPx.toDp() }
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(topHeightDp),
                ) {
                    topContent()
                }
                if (hingeHeightDp > 0.dp) {
                    Spacer(Modifier.height(hingeHeightDp))
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    bottomContent()
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    topContent()
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    bottomContent()
                }
            }
        }
    }
}

@Composable
private fun BackToReadingPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.M, vertical = Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Headphones,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(Spacing.XS))
            Text(
                text = stringResource(R.string.return_to_reading_position),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

private const val FULL_REFRESH_PHASE_MS = 150L

private enum class FullRefreshPhase {
    BLACK,
    WHITE,
}

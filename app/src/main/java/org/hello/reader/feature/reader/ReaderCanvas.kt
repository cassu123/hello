package org.hello.reader.feature.reader

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.hello.reader.BuildConfig
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.io.File
import kotlin.math.abs
import org.hello.reader.core.engine.smil.isChapterHeadingText
import org.hello.reader.core.model.ComicReadingMode
import org.hello.reader.core.model.EInkImageFilterMode
import org.hello.reader.core.model.PageTurnAnimation
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.core.model.TwoPageViewMode
import org.hello.reader.core.util.DeviceProfile
import org.hello.reader.core.util.HardwareKeyDispatcher
import org.hello.reader.core.util.ReaderPerfTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the canvas needs to draw one paragraph's decorations. */
data class ParagraphDecorations(
    val marks: Map<String, List<TextMark>>,
    val bookmarked: Set<String>,
    val selection: ReaderSelection?,
    val selectionColor: Color,
)

private fun LocaleList.toLanguageTags(): String = joinToString(",") { it.toLanguageTag() }

/** Horizontal padding [ReaderTextBlock] adds on each side; subtracted when measuring pages. */
private val BlockHorizontalPadding = 10.dp

/** Room above the text, and below it for the reader's footer line. */
internal val PageTopPadding = 20.dp
internal val PageBottomPadding = 40.dp

internal fun isSentenceResumed(elementId: String, resumedElementId: String?): Boolean {
    if (resumedElementId == null) return false
    return elementId == resumedElementId || elementId.startsWith(resumedElementId) || resumedElementId.startsWith(elementId)
}

/**
 * Shared predicate deciding whether a book is a comic / image-led book eligible for Guided Panel
 * View. Based on fixed-layout/comic metadata, plus a strict majority-of-pages full-page-image
 * fallback for reflowable image-only EPUB comics. A novel with a cover or occasional illustrations
 * never qualifies.
 */
internal fun isComicBookContent(
    isFixedLayoutOrComic: Boolean,
    sentences: List<ReaderSentenceItem>,
): Boolean {
    if (isFixedLayoutOrComic) return true
    val contentItems = sentences.filter { it.hasContent }
    if (contentItems.size < 2) return false
    val fullPageImages = contentItems.count { it.fillsPage }
    return fullPageImages >= 2 && fullPageImages * 2 > contentItems.size
}

/**
 * Tracks one-shot panel-entry edges per spread index for Guided Panel View.
 *
 * Only explicit backward step actions (stepping back past panel 1 onto the previous page) mark
 * the target spread to open at its last panel. Every other navigation (TOC, bookmark, search,
 * narration auto-follow, Full Page paging) and every mode toggle opens at panel 1.
 */
internal class GuidedEntryEdgeTracker {
    private val pendingFromEnd = mutableMapOf<Int, Boolean>()

    fun recordExplicitStep(targetSpread: Int, isBackward: Boolean) {
        if (isBackward) {
            pendingFromEnd[targetSpread] = true
        } else {
            pendingFromEnd.remove(targetSpread)
        }
    }

    fun clearAll() {
        pendingFromEnd.clear()
    }

    /** Drops stale pending marks for every spread except [spreadIndex] when the active spread changes. */
    fun retainOnly(spreadIndex: Int) {
        pendingFromEnd.keys.retainAll { it == spreadIndex }
    }

    fun shouldEnterFromEnd(spreadIndex: Int): Boolean = pendingFromEnd[spreadIndex] == true

    fun consume(spreadIndex: Int): Boolean = pendingFromEnd.remove(spreadIndex) == true
}

/**
 * Matches [stepGuidedOrTurn]: in-page panel stepping is only available while [ComicZoomState.isPanelStepActive]
 * is true (never while peeking at the full page), otherwise chevrons reflect spread bounds only.
 */
internal fun canStepGuidedComic(
    logicalDelta: Int,
    currentSpread: Int,
    spreadCount: Int,
    zoom: ComicZoomState,
): Boolean = if (logicalDelta < 0) {
    currentSpread > 0 || zoom.canStepWithinPage(-1)
} else {
    currentSpread < spreadCount - 1 || zoom.canStepWithinPage(1)
}

/**
 * Renders the book either as one continuous scroll or as swipeable pages.
 * Narration is followed in both modes: when the active sentence leaves the
 * screen, the canvas scrolls (or turns the page) to it. [scrollRequests] bring
 * an element into view on demand (jump-to from the notebook).
 * [onVisibleElementChanged] reports the first paragraph on screen, which the
 * top bar uses for its bookmark toggle. [onReadingPositionChanged] reports
 * movement after the canvas has restored its position.
 */
@Composable
fun ReaderCanvas(
    sentences: List<ReaderSentenceItem>,
    layoutMode: ReadingLayoutMode,
    style: TextStyle,
    paragraphSpacingPx: Float,
    horizontalMarginPx: Float,
    activeElementId: String?,
    activeColor: Color,
    decorations: ParagraphDecorations,
    gestures: ReaderTextGestures,
    scrollRequests: SharedFlow<ReaderScrollTarget>,
    onVisibleElementChanged: (String?) -> Unit,
    modifier: Modifier = Modifier,
    initialAnchorElementId: String? = null,
    onPageChanged: (page: Int, pageCount: Int) -> Unit = { _, _ -> },
    pageTurnAnimation: PageTurnAnimation = PageTurnAnimation.CURL,
    eInkOptimized: Boolean = false,
    twoPageViewMode: TwoPageViewMode = TwoPageViewMode.AUTO,
    backgroundColor: Color = MaterialTheme.colorScheme.background,
    resumedElementId: String? = null,
    onClearResumeHighlight: () -> Unit = {},
    onNarrationVisibilityChanged: (NarrationVisibility) -> Unit = {},
    /** The gutter between the two pages of a spread, or null when a single page or scroll is shown. */
    onSpreadGutterChanged: (Dp?) -> Unit = {},
    isFollowingNarration: Boolean = true,
    onFollowingNarrationChanged: (Boolean) -> Unit = {},
    fontFamilyName: String? = null,
    customFontUri: String? = null,
    pageProgressionDirection: String = "ltr",
    onCurrentPageHasImageChanged: (Boolean) -> Unit = {},
    eInkImageFilterMode: EInkImageFilterMode = EInkImageFilterMode.AUTO,
    comicReadingMode: ComicReadingMode = ComicReadingMode.PAGE,
    chromeVisible: Boolean = false,
    isComicBook: Boolean = isComicBookContent(isFixedLayoutOrComic = false, sentences = sentences),
    onReadingPositionChanged: (String?) -> Unit = {},
    narrationTarget: NarrationTarget? = activeElementId?.let { NarrationTarget(it, 0f) },
) {
    val currentOnSpreadGutter by rememberUpdatedState(onSpreadGutterChanged)
    if (layoutMode != ReadingLayoutMode.PAGED) {
        LaunchedEffect(Unit) { currentOnSpreadGutter(null) }
    }
    CompositionLocalProvider(LocalEInkImageFilterMode provides eInkImageFilterMode) {
        when (layoutMode) {
            ReadingLayoutMode.CONTINUOUS_SCROLL -> ContinuousCanvas(
                sentences, style, paragraphSpacingPx, horizontalMarginPx, activeElementId, initialAnchorElementId, activeColor,
                decorations, gestures, scrollRequests, onVisibleElementChanged, modifier, resumedElementId, eInkOptimized, onClearResumeHighlight,
                onNarrationVisibilityChanged, isFollowingNarration, onFollowingNarrationChanged,
                backgroundColor, pageProgressionDirection, onCurrentPageHasImageChanged, onReadingPositionChanged,
                narrationTarget,
            )
            ReadingLayoutMode.PAGED -> PagedCanvas(
                sentences, style, paragraphSpacingPx, horizontalMarginPx, activeElementId, initialAnchorElementId, activeColor,
                decorations, gestures, scrollRequests, onVisibleElementChanged, onPageChanged, pageTurnAnimation, eInkOptimized, twoPageViewMode, backgroundColor, modifier,
                resumedElementId, onClearResumeHighlight, onNarrationVisibilityChanged, currentOnSpreadGutter,
                isFollowingNarration, onFollowingNarrationChanged,
                fontFamilyName, customFontUri, pageProgressionDirection, onCurrentPageHasImageChanged,
                comicReadingMode, chromeVisible, isComicBook, onReadingPositionChanged,
                narrationTarget,
            )
        }
    }
}

enum class NarrationVisibility {
    UNRESOLVED,
    VISIBLE,
    OFF_SCREEN,
    AUTO_SCROLLING,
}

@Composable
private fun ContinuousCanvas(
    sentences: List<ReaderSentenceItem>,
    style: TextStyle,
    paragraphSpacingPx: Float,
    horizontalMarginPx: Float,
    activeElementId: String?,
    initialAnchorElementId: String?,
    activeColor: Color,
    decorations: ParagraphDecorations,
    gestures: ReaderTextGestures,
    scrollRequests: SharedFlow<ReaderScrollTarget>,
    onVisibleElementChanged: (String?) -> Unit,
    modifier: Modifier,
    resumedElementId: String?,
    eInkOptimized: Boolean,
    onClearResumeHighlight: () -> Unit,
    onNarrationVisibilityChanged: (NarrationVisibility) -> Unit,
    isFollowingNarration: Boolean,
    onFollowingNarrationChanged: (Boolean) -> Unit,
    backgroundColor: Color,
    pageProgressionDirection: String,
    onCurrentPageHasImageChanged: (Boolean) -> Unit,
    onReadingPositionChanged: (String?) -> Unit,
    narrationTarget: NarrationTarget?,
) {
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val indexById = remember(sentences) { sentences.withIndex().associate { it.value.elementId to it.index } }
    val currentOnVisible by rememberUpdatedState(onVisibleElementChanged)
    val currentOnReadingPosition by rememberUpdatedState(onReadingPositionChanged)
    val currentOnNarrationVisibilityChanged by rememberUpdatedState(onNarrationVisibilityChanged)
    val currentOnImageChanged by rememberUpdatedState(onCurrentPageHasImageChanged)
    val currentIsFollowing by rememberUpdatedState(isFollowingNarration)
    val narrationIndex = narrationTarget?.elementId?.let(indexById::get)
    val currentNarrationIndex by rememberUpdatedState(narrationIndex)
    var autoScrolling by remember(listState) { mutableStateOf(false) }
    var viewportRestored by remember(listState, indexById, initialAnchorElementId) { mutableStateOf(false) }
    val currentViewportRestored by rememberUpdatedState(viewportRestored)

    val visibleHasImage by remember(sentences, listState) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.any { info ->
                sentences.getOrNull(info.index)?.hasImage == true
            }
        }
    }
    LaunchedEffect(visibleHasImage) {
        currentOnImageChanged(visibleHasImage)
    }

    LaunchedEffect(sentences) {
        if (sentences.isNotEmpty()) {
            ReaderPerfTracker.logFirstPagesReady()
        }
    }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                onClearResumeHighlight()
                onFollowingNarrationChanged(false)
            }
        }
    }

    val narrationVisibility by remember(listState) {
        derivedStateOf {
            val index = currentNarrationIndex
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            when {
                !currentViewportRestored || index == null || visibleItems.isEmpty() -> NarrationVisibility.UNRESOLVED
                visibleItems.any { it.index == index } -> NarrationVisibility.VISIBLE
                autoScrolling && currentIsFollowing -> NarrationVisibility.AUTO_SCROLLING
                else -> NarrationVisibility.OFF_SCREEN
            }
        }
    }
    LaunchedEffect(narrationVisibility) {
        currentOnNarrationVisibilityChanged(narrationVisibility)
    }

    LaunchedEffect(listState) {
        var wasOnNarration = true
        snapshotFlow { listState.isScrollInProgress to narrationVisibility }
            .collect { (inProgress, visibility) ->
                // Resume following when a settled viewport and a resolved narration location meet.
                if (inProgress || visibility == NarrationVisibility.UNRESOLVED) return@collect
                val onNarration = visibility == NarrationVisibility.VISIBLE
                if (onNarration && !wasOnNarration && !currentIsFollowing) {
                    onFollowingNarrationChanged(true)
                }
                wasOnNarration = onNarration
            }
    }

    LaunchedEffect(listState, indexById, initialAnchorElementId) {
        initialAnchorElementId?.let(indexById::get)?.let { listState.scrollToItem(it) }
        viewportRestored = true
        var firstReport = true
        snapshotFlow { sentences.getOrNull(listState.firstVisibleItemIndex)?.elementId }
            .collect { elementId ->
                currentOnVisible(elementId)
                if (!firstReport) currentOnReadingPosition(elementId)
                firstReport = false
            }
    }
    LaunchedEffect(listState, narrationIndex, isFollowingNarration, viewportRestored) {
        if (!viewportRestored) return@LaunchedEffect
        val index = narrationIndex ?: return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
        if (isFollowingNarration && index !in visible.dropLast(1)) {
            autoScrolling = true
            try {
                listState.animateScrollToItem(index)
            } finally {
                autoScrolling = false
            }
        }
    }
    LaunchedEffect(scrollRequests, indexById) {
        scrollRequests.collect { target ->
            onFollowingNarrationChanged(!target.pauseAutoFollow)
            indexById[target.elementId]?.let { listState.animateScrollToItem(it) }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 600.dp
        val maxTextWidthPx = with(density) { 640.dp.toPx() }
        val effectiveMarginPx = if (isWideScreen && constraints.maxWidth > maxTextWidthPx) {
            ((constraints.maxWidth - maxTextWidthPx) / 2f).coerceAtLeast(horizontalMarginPx)
        } else {
            horizontalMarginPx
        }

        val isEInk = eInkOptimized || DeviceProfile.isCurrentDeviceEInk
        val isColorEInk = DeviceProfile.isCurrentDeviceColorEInk
        val isDarkPage = backgroundColor.luminance() < 0.4f
        val isRtlComic = pageProgressionDirection.equals("rtl", ignoreCase = true)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = with(density) {
                // Each text block already has its own inset, which can exceed the chosen margin.
                val outerMargin = (effectiveMarginPx.toDp() - BlockHorizontalPadding).coerceAtLeast(0.dp)
                PaddingValues(
                    start = outerMargin,
                    end = outerMargin,
                    top = PageTopPadding,
                    bottom = PageBottomPadding,
                )
            },
            verticalArrangement = Arrangement.spacedBy(with(density) { paragraphSpacingPx.toDp() }),
        ) {
            itemsIndexed(sentences, key = { _, s -> s.elementId }) { index, sentence ->
                if (!sentence.hasContent) return@itemsIndexed
                if (sentence.isChapterStart && index > 0) {
                    Spacer(Modifier.height(28.dp))
                }
                if (sentence.hasImage) {
                    val itemZoom = remember(sentence.elementId) { ComicZoomState() }
                    ReaderImageBlock(
                        sentence = sentence,
                        isFullPage = false,
                        isEInk = isEInk,
                        isColorEInk = isColorEInk,
                        isDarkPage = isDarkPage,
                        zoomState = itemZoom,
                        isRtl = isRtlComic,
                        pageGestures = gestures,
                        inlineMaxHeightPx = with(density) {
                            if (sentence.fillsPage) 560.dp.toPx() else 360.dp.toPx()
                        },
                    )
                }
                if (sentence.text.isNotBlank()) {
                    val selection = decorations.selection?.takeIf { it.sentence.elementId == sentence.elementId }?.range
                    ReaderTextBlock(
                        sentence = sentence,
                        text = ReaderTextLogic.annotate(
                            sentence.text,
                            decorations.marks[sentence.elementId].orEmpty(),
                            selection,
                            decorations.selectionColor,
                        ),
                        textOffset = 0,
                        style = style,
                        isActive = sentence.elementId == activeElementId,
                        activeColor = activeColor,
                        selection = selection,
                        gestures = gestures,
                        isBookmarked = sentence.elementId in decorations.bookmarked,
                        isResumed = isSentenceResumed(sentence.elementId, resumedElementId),
                        isEInk = isEInk,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagedCanvas(
    sentences: List<ReaderSentenceItem>,
    style: TextStyle,
    paragraphSpacingPx: Float,
    horizontalMarginPx: Float,
    activeElementId: String?,
    initialAnchorElementId: String?,
    activeColor: Color,
    decorations: ParagraphDecorations,
    gestures: ReaderTextGestures,
    scrollRequests: SharedFlow<ReaderScrollTarget>,
    onVisibleElementChanged: (String?) -> Unit,
    onPageChanged: (page: Int, pageCount: Int) -> Unit,
    pageTurnAnimation: PageTurnAnimation,
    eInkOptimized: Boolean,
    twoPageViewMode: TwoPageViewMode,
    backgroundColor: Color,
    modifier: Modifier,
    resumedElementId: String?,
    onClearResumeHighlight: () -> Unit,
    onNarrationVisibilityChanged: (NarrationVisibility) -> Unit,
    onSpreadGutterChanged: (Dp?) -> Unit,
    isFollowingNarration: Boolean,
    onFollowingNarrationChanged: (Boolean) -> Unit,
    fontFamilyName: String? = null,
    customFontUri: String? = null,
    pageProgressionDirection: String = "ltr",
    onCurrentPageHasImageChanged: (Boolean) -> Unit = {},
    comicReadingMode: ComicReadingMode = ComicReadingMode.PAGE,
    chromeVisible: Boolean = false,
    isComicBook: Boolean = false,
    onReadingPositionChanged: (String?) -> Unit,
    narrationTarget: NarrationTarget?,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val effectiveAnimation = remember(pageTurnAnimation, context, eInkOptimized) {
        effectivePageTurnAnimation(context, pageTurnAnimation, eInkOptimized)
    }
    val foldable = rememberFoldableLayoutInfo()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val cacheDir = remember(context) { context.cacheDir.resolve("reader-cache") }
    val topPaddingPx = with(density) { PageTopPadding.toPx() }
    val bottomPaddingPx = with(density) { PageBottomPadding.toPx() }
    val blockPaddingPx = with(density) { BlockHorizontalPadding.toPx() }
    val defaultInlineImageHeightPx = with(density) { 260.dp.toPx() }
    val footnoteChipPx = footnoteChipHeightPx(density)
    val isEInk = eInkOptimized || DeviceProfile.isCurrentDeviceEInk
    val isColorEInk = DeviceProfile.isCurrentDeviceColorEInk
    val isDarkPage = backgroundColor.luminance() < 0.4f
    val isRtlComic = pageProgressionDirection.equals("rtl", ignoreCase = true)
    SideEffect { HardwareKeyDispatcher.isRtl = isRtlComic }
    DisposableEffect(Unit) { onDispose { HardwareKeyDispatcher.isRtl = false } }
    val currentOnCurrentPageHasImageChanged by rememberUpdatedState(onCurrentPageHasImageChanged)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val pageWidthPx = constraints.maxWidth
        val pageHeightPx = constraints.maxHeight - topPaddingPx - bottomPaddingPx
        val isGuidedComicMode = comicReadingMode == ComicReadingMode.GUIDED_PANELS && isComicBook
        val isDualPage = !isGuidedComicMode && shouldDisplayDualPage(
            mode = twoPageViewMode,
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            isBookPosture = foldable.isBookPosture,
        )
        val hingePx = if (foldable.isBookPosture && foldable.foldingFeature != null) {
            foldable.foldingFeature.bounds.width().toFloat()
        } else 0f
        val gutterDp = if (hingePx > 0f) with(density) { hingePx.toDp().coerceAtLeast(24.dp) } else 32.dp
        DisposableEffect(isDualPage, gutterDp) {
            onSpreadGutterChanged(if (isDualPage) gutterDp else null)
            onDispose { onSpreadGutterChanged(null) }
        }
        val gutterPx = if (isDualPage) with(density) { gutterDp.toPx() } else 0f
        val effectiveMarginPx = if (pageWidthPx > with(density) { 640.dp.toPx() } && !isDualPage) {
            ((pageWidthPx - with(density) { 640.dp.toPx() }) / 2f).coerceAtLeast(horizontalMarginPx)
        } else {
            horizontalMarginPx
        }
        val textWidthPx = if (isDualPage) {
            val columnWidthPx = (pageWidthPx - 2 * (effectiveMarginPx - blockPaddingPx) - gutterPx) / 2f
            (columnWidthPx - 2 * blockPaddingPx).toInt().coerceAtLeast(1)
        } else {
            (pageWidthPx - 2 * effectiveMarginPx).toInt().coerceAtLeast(1)
        }

        // Paginating a whole book can take a while; measure off the main thread.
        val pages by produceState<List<ReaderPage>?>(
            initialValue = null,
            sentences, style, textWidthPx, pageHeightPx, paragraphSpacingPx,
            fontFamilyName, customFontUri, density.density, density.fontScale,
        ) {
            if (pageHeightPx <= 0f || textWidthPx <= 0 || sentences.isEmpty()) {
                value = emptyList()
                return@produceState
            }

            val startTime = ReaderPerfTracker.nowMs()
            val contentFingerprint = withContext(Dispatchers.Default) {
                ReaderPaginationCache.computeContentFingerprint(sentences)
            }

            val cacheParams = PaginationCacheParams(
                contentFingerprint = contentFingerprint,
                sentenceCount = sentences.size,
                textWidthPx = textWidthPx,
                pageHeightPx = pageHeightPx,
                paragraphSpacingPx = paragraphSpacingPx,
                density = density.density,
                fontScale = density.fontScale,
                fontFamilyName = fontFamilyName ?: style.fontFamily?.toString() ?: "default",
                customFontUri = customFontUri ?: "",
                fontSizeSp = style.fontSize.value,
                lineHeightSp = style.lineHeight.value,
                letterSpacingEm = style.letterSpacing.value,
                fontWeight = style.fontWeight?.weight ?: 400,
                textAlign = style.textAlign?.toString() ?: "Start",
                hyphens = style.hyphens?.toString() ?: "None",
                lineBreak = style.lineBreak?.toString() ?: "Simple",
                localeTags = (style.localeList ?: LocaleList.current).toLanguageTags(),
                appVersionCode = BuildConfig.VERSION_CODE.toLong(),
                buildFingerprint = Build.FINGERPRINT,
            )
            val key = ReaderPaginationCache.computeKey(cacheParams)

            // 1. Try reading from pagination disk cache
            val cached = withContext(Dispatchers.IO) {
                ReaderPaginationCache.load(cacheDir, key, sentences)
            }

            if (cached != null) {
                val durationMs = (ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L)
                ReaderPerfTracker.logPagination(durationMs, hit = true)
                value = cached
                ReaderPerfTracker.logFirstPagesReady()
                return@produceState
            }

            // 2. Cache miss: parallel sentence measurement using paginateParallel
            val computedPages = withContext(Dispatchers.Default) {
                ReaderPaginator.paginateParallel(
                    sentences = sentences,
                    pageHeightPx = pageHeightPx,
                    paragraphSpacingPx = paragraphSpacingPx,
                ) { chunk ->
                    val workerMeasurer = TextMeasurer(
                        fontFamilyResolver,
                        density,
                        layoutDirection,
                        0,
                    )
                    chunk.map { sentence ->
                        measureSentence(
                            measurer = workerMeasurer,
                            sentence = sentence,
                            style = style,
                            textWidthPx = textWidthPx,
                            pageHeightPx = pageHeightPx,
                            defaultInlineImageHeightPx = defaultInlineImageHeightPx,
                            paragraphSpacingPx = paragraphSpacingPx,
                            footnoteChipPx = footnoteChipPx,
                            density = density.density,
                        )
                    }
                }
            }

            val durationMs = (ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L)
            ReaderPerfTracker.logPagination(durationMs, hit = false)
            value = computedPages
            ReaderPerfTracker.logFirstPagesReady()

            // 3. Background cache write: never blocks first render
            if (computedPages.isNotEmpty()) {
                ReaderPaginationCache.saveAsync(cacheDir, key, computedPages, sentences)
            }
        }
        val current = pages
        if (current == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
            return@BoxWithConstraints
        }
        if (current.isEmpty()) return@BoxWithConstraints

        val spreadCount = if (isDualPage) ReaderPaginator.spreadCount(current.size) else current.size
        val pagerState = rememberPagerState { spreadCount }
        var curlSpreadIndex by remember { mutableIntStateOf(0) }
        val zoomStatesBySpread = remember(current, isDualPage) { mutableMapOf<Int, ComicZoomState>() }
        val zoomStateFor: (Int) -> ComicZoomState = remember(zoomStatesBySpread) {
            { idx -> zoomStatesBySpread.getOrPut(idx) { ComicZoomState() } }
        }
        val entryEdges = remember(current, isDualPage) { GuidedEntryEdgeTracker() }
        val inlineMaxImageHeightPx = (pageHeightPx * 0.72f).coerceAtLeast(120f)

        // Central spread reader
        val currentSpread = if (effectiveAnimation == PageTurnAnimation.CURL) {
            curlSpreadIndex
        } else {
            pagerState.currentPage
        }
        val activeZoom = zoomStateFor(currentSpread)

        // Any mode toggle clears pending backward entry edges so switching to Guided always starts at panel 1.
        LaunchedEffect(isGuidedComicMode) {
            entryEdges.clearAll()
            if (isGuidedComicMode) {
                activeZoom.focusEdge(fromEnd = false)
            } else {
                activeZoom.reset()
            }
        }

        LaunchedEffect(currentSpread, isGuidedComicMode) {
            entryEdges.retainOnly(currentSpread)
            val iterator = zoomStatesBySpread.keys.iterator()
            while (iterator.hasNext()) {
                val key = iterator.next()
                if (abs(key - currentSpread) > 3) {
                    iterator.remove()
                }
            }
            if (!isGuidedComicMode) {
                activeZoom.reset()
            }
        }

        // Pre-detect panels on current and adjacent comic pages off the main thread for instant transitions.
        LaunchedEffect(currentSpread, current, isGuidedComicMode, isRtlComic) {
            if (!isGuidedComicMode || isDualPage) return@LaunchedEffect
            val indicesToScan = listOf(currentSpread, currentSpread + 1, currentSpread - 1)
                .filter { it in current.indices }
            withContext(Dispatchers.Default) {
                for (idx in indicesToScan) {
                    val pageItem = current[idx]
                    if (pageItem.isFullPageImagePage) {
                        val imagePath = pageItem.fragments.firstOrNull()?.sentence?.imagePath
                        if (!imagePath.isNullOrBlank()) {
                            ComicPanelDetector.detectPanelsFromFile(File(imagePath), isRtlComic)
                        }
                    }
                }
            }
        }

        // The paragraph at the top of the current page: kept across re-pagination (font/size/width changes).
        var anchorElementId by remember(sentences) { mutableStateOf<String?>(null) }
        var lastRestoredAnchor by remember(sentences) { mutableStateOf<String?>(null) }
        var spreadRestored by remember(current, isDualPage, initialAnchorElementId) { mutableStateOf(false) }
        val currentOnVisible by rememberUpdatedState(onVisibleElementChanged)
        val currentOnReadingPosition by rememberUpdatedState(onReadingPositionChanged)
        val currentOnPage by rememberUpdatedState(onPageChanged)

        val scope = rememberCoroutineScope()

        val scrollPagerToSpread: suspend (Int, Boolean) -> Unit = remember(pagerState, spreadCount, effectiveAnimation) {
            { target, animate ->
                val clamped = target.coerceIn(0, (spreadCount - 1).coerceAtLeast(0))
                if (animate && effectiveAnimation != PageTurnAnimation.NONE) {
                    pagerState.animateScrollToPage(clamped)
                } else {
                    pagerState.scrollToPage(clamped)
                }
            }
        }

        // Helper to navigate to a target spread.
        // In CURL mode, sets curlSpreadIndex directly without touching the unattached PagerState.
        val goToSpread: (Int, Boolean) -> Unit = remember(scrollPagerToSpread, spreadCount, effectiveAnimation, scope) {
            { target, animate ->
                if (effectiveAnimation == PageTurnAnimation.CURL) {
                    curlSpreadIndex = target.coerceIn(0, (spreadCount - 1).coerceAtLeast(0))
                } else {
                    scope.launch { scrollPagerToSpread(target, animate) }
                }
            }
        }

        // When switching animation modes at runtime, carry the spread over between curlSpreadIndex and pagerState.
        var lastAnimation by remember { mutableStateOf(effectiveAnimation) }
        LaunchedEffect(effectiveAnimation) {
            if (lastAnimation != effectiveAnimation) {
                val clamped = (if (lastAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage)
                    .coerceIn(0, (spreadCount - 1).coerceAtLeast(0))
                if (effectiveAnimation == PageTurnAnimation.CURL) {
                    curlSpreadIndex = clamped
                } else {
                    pagerState.scrollToPage(clamped)
                }
                lastAnimation = effectiveAnimation
            }
        }

        val currentNarrationTarget by rememberUpdatedState(narrationTarget)
        val currentIsFollowing by rememberUpdatedState(isFollowingNarration)
        val currentOnNarrationVisibilityChanged by rememberUpdatedState(onNarrationVisibilityChanged)

        val narrationIndex = remember(current) { current?.let(::NarrationPageIndex) }
        val narrationSpread by remember(narrationIndex, isDualPage) {
            derivedStateOf {
                currentNarrationTarget?.let { narrationIndex?.pageForNarration(it.elementId, it.progress) }
                    ?.let { if (isDualPage) it / 2 else it }
            }
        }
        var autoScrolling by remember { mutableStateOf(false) }

        val narrationVisibility by remember(narrationIndex, isDualPage, effectiveAnimation, initialAnchorElementId) {
            derivedStateOf {
                val targetSpread = narrationSpread
                val spread = if (effectiveAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage
                when {
                    !spreadRestored || targetSpread == null -> NarrationVisibility.UNRESOLVED
                    targetSpread == spread -> NarrationVisibility.VISIBLE
                    autoScrolling && currentIsFollowing -> NarrationVisibility.AUTO_SCROLLING
                    else -> NarrationVisibility.OFF_SCREEN
                }
            }
        }
        LaunchedEffect(narrationVisibility) {
            currentOnNarrationVisibilityChanged(narrationVisibility)
        }

        // The curl flipper draws turns itself, so the pager does not report them as scrolling.
        var isCurling by remember(effectiveAnimation) { mutableStateOf(false) }
        LaunchedEffect(current, isDualPage, effectiveAnimation, initialAnchorElementId) {
            // Resume following only when the spread on screen and narration's spread come together
            // (narration reaches this spread, or the reader turns to narration's). A curl does not
            // move the spread until it lands, so a sentence change mid-turn must not count as arriving.
            var wasOnNarrationSpread = true
            snapshotFlow {
                val spread = if (effectiveAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage
                val inProgress = if (effectiveAnimation == PageTurnAnimation.CURL) isCurling else (pagerState.isScrollInProgress || isCurling)
                Triple(spreadRestored && !inProgress, spread, narrationSpread)
            }
                .distinctUntilChanged()
                .collect { (settled, page, targetSpread) ->
                    if (!settled || targetSpread == null) return@collect
                    val onNarrationSpread = page == targetSpread
                    if (onNarrationSpread && !wasOnNarrationSpread && !currentIsFollowing) {
                        onFollowingNarrationChanged(true)
                    }
                    wasOnNarrationSpread = onNarrationSpread
                }
        }

        LaunchedEffect(current, isDualPage, initialAnchorElementId) {
            val requestedAnchor = initialAnchorElementId?.takeIf { it != lastRestoredAnchor }
            val targetPage = (requestedAnchor ?: anchorElementId ?: initialAnchorElementId)?.let {
                narrationIndex?.pageOf(it)
            } ?: currentNarrationTarget?.let { narrationIndex?.pageForNarration(it.elementId, it.progress) } ?: 0
            val targetSpread = if (isDualPage) targetPage / 2 else targetPage
            val clamped = targetSpread.coerceIn(0, (spreadCount - 1).coerceAtLeast(0))
            if (effectiveAnimation == PageTurnAnimation.CURL) {
                curlSpreadIndex = clamped
            } else {
                pagerState.scrollToPage(clamped)
            }
            lastRestoredAnchor = initialAnchorElementId
            spreadRestored = true
        }

        // Wait for the pager's scroll to settle before reporting the restored spread.
        LaunchedEffect(current, isDualPage, effectiveAnimation, initialAnchorElementId) {
            var firstReport = true
            snapshotFlow {
                if (!spreadRestored) null
                else if (effectiveAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage
            }
                .collect { spreadIndex ->
                    if (spreadIndex == null) return@collect
                    val visiblePage = if (isDualPage) spreadIndex * 2 else spreadIndex
                    val visiblePages = (visiblePage until visiblePage + if (isDualPage) 2 else 1)
                        .mapNotNull { current.getOrNull(it) }
                    currentOnCurrentPageHasImageChanged(visiblePages.any { it.hasImages })
                    // The first paragraph that starts on screen: one continued from the previous page
                    // belongs to that page, so it would send restores and narration back a page.
                    val onScreen = visiblePages.flatMap { it.fragments }
                    anchorElementId = (onScreen.firstOrNull { it.start == 0 } ?: onScreen.firstOrNull())?.sentence?.elementId
                    currentOnVisible(anchorElementId)
                    if (!firstReport) currentOnReadingPosition(anchorElementId)
                    firstReport = false
                    currentOnPage(visiblePage, current.size)
                }
        }

        LaunchedEffect(pagerState) {
            var dragStartPage: Int? = null
            pagerState.interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> {
                        dragStartPage = pagerState.currentPage
                        onFollowingNarrationChanged(false)
                    }
                    is DragInteraction.Stop -> {
                        if (dragStartPage != null && pagerState.currentPage != dragStartPage) {
                            try {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } catch (_: Exception) {}
                            onClearResumeHighlight()
                        }
                        dragStartPage = null
                    }
                    is DragInteraction.Cancel -> {
                        dragStartPage = null
                    }
                }
            }
        }

        LaunchedEffect(current, effectiveAnimation, isDualPage, initialAnchorElementId) {
            snapshotFlow {
                narrationSpread.takeIf { spreadRestored && currentIsFollowing }
            }
                .distinctUntilChanged()
                .collectLatest { targetSpread ->
                    if (targetSpread == null || !currentIsFollowing) return@collectLatest
                    val spread = if (effectiveAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage
                    if (targetSpread != spread) {
                        if (effectiveAnimation == PageTurnAnimation.CURL) {
                            if (isCurling) {
                                snapshotFlow { isCurling }.first { !it }
                            }
                        } else {
                            if (pagerState.isScrollInProgress) {
                                snapshotFlow { pagerState.isScrollInProgress }
                                    .first { !it }
                            }
                        }
                        if (!currentIsFollowing) return@collectLatest
                        val currentSpreadNow = if (effectiveAnimation == PageTurnAnimation.CURL) curlSpreadIndex else pagerState.currentPage
                        if (targetSpread != currentSpreadNow) {
                            entryEdges.clearAll()
                            if (isGuidedComicMode) {
                                zoomStateFor(targetSpread).focusEdge(fromEnd = false)
                            }
                            if (effectiveAnimation == PageTurnAnimation.CURL) {
                                goToSpread(targetSpread, false)
                            } else {
                                autoScrolling = true
                                try {
                                    val animate = effectiveAnimation == PageTurnAnimation.SLIDE || effectiveAnimation == PageTurnAnimation.COVER
                                    scrollPagerToSpread(targetSpread, animate)
                                } finally {
                                    autoScrolling = false
                                }
                            }
                        }
                    }
                }
        }

        LaunchedEffect(scrollRequests, current, effectiveAnimation, isDualPage, spreadCount, isGuidedComicMode) {
            scrollRequests.collect { target ->
                onFollowingNarrationChanged(!target.pauseAutoFollow)
                narrationIndex?.pageForNarration(target.elementId, target.narrationProgress)?.let { targetPage ->
                    val targetSpread = if (isDualPage) targetPage / 2 else targetPage
                    entryEdges.clearAll()
                    if (isGuidedComicMode) {
                        zoomStateFor(targetSpread).focusEdge(fromEnd = false)
                    }
                    goToSpread(targetSpread, effectiveAnimation == PageTurnAnimation.SLIDE || effectiveAnimation == PageTurnAnimation.COVER)
                }
            }
        }

        val prepareGuidedTarget: (Int, Boolean) -> Unit = { target, fromEnd ->
            entryEdges.recordExplicitStep(target, isBackward = fromEnd)
            zoomStateFor(target).focusEdge(fromEnd = fromEnd)
        }

        val stepGuidedOrTurn: (Int, Boolean) -> Unit = { delta, animate ->
            val zoom = zoomStateFor(currentSpread)
            val handledInPage = !isDualPage &&
                zoom.isPanelStepActive &&
                zoom.stepPanel(delta, isRtl = isRtlComic)
            if (handledInPage) {
                try {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                } catch (_: Exception) {}
            } else {
                val target = (currentSpread + delta).coerceIn(0, spreadCount - 1)
                if (target != currentSpread) {
                    onFollowingNarrationChanged(false)
                    try {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } catch (_: Exception) {}
                    onClearResumeHighlight()
                    if (isGuidedComicMode) {
                        prepareGuidedTarget(target, delta < 0)
                    }
                    goToSpread(target, animate)
                }
            }
        }

        LaunchedEffect(pagerState, spreadCount, effectiveAnimation, activeZoom, isRtlComic, isDualPage, isGuidedComicMode) {
            if (effectiveAnimation == PageTurnAnimation.CURL) return@LaunchedEffect
            HardwareKeyDispatcher.pageTurnEvents.collect { delta ->
                stepGuidedOrTurn(delta, effectiveAnimation != PageTurnAnimation.NONE)
            }
        }

        val currentDecorations by rememberUpdatedState(decorations)
        // Left/right fifths of the screen turn pages; the middle keeps the normal tap behavior.
        val pageGestures = remember(gestures, currentSpread, pageWidthPx, effectiveAnimation, spreadCount, activeZoom, isRtlComic, isDualPage, isGuidedComicMode) {
            object : ReaderTextGestures by gestures {
                override fun onTap(positionInWindow: Offset) {
                    val zone = pageTurnZone(positionInWindow.x, pageWidthPx.toFloat())
                    if (currentDecorations.selection != null || zone == 0) {
                        gestures.onTap(positionInWindow)
                        return
                    }
                    val turnDelta = resolvePageTurnDelta(zone, isRtlComic)
                    stepGuidedOrTurn(turnDelta, effectiveAnimation != PageTurnAnimation.NONE)
                }
            }
        }

        val guidedSwipeHandler: ((Int) -> Unit)? = if (isGuidedComicMode) {
            { direction ->
                val turnDelta = resolvePageTurnDelta(direction, isRtlComic)
                stepGuidedOrTurn(turnDelta, effectiveAnimation != PageTurnAnimation.NONE)
            }
        } else {
            null
        }

        if (effectiveAnimation == PageTurnAnimation.CURL) {
            PageCurlFlipper(
                current = current,
                spreadCount = spreadCount,
                currentSpreadIndex = curlSpreadIndex,
                onTurnInitiated = { onFollowingNarrationChanged(false) },
                onCurlingChanged = { isCurling = it },
                onSpreadChanged = { target ->
                    onFollowingNarrationChanged(false)
                    onClearResumeHighlight()
                    goToSpread(target, false)
                },
                isDualPage = isDualPage,
                decorations = currentDecorations,
                style = style,
                activeElementId = activeElementId,
                activeColor = activeColor,
                gestures = gestures,
                paragraphSpacingPx = paragraphSpacingPx,
                effectiveMarginPx = effectiveMarginPx,
                blockPaddingPx = blockPaddingPx,
                gutterDp = gutterDp,
                backgroundColor = backgroundColor,
                foldable = foldable,
                isEInk = isEInk,
                onClearResumeHighlight = onClearResumeHighlight,
                haptic = haptic,
                hardwareKeyEvents = HardwareKeyDispatcher.pageTurnEvents,
                resumedElementId = resumedElementId,
                comicZoomState = activeZoom,
                isRtlComic = isRtlComic,
                isColorEInk = isColorEInk,
                inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                isGuidedComicMode = isGuidedComicMode,
                consumeEnterFromEndFor = { idx -> entryEdges.consume(idx) },
                onPrepareGuidedTarget = prepareGuidedTarget,
                zoomStateProvider = zoomStateFor,
                onGuidedSwipe = guidedSwipeHandler,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val hasActiveSelection = currentDecorations.selection != null
            val currentHasSelection by rememberUpdatedState(hasActiveSelection)
            val allowSwipePageTurn = isDualPage || !activeZoom.isPanelStepActive
            HorizontalPager(
                state = pagerState,
                reverseLayout = isRtlComic,
                userScrollEnabled = effectiveAnimation != PageTurnAnimation.NONE && allowSwipePageTurn,
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .then(
                        if (effectiveAnimation == PageTurnAnimation.NONE && shouldAllowHorizontalPageTurnDrag(hasActiveSelection) && allowSwipePageTurn) {
                            Modifier.pointerInput(spreadCount, hasActiveSelection, isRtlComic) {
                                var totalDrag = 0f
                                val swipeThreshold = 36.dp.toPx()
                                var handled = false
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        totalDrag = 0f
                                        handled = false
                                    },
                                    onDragEnd = {
                                        if (currentHasSelection) return@detectHorizontalDragGestures
                                        if (!handled && kotlin.math.abs(totalDrag) > swipeThreshold) {
                                            val delta = resolvePageTurnDelta(if (totalDrag < 0f) 1 else -1, isRtlComic)
                                            val target = (pagerState.currentPage + delta).coerceIn(0, spreadCount - 1)
                                            if (target != pagerState.currentPage) {
                                                onFollowingNarrationChanged(false)
                                                try {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } catch (_: Exception) {}
                                                onClearResumeHighlight()
                                                goToSpread(target, false)
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        totalDrag = 0f
                                        handled = false
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        if (currentHasSelection) return@detectHorizontalDragGestures
                                        change.consume()
                                        totalDrag += dragAmount
                                        if (!handled && kotlin.math.abs(totalDrag) > swipeThreshold * 2) {
                                            handled = true
                                            val delta = resolvePageTurnDelta(if (totalDrag < 0f) 1 else -1, isRtlComic)
                                            val target = (pagerState.currentPage + delta).coerceIn(0, spreadCount - 1)
                                            if (target != pagerState.currentPage) {
                                                onFollowingNarrationChanged(false)
                                                try {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } catch (_: Exception) {}
                                                onClearResumeHighlight()
                                                goToSpread(target, false)
                                            }
                                        }
                                    }
                                )
                            }
                        } else Modifier
                    ),
                beyondViewportPageCount = 1,
            ) { spreadIndex ->
                var pageOrigin by remember { mutableStateOf(Offset.Zero) }
                val pageOffset = pagerState.getOffsetDistanceInPages(spreadIndex).coerceIn(-1f, 1f)
                val spreadZIndex = if (pageOffset <= 0f) 2f else 1f
                if (isDualPage) {
                    val (leftPageIndex, rightPageIndex) = dualSpreadPageIndices(spreadIndex, isRtlComic)
                    val leftPage = current.getOrNull(leftPageIndex)
                    val rightPage = current.getOrNull(rightPageIndex)
                    val isComicSpread = leftPage?.isFullPageImagePage == true || rightPage?.isFullPageImagePage == true
                    val effectiveOuterMargin = if (isComicSpread) 4.dp else with(density) { (effectiveMarginPx - blockPaddingPx).toDp() }
                    val effectiveGutter = if (isComicSpread && !foldable.isBookPosture) 0.dp else gutterDp
                    val effectiveTopPad = if (isComicSpread) 4.dp else PageTopPadding
                    val effectiveBottomPad = if (isComicSpread) 28.dp else PageBottomPadding

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(backgroundColor)
                            .zIndex(spreadZIndex)
                    ) {
                        if (!isComicSpread) {
                            SpreadCreaseSpine(
                                foldable = foldable,
                                gutterDp = gutterDp,
                                isDark = backgroundColor.luminance() < 0.5f,
                                isEInk = isEInk,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { pageOrigin = it.positionInWindow() }
                                .pointerInput(pageGestures) { detectTapGestures { pageGestures.onTap(it + pageOrigin) } }
                                .padding(horizontal = effectiveOuterMargin)
                                .padding(top = effectiveTopPad, bottom = effectiveBottomPad),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .graphicsLayer {
                                        if (effectiveAnimation == PageTurnAnimation.COVER) {
                                            if (isRtlComic) {
                                                applyRightPageSpreadAnimation(effectiveAnimation, pageOffset, density, pageWidthPx.toFloat(), isRtl = true)
                                            } else {
                                                applyLeftPageSpreadAnimation(effectiveAnimation, pageOffset, density, pageWidthPx.toFloat())
                                            }
                                        }
                                    }
                            ) {
                                if (leftPage != null) {
                                    val leftZoom = remember(spreadIndex, "left") { ComicZoomState() }
                                    PageContent(
                                        page = leftPage,
                                        decorations = currentDecorations,
                                        style = style,
                                        activeElementId = activeElementId,
                                        activeColor = activeColor,
                                        pageGestures = pageGestures,
                                        paragraphSpacingPx = paragraphSpacingPx,
                                        density = density,
                                        resumedElementId = resumedElementId,
                                        isEInk = isEInk,
                                        isColorEInk = isColorEInk,
                                        isDarkPage = isDarkPage,
                                        comicZoomState = leftZoom,
                                        isRtlComic = isRtlComic,
                                        imageAlignment = if (leftPage.isFullPageImagePage) Alignment.CenterEnd else Alignment.Center,
                                        inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                                    )
                                }
                            }
                            if (effectiveGutter > 0.dp) {
                                Spacer(
                                    Modifier
                                        .width(effectiveGutter)
                                        .fillMaxHeight()
                                )
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .graphicsLayer {
                                        if (effectiveAnimation == PageTurnAnimation.COVER) {
                                            if (isRtlComic) {
                                                applyLeftPageSpreadAnimation(effectiveAnimation, pageOffset, density, pageWidthPx.toFloat(), isRtl = true)
                                            } else {
                                                applyRightPageSpreadAnimation(effectiveAnimation, pageOffset, density, pageWidthPx.toFloat())
                                            }
                                        }
                                    }
                            ) {
                                if (rightPage != null) {
                                    val rightZoom = remember(spreadIndex, "right") { ComicZoomState() }
                                    PageContent(
                                        page = rightPage,
                                        decorations = currentDecorations,
                                        style = style,
                                        activeElementId = activeElementId,
                                        activeColor = activeColor,
                                        pageGestures = pageGestures,
                                        paragraphSpacingPx = paragraphSpacingPx,
                                        density = density,
                                        resumedElementId = resumedElementId,
                                        isEInk = isEInk,
                                        isColorEInk = isColorEInk,
                                        isDarkPage = isDarkPage,
                                        comicZoomState = rightZoom,
                                        isRtlComic = isRtlComic,
                                        imageAlignment = if (rightPage.isFullPageImagePage) Alignment.CenterStart else Alignment.Center,
                                        inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val pageItem = current[spreadIndex]
                    val isFullComic = pageItem.isFullPageImagePage
                    val effectiveHorizontalPad = if (isFullComic) 0.dp else with(density) { (effectiveMarginPx - blockPaddingPx).toDp() }
                    val effectiveTopPad = if (isFullComic) 4.dp else PageTopPadding
                    val effectiveBottomPad = if (isFullComic) 28.dp else PageBottomPadding

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(backgroundColor)
                            .zIndex(spreadZIndex)
                            .graphicsLayer {
                                applyPageAnimation(
                                    effectiveAnimation = effectiveAnimation,
                                    pageOffset = pageOffset,
                                    density = density,
                                    width = size.width,
                                    isRtl = isRtlComic,
                                )
                            }
                            .onGloballyPositioned { pageOrigin = it.positionInWindow() }
                            .pointerInput(pageGestures) {
                                detectTapGestures { offset ->
                                    pageGestures.onTap(offset + pageOrigin)
                                }
                            }
                            .padding(horizontal = effectiveHorizontalPad)
                            .padding(top = effectiveTopPad, bottom = effectiveBottomPad),
                        verticalArrangement = Arrangement.spacedBy(with(density) { paragraphSpacingPx.toDp() }),
                    ) {
                        val pageZoom = zoomStateFor(spreadIndex)
                        PageContent(
                            page = pageItem,
                            decorations = currentDecorations,
                            style = style,
                            activeElementId = activeElementId,
                            activeColor = activeColor,
                            pageGestures = pageGestures,
                            paragraphSpacingPx = paragraphSpacingPx,
                            density = density,
                            resumedElementId = resumedElementId,
                            isEInk = isEInk,
                            isColorEInk = isColorEInk,
                            isDarkPage = isDarkPage,
                            comicZoomState = pageZoom,
                            isRtlComic = isRtlComic,
                            imageAlignment = Alignment.Center,
                            inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                            isGuidedComicMode = isGuidedComicMode,
                            consumeEnterFromEnd = { entryEdges.consume(spreadIndex) },
                            onGuidedSwipe = guidedSwipeHandler,
                            showInternalZoomPill = !isGuidedComicMode,
                        )
                    }
                }
            }
        }

        val currentPageItem = if (!isDualPage) current.getOrNull(currentSpread) else null
        if (isGuidedComicMode && currentPageItem?.isFullPageImagePage == true) {
            val leftDelta = resolvePageTurnDelta(-1, isRtlComic)
            val rightDelta = resolvePageTurnDelta(1, isRtlComic)
            ComicGuidedHudOverlay(
                pageIndex = currentSpread,
                pageCount = current.size,
                panelNumber = activeZoom.currentGuidedPanelNumber,
                totalPanels = activeZoom.detectedPanels.size,
                isPeekingFullPage = activeZoom.isPeekingFullPage,
                isRtl = isRtlComic,
                isEInk = isEInk,
                isDarkPage = isDarkPage,
                chromeVisible = chromeVisible,
                canStepLeft = canStepGuidedComic(leftDelta, currentSpread, spreadCount, activeZoom),
                canStepRight = canStepGuidedComic(rightDelta, currentSpread, spreadCount, activeZoom),
                onStepLeft = { stepGuidedOrTurn(leftDelta, effectiveAnimation != PageTurnAnimation.NONE) },
                onStepRight = { stepGuidedOrTurn(rightDelta, effectiveAnimation != PageTurnAnimation.NONE) },
                onToggleFullPagePeek = { activeZoom.toggleFullPagePeek() },
                modifier = Modifier.fillMaxSize(),
                panelRangeEnd = activeZoom.activeShot?.takeIf { it.isGroup }?.let { it.lastPanel + 1 },
                subStep = (activeZoom.activeShot?.subStep ?: 0) + 1,
                subStepCount = activeZoom.activeShot?.subStepCount ?: 1,
            )
        }
    }
}

@Composable
internal fun PageContent(
    page: ReaderPage,
    decorations: ParagraphDecorations,
    style: TextStyle,
    activeElementId: String?,
    activeColor: Color,
    pageGestures: ReaderTextGestures,
    paragraphSpacingPx: Float,
    density: androidx.compose.ui.unit.Density,
    resumedElementId: String? = null,
    isEInk: Boolean = false,
    isColorEInk: Boolean = false,
    isDarkPage: Boolean = false,
    comicZoomState: ComicZoomState = remember { ComicZoomState() },
    isRtlComic: Boolean = false,
    imageAlignment: Alignment = Alignment.Center,
    inlineMaxImageHeightPx: Float? = null,
    isGuidedComicMode: Boolean = false,
    consumeEnterFromEnd: () -> Boolean = { false },
    onGuidedSwipe: ((direction: Int) -> Unit)? = null,
    showInternalZoomPill: Boolean = true,
) {
    if (page.isFullPageImagePage) {
        val fragment = page.fragments.first()
        Box(modifier = Modifier.fillMaxSize()) {
            ReaderImageBlock(
                sentence = fragment.sentence,
                isFullPage = true,
                isEInk = isEInk,
                isColorEInk = isColorEInk,
                isDarkPage = isDarkPage,
                zoomState = comicZoomState,
                isRtl = isRtlComic,
                pageGestures = pageGestures,
                imageAlignment = imageAlignment,
                isGuidedMode = isGuidedComicMode,
                consumeEnterFromEnd = consumeEnterFromEnd,
                onGuidedSwipe = onGuidedSwipe,
                showInternalZoomPill = showInternalZoomPill,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(with(density) { paragraphSpacingPx.toDp() }),
    ) {
        page.fragments.forEach { fragment ->
            val id = fragment.sentence.elementId
            val selection = decorations.selection?.takeIf { it.sentence.elementId == id }?.range
            if (fragment.hasImage) {
                ReaderImageBlock(
                    sentence = fragment.sentence,
                    isFullPage = false,
                    isEInk = isEInk,
                    isColorEInk = isColorEInk,
                    isDarkPage = isDarkPage,
                    zoomState = comicZoomState,
                    isRtl = isRtlComic,
                    pageGestures = pageGestures,
                    imageAlignment = Alignment.Center,
                    inlineMaxHeightPx = inlineMaxImageHeightPx?.let { inlineImageMaxHeightPx(fragment.sentence, it) },
                    // The width it was measured at.
                    modifier = Modifier.padding(horizontal = BlockHorizontalPadding),
                )
            }
            if (fragment.text.isNotBlank()) {
                ReaderTextBlock(
                    sentence = fragment.sentence,
                    text = ReaderTextLogic.annotate(
                        fragment.text,
                        decorations.marks[id].orEmpty(),
                        selection,
                        decorations.selectionColor,
                        offset = fragment.start,
                    ),
                    textOffset = fragment.start,
                    style = style,
                    isActive = id == activeElementId,
                    activeColor = activeColor,
                    selection = selection,
                    gestures = pageGestures,
                    isBookmarked = fragment.isParagraphStart && id in decorations.bookmarked,
                    verticalPadding = 0.dp,
                    isResumed = isSentenceResumed(id, resumedElementId),
                    isEInk = isEInk,
                    showFootnote = fragment.showsFootnote,
                )
            }
        }
    }
}

internal fun shouldAllowHorizontalPageTurnDrag(hasActiveSelection: Boolean): Boolean = !hasActiveSelection

private fun GraphicsLayerScope.applyPageAnimation(
    effectiveAnimation: PageTurnAnimation,
    pageOffset: Float,
    density: androidx.compose.ui.unit.Density,
    width: Float,
    isRtl: Boolean = false,
) {
    if (kotlin.math.abs(pageOffset) >= 0.999f) {
        alpha = 0f
        rotationY = 0f
        translationX = 0f
        scaleX = 1f
        scaleY = 1f
        shadowElevation = 0f
        renderEffect = null
        return
    }
    val xSign = if (isRtl) -1f else 1f
    when (effectiveAnimation) {
        PageTurnAnimation.NONE -> {
            alpha = 1f
            rotationY = 0f
            translationX = 0f
            scaleX = 1f
            scaleY = 1f
            shadowElevation = 0f
            renderEffect = null
        }
        PageTurnAnimation.SLIDE -> {
            rotationY = 0f
            translationX = 0f
            scaleX = 1f
            scaleY = 1f
            shadowElevation = 0f
            renderEffect = null
            alpha = (1f - kotlin.math.abs(pageOffset) * 0.15f).coerceIn(0f, 1f)
        }
        PageTurnAnimation.COVER, PageTurnAnimation.CURL -> {
            rotationY = 0f
            scaleX = 1f
            scaleY = 1f
            renderEffect = null
            if (pageOffset < 0f) {
                // Current page sliding off over stationary page beneath
                translationX = 0f
                shadowElevation = (kotlin.math.abs(pageOffset) * 14f) * density.density
                alpha = 1f
            } else if (pageOffset > 0f) {
                // Incoming page stays stationary underneath
                translationX = -pageOffset * width * xSign
                shadowElevation = 0f
                alpha = 1f
            } else {
                translationX = 0f
                shadowElevation = 0f
                alpha = 1f
            }
        }
    }
}

private fun GraphicsLayerScope.applyLeftPageSpreadAnimation(
    effectiveAnimation: PageTurnAnimation,
    pageOffset: Float,
    density: androidx.compose.ui.unit.Density,
    spreadWidth: Float,
    isRtl: Boolean = false,
) {
    if (kotlin.math.abs(pageOffset) >= 0.999f) {
        alpha = 0f
        translationX = 0f
        rotationY = 0f
        shadowElevation = 0f
        return
    }
    val xSign = if (isRtl) -1f else 1f
    when (effectiveAnimation) {
        PageTurnAnimation.NONE, PageTurnAnimation.SLIDE -> {
            translationX = 0f
            rotationY = 0f
            alpha = 1f
            shadowElevation = 0f
        }
        PageTurnAnimation.COVER, PageTurnAnimation.CURL -> {
            if (pageOffset < 0f) {
                // Opposite page stays COMPLETELY STATIONARY!
                translationX = -pageOffset * spreadWidth * xSign
                rotationY = 0f
                alpha = 1f
                shadowElevation = 0f
            } else if (pageOffset > 0f) {
                // Underneath next spread pinned stationary
                translationX = -pageOffset * spreadWidth * xSign
                rotationY = 0f
                alpha = 1f
                shadowElevation = 0f
            } else {
                translationX = 0f
                rotationY = 0f
                alpha = 1f
                shadowElevation = 0f
            }
        }
    }
}

private fun GraphicsLayerScope.applyRightPageSpreadAnimation(
    effectiveAnimation: PageTurnAnimation,
    pageOffset: Float,
    density: androidx.compose.ui.unit.Density,
    spreadWidth: Float,
    isRtl: Boolean = false,
) {
    if (kotlin.math.abs(pageOffset) >= 0.999f) {
        alpha = 0f
        translationX = 0f
        rotationY = 0f
        shadowElevation = 0f
        return
    }
    val xSign = if (isRtl) -1f else 1f
    when (effectiveAnimation) {
        PageTurnAnimation.NONE, PageTurnAnimation.SLIDE -> {
            translationX = 0f
            rotationY = 0f
            alpha = 1f
            shadowElevation = 0f
        }
        PageTurnAnimation.COVER, PageTurnAnimation.CURL -> {
            if (pageOffset < 0f) {
                // Turning leaf slides off across spine
                val progress = -pageOffset
                translationX = -progress * (spreadWidth * 0.5f) * xSign
                rotationY = 0f
                shadowElevation = (progress * 14f) * density.density
                alpha = (1f - progress * 0.2f).coerceIn(0f, 1f)
            } else if (pageOffset > 0f) {
                // Next spread's page stationary underneath
                translationX = -pageOffset * spreadWidth * xSign
                rotationY = 0f
                alpha = 1f
                shadowElevation = 0f
            } else {
                translationX = 0f
                rotationY = 0f
                alpha = 1f
                shadowElevation = 0f
            }
        }
    }
}

/** Resolves the effective animation, honoring e-ink optimization and the system's "Remove animations" accessibility setting. */
fun effectivePageTurnAnimation(
    context: Context,
    preference: PageTurnAnimation,
    eInkOptimized: Boolean = false,
): PageTurnAnimation {
    if (eInkOptimized) {
        return PageTurnAnimation.NONE
    }
    val durationScale = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (_: Exception) {
        1f
    }
    return if (durationScale == 0f) PageTurnAnimation.NONE else preference
}

/** Determines whether the reader canvas renders a dual-page spread. */
fun shouldDisplayDualPage(
    mode: TwoPageViewMode,
    widthDp: Float,
    heightDp: Float,
    isBookPosture: Boolean,
): Boolean = when (mode) {
    TwoPageViewMode.OFF -> false
    TwoPageViewMode.ON -> true
    TwoPageViewMode.AUTO -> isBookPosture || (widthDp >= 680f && heightDp >= 480f && widthDp > heightDp)
}

/** -1 for the left fifth (previous page), +1 for the right fifth (next page), 0 for the middle. */
internal fun pageTurnZone(x: Float, width: Float): Int = when {
    width <= 0f -> 0
    x < width * 0.2f -> -1
    x > width * 0.8f -> 1
    else -> 0
}

/** Maps a horizontal tap/swipe direction (-1 left, +1 right) to a spread delta for [isRtl]. */
internal fun resolvePageTurnDelta(direction: Int, isRtl: Boolean): Int =
    if (isRtl) -direction else direction

/** Returns `(leftPageIndex, rightPageIndex)` for a dual-page spread at [spreadIndex]. */
internal fun dualSpreadPageIndices(spreadIndex: Int, isRtl: Boolean): Pair<Int, Int> =
    if (isRtl) (spreadIndex * 2 + 1) to (spreadIndex * 2) else (spreadIndex * 2) to (spreadIndex * 2 + 1)

private fun measureSentence(
    measurer: TextMeasurer,
    sentence: ReaderSentenceItem,
    style: TextStyle,
    textWidthPx: Int,
    pageHeightPx: Float,
    defaultInlineImageHeightPx: Float,
    paragraphSpacingPx: Float,
    footnoteChipPx: Float,
    density: Float = 1f,
): List<MeasuredLine> {
    if (sentence.fillsPage) {
        return listOf(MeasuredLine(0, 0, pageHeightPx, endsMidWord = false))
    }
    val imageHeightPx = if (sentence.hasImage) {
        inlineImageHeightPx(
            sentence = sentence,
            widthPx = textWidthPx.toFloat(),
            maxPx = inlineImageMaxHeightPx(sentence, (pageHeightPx * 0.72f).coerceAtLeast(120f)),
            unknownSizePx = defaultInlineImageHeightPx,
            density = density,
        )
    } else {
        0f
    }
    val lines = measureTextLines(measurer, sentence, style, textWidthPx).toMutableList()
    if (lines.isEmpty()) {
        return if (sentence.hasImage) listOf(MeasuredLine(0, 0, imageHeightPx, endsMidWord = false)) else emptyList()
    }
    if (sentence.hasImage) {
        // The image and the first line are two blocks on the page, with the paragraph gap between them.
        lines[0] = lines[0].copy(
            height = imageHeightPx + paragraphSpacingPx + ReaderPaginator.PER_BLOCK_HEIGHT_RESERVE_PX + lines[0].height,
        )
    }
    if (!sentence.footnoteText.isNullOrBlank()) {
        val lastShown = lines.indexOfLast { it.end > it.start }
        if (lastShown >= 0) lines[lastShown] = lines[lastShown].copy(height = lines[lastShown].height + footnoteChipPx)
    }
    return lines
}

private fun measureTextLines(
    measurer: TextMeasurer,
    sentence: ReaderSentenceItem,
    style: TextStyle,
    textWidthPx: Int,
): List<MeasuredLine> {
    if (sentence.text.isBlank()) return emptyList()
    val lineStyle = effectiveReaderTextStyle(sentence, style)
    val layout = measurer.measure(
        text = AnnotatedString(sentence.text),
        style = lineStyle,
        constraints = Constraints(maxWidth = textWidthPx),
    )
    return (0 until layout.lineCount).map { line ->
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line)
        MeasuredLine(
            start = start,
            end = end,
            height = layout.getLineBottom(line) - layout.getLineTop(line),
            endsMidWord = isMidWordBreak(sentence.text, end),
        )
    }
}

@Composable
internal fun SpreadCreaseSpine(
    foldable: FoldableLayoutInfo,
    gutterDp: Dp,
    isDark: Boolean,
    isEInk: Boolean,
    modifier: Modifier = Modifier,
    /** Fade the spine out at the top and bottom; off where it continues past this box. */
    fadeEnds: Boolean = false,
) {
    BoxWithConstraints(modifier) {
        val totalWidthPx = constraints.maxWidth.toFloat()
        val totalHeightPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current

        val hingeBounds = foldable.foldingFeature?.bounds
        val centerX = if (foldable.isBookPosture && hingeBounds != null && hingeBounds.width() > 0) {
            (hingeBounds.left + hingeBounds.width() / 2f).coerceIn(totalWidthPx * 0.2f, totalWidthPx * 0.8f)
        } else {
            totalWidthPx / 2f
        }

        val gutterPx = with(density) { gutterDp.toPx() }
        val halfGutter = gutterPx / 2f
        val left = centerX - halfGutter
        val right = centerX + halfGutter

        if (isEInk) {
            Canvas(Modifier.fillMaxSize()) {
                drawLine(
                    color = Color.Black.copy(alpha = 0.25f),
                    start = Offset(centerX, 0f),
                    end = Offset(centerX, totalHeightPx),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val shadowAlpha = if (isDark) 0.36f else 0.14f
                val spineColor = Color.Black

                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            spineColor.copy(alpha = shadowAlpha * 0.25f),
                            spineColor.copy(alpha = shadowAlpha),
                            spineColor.copy(alpha = shadowAlpha * 0.25f),
                            Color.Transparent,
                        ),
                        startX = left,
                        endX = right,
                    ),
                    topLeft = Offset(left, 0f),
                    size = androidx.compose.ui.geometry.Size(gutterPx, totalHeightPx),
                )

                val fadeHeight = if (fadeEnds) (totalHeightPx * 0.08f).coerceAtMost(48.dp.toPx()) else 0f
                if (fadeEnds) drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            spineColor.copy(alpha = shadowAlpha * 0.1f),
                        ),
                        startY = 0f,
                        endY = fadeHeight,
                    ),
                    topLeft = Offset(left, 0f),
                    size = androidx.compose.ui.geometry.Size(gutterPx, fadeHeight),
                )
                if (fadeEnds) drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            spineColor.copy(alpha = shadowAlpha * 0.1f),
                            Color.Transparent,
                        ),
                        startY = totalHeightPx - fadeHeight,
                        endY = totalHeightPx,
                    ),
                    topLeft = Offset(left, totalHeightPx - fadeHeight),
                    size = androidx.compose.ui.geometry.Size(gutterPx, fadeHeight),
                )

                val centerLineAlpha = if (isDark) 0.22f else 0.08f
                drawLine(
                    color = spineColor.copy(alpha = centerLineAlpha),
                    start = Offset(centerX, fadeHeight * 0.5f),
                    end = Offset(centerX, totalHeightPx - fadeHeight * 0.5f),
                    strokeWidth = 1f,
                )
            }
        }
    }
}



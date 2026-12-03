package org.hello.reader.feature.reader

import android.graphics.Matrix
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Controller/state for [PageCurlFlipper], coordinating touch drag, synthetic turns, and page capture.
 */
@Stable
class PageCurlState(
    val spreadCount: Int,
    val isDualPage: Boolean,
) {
    var isCurling by mutableStateOf(false)
        internal set

    var isForward by mutableStateOf(true)
        internal set

    var activeCorner by mutableStateOf(CurlCorner.BOTTOM_RIGHT)
        internal set

    // Current touch position in turning leaf local coordinates, updated synchronously during drag
    var touchPos by mutableStateOf(Offset.Zero)
        internal set

    // Pending target spread to prevent single-frame flash when turn finishes
    var pendingTargetSpread by mutableStateOf<Int?>(null)
        internal set

    // Animatable for smooth release flings and synthetic turns
    val animatingOffset = Animatable(Offset.Zero, Offset.VectorConverter)

    // Reusable paths & matrix to minimize allocations during draw
    internal val frontPath = Path()
    internal val flapPath = Path()
    internal val reflectedFlapPath = Path()
    internal val shadowPath = Path()
    internal val androidMatrix = Matrix()

    /**
     * Handles the start of a drag gesture synchronously based on the drag delta direction.
     * Returns true if a curl turn was initiated.
     */
    fun onDragStarted(
        downPos: Offset,
        dragDelta: Offset,
        currentSpreadIndex: Int,
        totalHeight: Float,
        leafWidth: Float,
        isRtl: Boolean = false,
    ): Boolean {
        if (abs(dragDelta.x) < 0.5f) return false
        val fwd = dragDelta.x < 0f // Physical right-to-left leaf motion
        val logicalDelta = resolvePageTurnDelta(if (fwd) 1 else -1, isRtl)
        if (logicalDelta > 0 && currentSpreadIndex >= spreadCount - 1) return false
        if (logicalDelta < 0 && currentSpreadIndex <= 0) return false

        isForward = fwd
        activeCorner = when {
            fwd && downPos.y >= totalHeight * 0.5f -> CurlCorner.BOTTOM_RIGHT
            fwd -> CurlCorner.TOP_RIGHT
            !isDualPage && downPos.y >= totalHeight * 0.5f -> CurlCorner.BOTTOM_RIGHT
            !isDualPage -> CurlCorner.TOP_RIGHT
            downPos.y >= totalHeight * 0.5f -> CurlCorner.BOTTOM_LEFT
            else -> CurlCorner.TOP_LEFT
        }

        val initialX = when {
            fwd -> leafWidth
            !isDualPage -> -leafWidth
            else -> 0f
        }
        val initialY = if (activeCorner.isBottomSide) totalHeight else 0f
        val deltaX = if (!fwd && !isDualPage) dragDelta.x * 2f else dragDelta.x
        touchPos = Offset(initialX + deltaX, initialY + dragDelta.y)
        pendingTargetSpread = currentSpreadIndex + logicalDelta
        isCurling = true
        return true
    }

    /** Updates touch position synchronously during drag frames. */
    fun onDragDelta(dragDelta: Offset, leafWidth: Float = 0f, totalHeight: Float = 0f) {
        val scaledDeltaX = if (!isForward && !isDualPage) dragDelta.x * 2f else dragDelta.x
        val next = touchPos + Offset(scaledDeltaX, dragDelta.y)
        touchPos = if (leafWidth > 0f) {
            val minX = when {
                !isForward && !isDualPage -> -leafWidth * 1.1f
                isForward -> -leafWidth * 1.3f
                else -> -leafWidth * 0.1f
            }
            val maxX = when {
                !isForward && !isDualPage -> leafWidth * 1.1f
                isForward -> leafWidth * 1.1f
                else -> leafWidth * 2.3f
            }
            val maxY = if (totalHeight > 0f) totalHeight + 100f else next.y
            Offset(next.x.coerceIn(minX, maxX), next.y.coerceIn(-100f, maxY))
        } else {
            next
        }
    }

    /**
     * Determines whether the current drag progress and velocity completes the turn.
     *
     * In single-page mode (`!isDualPage`), `CurlGeometry.compute` spans `2 * leafWidth` (`[-leafWidth, +leafWidth]`):
     * - Left-to-right (`!isForward`) scales drag delta by `2x`, so `turnAmount = 1f - progress >= 0.40f`
     *   corresponds to dragging 40% of the screen width.
     * - Right-to-left (`isForward`) tracks the lifted corner 1:1 (`1x`), so dragging 40% of the screen
     *   width corresponds to `progress >= 0.20f` (half of the `2 * leafWidth` fold span).
     */
    fun shouldCompleteTurn(progress: Float, velocityX: Float): Boolean {
        if (!isDualPage && !isForward) {
            val turnAmount = 1f - progress
            return (turnAmount >= 0.40f && velocityX >= 0f) || velocityX > 600f
        }
        val forwardThreshold = if (isDualPage) 0.40f else 0.20f
        return if (isForward) {
            (progress >= forwardThreshold && velocityX <= 0f) || velocityX < -600f
        } else {
            (progress >= 0.40f && velocityX >= 0f) || velocityX > 600f
        }
    }
}

@Composable
fun rememberPageCurlState(
    spreadCount: Int,
    isDualPage: Boolean,
): PageCurlState = remember(spreadCount, isDualPage) {
    PageCurlState(spreadCount, isDualPage)
}

@Composable
private fun rememberGraphicsLayer(): GraphicsLayer {
    val context = LocalGraphicsContext.current
    val layer = remember { context.createGraphicsLayer() }
    DisposableEffect(layer) {
        onDispose {
            context.releaseGraphicsLayer(layer)
        }
    }
    return layer
}

/**
 * Dedicated 2D paper-curl flipper composable.
 *
 * Replaces HorizontalPager for [PageTurnAnimation.CURL]:
 * - At rest, renders the current spread interactively (taps, text selection, readaloud highlight).
 * - On turn start (gesture, tap-zone, or hardware key), captures pages into [GraphicsLayer]s.
 * - Draws flat-fold geometry with dynamic perpendicular bisector, spine clamping, and realistic shadows.
 * - Works identically across all Android versions (Android 12 onn tablet through Android 15+).
 */
@Composable
fun PageCurlFlipper(
    current: List<ReaderPage>,
    spreadCount: Int,
    currentSpreadIndex: Int,
    onSpreadChanged: (Int) -> Unit,
    isDualPage: Boolean,
    decorations: ParagraphDecorations,
    style: TextStyle,
    activeElementId: String?,
    activeColor: Color,
    gestures: ReaderTextGestures,
    paragraphSpacingPx: Float,
    effectiveMarginPx: Float,
    blockPaddingPx: Float,
    gutterDp: Dp,
    backgroundColor: Color,
    foldable: FoldableLayoutInfo,
    isEInk: Boolean,
    onClearResumeHighlight: () -> Unit,
    haptic: HapticFeedback,
    hardwareKeyEvents: SharedFlow<Int>,
    modifier: Modifier = Modifier,
    resumedElementId: String? = null,
    onTurnInitiated: () -> Unit = {},
    /** True from the start of a turn until the pager lands on its spread (or the turn is cancelled). */
    onCurlingChanged: (Boolean) -> Unit = {},
    comicZoomState: ComicZoomState? = null,
    isRtlComic: Boolean = false,
    isColorEInk: Boolean = false,
    inlineMaxImageHeightPx: Float? = null,
    isGuidedComicMode: Boolean = false,
    consumeEnterFromEndFor: ((spreadIndex: Int) -> Boolean)? = null,
    onPrepareGuidedTarget: ((targetSpread: Int, fromEnd: Boolean) -> Unit)? = null,
    zoomStateProvider: ((spreadIndex: Int) -> ComicZoomState)? = null,
    onGuidedSwipe: ((direction: Int) -> Unit)? = null,
) {
    val state = rememberPageCurlState(spreadCount, isDualPage)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // GraphicsLayers to record pages without recomposing text during turns
    val currentSpreadLayer = rememberGraphicsLayer()
    val nextSpreadLayer = rememberGraphicsLayer()
    val prevSpreadLayer = rememberGraphicsLayer()

    val currentDecorations by rememberUpdatedState(decorations)
    val currentOnCurlingChanged by rememberUpdatedState(onCurlingChanged)
    LaunchedEffect(state) {
        snapshotFlow { state.isCurling }.collect { currentOnCurlingChanged(it) }
    }

    DisposableEffect(Unit) {
        onDispose {
            state.pendingTargetSpread = null
            state.isCurling = false
        }
    }

    // Clear curling state whenever the current spread index updates
    LaunchedEffect(currentSpreadIndex) {
        state.pendingTargetSpread = null
        state.isCurling = false
    }

    val noOpGestures = remember {
        object : ReaderTextGestures {
            override fun onTap(positionInWindow: Offset) {}
            override fun onDoubleTap(sentence: ReaderSentenceItem) {}
            override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
            override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
            override fun onSelectionEnd(sentence: ReaderSentenceItem, boundsInWindow: Rect) {}
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        val totalWidth = constraints.maxWidth.toFloat()
        val totalHeight = constraints.maxHeight.toFloat()
        val leafWidth = if (isDualPage) totalWidth / 2f else totalWidth
        val leafSize = Size(leafWidth, totalHeight)

        val activeZoom = zoomStateProvider?.invoke(currentSpreadIndex) ?: comicZoomState

        // Hardware keys (volume buttons or D-pad)
        LaunchedEffect(hardwareKeyEvents, currentSpreadIndex, spreadCount, leafSize, activeZoom, isRtlComic, isGuidedComicMode) {
            hardwareKeyEvents.collect { delta ->
                if (!isDualPage &&
                    activeZoom != null &&
                    activeZoom.isPanelStepActive &&
                    activeZoom.stepPanel(delta, isRtl = isRtlComic)
                ) {
                    return@collect
                }
                if (state.isCurling) return@collect
                val target = (currentSpreadIndex + delta).coerceIn(0, spreadCount - 1)
                if (target != currentSpreadIndex) {
                    onTurnInitiated()
                    try {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } catch (_: Exception) {}
                    onClearResumeHighlight()
                    if (isGuidedComicMode) {
                        onPrepareGuidedTarget?.invoke(target, delta < 0)
                    }
                    val isFwd = resolvePageTurnDelta(delta, isRtlComic) > 0
                    state.isForward = isFwd
                    state.activeCorner = when {
                        isFwd -> CurlCorner.BOTTOM_RIGHT
                        !isDualPage -> CurlCorner.BOTTOM_RIGHT
                        else -> CurlCorner.BOTTOM_LEFT
                    }
                    state.isCurling = true
                    state.pendingTargetSpread = target
                    scope.launch {
                        runSyntheticCurl(
                            state = state,
                            isForward = isFwd,
                            leafSize = leafSize,
                            onFinished = {
                                onSpreadChanged(target)
                            },
                        )
                    }
                }
            }
        }

        // Tap gestures on page zones (left/right fifths)
        var flipperOrigin by remember { mutableStateOf(Offset.Zero) }
        var flipperWidth by remember { mutableFloatStateOf(0f) }

        val pageGestures = remember(gestures, currentSpreadIndex, spreadCount, isDualPage, leafSize, activeZoom, isRtlComic, isGuidedComicMode) {
            object : ReaderTextGestures by gestures {
                override fun onTap(positionInWindow: Offset) {
                    val zone = pageTurnZone(positionInWindow.x - flipperOrigin.x, flipperWidth)
                    if (currentDecorations.selection != null || zone == 0) {
                        gestures.onTap(positionInWindow)
                        return
                    }
                    val turnDelta = resolvePageTurnDelta(zone, isRtlComic)
                    if (!isDualPage && activeZoom != null && activeZoom.isPanelStepActive) {
                        if (activeZoom.stepPanel(turnDelta, isRtl = isRtlComic)) {
                            try {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } catch (_: Exception) {}
                            return
                        }
                    }
                    if (state.isCurling) return
                    val target = (currentSpreadIndex + turnDelta).coerceIn(0, spreadCount - 1)
                    if (target != currentSpreadIndex) {
                        onTurnInitiated()
                        try {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } catch (_: Exception) {}
                        onClearResumeHighlight()
                        if (isGuidedComicMode) {
                            onPrepareGuidedTarget?.invoke(target, turnDelta < 0)
                        }
                        val isFwd = zone > 0
                        state.isForward = isFwd
                        state.activeCorner = when {
                            isFwd -> CurlCorner.BOTTOM_RIGHT
                            !isDualPage -> CurlCorner.BOTTOM_RIGHT
                            else -> CurlCorner.BOTTOM_LEFT
                        }
                        state.isCurling = true
                        state.pendingTargetSpread = target
                        scope.launch {
                            runSyntheticCurl(
                                state = state,
                                isForward = isFwd,
                                leafSize = leafSize,
                                onFinished = {
                                    onSpreadChanged(target)
                                },
                            )
                        }
                    }
                }
            }
        }

        // Detect drag gestures on the container so child long-press text selection takes precedence
        val velocityTracker = remember { VelocityTracker() }
        val isSinglePageZoomed = !isDualPage && activeZoom?.isPanelStepActive == true
        var releaseJob by remember { mutableStateOf<Job?>(null) }
        var pendingCommitTarget by remember { mutableStateOf<Int?>(null) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(currentSpreadIndex, spreadCount, currentDecorations.selection != null, leafSize, isSinglePageZoomed, isRtlComic) {
                    if (currentDecorations.selection != null || isSinglePageZoomed) return@pointerInput
                    var dragActive = false
                    var downPos = Offset.Zero
                    var pendingDragDelta = Offset.Zero

                    detectDragGestures(
                        onDragStart = { pos ->
                            if (releaseJob?.isActive == true) {
                                releaseJob?.cancel()
                                releaseJob = null
                                val toCommit = pendingCommitTarget
                                pendingCommitTarget = null
                                state.pendingTargetSpread = null
                                state.isCurling = false
                                if (toCommit != null && toCommit != currentSpreadIndex) {
                                    onTurnInitiated()
                                    onSpreadChanged(toCommit)
                                }
                            }
                            velocityTracker.resetTracking()
                            downPos = pos
                            pendingDragDelta = Offset.Zero
                            dragActive = false
                        },
                        onDrag = { change, dragAmount ->
                            // Always consume once a drag has passed touch slop so inner tap detectors never fire on release.
                            change.consume()
                            if (!dragActive) {
                                velocityTracker.addPosition(change.previousUptimeMillis, change.previousPosition)
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                pendingDragDelta += dragAmount
                                if (state.onDragStarted(
                                        downPos = downPos,
                                        dragDelta = pendingDragDelta,
                                        currentSpreadIndex = currentSpreadIndex,
                                        totalHeight = totalHeight,
                                        leafWidth = leafWidth,
                                        isRtl = isRtlComic,
                                    )
                                ) {
                                    dragActive = true
                                    onClearResumeHighlight()
                                }
                            } else {
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                state.onDragDelta(dragAmount, leafWidth, totalHeight)
                            }
                        },
                        onDragEnd = {
                            if (!dragActive) return@detectDragGestures
                            dragActive = false
                            val velocity = velocityTracker.calculateVelocity()
                            val result = CurlGeometry.compute(
                                pageSize = leafSize,
                                corner = state.activeCorner,
                                touch = state.touchPos,
                            )
                            val completesTurn = state.shouldCompleteTurn(result.progress, velocity.x)
                            val targetX = when {
                                state.isForward -> if (completesTurn) -leafWidth else leafWidth
                                !isDualPage -> if (completesTurn) leafWidth else -leafWidth
                                else -> if (completesTurn) 2f * leafWidth else 0f
                            }
                            val targetY = if (state.activeCorner.isBottomSide) totalHeight else 0f
                            val targetSpread = state.pendingTargetSpread
                            pendingCommitTarget = if (completesTurn && targetSpread != null && targetSpread != currentSpreadIndex) {
                                targetSpread
                            } else {
                                null
                            }

                            releaseJob?.cancel()
                            releaseJob = scope.launch {
                                try {
                                    state.animatingOffset.snapTo(state.touchPos)
                                    state.animatingOffset.animateTo(
                                        targetValue = Offset(targetX, targetY),
                                        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                                    ) {
                                        state.touchPos = value
                                    }
                                    val committed = pendingCommitTarget
                                    pendingCommitTarget = null
                                    if (committed != null && committed != currentSpreadIndex) {
                                        onTurnInitiated()
                                        state.pendingTargetSpread = null
                                        state.isCurling = false
                                        onSpreadChanged(committed)
                                    } else {
                                        state.pendingTargetSpread = null
                                        state.isCurling = false
                                    }
                                } catch (_: CancellationException) {
                                    state.pendingTargetSpread = null
                                    state.isCurling = false
                                } finally {
                                    if (!completesTurn || targetSpread == null || targetSpread == currentSpreadIndex) {
                                        pendingCommitTarget = null
                                        state.pendingTargetSpread = null
                                        state.isCurling = false
                                    }
                                }
                            }
                        },
                        onDragCancel = {
                            if (!dragActive) return@detectDragGestures
                            dragActive = false
                            pendingCommitTarget = null
                            val targetX = when {
                                state.isForward -> leafWidth
                                !isDualPage -> -leafWidth
                                else -> 0f
                            }
                            val targetY = if (state.activeCorner.isBottomSide) totalHeight else 0f
                            releaseJob?.cancel()
                            releaseJob = scope.launch {
                                try {
                                    state.animatingOffset.snapTo(state.touchPos)
                                    state.animatingOffset.animateTo(
                                        targetValue = Offset(targetX, targetY),
                                        animationSpec = tween(durationMillis = 200),
                                    ) {
                                        state.touchPos = value
                                    }
                                } finally {
                                    state.pendingTargetSpread = null
                                    state.isCurling = false
                                }
                            }
                        },
                    )
                }
        ) {
            // 1. Offscreen/recording layers: placed BEHIND the interactive layer with no-op semantics
            // Previous spread recorded offscreen
            if (currentSpreadIndex > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {}
                        .drawWithContent {
                            prevSpreadLayer.record {
                                this@drawWithContent.drawContent()
                            }
                        }
                ) {
                    SpreadItemContent(
                        spreadIndex = currentSpreadIndex - 1,
                        current = current,
                        isDualPage = isDualPage,
                        decorations = currentDecorations,
                        style = style,
                        activeElementId = null,
                        activeColor = activeColor,
                        pageGestures = noOpGestures,
                        paragraphSpacingPx = paragraphSpacingPx,
                        density = density,
                        resumedElementId = null,
                        isEInk = isEInk,
                        effectiveMarginPx = effectiveMarginPx,
                        blockPaddingPx = blockPaddingPx,
                        gutterDp = gutterDp,
                        backgroundColor = backgroundColor,
                        foldable = foldable,
                        comicZoomState = zoomStateProvider?.invoke(currentSpreadIndex - 1),
                        isColorEInk = isColorEInk,
                        isRtlComic = isRtlComic,
                        inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                        isGuidedComicMode = isGuidedComicMode,
                        consumeEnterFromEnd = { false },
                    )
                }
            }

            // Next spread recorded offscreen
            if (currentSpreadIndex + 1 < spreadCount) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {}
                        .drawWithContent {
                            nextSpreadLayer.record {
                                this@drawWithContent.drawContent()
                            }
                        }
                ) {
                    SpreadItemContent(
                        spreadIndex = currentSpreadIndex + 1,
                        current = current,
                        isDualPage = isDualPage,
                        decorations = currentDecorations,
                        style = style,
                        activeElementId = null,
                        activeColor = activeColor,
                        pageGestures = noOpGestures,
                        paragraphSpacingPx = paragraphSpacingPx,
                        density = density,
                        resumedElementId = null,
                        isEInk = isEInk,
                        effectiveMarginPx = effectiveMarginPx,
                        blockPaddingPx = blockPaddingPx,
                        gutterDp = gutterDp,
                        backgroundColor = backgroundColor,
                        foldable = foldable,
                        comicZoomState = zoomStateProvider?.invoke(currentSpreadIndex + 1),
                        isColorEInk = isColorEInk,
                        isRtlComic = isRtlComic,
                        inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                        isGuidedComicMode = isGuidedComicMode,
                        consumeEnterFromEnd = { false },
                    )
                }
            }

            // 2. Current spread (interactive, rendered in front of offscreen layers)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned {
                        flipperOrigin = it.positionInWindow()
                        flipperWidth = it.size.width.toFloat()
                    }
                    .drawWithContent {
                        currentSpreadLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        if (!state.isCurling) {
                            drawContent()
                        }
                    }
            ) {
                SpreadItemContent(
                    spreadIndex = currentSpreadIndex,
                    current = current,
                    isDualPage = isDualPage,
                    decorations = currentDecorations,
                    style = style,
                    activeElementId = activeElementId,
                    activeColor = activeColor,
                    pageGestures = pageGestures,
                    paragraphSpacingPx = paragraphSpacingPx,
                    density = density,
                    resumedElementId = resumedElementId,
                    isEInk = isEInk,
                    effectiveMarginPx = effectiveMarginPx,
                    blockPaddingPx = blockPaddingPx,
                    gutterDp = gutterDp,
                    backgroundColor = backgroundColor,
                    foldable = foldable,
                    comicZoomState = activeZoom,
                    isColorEInk = isColorEInk,
                    isRtlComic = isRtlComic,
                    inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                    isGuidedComicMode = isGuidedComicMode,
                    consumeEnterFromEnd = { consumeEnterFromEndFor?.invoke(currentSpreadIndex) == true },
                    onGuidedSwipe = onGuidedSwipe,
                )
            }

            // 3. Curl Canvas: purely visual overlay, drawn ONLY when curling, NO pointerInput
            if (state.isCurling) {
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            drawCurlFrame(
                                state = state,
                                currentSpreadIndex = currentSpreadIndex,
                                currentLayer = currentSpreadLayer,
                                nextLayer = if (isRtlComic) prevSpreadLayer else nextSpreadLayer,
                                prevLayer = if (isRtlComic) nextSpreadLayer else prevSpreadLayer,
                                pageSize = leafSize,
                                totalWidth = totalWidth,
                                totalHeight = totalHeight,
                                isDualPage = isDualPage,
                                backgroundColor = backgroundColor,
                                isEInk = isEInk,
                            )
                        }
                )
            }
        }
    }
}

/** Draws the animated curl frame reading state only during draw phase. */
private fun DrawScope.drawCurlFrame(
    state: PageCurlState,
    currentSpreadIndex: Int,
    currentLayer: GraphicsLayer,
    nextLayer: GraphicsLayer,
    prevLayer: GraphicsLayer,
    pageSize: Size,
    totalWidth: Float,
    totalHeight: Float,
    isDualPage: Boolean,
    backgroundColor: Color,
    isEInk: Boolean,
) {
    val touch = state.touchPos
    val corner = state.activeCorner
    val isFwd = state.isForward

    val curl = CurlGeometry.compute(
        pageSize = pageSize,
        corner = corner,
        touch = touch,
    )

    if (!curl.isCurlActive || curl.progress <= 0.001f || (state.pendingTargetSpread != null && state.pendingTargetSpread == currentSpreadIndex)) {
        if (!isDualPage && !isFwd && state.pendingTargetSpread != null && state.pendingTargetSpread != currentSpreadIndex) {
            drawLayer(prevLayer)
        } else {
            drawLayer(currentLayer)
        }
        return
    }

    val spineX = if (isDualPage) totalWidth / 2f else 0f

    // Populate reusable paths
    populatePolygonPath(curl.frontPolygon, state.frontPath)
    populatePolygonPath(curl.flapPolygon, state.flapPath)
    populatePolygonPath(curl.reflectedFlapPolygon, state.reflectedFlapPath)

    if (!isDualPage) {
        // --- SINGLE PAGE MODE ---
        // 1. Underneath page (next if fwd, curr if bwd)
        if (isFwd) {
            drawLayer(nextLayer)
        } else {
            drawLayer(currentLayer)
        }

        // 2. Soft cast shadow on under page along the fold falling toward -normal
        if (!isEInk && curl.progress < 0.99f) {
            drawFoldShadowQuad(
                start = curl.foldStart,
                end = curl.foldEnd,
                direction = -curl.foldNormal,
                width = 24.dp.toPx(),
                maxAlpha = 0.35f,
                state = state,
            )
        }

        // 3. Front of turning page (flat remaining portion)
        clipPath(state.frontPath) {
            if (isFwd) {
                drawLayer(currentLayer)
            } else {
                drawLayer(prevLayer)
            }
            if (!isEInk) {
                drawFoldShadowQuad(
                    start = curl.foldStart,
                    end = curl.foldEnd,
                    direction = curl.foldNormal,
                    width = 12.dp.toPx(),
                    maxAlpha = 0.15f,
                    state = state,
                )
            }
        }

        // 4. Back of turning page (flap)
        clipPath(state.reflectedFlapPath) {
            drawIntoCanvas { canvas ->
                canvas.save()
                curl.populateAndroidMatrix(state.androidMatrix)
                canvas.nativeCanvas.concat(state.androidMatrix)
                if (isFwd) {
                    drawLayer(currentLayer)
                } else {
                    drawLayer(prevLayer)
                }
                // Physical paper show-through blend (85% paper color)
                drawRect(color = backgroundColor.copy(alpha = 0.85f))
                canvas.restore()
            }
            if (!isEInk) {
                drawFoldShadowQuad(
                    start = curl.foldStart,
                    end = curl.foldEnd,
                    direction = curl.foldNormal,
                    width = 14.dp.toPx(),
                    maxAlpha = 0.22f,
                    state = state,
                )
                drawFoldHighlight(
                    start = curl.foldStart,
                    end = curl.foldEnd,
                    width = 2.5.dp.toPx(),
                    alpha = 0.25f,
                )
            }
        }
    } else {
        // --- TWO-PAGE SPREAD MODE ---
        // Leaf hinges at spine center spineX = totalWidth / 2f
        if (isFwd) {
            // Forward: Right page turns over center spine onto left page
            // 1. Base layer:
            // Left half shows stationary current left page
            drawLayer(currentLayer)

            // Right half shows underneath next right page
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.nativeCanvas.clipRect(spineX, 0f, totalWidth, totalHeight)
                drawLayer(nextLayer)
                canvas.restore()
            }

            // 2. Soft cast shadow on under right page along fold falling toward -normal
            if (!isEInk && curl.progress < 0.99f) {
                drawIntoCanvas { canvas ->
                    canvas.save()
                    canvas.nativeCanvas.translate(spineX, 0f)
                    drawFoldShadowQuad(
                        start = curl.foldStart,
                        end = curl.foldEnd,
                        direction = -curl.foldNormal,
                        width = 24.dp.toPx(),
                        maxAlpha = 0.35f,
                        state = state,
                    )
                    canvas.restore()
                }
            }

            // 3. Turning Leaf Front (current right page)
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.nativeCanvas.translate(spineX, 0f)
                clipPath(state.frontPath) {
                    drawIntoCanvas { c ->
                        c.save()
                        c.nativeCanvas.translate(-spineX, 0f)
                        drawLayer(currentLayer)
                        c.restore()
                    }
                    if (!isEInk) {
                        drawFoldShadowQuad(
                            start = curl.foldStart,
                            end = curl.foldEnd,
                            direction = curl.foldNormal,
                            width = 12.dp.toPx(),
                            maxAlpha = 0.15f,
                            state = state,
                        )
                    }
                }
                canvas.restore()
            }

            // 4. Turning Leaf Flap (Back face = next spread left page, unmirrored, hinged at spineX)
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.nativeCanvas.translate(spineX, 0f)
                clipPath(state.reflectedFlapPath) {
                    canvas.save()
                    curl.populateAndroidMatrix(state.androidMatrix)
                    canvas.nativeCanvas.concat(state.androidMatrix)

                    // Un-mirror horizontally across leaf center
                    canvas.nativeCanvas.scale(-1f, 1f, pageSize.width / 2f, pageSize.height / 2f)
                    drawRect(color = backgroundColor)
                    drawLayer(nextLayer)
                    canvas.restore()

                    if (!isEInk) {
                        drawFoldShadowQuad(
                            start = curl.foldStart,
                            end = curl.foldEnd,
                            direction = curl.foldNormal,
                            width = 14.dp.toPx(),
                            maxAlpha = 0.22f,
                            state = state,
                        )
                        drawFoldHighlight(
                            start = curl.foldStart,
                            end = curl.foldEnd,
                            width = 2.5.dp.toPx(),
                            alpha = 0.25f,
                        )
                    }
                }
                canvas.restore()
            }
        } else {
            // Backward: Left page turns over center spine onto right page
            // 1. Base layer:
            // Right half shows stationary current right page
            drawLayer(currentLayer)

            // Left half shows underneath previous left page
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.nativeCanvas.clipRect(0f, 0f, spineX, totalHeight)
                drawLayer(prevLayer)
                canvas.restore()
            }

            // 2. Soft cast shadow on under left page falling toward -normal
            if (!isEInk && curl.progress < 0.99f) {
                drawFoldShadowQuad(
                    start = curl.foldStart,
                    end = curl.foldEnd,
                    direction = -curl.foldNormal,
                    width = 24.dp.toPx(),
                    maxAlpha = 0.35f,
                    state = state,
                )
            }

            // 3. Turning Leaf Front (current left page)
            clipPath(state.frontPath) {
                drawLayer(currentLayer)
                if (!isEInk) {
                    drawFoldShadowQuad(
                        start = curl.foldStart,
                        end = curl.foldEnd,
                        direction = curl.foldNormal,
                        width = 12.dp.toPx(),
                        maxAlpha = 0.15f,
                        state = state,
                    )
                }
            }

            // 4. Turning Leaf Flap (Back face = prev spread right page, unmirrored, hinged at spineX)
            clipPath(state.reflectedFlapPath) {
                drawIntoCanvas { canvas ->
                    canvas.save()
                    curl.populateAndroidMatrix(state.androidMatrix)
                    canvas.nativeCanvas.concat(state.androidMatrix)

                    // Un-mirror horizontally across leaf center
                    canvas.nativeCanvas.scale(-1f, 1f, pageSize.width / 2f, pageSize.height / 2f)
                    drawRect(color = backgroundColor)
                    // Shift so previous spread's right page lines up
                    canvas.nativeCanvas.translate(-spineX, 0f)
                    drawLayer(prevLayer)
                    canvas.restore()
                }

                if (!isEInk) {
                    drawFoldShadowQuad(
                        start = curl.foldStart,
                        end = curl.foldEnd,
                        direction = curl.foldNormal,
                        width = 14.dp.toPx(),
                        maxAlpha = 0.22f,
                        state = state,
                    )
                    drawFoldHighlight(
                        start = curl.foldStart,
                        end = curl.foldEnd,
                        width = 2.5.dp.toPx(),
                        alpha = 0.25f,
                    )
                }
            }
        }
    }
}

/** Populates a reusable Path from a list of polygon vertices. */
private fun populatePolygonPath(vertices: List<Offset>, path: Path) {
    path.reset()
    if (vertices.isEmpty()) return
    path.moveTo(vertices[0].x, vertices[0].y)
    for (i in 1 until vertices.size) {
        path.lineTo(vertices[i].x, vertices[i].y)
    }
    path.close()
}

/** Draws a one-sided soft shadow quad along the fold line with linear gradient falloff. */
private fun DrawScope.drawFoldShadowQuad(
    start: Offset,
    end: Offset,
    direction: Offset,
    width: Float,
    maxAlpha: Float,
    state: PageCurlState,
    color: Color = Color.Black,
) {
    if (width <= 0f || maxAlpha <= 0f) return
    val ox = direction.x * width
    val oy = direction.y * width

    state.shadowPath.reset()
    state.shadowPath.moveTo(start.x, start.y)
    state.shadowPath.lineTo(end.x, end.y)
    state.shadowPath.lineTo(end.x + ox, end.y + oy)
    state.shadowPath.lineTo(start.x + ox, start.y + oy)
    state.shadowPath.close()

    val mid = Offset((start.x + end.x) / 2f, (start.y + end.y) / 2f)
    val gradEnd = mid + Offset(ox, oy)

    drawPath(
        path = state.shadowPath,
        brush = Brush.linearGradient(
            colors = listOf(color.copy(alpha = maxAlpha), Color.Transparent),
            start = mid,
            end = gradEnd,
        ),
    )
}

/** Draws thin specular crease highlight on the turning flap. */
private fun DrawScope.drawFoldHighlight(
    start: Offset,
    end: Offset,
    width: Float,
    alpha: Float,
) {
    drawLine(
        color = Color.White.copy(alpha = alpha),
        start = start,
        end = end,
        strokeWidth = width,
    )
}

/** Runs a 350ms synthetic curl for tap-zone or hardware-key turns. */
private suspend fun runSyntheticCurl(
    state: PageCurlState,
    isForward: Boolean,
    leafSize: Size,
    onFinished: () -> Unit,
) {
    val pageW = leafSize.width
    val pageH = leafSize.height
    val startX = when {
        isForward -> pageW
        !state.isDualPage -> -pageW
        else -> 0f
    }
    val endX = when {
        isForward -> -pageW
        !state.isDualPage -> pageW
        else -> 2f * pageW
    }
    val startY = if (state.activeCorner.isBottomSide) pageH else 0f
    val endY = if (state.activeCorner.isBottomSide) (pageH - 40f).coerceAtLeast(0f) else 40f

    try {
        state.animatingOffset.snapTo(Offset(startX, startY))
        state.touchPos = Offset(startX, startY)
        state.animatingOffset.animateTo(
            targetValue = Offset(endX, endY),
            animationSpec = tween(durationMillis = 350, easing = FastOutSlowInEasing),
        ) {
            state.touchPos = value
        }
        state.pendingTargetSpread = null
        state.isCurling = false
        onFinished()
    } catch (_: CancellationException) {
        state.pendingTargetSpread = null
        state.isCurling = false
    }
}

/** Composable rendering a spread or page content at rest with tap detection. */
@Composable
private fun SpreadItemContent(
    spreadIndex: Int,
    current: List<ReaderPage>,
    isDualPage: Boolean,
    decorations: ParagraphDecorations,
    style: TextStyle,
    activeElementId: String?,
    activeColor: Color,
    pageGestures: ReaderTextGestures,
    paragraphSpacingPx: Float,
    density: Density,
    resumedElementId: String?,
    isEInk: Boolean,
    effectiveMarginPx: Float,
    blockPaddingPx: Float,
    gutterDp: Dp,
    backgroundColor: Color,
    foldable: FoldableLayoutInfo,
    comicZoomState: ComicZoomState? = null,
    isColorEInk: Boolean = false,
    isRtlComic: Boolean = false,
    inlineMaxImageHeightPx: Float? = null,
    isGuidedComicMode: Boolean = false,
    consumeEnterFromEnd: () -> Boolean = { false },
    onGuidedSwipe: ((direction: Int) -> Unit)? = null,
) {
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }
    val isDarkPage = backgroundColor.luminance() < 0.4f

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
                ) {
                    if (leftPage != null) {
                        val leftZoom = remember(spreadIndex, "left") { ComicZoomState() }
                        PageContent(
                            page = leftPage,
                            decorations = decorations,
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
                ) {
                    if (rightPage != null) {
                        val rightZoom = remember(spreadIndex, "right") { ComicZoomState() }
                        PageContent(
                            page = rightPage,
                            decorations = decorations,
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
        val page = current.getOrNull(spreadIndex)
        val isFullComic = page?.isFullPageImagePage == true
        val effectiveHorizontalPad = if (isFullComic) 0.dp else with(density) { (effectiveMarginPx - blockPaddingPx).toDp() }
        val effectiveTopPad = if (isFullComic) 4.dp else PageTopPadding
        val effectiveBottomPad = if (isFullComic) 28.dp else PageBottomPadding
        val singleZoom = comicZoomState ?: remember(spreadIndex) { ComicZoomState() }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundColor)
                .onGloballyPositioned { pageOrigin = it.positionInWindow() }
                .pointerInput(pageGestures) { detectTapGestures { pageGestures.onTap(it + pageOrigin) } }
                .padding(horizontal = effectiveHorizontalPad)
                .padding(top = effectiveTopPad, bottom = effectiveBottomPad),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(
                with(density) { paragraphSpacingPx.toDp() }
            ),
        ) {
            if (page != null) {
                PageContent(
                    page = page,
                    decorations = decorations,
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
                    comicZoomState = singleZoom,
                    isRtlComic = isRtlComic,
                    imageAlignment = Alignment.Center,
                    inlineMaxImageHeightPx = inlineMaxImageHeightPx,
                    isGuidedComicMode = isGuidedComicMode,
                    consumeEnterFromEnd = consumeEnterFromEnd,
                    onGuidedSwipe = onGuidedSwipe,
                    showInternalZoomPill = !isGuidedComicMode,
                )
            }
        }
    }
}

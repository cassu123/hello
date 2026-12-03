package org.hello.reader.feature.reader

import android.graphics.Bitmap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.hello.reader.R
import org.hello.reader.core.model.EInkImageFilterMode
import org.hello.reader.core.util.InsufficientSpaceException

/**
 * The four panel quadrants of a comic page, supporting both LTR (Western) and RTL (Manga)
 * reading orders for guided panel-by-panel stepping on E-Ink and mobile screens.
 */
enum class ComicQuadrant(
    val normalizedFocalX: Float,
    val normalizedFocalY: Float,
) {
    TOP_LEFT(0.25f, 0.25f),
    TOP_RIGHT(0.75f, 0.25f),
    BOTTOM_LEFT(0.25f, 0.75f),
    BOTTOM_RIGHT(0.75f, 0.75f);

    companion object {
        fun order(isRtl: Boolean): List<ComicQuadrant> = if (isRtl) {
            listOf(TOP_RIGHT, TOP_LEFT, BOTTOM_RIGHT, BOTTOM_LEFT)
        } else {
            listOf(TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT)
        }
    }
}

/**
 * Pure, JVM-testable zoom & guided-panel state for comic book pages.
 *
 * - Normal Page View (`!isGuidedMode`): `scale == 1.0f` fit-to-page; double-tap (`2.0x`) or
 *   pinch-to-zoom (`1.0x..3.5x`) with clamped pan offsets and 4-quadrant stepping.
 * - Guided Panel View (`isGuidedMode`): automatically frames detected comic panels one-by-one
 *   in LTR or RTL reading order with optimal scale/offset math accounting for `ContentScale.Fit`
 *   letterboxing on phones, foldables, tablets, and E-Ink displays.
 */
@Stable
class ComicZoomState {
    var scale by mutableFloatStateOf(1f)
        private set

    var offsetX by mutableFloatStateOf(0f)
        private set

    var offsetY by mutableFloatStateOf(0f)
        private set

    var activeQuadrant by mutableStateOf<ComicQuadrant?>(null)
        private set

    var viewportWidth by mutableFloatStateOf(0f)
        private set

    var viewportHeight by mutableFloatStateOf(0f)
        private set

    var imageIntrinsicWidth by mutableFloatStateOf(0f)
        private set

    var imageIntrinsicHeight by mutableFloatStateOf(0f)
        private set

    var horizontalAlignBias by mutableFloatStateOf(0f)
        private set

    var detectedPanels by mutableStateOf<List<NormalizedPanelRect>>(emptyList())
        private set

    var activePanelIndex by mutableIntStateOf(-1)
        private set

    var isGuidedMode by mutableStateOf(false)
        private set

    var isPeekingFullPage by mutableStateOf(false)
        private set

    var isManualZoom by mutableStateOf(false)
        private set

    var isGestureInteracting by mutableStateOf(false)
        internal set

    /** True while the reader has dragged the camera off the focused panel to see past its edge. */
    var isPeekPanned by mutableStateOf(false)
        private set

    /** Screen pixels per millimetre (0 = unknown, then the camera keeps its legacy rules). */
    var pxPerMmX by mutableFloatStateOf(0f)
        private set
    var pxPerMmY by mutableFloatStateOf(0f)
        private set

    /** Pixels of real page detail across the page's width (0 = unknown, no detail cap). */
    var detailWidth by mutableFloatStateOf(0f)
        private set

    /** Reading direction, for the order of steps through a wide panel. */
    var isRtl by mutableStateOf(false)
        private set

    /** The planned camera positions for this page (see [ComicCameraPlanner]). */
    var shots by mutableStateOf<List<CameraShot>>(emptyList())
        private set

    var activeShotIndex by mutableIntStateOf(-1)
        private set

    val activeShot: CameraShot?
        get() = shots.getOrNull(activeShotIndex)

    val isZoomed: Boolean
        get() = scale > ZOOM_THRESHOLD

    /**
     * True when panel-by-panel stepping owns tap zones and horizontal swipes: either Guided Panel
     * View is focused on a detected panel (even if a wide strip fits at 1.0× scale) and not peeking
     * at the full page, or Normal Page View is manually zoomed in.
     */
    val isPanelStepActive: Boolean
        get() = if (isGuidedMode && detectedPanels.size > 1) {
            activePanelIndex in detectedPanels.indices && !isPeekingFullPage
        } else {
            isZoomed
        }

    val hasDetectedPanels: Boolean
        get() = detectedPanels.isNotEmpty()

    val totalPanelCount: Int
        get() = if (detectedPanels.isNotEmpty()) detectedPanels.size else 4

    /** 1-based panel index when focused on a detected panel, or null when at full-page overview. */
    val currentGuidedPanelNumber: Int?
        get() = if (detectedPanels.isNotEmpty() && activePanelIndex in detectedPanels.indices && !isPeekingFullPage) {
            activePanelIndex + 1
        } else {
            null
        }

    fun updateViewport(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val changed = abs(viewportWidth - width) > 0.5f || abs(viewportHeight - height) > 0.5f
        viewportWidth = width
        viewportHeight = height
        if (changed) replan()
        if (isGuidedMode && !isPeekingFullPage && !isManualZoom && activePanelIndex in detectedPanels.indices) {
            if (changed || !isZoomed) {
                applyActiveShot()
            }
        } else {
            clampOffsets()
        }
    }

    /** Tells the camera the screen's physical pixel density, so it can judge readable zoom. */
    fun updateDisplayDensity(pxPerMmX: Float, pxPerMmY: Float) {
        if (pxPerMmX <= 0f || pxPerMmY <= 0f) return
        if (abs(this.pxPerMmX - pxPerMmX) < 0.01f && abs(this.pxPerMmY - pxPerMmY) < 0.01f) return
        this.pxPerMmX = pxPerMmX
        this.pxPerMmY = pxPerMmY
        replanAndReframe()
    }

    /** Tells the camera how much real detail the page has (its width in source pixels). */
    fun updateDetailWidth(width: Float) {
        if (width <= 0f || abs(detailWidth - width) < 0.5f) return
        detailWidth = width
        replanAndReframe()
    }

    fun updateImageGeometry(width: Float, height: Float, alignBias: Float = 0f) {
        if (width <= 0f || height <= 0f) return
        val changed = abs(imageIntrinsicWidth - width) > 0.5f ||
            abs(imageIntrinsicHeight - height) > 0.5f ||
            abs(horizontalAlignBias - alignBias) > 0.01f
        imageIntrinsicWidth = width
        imageIntrinsicHeight = height
        horizontalAlignBias = alignBias.coerceIn(-1f, 1f)
        if (changed) replanAndReframe()
    }

    fun reset() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        activeQuadrant = null
        activePanelIndex = -1
        activeShotIndex = -1
        isPeekingFullPage = false
        isManualZoom = false
        isPeekPanned = false
    }

    fun resetForPageChange() {
        reset()
        detectedPanels = emptyList()
        shots = emptyList()
    }

    fun configureGuidedMode(
        enabled: Boolean,
        panels: List<NormalizedPanelRect>,
        enterFromEnd: Boolean = false,
        isRtl: Boolean = this.isRtl,
    ) {
        val wasGuided = isGuidedMode
        val panelsChanged = detectedPanels != panels || this.isRtl != isRtl
        detectedPanels = panels
        this.isRtl = isRtl
        if (panelsChanged) replan()
        isGuidedMode = enabled
        if (!enabled) {
            if (wasGuided) {
                reset()
            } else {
                activePanelIndex = -1
                isPeekingFullPage = false
            }
            return
        }
        isManualZoom = false
        if (panels.isEmpty()) {
            activePanelIndex = -1
            isPeekingFullPage = false
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            return
        }
        if (isPeekingFullPage && !panelsChanged) {
            activePanelIndex = activePanelIndex.coerceIn(0, panels.lastIndex)
            activeShotIndex = firstShotOf(activePanelIndex)
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            return
        }
        if (!wasGuided || panelsChanged || activePanelIndex !in panels.indices) {
            focusShot(if (enterFromEnd) shots.lastIndex else 0)
        } else {
            applyActiveShot()
        }
    }

    /** Shows panel [index] (the first step of it, or the group it belongs to). */
    fun focusPanel(index: Int) {
        if (index !in detectedPanels.indices) return
        focusShot(firstShotOf(index))
    }

    /** Shows the planned camera position [index]. */
    fun focusShot(index: Int) {
        val shot = shots.getOrNull(index) ?: return
        activeShotIndex = index
        activePanelIndex = shot.firstPanel
        activeQuadrant = null
        isPeekingFullPage = false
        isManualZoom = false
        isPeekPanned = false
        applyActiveShot()
    }

    /**
     * Drags the camera off the focused panel by ([dx], [dy]) so text cut off at a panel edge can be
     * read. Stays inside the page image; [returnToPanel] brings the camera back.
     */
    fun peekPan(dx: Float, dy: Float) {
        if (!isPanelStepActive || viewportWidth <= 0f || viewportHeight <= 0f) return
        val (drawnW, drawnH) = drawnImageSize()
        val imgCenterOffsetX = (viewportWidth - drawnW) * 0.5f * horizontalAlignBias
        offsetX = if (drawnW * scale <= viewportWidth) {
            -imgCenterOffsetX * scale
        } else {
            val minOx = viewportWidth * 0.5f - (imgCenterOffsetX + drawnW * 0.5f) * scale
            val maxOx = -viewportWidth * 0.5f - (imgCenterOffsetX - drawnW * 0.5f) * scale
            (offsetX + dx).coerceIn(minOx, maxOx)
        }
        offsetY = if (drawnH * scale <= viewportHeight) {
            0f
        } else {
            val maxOy = (drawnH * scale - viewportHeight) * 0.5f
            (offsetY + dy).coerceIn(-maxOy, maxOy)
        }
        isPeekPanned = true
    }

    /** Puts the camera back on the focused panel after [peekPan]. Does nothing otherwise. */
    fun returnToPanel() {
        if (!isPeekPanned) return
        isPeekPanned = false
        if (isPanelStepActive) applyActiveShot()
    }

    fun focusEdge(fromEnd: Boolean) {
        if (!isGuidedMode || detectedPanels.isEmpty()) return
        focusShot(if (fromEnd) shots.lastIndex else 0)
    }

    fun toggleFullPagePeek() {
        if (!isGuidedMode || detectedPanels.isEmpty()) return
        if (isPeekingFullPage) {
            isPeekingFullPage = false
            isManualZoom = false
            val target = activePanelIndex.coerceIn(0, detectedPanels.lastIndex)
            activePanelIndex = target
            if (activeShot?.let { target in it.firstPanel..it.lastPanel } != true) {
                activeShotIndex = firstShotOf(target)
            }
            applyActiveShot()
        } else {
            isPeekingFullPage = true
            isManualZoom = false
            isPeekPanned = false
            scale = 1f
            offsetX = 0f
            offsetY = 0f
        }
    }

    fun zoomToQuadrant(quadrant: ComicQuadrant, targetScale: Float = DEFAULT_DOUBLE_TAP_SCALE) {
        scale = targetScale.coerceIn(MIN_SCALE, MAX_SCALE)
        activeQuadrant = quadrant
        isManualZoom = true
        if (viewportWidth > 0f && viewportHeight > 0f) {
            offsetX = (0.5f - quadrant.normalizedFocalX) * viewportWidth * scale
            offsetY = (0.5f - quadrant.normalizedFocalY) * viewportHeight * scale
            clampOffsets()
        }
    }

    fun onDoubleTap(tapX: Float, tapY: Float, width: Float, height: Float) {
        if (width > 0f && height > 0f) {
            viewportWidth = width
            viewportHeight = height
        }
        if (isGuidedMode && detectedPanels.isNotEmpty()) {
            if (isManualZoom) {
                focusPanel(activePanelIndex.coerceIn(0, detectedPanels.lastIndex))
            } else {
                toggleFullPagePeek()
            }
            return
        }
        if (isZoomed) {
            reset()
            return
        }
        val targetScale = DEFAULT_DOUBLE_TAP_SCALE
        scale = targetScale
        isManualZoom = true
        if (viewportWidth > 0f && viewportHeight > 0f) {
            val normX = (tapX / viewportWidth).coerceIn(0f, 1f)
            val normY = (tapY / viewportHeight).coerceIn(0f, 1f)
            activeQuadrant = nearestQuadrant(normX, normY)
            offsetX = (viewportWidth * 0.5f - tapX) * targetScale
            offsetY = (viewportHeight * 0.5f - tapY) * targetScale
            clampOffsets()
        } else {
            activeQuadrant = ComicQuadrant.TOP_LEFT
        }
    }

    fun onPinchZoom(
        zoomChange: Float,
        panChangeX: Float,
        panChangeY: Float,
        centroidX: Float,
        centroidY: Float,
    ) {
        isPeekPanned = false
        val oldScale = scale
        val nextScale = (oldScale * zoomChange).coerceIn(MIN_SCALE, pinchMaxScale())
        if (nextScale <= ZOOM_THRESHOLD && zoomChange <= 1f) {
            if (isGuidedMode && detectedPanels.isNotEmpty()) {
                isPeekingFullPage = true
                isManualZoom = false
                scale = 1f
                offsetX = 0f
                offsetY = 0f
            } else {
                reset()
            }
            return
        }
        scale = nextScale
        isManualZoom = true
        isPeekingFullPage = false
        if (viewportWidth > 0f && viewportHeight > 0f && oldScale > 0f) {
            val ratio = nextScale / oldScale
            val cx = centroidX - viewportWidth * 0.5f
            val cy = centroidY - viewportHeight * 0.5f
            offsetX = (offsetX - cx) * ratio + cx + panChangeX
            offsetY = (offsetY - cy) * ratio + cy + panChangeY
            clampOffsets()
            activeQuadrant = nearestQuadrantFromOffset()
        } else {
            offsetX += panChangeX
            offsetY += panChangeY
        }
    }

    fun onPan(dx: Float, dy: Float) {
        if (!isZoomed) return
        offsetX += dx
        offsetY += dy
        clampOffsets()
        activeQuadrant = nearestQuadrantFromOffset()
    }

    /**
     * Steps panel-by-panel.
     *
     * - In Guided Panel Mode with detected panels: advances to the next/previous panel and returns
     *   `true`; when stepping past the last panel (or before the first), returns `false` so the
     *   caller turns to the next/previous page.
     * - In Normal Page View (zoomed manually): steps across the 4 quadrants in LTR/RTL order and
     *   resets to `1.0x` returning `false` when stepping past the final quadrant.
     */
    fun stepPanel(delta: Int, isRtl: Boolean = false): Boolean {
        if (delta == 0) return false
        if (isGuidedMode && detectedPanels.isNotEmpty()) {
            val step = if (delta > 0) 1 else -1
            val nextIndex = if (activeShotIndex < 0) {
                if (step > 0) 0 else shots.lastIndex
            } else {
                activeShotIndex + step
            }
            return if (nextIndex in shots.indices) {
                focusShot(nextIndex)
                true
            } else {
                false
            }
        }
        if (!isZoomed) return false
        val order = ComicQuadrant.order(isRtl)
        val current = activeQuadrant ?: nearestQuadrantFromOffset()
        val currentIndex = order.indexOf(current).coerceAtLeast(0)
        val nextIndex = currentIndex + if (delta > 0) 1 else -1
        return if (nextIndex in order.indices) {
            zoomToQuadrant(order[nextIndex], targetScale = scale.coerceAtLeast(DEFAULT_DOUBLE_TAP_SCALE))
            true
        } else {
            reset()
            false
        }
    }

    fun currentPanelNumber(isRtl: Boolean = false): Int? {
        if (isGuidedMode && detectedPanels.isNotEmpty()) {
            return currentGuidedPanelNumber
        }
        if (!isZoomed) return null
        val order = ComicQuadrant.order(isRtl)
        val current = activeQuadrant ?: nearestQuadrantFromOffset()
        val idx = order.indexOf(current)
        return if (idx >= 0) idx + 1 else 1
    }

    /** Whether stepping can go further in [delta]'s direction within this page. */
    fun canStepWithinPage(delta: Int): Boolean =
        isPanelStepActive && if (delta < 0) activeShotIndex > 0 else activeShotIndex in 0 until shots.lastIndex

    private fun geometry(): CameraGeometry {
        val (drawnW, drawnH) = drawnImageSize()
        return CameraGeometry(
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            drawnWidth = if (viewportWidth > 0f) drawnW else 0f,
            drawnHeight = if (viewportHeight > 0f) drawnH else 0f,
            horizontalAlignBias = horizontalAlignBias,
            pxPerMmX = pxPerMmX,
            pxPerMmY = pxPerMmY,
            detailWidth = detailWidth,
        )
    }

    /** Largest zoom the camera frames panels with on this screen. */
    fun framingMaxScale(): Float = ComicCameraPlanner.maxScale(geometry())

    private fun pinchMaxScale(): Float = max(MAX_SCALE, framingMaxScale())

    /** First planned shot that shows panel [panel]. */
    private fun firstShotOf(panel: Int): Int {
        val idx = shots.indexOfFirst { panel in it.firstPanel..it.lastPanel }
        return if (idx >= 0) idx else 0
    }

    /**
     * Re-plans the shots for the current screen and page, keeping the reader on the same panel.
     * A panel that is still stepped the same way keeps its step; otherwise it restarts at its first.
     */
    private fun replan() {
        val old = activeShot
        shots = ComicCameraPlanner.plan(detectedPanels, geometry(), isRtl)
        if (activeShotIndex < 0 || activePanelIndex !in detectedPanels.indices) return
        val panel = activePanelIndex
        val same = if (old != null && old.isStepped) {
            shots.indexOfFirst { it.firstPanel == panel && it.subStepCount == old.subStepCount && it.subStep == old.subStep }
        } else {
            -1
        }
        activeShotIndex = if (same >= 0) same else firstShotOf(panel)
        activePanelIndex = shots[activeShotIndex].firstPanel
    }

    private fun replanAndReframe() {
        replan()
        if (isGuidedMode && !isPeekingFullPage && !isManualZoom && activePanelIndex in detectedPanels.indices) {
            applyActiveShot()
        }
    }

    private fun applyActiveShot() {
        isPeekPanned = false
        val shot = activeShot
        if (shot == null) {
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            return
        }
        scale = shot.scale
        offsetX = shot.offsetX
        offsetY = shot.offsetY
    }

    /** The page image's size on screen at scale 1 under ContentScale.Fit (the viewport if unknown). */
    private fun drawnImageSize(): Pair<Float, Float> {
        if (imageIntrinsicWidth <= 0f || imageIntrinsicHeight <= 0f) return viewportWidth to viewportHeight
        val fitScale = minOf(viewportWidth / imageIntrinsicWidth, viewportHeight / imageIntrinsicHeight)
        return (imageIntrinsicWidth * fitScale).coerceAtLeast(1f) to (imageIntrinsicHeight * fitScale).coerceAtLeast(1f)
    }

    private fun clampOffsets() {
        if (scale <= 1f || viewportWidth <= 0f || viewportHeight <= 0f) {
            offsetX = 0f
            offsetY = 0f
            return
        }
        val maxX = (viewportWidth * (scale - 1f)) * 0.5f
        val maxY = (viewportHeight * (scale - 1f)) * 0.5f
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }

    private fun nearestQuadrantFromOffset(): ComicQuadrant {
        if (viewportWidth <= 0f || viewportHeight <= 0f || scale <= 0f) {
            return ComicQuadrant.TOP_LEFT
        }
        val focalX = (0.5f - offsetX / (viewportWidth * scale)).coerceIn(0f, 1f)
        val focalY = (0.5f - offsetY / (viewportHeight * scale)).coerceIn(0f, 1f)
        return nearestQuadrant(focalX, focalY)
    }

    private fun nearestQuadrant(normX: Float, normY: Float): ComicQuadrant = when {
        normX < 0.5f && normY < 0.5f -> ComicQuadrant.TOP_LEFT
        normX >= 0.5f && normY < 0.5f -> ComicQuadrant.TOP_RIGHT
        normX < 0.5f -> ComicQuadrant.BOTTOM_LEFT
        else -> ComicQuadrant.BOTTOM_RIGHT
    }

    companion object {
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 3.5f
        const val DEFAULT_DOUBLE_TAP_SCALE = 2.0f
        private const val ZOOM_THRESHOLD = 1.02f
    }
}

/**
 * CompositionLocal propagating the user's [EInkImageFilterMode] to every [ReaderImageBlock]
 * inside `ReaderCanvas` (paged, page-curl spread, and continuous scroll) without wiring
 * parameters through `PageCurlFlipper`.
 */
val LocalEInkImageFilterMode = compositionLocalOf { EInkImageFilterMode.AUTO }

/**
 * Returns an image [ColorMatrix] tuned for E-Ink displays, or `null` for standard LCD/OLED screens
 * or when [filterMode] is [EInkImageFilterMode.ORIGINAL].
 *
 * - [EInkImageFilterMode.VIVID_COLOR] (or [EInkImageFilterMode.AUTO] when [isColorEInk] is true,
 *   e.g. Onyx Boox Go Color 7 Kaleido 3): applies a contrast curve combined with a 1.18x saturation
 *   boost so 150 PPI CFA comic art and ink lines stay crisp and vivid without muddying paper white.
 * - [EInkImageFilterMode.CRISP_INK] (or [EInkImageFilterMode.AUTO] on monochrome E-Ink): applies
 *   a luminance contrast curve (`1.18x` when explicitly selected on light pages, `1.15x` auto)
 *   for sharp black linework and clean paper white.
 */
fun eInkComicColorMatrix(
    isEInk: Boolean,
    isColorEInk: Boolean,
    isDarkPage: Boolean = false,
    filterMode: EInkImageFilterMode = EInkImageFilterMode.AUTO,
): ColorMatrix? {
    if (!isEInk || filterMode == EInkImageFilterMode.ORIGINAL) return null
    val useVividColor = when (filterMode) {
        EInkImageFilterMode.VIVID_COLOR -> true
        EInkImageFilterMode.CRISP_INK -> false
        EInkImageFilterMode.AUTO -> isColorEInk
        EInkImageFilterMode.ORIGINAL -> return null
    }
    if (useVividColor) {
        val contrast = if (isDarkPage) 1.10f else 1.12f
        val translate = 127.5f * (1f - contrast)
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        val saturationMatrix = ColorMatrix().apply { setToSaturation(1.18f) }
        saturationMatrix.timesAssign(contrastMatrix)
        return saturationMatrix
    }
    val contrast = when {
        filterMode == EInkImageFilterMode.CRISP_INK && !isDarkPage -> 1.18f
        isDarkPage -> 1.12f
        else -> 1.15f
    }
    val translate = 127.5f * (1f - contrast)
    return ColorMatrix(
        floatArrayOf(
            contrast, 0f, 0f, 0f, translate,
            0f, contrast, 0f, 0f, translate,
            0f, 0f, contrast, 0f, translate,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
}

/**
 * Renders either a full-page comic panel or an inline EPUB 3 illustration with Coil.
 *
 * Supports double-tap zoom, pinch-to-zoom, clamped pan, automatic Guided Panel View with
 * smooth LCD/OLED transitions or 0ms E-Ink snaps, Onyx Boox Go Color 7 / Kaleido 3 color &
 * contrast tuning, and retryable error recovery.
 */
@Composable
fun ReaderImageBlock(
    sentence: ReaderSentenceItem,
    isFullPage: Boolean,
    isEInk: Boolean,
    isColorEInk: Boolean,
    isDarkPage: Boolean,
    zoomState: ComicZoomState,
    isRtl: Boolean,
    pageGestures: ReaderTextGestures,
    modifier: Modifier = Modifier,
    imageAlignment: Alignment = Alignment.Center,
    inlineMaxHeightPx: Float? = null,
    onTapZoneWhileZoomed: ((zone: Int) -> Unit)? = null,
    eInkImageFilterMode: EInkImageFilterMode = LocalEInkImageFilterMode.current,
    isGuidedMode: Boolean = false,
    consumeEnterFromEnd: () -> Boolean = { false },
    onGuidedSwipe: ((direction: Int) -> Unit)? = null,
    showInternalZoomPill: Boolean = true,
) {
    val path = sentence.imagePath ?: return
    val context = LocalContext.current
    val density = LocalDensity.current
    val currentZoomState by rememberUpdatedState(zoomState)
    val currentGestures by rememberUpdatedState(pageGestures)
    val currentOnZoneTap by rememberUpdatedState(onTapZoneWhileZoomed)
    val currentOnGuidedSwipe by rememberUpdatedState(onGuidedSwipe)
    val currentConsumeEnterFromEnd by rememberUpdatedState(consumeEnterFromEnd)
    val currentIsRtl by rememberUpdatedState(isRtl)

    val colorMatrix = remember(isEInk, isColorEInk, isDarkPage, eInkImageFilterMode) {
        eInkComicColorMatrix(
            isEInk = isEInk,
            isColorEInk = isColorEInk,
            isDarkPage = isDarkPage,
            filterMode = eInkImageFilterMode,
        )
    }
    val colorFilter = remember(colorMatrix) { colorMatrix?.let { ColorFilter.colorMatrix(it) } }

    var retryAttempt by remember(path) { mutableIntStateOf(0) }
    val imageRequest = remember(path, isEInk, context, retryAttempt) {
        ImageRequest.Builder(context)
            .data(File(path))
            .crossfade(!isEInk)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .allowHardware(false)
            .size(2048, 3072)
            .precision(Precision.INEXACT)
            .setParameter("retry", retryAttempt, memoryCacheKey = null)
            .memoryCachePolicy(if (retryAttempt > 0) CachePolicy.WRITE_ONLY else CachePolicy.ENABLED)
            .build()
    }
    val painter = rememberAsyncImagePainter(model = imageRequest)
    val errorState = painter.state as? AsyncImagePainter.State.Error

    var blockOrigin by remember { mutableStateOf(Offset.Zero) }

    if (!isFullPage) {
        BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            val widthPx = constraints.maxWidth.toFloat()
            val heightDp = with(density) {
                inlineImageHeightPx(
                    sentence = sentence,
                    widthPx = widthPx,
                    maxPx = inlineMaxHeightPx,
                    unknownSizePx = 260.dp.toPx(),
                    density = density.density,
                ).toDp()
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heightDp)
                    .clipToBounds()
                    .onGloballyPositioned { coords -> blockOrigin = coords.positionInWindow() }
                    .pointerInput(sentence.elementId) {
                        detectTapGestures(
                            onTap = { localPos -> currentGestures.onTap(localPos + blockOrigin) },
                        )
                    },
            ) {
                if (errorState != null) {
                    ImageLoadErrorNotice(
                        path = path,
                        sentence = sentence,
                        throwable = errorState.result.throwable,
                        isDarkPage = isDarkPage,
                        onRetry = { retryAttempt++ },
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    Image(
                        painter = painter,
                        contentDescription = sentence.imageAlt ?: sentence.chapterTitle,
                        alignment = imageAlignment,
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        return
    }

    val alignBias = when (imageAlignment) {
        Alignment.CenterStart -> -1f
        Alignment.CenterEnd -> 1f
        else -> 0f
    }
    val painterIntrinsic = painter.intrinsicSize
    val intrinsicW = when {
        painterIntrinsic.isSpecified && painterIntrinsic.width > 0f -> painterIntrinsic.width
        (sentence.imageWidth ?: 0) > 0 -> sentence.imageWidth!!.toFloat()
        else -> 0f
    }
    val intrinsicH = when {
        painterIntrinsic.isSpecified && painterIntrinsic.height > 0f -> painterIntrinsic.height
        (sentence.imageHeight ?: 0) > 0 -> sentence.imageHeight!!.toFloat()
        else -> 0f
    }
    // The same ReaderImageBlock can be handed a different page's ComicZoomState without changing size
    // (the curl flipper's leaves, reused pager pages), so push the measured size and image geometry
    // into whichever state it holds now, not only when the size changes.
    var blockSize by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(zoomState, blockSize) {
        if (blockSize.width > 0 && blockSize.height > 0) {
            zoomState.updateViewport(blockSize.width.toFloat(), blockSize.height.toFloat())
        }
    }
    LaunchedEffect(zoomState, intrinsicW, intrinsicH, alignBias) {
        if (intrinsicW > 0f && intrinsicH > 0f) {
            zoomState.updateImageGeometry(intrinsicW, intrinsicH, alignBias)
        }
    }
    // The screen's physical density lets the camera judge readable zoom (phone vs tablet).
    val displayMetrics = context.resources.displayMetrics
    val pxPerMm = remember(displayMetrics.xdpi, displayMetrics.ydpi, displayMetrics.densityDpi) {
        physicalPxPerMm(displayMetrics.xdpi, displayMetrics.ydpi, displayMetrics.densityDpi)
    }
    LaunchedEffect(zoomState, pxPerMm) {
        zoomState.updateDisplayDensity(pxPerMm.first, pxPerMm.second)
    }
    // How much real detail the camera can show: the decoded page bitmap's width. Zooming past
    // two screen pixels per bitmap pixel only blurs.
    val decodedWidth = if (painterIntrinsic.isSpecified && painterIntrinsic.width > 0f) painterIntrinsic.width else 0f
    // With sharp zoom the camera can show the original file's detail; until the file is known to be
    // region-decodable (or when it isn't), only the bitmap's.
    var regionSourceWidth by remember(path) { mutableFloatStateOf(0f) }
    LaunchedEffect(zoomState, decodedWidth, regionSourceWidth) {
        val detail = max(decodedWidth, regionSourceWidth)
        if (detail > 0f) zoomState.updateDetailWidth(detail)
    }

    // Keyed on zoomState too: a re-pagination hands the same page a fresh state that must be set up.
    LaunchedEffect(zoomState, path, isRtl, isGuidedMode, retryAttempt) {
        if (!isGuidedMode) {
            zoomState.configureGuidedMode(enabled = false, panels = emptyList())
        } else {
            val file = File(path)
            val panels = ComicPanelDetector.getCachedPanels(file, isRtl)
                ?: withContext(Dispatchers.Default) { ComicPanelDetector.detectPanelsFromFile(file, isRtl) }
            val enterFromEnd = currentConsumeEnterFromEnd()
            zoomState.configureGuidedMode(
                enabled = true,
                panels = panels,
                enterFromEnd = enterFromEnd,
                isRtl = isRtl,
            )
        }
    }

    // After a peek drag the camera drifts back to the panel on its own, slowly, a moment after release.
    val returnScope = rememberCoroutineScope()
    var returnJob by remember { mutableStateOf<Job?>(null) }
    var isSlowReturn by remember { mutableStateOf(false) }
    val cameraAnimSpec = remember(isEInk, zoomState.isGestureInteracting, isSlowReturn) {
        when {
            isEInk || zoomState.isGestureInteracting -> snap<Float>()
            isSlowReturn -> tween<Float>(durationMillis = PEEK_RETURN_DURATION_MS, easing = FastOutSlowInEasing)
            else -> tween<Float>(durationMillis = 280, easing = FastOutSlowInEasing)
        }
    }
    val animatedScale by animateFloatAsState(
        targetValue = zoomState.scale,
        animationSpec = cameraAnimSpec,
        label = "comicScale",
    )
    val animatedOffsetX by animateFloatAsState(
        targetValue = zoomState.offsetX,
        animationSpec = cameraAnimSpec,
        label = "comicOffsetX",
    )
    val animatedOffsetY by animateFloatAsState(
        targetValue = zoomState.offsetY,
        animationSpec = cameraAnimSpec,
        label = "comicOffsetY",
    )

    val letterboxColor = if (isEInk) {
        if (isDarkPage) Color.Black else Color.White
    } else {
        Color.Transparent
    }
    val swipeStepThresholdPx = with(density) { 48.dp.toPx() }
    val flingVelocityPx = with(density) { PANEL_FLING_VELOCITY_DP_PER_S.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(letterboxColor)
            .clipToBounds()
            .onGloballyPositioned { coords ->
                blockOrigin = coords.positionInWindow()
            }
            .onSizeChanged { size -> blockSize = size }
            .pointerInput(sentence.elementId) {
                detectTapGestures(
                    onTap = { localPos ->
                        val windowPos = localPos + blockOrigin
                        val zone = pageTurnZone(localPos.x, size.width.toFloat())
                        if (currentZoomState.isPanelStepActive && zone != 0 && currentOnZoneTap != null) {
                            currentOnZoneTap?.invoke(zone)
                        } else {
                            currentGestures.onTap(windowPos)
                        }
                    },
                    onDoubleTap = { localPos ->
                        currentZoomState.onDoubleTap(
                            tapX = localPos.x,
                            tapY = localPos.y,
                            width = size.width.toFloat(),
                            height = size.height.toFloat(),
                        )
                    },
                )
            }
            .pointerInput(sentence.elementId, swipeStepThresholdPx, flingVelocityPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // A new touch keeps the camera where the reader put it.
                    returnJob?.cancel()
                    isSlowReturn = false
                    var pastTouchSlop = false
                    // Movement and zoom since the finger went down, until the gesture passes touch slop.
                    // A slow drag arrives as many small moves, each below the slop on its own.
                    var slopPan = Offset.Zero
                    var slopZoom = 1f
                    var wasMultiTouch = false
                    var totalPanX = 0f
                    var totalPanY = 0f
                    var peeked = false
                    val velocity = VelocityTracker()
                    velocity.addPosition(down.uptimeMillis, down.position)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.firstOrNull { it.id == down.id }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount == 0) break
                            if (pressedCount >= 2) wasMultiTouch = true

                            val guidedSwipeMode = currentZoomState.isGuidedMode &&
                                !currentZoomState.isManualZoom &&
                                currentZoomState.isPanelStepActive &&
                                currentOnGuidedSwipe != null
                            val shouldIntercept = pressedCount >= 2 || currentZoomState.isZoomed || guidedSwipeMode
                            if (!shouldIntercept) continue

                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()

                            if (!pastTouchSlop) {
                                slopPan += panChange
                                slopZoom *= zoomChange
                                if (abs(1f - slopZoom) > 0.02f || slopPan.getDistance() > viewConfiguration.touchSlop) {
                                    pastTouchSlop = true
                                }
                            }

                            if (pastTouchSlop) {
                                if (pressedCount >= 2 || abs(1f - zoomChange) > 0.005f) {
                                    currentZoomState.isGestureInteracting = true
                                    val centroid = event.changes
                                        .filter { it.pressed }
                                        .fold(Offset.Zero) { acc, c -> acc + c.position } / pressedCount.toFloat()
                                    currentZoomState.onPinchZoom(
                                        zoomChange = zoomChange,
                                        panChangeX = panChange.x,
                                        panChangeY = panChange.y,
                                        centroidX = centroid.x,
                                        centroidY = centroid.y,
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else if (guidedSwipeMode && !wasMultiTouch) {
                                    // The camera follows the finger, so text cut off at a panel edge can be read.
                                    currentZoomState.isGestureInteracting = true
                                    currentZoomState.peekPan(panChange.x, panChange.y)
                                    peeked = true
                                    totalPanX += panChange.x
                                    totalPanY += panChange.y
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else if (currentZoomState.isZoomed) {
                                    currentZoomState.isGestureInteracting = true
                                    currentZoomState.onPan(panChange.x, panChange.y)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        }
                        currentZoomState.isGestureInteracting = false
                        val vx = velocity.calculateVelocity().x
                        val isPanelFling = !wasMultiTouch &&
                            currentZoomState.isGuidedMode &&
                            !currentZoomState.isManualZoom &&
                            abs(totalPanX) >= swipeStepThresholdPx &&
                            abs(totalPanX) > abs(totalPanY) * 1.35f &&
                            abs(vx) >= flingVelocityPx
                        if (isPanelFling) {
                            // A quick flick still steps to the next or previous panel.
                            currentOnGuidedSwipe?.invoke(if (totalPanX < 0f) 1 else -1)
                        } else if (peeked && currentZoomState.isPeekPanned) {
                            val heldState = currentZoomState
                            returnJob = returnScope.launch {
                                delay(PEEK_RETURN_DELAY_MS)
                                isSlowReturn = true
                                heldState.returnToPanel()
                                delay(PEEK_RETURN_DURATION_MS.toLong())
                                isSlowReturn = false
                            }
                        }
                    } finally {
                        currentZoomState.isGestureInteracting = false
                    }
                }
            },
    ) {
        if (errorState != null) {
            ImageLoadErrorNotice(
                path = path,
                sentence = sentence,
                throwable = errorState.result.throwable,
                isDarkPage = isDarkPage,
                onRetry = { retryAttempt++ },
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            Image(
                painter = painter,
                contentDescription = sentence.imageAlt ?: sentence.chapterTitle,
                alignment = imageAlignment,
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = animatedScale
                        scaleY = animatedScale
                        translationX = animatedOffsetX
                        translationY = animatedOffsetY
                    },
            )
            // Sharp zoom: a full-detail tile of the visible region, drawn in the page's own
            // coordinates so it moves with the camera.
            val vw = blockSize.width.toFloat()
            val vh = blockSize.height.toFloat()
            val fit = if (intrinsicW > 0f && intrinsicH > 0f && vw > 0f && vh > 0f) min(vw / intrinsicW, vh / intrinsicH) else 0f
            val isSettled = !zoomState.isGestureInteracting &&
                abs(animatedScale - zoomState.scale) < 0.001f &&
                abs(animatedOffsetX - zoomState.offsetX) < 0.5f &&
                abs(animatedOffsetY - zoomState.offsetY) < 0.5f
            SharpZoomLayer(
                path = path,
                enabled = isFullPage && decodedWidth > 0f && LocalSharpZoomEnabled.current,
                isSettled = isSettled,
                viewportWidth = vw,
                viewportHeight = vh,
                drawnWidth = intrinsicW * fit,
                drawnHeight = intrinsicH * fit,
                alignBias = alignBias,
                targetScale = zoomState.scale,
                targetOffsetX = zoomState.offsetX,
                targetOffsetY = zoomState.offsetY,
                decodedWidth = decodedWidth,
                isEInk = isEInk,
                colorFilter = colorFilter,
                layerScale = { animatedScale },
                layerOffsetX = { animatedOffsetX },
                layerOffsetY = { animatedOffsetY },
                onSourceWidth = { regionSourceWidth = it.toFloat() },
            )
        }

        if (showInternalZoomPill && zoomState.isZoomed && !isGuidedMode) {
            val panelNum = zoomState.currentPanelNumber(isRtl = currentIsRtl)
            val zoomLabel = String.format(Locale.US, "%.1f×", zoomState.scale)
            val pillText = if (panelNum != null) {
                stringResource(R.string.image_zoom_panel_reset, zoomLabel, panelNum)
            } else {
                stringResource(R.string.image_zoom_reset, zoomLabel)
            }
            val pillBg = if (isEInk) {
                if (isDarkPage) Color.Black else Color.White
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
            }
            val pillFg = if (isEInk) {
                if (isDarkPage) Color.White else Color.Black
            } else {
                MaterialTheme.colorScheme.onSurface
            }
            val pillBorder = if (isEInk) {
                BorderStroke(1.5.dp, pillFg)
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = pillBg,
                contentColor = pillFg,
                border = pillBorder,
                shadowElevation = if (isEInk) 0.dp else 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
                    .clickable(role = Role.Button, onClick = { currentZoomState.reset() }),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = pillText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/** How long a peek drag holds before the camera starts back to the panel. */
private const val PEEK_RETURN_DELAY_MS = 2_500L

/** How long the camera takes to drift back to the panel after a peek drag. */
private const val PEEK_RETURN_DURATION_MS = 900

/** A horizontal release faster than this steps panels; slower drags only peek. */
private const val PANEL_FLING_VELOCITY_DP_PER_S = 700

private val PDF_PAGE_NUMBER_REGEX = Regex("""pdf_page_0*(\d+)\.png$""", RegexOption.IGNORE_CASE)

private fun isDiskFullThrowable(throwable: Throwable?): Boolean {
    var cur = throwable
    var depth = 0
    while (cur != null && depth++ < 8) {
        if (cur is InsufficientSpaceException) return true
        val msg = cur.message.orEmpty().lowercase()
        if ("enospc" in msg || "no space left" in msg) return true
        cur = cur.cause
    }
    return false
}

internal fun imageErrorPageLabel(path: String, sentence: ReaderSentenceItem): String {
    val fileName = File(path).name
    PDF_PAGE_NUMBER_REGEX.find(fileName)?.groupValues?.get(1)?.let { return it }
    sentence.elementId.substringAfterLast('_')
        .takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        ?.let { return it }
    return fileName
}

@Composable
private fun ImageLoadErrorNotice(
    path: String,
    sentence: ReaderSentenceItem,
    throwable: Throwable?,
    isDarkPage: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = imageErrorPageLabel(path, sentence)
    val isDiskFull = isDiskFullThrowable(throwable)
    val message = if (isDiskFull) {
        "\u26A0 $label \u2014 ${stringResource(R.string.error_disk_full)}"
    } else {
        "\u26A0 $label"
    }
    val textColor = if (isDarkPage) Color.White else MaterialTheme.colorScheme.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.padding(24.dp),
    ) {
        Text(
            text = message,
            color = textColor,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onRetry) {
            Text(text = stringResource(R.string.retry))
        }
    }
}

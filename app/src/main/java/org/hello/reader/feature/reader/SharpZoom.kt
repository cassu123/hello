package org.hello.reader.feature.reader

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.hello.reader.core.util.AppLog

/**
 * A region of the original page image to show at full detail, and where it sits on the page.
 *
 * [srcLeft]..[srcBottom] are source pixels. The region is decoded with the power-of-two subsample
 * [sampleSize] (in strips, so peak memory stays small) and scaled into a tile of
 * [outWidth]×[outHeight] pixels: about one tile pixel per screen pixel, fewer on constrained
 * devices, never more than the source has. [dstLeft]..[dstHeight] are the region's place in the
 * page layer (the coordinates the page image is drawn in before the camera's graphicsLayer
 * transform), so the tile stays aligned with the page while the camera moves.
 */
data class SharpTilePlan(
    val srcLeft: Int,
    val srcTop: Int,
    val srcRight: Int,
    val srcBottom: Int,
    val sampleSize: Int,
    val outWidth: Int,
    val outHeight: Int,
    val dstLeft: Float,
    val dstTop: Float,
    val dstWidth: Float,
    val dstHeight: Float,
)

/**
 * Sharp zoom (Step 6b of the Guided Panels engine plan, Part D2).
 *
 * The page bitmap is decoded at most 2048×3072, so at high zoom it is enlarged and lettering goes
 * soft. When the camera is zoomed in and settled, the visible part of the original file is decoded
 * at full detail with [BitmapRegionDecoder] and drawn over the page. This is the standard
 * subsampling technique of big-image viewers.
 */
object SharpZoom {

    /** Below this zoom the page bitmap is detailed enough. */
    const val MIN_SCALE = 1.25f

    /** The decoded region extends this share of the visible size past each edge, for small pans. */
    private const val MARGIN = 0.05f

    /** Tile resolution relative to the screen on E-Ink and low-RAM devices (about half the pixels). */
    const val CONSTRAINED_RESOLUTION = 0.7f

    /** A tile must be at least this much more detailed than the page bitmap to be worth decoding. */
    private const val MIN_GAIN = 1.05f

    /**
     * Plans the tile for the current camera, or returns null when no tile would add detail.
     *
     * @param decodedWidth width of the page bitmap already on screen (its detail is the baseline)
     * @param resolution tile pixels per screen pixel: 1, or [CONSTRAINED_RESOLUTION]
     */
    fun plan(
        viewportWidth: Float,
        viewportHeight: Float,
        drawnWidth: Float,
        drawnHeight: Float,
        alignBias: Float,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        sourceWidth: Int,
        sourceHeight: Int,
        decodedWidth: Float,
        resolution: Float = 1f,
    ): SharpTilePlan? {
        if (scale <= MIN_SCALE || viewportWidth <= 0f || viewportHeight <= 0f) return null
        if (drawnWidth <= 0f || drawnHeight <= 0f || sourceWidth <= 0 || sourceHeight <= 0) return null
        val imgLeft = viewportWidth * 0.5f + (viewportWidth - drawnWidth) * 0.5f * alignBias - drawnWidth * 0.5f
        val imgTop = (viewportHeight - drawnHeight) * 0.5f

        // The viewport in page-layer coordinates: invert the scale-about-centre plus translation.
        fun layerX(screenX: Float) = viewportWidth * 0.5f + (screenX - viewportWidth * 0.5f - offsetX) / scale
        fun layerY(screenY: Float) = viewportHeight * 0.5f + (screenY - viewportHeight * 0.5f - offsetY) / scale
        val visL = layerX(0f)
        val visR = layerX(viewportWidth)
        val visT = layerY(0f)
        val visB = layerY(viewportHeight)
        val padX = (visR - visL) * MARGIN
        val padY = (visB - visT) * MARGIN

        val l = max(imgLeft, visL - padX)
        val t = max(imgTop, visT - padY)
        val r = min(imgLeft + drawnWidth, visR + padX)
        val b = min(imgTop + drawnHeight, visB + padY)
        if (r - l < 1f || b - t < 1f) return null

        val pxPerLayerX = sourceWidth / drawnWidth
        val pxPerLayerY = sourceHeight / drawnHeight
        val sx0 = floor((l - imgLeft) * pxPerLayerX).toInt().coerceIn(0, sourceWidth - 1)
        val sy0 = floor((t - imgTop) * pxPerLayerY).toInt().coerceIn(0, sourceHeight - 1)
        val sx1 = ceil((r - imgLeft) * pxPerLayerX).toInt().coerceIn(sx0 + 1, sourceWidth)
        val sy1 = ceil((b - imgTop) * pxPerLayerY).toInt().coerceIn(sy0 + 1, sourceHeight)

        // The tile: about [resolution] pixels per screen pixel, never more than the source has.
        val srcW = sx1 - sx0
        val srcH = sy1 - sy0
        val screenW = (r - l) * scale
        val screenH = (b - t) * scale
        val outW = ceil(min(srcW.toFloat(), screenW * resolution)).toInt().coerceAtLeast(1)
        val outH = ceil(min(srcH.toFloat(), screenH * resolution)).toInt().coerceAtLeast(1)
        // Largest power-of-two subsample that still decodes at least the tile's resolution.
        var sample = 1
        while (srcW / (sample * 2) >= outW && srcH / (sample * 2) >= outH) sample *= 2

        // Detail per screen pixel (capped at 1: finer detail can't be seen). No tile unless it beats
        // the page bitmap.
        val tileDetail = min(1f, outW / screenW)
        val bitmapDetail = if (decodedWidth > 0f) min(1f, decodedWidth / (drawnWidth * scale)) else 1f
        if (tileDetail <= bitmapDetail * MIN_GAIN) return null

        return SharpTilePlan(
            srcLeft = sx0,
            srcTop = sy0,
            srcRight = sx1,
            srcBottom = sy1,
            sampleSize = sample,
            outWidth = outW,
            outHeight = outH,
            dstLeft = imgLeft + sx0 / pxPerLayerX,
            dstTop = imgTop + sy0 / pxPerLayerY,
            dstWidth = (sx1 - sx0) / pxPerLayerX,
            dstHeight = (sy1 - sy0) / pxPerLayerY,
        )
    }

    /** Tile resolution for this device: full on most, [CONSTRAINED_RESOLUTION] on E-Ink and low-RAM. */
    fun resolutionFor(context: Context, isEInk: Boolean): Float {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val constrained = isEInk || am == null || am.isLowRamDevice || am.memoryClass <= 128
        return if (constrained) CONSTRAINED_RESOLUTION else 1f
    }

    /**
     * Decodes [plan] into a tile through [decodeRegion], a strip at a time so that no decoded strip
     * is bigger than [stripBudgetPixels]. Each strip is decoded with a little overlap and drawn
     * clipped to its own rows, so filtering leaves no seams. Returns null, with nothing left
     * allocated, when [isActive] turns false, [decodeRegion] returns null, or a strip fails.
     */
    fun decodeTile(
        plan: SharpTilePlan,
        stripBudgetPixels: Long,
        isActive: () -> Boolean,
        decodeRegion: (Rect, BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        val out = createBitmap(plan.outWidth, plan.outHeight, Bitmap.Config.ARGB_8888)
        var complete = false
        try {
            val canvas = android.graphics.Canvas(out)
            val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            val srcW = plan.srcRight - plan.srcLeft
            val srcH = plan.srcBottom - plan.srcTop
            val decodedRowWidth = (srcW / plan.sampleSize).coerceAtLeast(1)
            val rowsPerStrip = (stripBudgetPixels / decodedRowWidth * plan.sampleSize).toInt().coerceIn(plan.sampleSize, srcH)
            val outPerSrcY = plan.outHeight / srcH.toFloat()
            val outPerSrcX = plan.outWidth / srcW.toFloat()
            val opts = BitmapFactory.Options().apply {
                inSampleSize = plan.sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val overlap = 2 * plan.sampleSize
            var y = plan.srcTop
            while (y < plan.srcBottom) {
                if (!isActive()) return null
                val y1 = min(plan.srcBottom, y + rowsPerStrip)
                val decTop = max(plan.srcTop, y - overlap)
                val decBottom = min(plan.srcBottom, y1 + overlap)
                val strip = decodeRegion(Rect(plan.srcLeft, decTop, plan.srcRight, decBottom), opts) ?: return null
                try {
                    canvas.withClip(0f, (y - plan.srcTop) * outPerSrcY, plan.outWidth.toFloat(), (y1 - plan.srcTop) * outPerSrcY) {
                        drawBitmap(
                            strip,
                            null,
                            android.graphics.RectF(0f, (decTop - plan.srcTop) * outPerSrcY, srcW * outPerSrcX, (decBottom - plan.srcTop) * outPerSrcY),
                            paint,
                        )
                    }
                } finally {
                    strip.recycle()
                }
                y = y1
            }
            complete = true
            return out
        } finally {
            if (!complete) out.recycle()
        }
    }
}

/**
 * Owns a resource that background work uses and the main thread closes, so that closing never
 * waits on the work. [close] releases the resource at once when no [withResource] call is running,
 * or else when the last running call returns. After [close], [withResource] returns null without
 * touching the resource. [release] runs exactly once.
 *
 * [BitmapRegionDecoder] needs this: recycle() and decodeRegion() take the same native lock, so
 * recycling from the main thread while a strip decodes would stall the UI for the whole strip, and
 * decoding after recycle() throws.
 */
internal class DeferredRelease<T : Any>(private val resource: T, private val release: (T) -> Unit) {
    private val lock = Any()
    private var users = 0
    private var closed = false

    /** Runs [block] with the resource, or returns null when it is closed. */
    fun <R> withResource(block: (T) -> R): R? {
        synchronized(lock) {
            if (closed) return null
            users++
        }
        try {
            return block(resource)
        } finally {
            val releaseNow = synchronized(lock) {
                users--
                closed && users == 0
            }
            if (releaseNow) release(resource)
        }
    }

    /** Closes the resource without waiting; idempotent. */
    fun close() {
        val releaseNow = synchronized(lock) {
            if (closed) return
            closed = true
            users == 0
        }
        if (releaseNow) release(resource)
    }
}

/**
 * An open region decoder and the page's real size. The size is read once on open, because
 * BitmapRegionDecoder.getWidth() takes the decoder's native lock and would wait on a running
 * decode if read on the main thread.
 */
internal class RegionSource(val width: Int, val height: Int, val decoder: DeferredRelease<BitmapRegionDecoder>)

private const val SHARP_ZOOM_TAG = "SharpZoom"

/**
 * Whether sharp-zoom tiles are drawn (true in the app). Tests turn it off to compare the page
 * bitmap alone with the tile at the very same camera position.
 */
val LocalSharpZoomEnabled = compositionLocalOf { true }

/** Opens a region decoder for [file], or null when the format can't be region-decoded. */
private fun openRegionDecoder(file: File): BitmapRegionDecoder? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BitmapRegionDecoder.newInstance(file.absolutePath)
    } else {
        @Suppress("DEPRECATION")
        BitmapRegionDecoder.newInstance(file.absolutePath, false)
    }
} catch (e: Exception) {
    AppLog.w(SHARP_ZOOM_TAG, "Region decoding unavailable for ${file.name}; zoom uses the page bitmap", e)
    null
}

private fun openRegionSource(file: File): RegionSource? {
    val decoder = openRegionDecoder(file) ?: return null
    return RegionSource(decoder.width, decoder.height, DeferredRelease(decoder) { it.recycle() })
}

/**
 * Draws a full-detail tile of the visible page region over the page image while the camera is
 * zoomed in and settled. Reports the page's real width through [onSourceWidth] once the file is
 * known to be region-decodable, so the camera may zoom as far as that detail allows.
 */
@Composable
internal fun SharpZoomLayer(
    path: String,
    enabled: Boolean,
    isSettled: Boolean,
    viewportWidth: Float,
    viewportHeight: Float,
    drawnWidth: Float,
    drawnHeight: Float,
    alignBias: Float,
    targetScale: Float,
    targetOffsetX: Float,
    targetOffsetY: Float,
    decodedWidth: Float,
    isEInk: Boolean,
    colorFilter: ColorFilter?,
    layerScale: () -> Float,
    layerOffsetX: () -> Float,
    layerOffsetY: () -> Float,
    onSourceWidth: (Int) -> Unit,
) {
    val context = LocalContext.current
    var source by remember(path) { mutableStateOf<RegionSource?>(null) }
    var tile by remember(path) { mutableStateOf<Pair<SharpTilePlan, ImageBitmap>?>(null) }

    // This effect owns the decoder for the page: it is closed when the page changes or the layer
    // leaves, also if that happens while the file is still opening (withContext returns only once
    // the blocking open has, so the slot is filled before the finally runs). Closing never waits
    // on a running decode; see DeferredRelease.
    LaunchedEffect(path) {
        val opened = AtomicReference<RegionSource?>(null)
        try {
            withContext(Dispatchers.IO) { opened.set(openRegionSource(File(path))) }
            val src = opened.get() ?: return@LaunchedEffect
            source = src
            onSourceWidth(src.width)
            awaitCancellation()
        } finally {
            opened.get()?.decoder?.close()
        }
    }

    val src = source
    LaunchedEffect(
        src, enabled, isSettled, targetScale, targetOffsetX, targetOffsetY,
        viewportWidth, viewportHeight, drawnWidth, drawnHeight, alignBias, decodedWidth, isEInk,
    ) {
        if (src == null || !enabled) {
            tile = null
            return@LaunchedEffect
        }
        if (!isSettled) return@LaunchedEffect
        val plan = SharpZoom.plan(
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            drawnWidth = drawnWidth,
            drawnHeight = drawnHeight,
            alignBias = alignBias,
            scale = targetScale,
            offsetX = targetOffsetX,
            offsetY = targetOffsetY,
            sourceWidth = src.width,
            sourceHeight = src.height,
            decodedWidth = decodedWidth,
            resolution = SharpZoom.resolutionFor(context, isEInk),
        )
        if (plan == null) {
            tile = null
            return@LaunchedEffect
        }
        if (tile?.first == plan) return@LaunchedEffect
        // Let a burst of camera changes settle before decoding.
        delay(120)
        val stripBudget = (viewportWidth * viewportHeight * 0.5f).toLong().coerceAtLeast(65_536L)
        val bitmap = try {
            withContext(Dispatchers.IO) {
                SharpZoom.decodeTile(plan, stripBudget, isActive = { isActive }) { rect, opts ->
                    src.decoder.withResource { it.decodeRegion(rect, opts) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(SHARP_ZOOM_TAG, "Region decode failed; zoom uses the page bitmap", e)
            null
        } catch (e: OutOfMemoryError) {
            AppLog.w(SHARP_ZOOM_TAG, "No memory for a sharp tile; zoom uses the page bitmap", e)
            null
        }
        // The previous tile stays on screen until the new one is ready, so nothing flashes.
        tile = bitmap?.let { plan to it.asImageBitmap() }
    }

    val current = tile ?: return
    val (plan, image) = current
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                transformOrigin = TransformOrigin.Center
                scaleX = layerScale()
                scaleY = layerScale()
                translationX = layerOffsetX()
                translationY = layerOffsetY()
            },
    ) {
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(image.width, image.height),
            dstOffset = IntOffset(plan.dstLeft.roundToInt(), plan.dstTop.roundToInt()),
            dstSize = IntSize(plan.dstWidth.roundToInt(), plan.dstHeight.roundToInt()),
            colorFilter = colorFilter,
            filterQuality = FilterQuality.High,
        )
    }
}

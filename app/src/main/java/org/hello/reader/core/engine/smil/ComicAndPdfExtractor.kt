package org.hello.reader.core.engine.smil

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.core.util.BookContentException
import org.hello.reader.core.util.InsufficientSpaceException
import org.hello.reader.core.util.NaturalOrderComparator
import org.hello.reader.core.util.ReaderPerfTracker
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.Semaphore
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** Pixel bounding rectangle `[left, top, right, bottom)` computed by auto-margin cropping. */
data class MarginCropBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/**
 * Extracts `.cbz` comic archives and `.pdf` documents (via Android's native `PdfRenderer`)
 * into [ExtractedEpubContent] so they plug directly into the comic/E-Ink reader pipeline.
 */
object ComicAndPdfExtractor {

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private const val PDF_TARGET_WIDTH_PX = 1440
    private const val MAX_PIXELS_IN_MEMORY = 8_000_000
    private const val PAPER_LIGHT = 250
    private const val PAPER_DARK = 5
    private const val TAG = "ComicAndPdfExtractor"
    private const val MAX_CONCURRENT_PDF_RENDERS = 2
    private val lazyPdfLocks = Array(16) { Any() }
    private val pdfRenderSemaphore = Semaphore(MAX_CONCURRENT_PDF_RENDERS)
    private val PDF_PAGE_NAME_REGEX = Regex("""^pdf_page_(\d+)\.png$""")

    internal data class ComicMetadata(
        val title: String? = null,
        val isRtl: Boolean = false,
        val pageBookmarks: Map<Int, String> = emptyMap(),
    )

    /**
     * Pure, JVM-testable outer margin detector. A row or column is margin only if **every** pixel
     * in it is plain paper ([pixelBrightnessAt] at least [PAPER_LIGHT], or at most [PAPER_DARK]
     * for dark pages), so a lone page number, note or speck is never cropped. Crops nothing below
     * 2% and at most [maxCropFraction] (default 16%) per edge.
     */
    fun computeAutoCropBounds(
        width: Int,
        height: Int,
        pixelBrightnessAt: (x: Int, y: Int) -> Int,
        maxCropFraction: Float = 0.16f,
    ): MarginCropBounds {
        val full = MarginCropBounds(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        if (width < 32 || height < 32) return full

        val corners = listOf(
            pixelBrightnessAt(0, 0),
            pixelBrightnessAt(width - 1, 0),
            pixelBrightnessAt(0, height - 1),
            pixelBrightnessAt(width - 1, height - 1),
        )
        val isLightBg = corners.count { it >= PAPER_LIGHT } >= 3
        val isDarkBg = !isLightBg && corners.count { it <= PAPER_DARK } >= 3
        if (!isLightBg && !isDarkBg) return full

        fun isPaper(x: Int, y: Int): Boolean {
            val b = pixelBrightnessAt(x, y)
            return if (isLightBg) b >= PAPER_LIGHT else b <= PAPER_DARK
        }
        fun isPaperColumn(x: Int): Boolean = (0 until height).all { y -> isPaper(x, y) }
        fun isPaperRow(y: Int): Boolean = (0 until width).all { x -> isPaper(x, y) }

        val maxCropX = (width * maxCropFraction).toInt().coerceAtLeast(0)
        val maxCropY = (height * maxCropFraction).toInt().coerceAtLeast(0)
        val minCropX = (width * 0.02f).toInt().coerceAtLeast(1)
        val minCropY = (height * 0.02f).toInt().coerceAtLeast(1)

        var left = 0
        while (left < maxCropX && isPaperColumn(left)) left++
        var right = width
        while (width - right < maxCropX && right > left && isPaperColumn(right - 1)) right--
        var top = 0
        while (top < maxCropY && isPaperRow(top)) top++
        var bottom = height
        while (height - bottom < maxCropY && bottom > top && isPaperRow(bottom - 1)) bottom--

        val finalLeft = if (left >= minCropX) left else 0
        val finalRight = if ((width - right) >= minCropX) right else width
        val finalTop = if (top >= minCropY) top else 0
        val finalBottom = if ((height - bottom) >= minCropY) bottom else height

        if ((finalRight - finalLeft) < width / 2 || (finalBottom - finalTop) < height / 2) {
            return full
        }
        return MarginCropBounds(finalLeft, finalTop, finalRight, finalBottom)
    }

    /**
     * A pixel as [computeAutoCropBounds] should judge it: paper only if all three channels are,
     * so pale yellow or a red mark on black still counts as content.
     */
    internal fun paperBrightness(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return when {
            r >= PAPER_LIGHT && g >= PAPER_LIGHT && b >= PAPER_LIGHT -> 255
            r <= PAPER_DARK && g <= PAPER_DARK && b <= PAPER_DARK -> 0
            else -> 128
        }
    }

    internal fun parseComicInfoXml(xml: String): ComicMetadata {
        val title = Markup.elements(xml, "title").firstOrNull()?.body?.trim()?.takeIf { it.isNotBlank() }
        val manga = Markup.elements(xml, "manga").firstOrNull()?.body?.trim().orEmpty()
        val isRtl = manga.equals("YesAndRightToLeft", ignoreCase = true) ||
            manga.equals("Yes", ignoreCase = true)
        val bookmarks = mutableMapOf<Int, String>()
        for (tag in Markup.openTags(xml, "page")) {
            val attrs = Markup.attributeRegex.findAll(tag.attributes)
                .associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
            val imageIndex = attrs["image"]?.toIntOrNull() ?: continue
            val bookmark = attrs["bookmark"]?.takeIf { it.isNotBlank() }
                ?: attrs["type"]?.takeIf { it.equals("FrontCover", ignoreCase = true) }?.let { "Cover" }
            if (bookmark != null) {
                bookmarks.putIfAbsent(imageIndex, bookmark)
            }
        }
        return ComicMetadata(title = title, isRtl = isRtl, pageBookmarks = bookmarks)
    }

    fun extractCbz(
        cbzFile: File,
        cacheDir: File? = null,
        checkCancelled: () -> Unit = {},
    ): ExtractedEpubContent? {
        if (!cbzFile.isFile) return null
        val startTime = ReaderPerfTracker.nowMs()
        if (cacheDir != null) {
            val cached = BookContentCache.load(cacheDir, cbzFile, null)
            if (cached != null) {
                ReaderPerfTracker.logContentLoad((ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L), hit = true)
                return cached
            }
        }

        val extracted = runCatching {
            ZipFile(cbzFile).use { zip ->
                val entries = zip.entries().asSequence()
                    .take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1)
                    .toList()
                if (entries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) {
                    throw BookContentException(BookContentException.Reason.TOO_MANY_FILES)
                }

                val fileEntries = entries.filterNot { it.isDirectory }
                val comicInfoEntry = fileEntries.firstOrNull {
                    it.name.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)
                }
                val comicMeta = comicInfoEntry?.let { entry ->
                    runCatching {
                        zip.getInputStream(entry).use { input ->
                            parseComicInfoXml(ArchiveSecurity.readTextBounded(input, ArchiveSecurity.MAX_COMIC_INFO_XML_BYTES))
                        }
                    }.onFailure { AppLog.w(TAG, "ComicInfo.xml is ignored", it) }.getOrNull()
                } ?: ComicMetadata()

                // The book's own panels (ACBF frames), by page image path.
                val acbfFrames = fileEntries.firstOrNull { entry ->
                    val norm = entry.name.replace('\\', '/')
                    norm.endsWith(".acbf", ignoreCase = true) && ArchiveSecurity.isSafeEntryName(norm)
                }?.let { entry ->
                    runCatching {
                        zip.getInputStream(entry).use { input ->
                            AuthoredPanels.parseAcbfFrames(ArchiveSecurity.readTextBounded(input, ArchiveSecurity.MAX_XML_ENTRY_BYTES))
                        }
                    }.onFailure { AppLog.w(TAG, "The ACBF panel data is ignored", it) }.getOrNull()
                }.orEmpty()

                val imageEntries = fileEntries
                    .filter { entry ->
                        val norm = entry.name.replace('\\', '/')
                        val base = norm.substringAfterLast('/')
                        val ext = base.substringAfterLast('.', "").lowercase()
                        ext in IMAGE_EXTENSIONS &&
                            !norm.startsWith("__MACOSX/", ignoreCase = true) &&
                            !base.startsWith("._") &&
                            ArchiveSecurity.isSafeEntryName(norm)
                    }
                    .sortedWith(compareBy(NaturalOrderComparator) { it.name })

                if (imageEntries.isEmpty()) return@use null

                val baseDir = cacheDir ?: cbzFile.parentFile ?: return@use null
                val bookKey = sha256Short("${cbzFile.absolutePath}:${cbzFile.length()}:${cbzFile.lastModified()}")
                val imagesRoot = File(baseDir, "epub_images")
                val outDir = File(imagesRoot, bookKey).apply { mkdirs() }
                BookContentCache.recordAndEvictImageCacheDir(imagesRoot, outDir, cbzFile)
                val canonicalBase = outDir.canonicalPath

                var totalExtractedBytes = 0L
                val segments = mutableListOf<EpubSentenceSegment>()
                val syntheticNodes = mutableListOf<SmilParNode>()
                val tocTitles = linkedMapOf<String, String>()
                val segmentDurationMs = 5_000L

                val maxTotalBytes = ArchiveSecurity.maxExtractedImageBytes(cbzFile.length())
                var shownPages = 0
                for ((index, entry) in imageEntries.withIndex()) {
                    checkCancelled()
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("CBZ extraction interrupted")
                    val bytes = runCatching {
                        zip.getInputStream(entry).use { input ->
                            ArchiveSecurity.readBytesBounded(input, ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES)
                        }
                    }.onFailure { AppLog.w(TAG, "Page ${index + 1} couldn't be read", it) }.getOrNull()
                    val dims = bytes?.let { EpubImageDimensionParser.parse(it, entry.name) }
                    if (bytes == null || dims == null || !ArchiveSecurity.isSafeImageDimensions(dims.width, dims.height)) {
                        // Never drop a page quietly: its place says which file couldn't be shown.
                        AppLog.w(TAG, "Page ${index + 1} is unreadable or over the limits")
                        val number = segments.size + 1
                        segments += unshownPage("cbz_$number", "cbz_page_$number", entry.name.substringAfterLast('/'))
                        continue
                    }

                    totalExtractedBytes += bytes.size
                    if (totalExtractedBytes > maxTotalBytes) throw IOException("Comic archive is corrupt: it expands too far")
                    ArchiveSecurity.requireSpace(outDir, bytes.size.toLong())
                    shownPages++

                    val ext = entry.name.substringAfterLast('.', "jpg").lowercase()
                        .filter { it.isLetterOrDigit() }
                        .take(8)
                        .ifBlank { "jpg" }
                    val fileName = "cbz_page_${"%04d".format(index + 1)}.$ext"
                    val targetFile = File(outDir, fileName)
                    val isContained = runCatching {
                        targetFile.canonicalPath.startsWith(canonicalBase + File.separator)
                    }.onFailure { AppLog.w(TAG, "An unpack path couldn't be checked", it) }.getOrDefault(false)
                    if (!isContained) continue

                    if (!targetFile.isFile || targetFile.length() != bytes.size.toLong()) {
                        val tmpFile = File(outDir, "$fileName.tmp")
                        tmpFile.writeBytes(bytes)
                        if (!tmpFile.renameTo(targetFile)) {
                            targetFile.writeBytes(bytes)
                            tmpFile.delete()
                        }
                    }

                    if (acbfFrames.isNotEmpty()) {
                        val norm = entry.name.replace('\\', '/')
                        val frames = acbfFrames[norm] ?: acbfFrames[norm.substringAfterLast('/')]
                        AuthoredPanels.writeSidecar(targetFile, frames?.let { AuthoredPanels.normalize(it, dims.width, dims.height) })
                    }

                    val pageIdx = segments.size
                    val elemId = "cbz_${pageIdx + 1}"
                    val href = "cbz_page_${pageIdx + 1}"
                    val startMs = pageIdx * segmentDurationMs
                    val endMs = startMs + segmentDurationMs
                    val bookmarkTitle = comicMeta.pageBookmarks[index]
                    val isStart = pageIdx == 0 || bookmarkTitle != null
                    val title = when {
                        pageIdx == 0 -> comicMeta.title ?: bookmarkTitle
                        bookmarkTitle != null -> bookmarkTitle
                        else -> null
                    }
                    if (title != null) {
                        tocTitles[href] = title
                    }

                    segments += EpubSentenceSegment(
                        elementId = elemId,
                        textHref = href,
                        text = "",
                        audioSrc = "",
                        clipBeginMs = startMs,
                        clipEndMs = endMs,
                        isChapterStart = isStart,
                        chapterTitle = title,
                        imageFile = targetFile,
                        imageWidth = dims.width,
                        imageHeight = dims.height,
                        isFullPageImage = true,
                    )
                    syntheticNodes += SmilParNode(
                        id = "par_${pageIdx + 1}",
                        textHref = href,
                        fragmentId = elemId,
                        audioSrc = "",
                        clipBeginMs = startMs,
                        clipEndMs = endMs,
                    )
                }

                if (shownPages == 0) return@use null

                ExtractedEpubContent(
                    smilNodes = syntheticNodes,
                    sentences = segments,
                    extractedAudioFile = null,
                    tocTitles = tocTitles,
                    isFixedLayoutOrComic = true,
                    pageProgressionDirection = if (comicMeta.isRtl) "rtl" else "ltr",
                )
            }
        }.getOrElse {
            if (it is CancellationException) throw it
            if (it is InterruptedIOException || it is InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (it is InsufficientSpaceException || it is BookContentException) throw it
            AppLog.w(TAG, "The book couldn't be read", it)
            null
        }

        ReaderPerfTracker.logContentLoad((ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L), hit = false)
        if (extracted != null && cacheDir != null) {
            BookContentCache.saveAsync(cacheDir, cbzFile, extracted, null)
        }
        return extracted
    }

    fun extractPdf(
        pdfFile: File,
        cacheDir: File? = null,
        checkCancelled: () -> Unit = {},
    ): ExtractedEpubContent? {
        if (!pdfFile.isFile || !ArchiveSecurity.hasPdfMagicHeader(pdfFile)) return null
        val startTime = ReaderPerfTracker.nowMs()
        if (cacheDir != null) {
            val cached = BookContentCache.load(cacheDir, pdfFile, null)
            if (cached != null) {
                ReaderPerfTracker.logContentLoad((ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L), hit = true)
                return cached
            }
        }

        val extracted = runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                openPdf(pfd).use { renderer ->
                    val pageCount = minOf(renderer.pageCount, ArchiveSecurity.MAX_PDF_PAGES)
                    if (pageCount <= 0) return@use null

                    val baseDir = cacheDir ?: pdfFile.parentFile ?: return@use null
                    val bookKey = sha256Short("${pdfFile.absolutePath}:${pdfFile.length()}:${pdfFile.lastModified()}")
                    val imagesRoot = File(baseDir, "epub_images")
                    val outDir = File(imagesRoot, bookKey).apply { mkdirs() }
                    val canonicalPdf = runCatching { pdfFile.canonicalPath }.getOrDefault(pdfFile.absolutePath)
                    File(outDir, ".pdf_source").writeText(canonicalPdf)
                    BookContentCache.recordAndEvictImageCacheDir(imagesRoot, outDir, pdfFile)
                    val canonicalBase = outDir.canonicalPath

                    val segments = mutableListOf<EpubSentenceSegment>()
                    val syntheticNodes = mutableListOf<SmilParNode>()
                    val segmentDurationMs = 5_000L

                    var shownPages = 0
                    var firstValidPageIdx = -1
                    var firstValidSegmentIdx = -1
                    var firstValidOutFile: File? = null
                    for (pageIdx in 0 until pageCount) {
                        checkCancelled()
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF extraction interrupted")
                        try {
                            renderer.openPage(pageIdx).use { page ->
                                // Older Androids throw for a broken page; Android 15 hands back one with no size.
                                check(page.width > 0 && page.height > 0) { "PDF page has no size" }
                                val fileName = "pdf_page_${"%04d".format(pageIdx + 1)}.png"
                                val outFile = File(outDir, fileName)
                                val isContained = runCatching {
                                    outFile.canonicalPath.startsWith(canonicalBase + File.separator)
                                }.onFailure { AppLog.w(TAG, "An unpack path couldn't be checked", it) }.getOrDefault(false)
                                if (isContained) {
                                    val (pageW, pageH) = computeScaledPdfDimensions(page.width, page.height)

                                    val elemId = "pdf_${pageIdx + 1}"
                                    val href = "pdf_page_${pageIdx + 1}"
                                    val startMs = pageIdx * segmentDurationMs
                                    val endMs = startMs + segmentDurationMs
                                    val isStart = pageIdx == 0

                                    if (firstValidPageIdx < 0) {
                                        firstValidPageIdx = pageIdx
                                        firstValidSegmentIdx = segments.size
                                        firstValidOutFile = outFile
                                    }

                                    segments += EpubSentenceSegment(
                                        elementId = elemId,
                                        textHref = href,
                                        text = "",
                                        audioSrc = "",
                                        clipBeginMs = startMs,
                                        clipEndMs = endMs,
                                        isChapterStart = isStart,
                                        chapterTitle = null,
                                        imageFile = outFile,
                                        imageWidth = pageW,
                                        imageHeight = pageH,
                                        isFullPageImage = true,
                                    )
                                    syntheticNodes += SmilParNode(
                                        id = "par_${pageIdx + 1}",
                                        textHref = href,
                                        fragmentId = elemId,
                                        audioSrc = "",
                                        clipBeginMs = startMs,
                                        clipEndMs = endMs,
                                    )
                                }
                            }
                            shownPages++
                        } catch (e: RuntimeException) {
                            // PdfRenderer's way of saying this one page is broken. Failed writes are IOExceptions.
                            AppLog.w(TAG, "PDF page ${pageIdx + 1} couldn't be shown", e)
                            val number = pageIdx + 1
                            segments += unshownPage("pdf_$number", "pdf_page_$number", "$number")
                        }
                    }

                    if (shownPages == 0) return@use null
                    checkCancelled()
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF extraction interrupted")
                    // Render only the opening valid page eagerly after validating pages so cancellation aborts fast.
                    if (firstValidPageIdx >= 0 && firstValidOutFile != null && firstValidSegmentIdx in segments.indices) {
                        renderer.openPage(firstValidPageIdx).use { page ->
                            val (renderedW, renderedH) = renderPdfPageToFile(page, outDir, firstValidOutFile, checkCancelled)
                            segments[firstValidSegmentIdx] = segments[firstValidSegmentIdx].copy(
                                imageWidth = renderedW,
                                imageHeight = renderedH,
                            )
                        }
                    }
                    if (renderer.pageCount > pageCount) {
                        AppLog.w(TAG, "PDF has ${renderer.pageCount} pages; showing $pageCount")
                        val range = "${pageCount + 1}\u2013${renderer.pageCount}"
                        segments += unshownPage("pdf_${pageCount + 1}", "pdf_page_${pageCount + 1}", range)
                    }
                    ExtractedEpubContent(
                        smilNodes = syntheticNodes,
                        sentences = segments,
                        extractedAudioFile = null,
                        tocTitles = emptyMap(),
                        isFixedLayoutOrComic = true,
                        pageProgressionDirection = "ltr",
                    )
                }
            }
        }.getOrElse {
            if (it is CancellationException) throw it
            if (it is InterruptedIOException || it is InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (it is InsufficientSpaceException || it is BookContentException) throw it
            AppLog.w(TAG, "The book couldn't be read", it)
            null
        }

        ReaderPerfTracker.logContentLoad((ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L), hit = false)
        if (extracted != null && cacheDir != null) {
            BookContentCache.saveAsync(cacheDir, pdfFile, extracted, null)
        }
        return extracted
    }

    /** Renders a lazy PDF page image file on demand if not yet materialized on disk, swallowing failures after logging. */
    fun ensurePdfPageRendered(imageFile: File): File {
        runCatching { renderPdfPageOrThrow(imageFile) }
            .onFailure { AppLog.w(TAG, "Failed lazy render for ${imageFile.name}", it) }
        return imageFile
    }

    /**
     * Renders a lazy PDF page image file on demand if not yet materialized on disk, throwing the
     * underlying error (e.g. [InsufficientSpaceException] or [IOException]) if rendering fails.
     * Caps concurrent bitmap renders to [MAX_CONCURRENT_PDF_RENDERS] using a fixed striped lock table.
     */
    fun renderPdfPageOrThrow(imageFile: File): File {
        if (imageFile.isFile) return imageFile
        val match = PDF_PAGE_NAME_REGEX.matchEntire(imageFile.name) ?: return imageFile
        val pageIndex = match.groupValues[1].toIntOrNull()?.minus(1) ?: return imageFile
        if (pageIndex < 0) return imageFile
        val outDir = imageFile.parentFile ?: throw IOException("Missing PDF cache directory")
        val sourceMarker = File(outDir, ".pdf_source")
        if (!outDir.isDirectory || !sourceMarker.isFile) {
            throw IOException("PDF source marker missing for ${imageFile.name}")
        }

        val lockKey = runCatching { imageFile.canonicalPath }.getOrDefault(imageFile.absolutePath)
        val lock = lazyPdfLocks[(lockKey.hashCode() and 0x7FFFFFFF) % lazyPdfLocks.size]
        synchronized(lock) {
            if (imageFile.isFile) return imageFile
            if (!outDir.isDirectory || !sourceMarker.isFile) {
                throw IOException("PDF source marker missing for ${imageFile.name}")
            }
            val canonicalBase = outDir.canonicalPath
            val isContained = imageFile.canonicalPath.startsWith(canonicalBase + File.separator)
            if (!isContained) throw IOException("PDF target path outside cache directory")
            val pdfPath = sourceMarker.readText().trim()
            val pdfFile = File(pdfPath)
            if (!pdfFile.isFile || !ArchiveSecurity.hasPdfMagicHeader(pdfFile)) {
                throw IOException("PDF source file is unavailable")
            }
            pdfRenderSemaphore.acquire()
            try {
                if (imageFile.isFile) return imageFile
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    openPdf(pfd).use { renderer ->
                        if (pageIndex >= renderer.pageCount) {
                            throw IOException("PDF page ${pageIndex + 1} out of range")
                        }
                        renderer.openPage(pageIndex).use { page ->
                            check(page.width > 0 && page.height > 0) { "PDF page has no size" }
                            renderPdfPageToFile(page, outDir, imageFile)
                        }
                    }
                }
            } finally {
                pdfRenderSemaphore.release()
            }
            BookContentCache.recordAndEvictImageCacheDir(outDir.parentFile ?: outDir, outDir, pdfFile)
        }
        if (!imageFile.isFile) throw IOException("PDF page ${pageIndex + 1} could not be rendered")
        return imageFile
    }

    private fun computeScaledPdfDimensions(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
        val scale = PDF_TARGET_WIDTH_PX.toFloat() / rawWidth.toFloat()
        var targetW = (rawWidth * scale).roundToInt().coerceIn(1, ArchiveSecurity.MAX_IMAGE_DIMENSION_PX)
        var targetH = (rawHeight * scale).roundToInt().coerceIn(1, ArchiveSecurity.MAX_IMAGE_DIMENSION_PX)
        if (targetW.toLong() * targetH.toLong() > ArchiveSecurity.MAX_IMAGE_TOTAL_PIXELS) {
            val downScale = kotlin.math.sqrt(
                ArchiveSecurity.MAX_IMAGE_TOTAL_PIXELS.toDouble() / (targetW.toDouble() * targetH.toDouble()),
            )
            targetW = (targetW * downScale).toInt().coerceAtLeast(1)
            targetH = (targetH * downScale).toInt().coerceAtLeast(1)
        }
        return targetW to targetH
    }

    private fun renderPdfPageToFile(
        page: PdfRenderer.Page,
        outDir: File,
        outFile: File,
        checkCancelled: () -> Unit = {},
    ): Pair<Int, Int> {
        checkCancelled()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF render interrupted")
        val (targetW, targetH) = computeScaledPdfDimensions(page.width, page.height)
        val rawBitmap = createBitmap(targetW, targetH)
        var finalBitmap = rawBitmap
        try {
            Canvas(rawBitmap).drawColor(Color.WHITE)
            page.render(rawBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            checkCancelled()
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF render interrupted")

            // Every margin pixel gets looked at, so read them all at once, unless the page
            // is so long that the copy itself could run out of heap.
            val pixels = if (targetW * targetH <= MAX_PIXELS_IN_MEMORY) {
                IntArray(targetW * targetH).also { rawBitmap.getPixels(it, 0, targetW, 0, 0, targetW, targetH) }
            } else {
                null
            }
            val bounds = computeAutoCropBounds(targetW, targetH, { x, y ->
                paperBrightness(if (pixels != null) pixels[y * targetW + x] else rawBitmap[x, y])
            })
            checkCancelled()
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PDF render interrupted")
            if (bounds.left > 0 || bounds.top > 0 || bounds.right < rawBitmap.width || bounds.bottom < rawBitmap.height) {
                finalBitmap = Bitmap.createBitmap(
                    rawBitmap,
                    bounds.left,
                    bounds.top,
                    bounds.width,
                    bounds.height,
                )
            }

            ArchiveSecurity.requireSpace(outDir, finalBitmap.width * finalBitmap.height * 4L)
            val tmpFile = File(outDir, "${outFile.name}.tmp")
            var wrote = false
            try {
                tmpFile.outputStream().use { out ->
                    if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("PDF page not written")
                }
                if (!tmpFile.renameTo(outFile)) {
                    outFile.outputStream().use { out ->
                        if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("PDF page not written")
                    }
                    tmpFile.delete()
                }
                wrote = true
            } finally {
                if (!wrote) tmpFile.delete()
            }
            return finalBitmap.width to finalBitmap.height
        } finally {
            if (finalBitmap !== rawBitmap && !finalBitmap.isRecycled) {
                finalBitmap.recycle()
            }
            if (!rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }
        }
    }

    /** [PdfRenderer] reports a password as a [SecurityException]. */
    internal fun openPdf(pfd: ParcelFileDescriptor): PdfRenderer = try {
        PdfRenderer(pfd)
    } catch (e: SecurityException) {
        throw BookContentException(BookContentException.Reason.PASSWORD_PROTECTED, e)
    }

    /** A page that couldn't be shown: a warning sign and what it was, needing no translation. */
    private fun unshownPage(id: String, href: String, what: String) = EpubSentenceSegment(
        elementId = id,
        textHref = href,
        text = "\u26A0 $what",
        audioSrc = "",
        clipBeginMs = 0L,
        clipEndMs = 0L,
    )

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}

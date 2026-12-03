package org.hello.reader.core.engine.smil

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.feature.reader.ComicZoomState
import org.hello.reader.feature.reader.ReaderImageBlock
import org.hello.reader.feature.reader.ReaderSentenceItem
import org.hello.reader.feature.reader.ReaderTextGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** H3 device verification: 60-page PDF opens quickly, writes only page 1 eagerly, and renders subsequent pages on demand. */
@RunWith(AndroidJUnit4::class)
class PdfLazyRenderDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sixtyPagePdfRendersFirstPageEagerlyAndRestOnDemandViaCoil() = runBlocking {
        val dir = rule.activity.cacheDir
        val pdfFile = File(dir, "h3_60pages.pdf")
        val doc = PdfDocument()
        val bodyPaint = Paint().apply { textSize = 11f; color = Color.BLACK }
        val redPaint = Paint().apply { color = Color.RED }
        val greenPaint = Paint().apply { color = Color.GREEN }
        for (i in 1..60) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            for (line in 0 until 40) {
                page.canvas.drawText(
                    "The lighthouse keeper woke before the tide on page $i line $line",
                    110f,
                    130f + line * 14f,
                    bodyPaint,
                )
            }
            page.canvas.drawRect(50f, 400f, 74f, 406f, if (i == 60) greenPaint else redPaint)
            doc.finishPage(page)
        }
        pdfFile.outputStream().use(doc::writeTo)
        doc.close()

        val cache = File(dir, "h3_pdf_cache").apply {
            deleteRecursively()
            mkdirs()
        }

        val tStart = System.nanoTime()
        val extracted = checkNotNull(ComicAndPdfExtractor.extractPdf(pdfFile, cache))
        val elapsedMs = (System.nanoTime() - tStart) / 1_000_000L

        assertEquals(60, extracted.sentences.size)
        val firstFile = checkNotNull(extracted.sentences[0].imageFile)
        val secondFile = checkNotNull(extracted.sentences[1].imageFile)
        val lastFile = checkNotNull(extracted.sentences[59].imageFile)

        assertTrue("First page must be rendered eagerly", firstFile.isFile)
        assertFalse("Page 2 must stay lazy until viewed", secondFile.exists())
        assertFalse("Page 60 must stay lazy until viewed", lastFile.exists())

        val eagerDiskBytes = extracted.sentences.sumOf { it.imageFile?.takeIf(File::isFile)?.length() ?: 0L }
        assertTrue("Expected <5MB eager PNG output, got $eagerDiskBytes bytes", eagerDiskBytes < 5_000_000L)
        assertTrue("Expected lazy 60-page open under 5000ms, took ${elapsedMs}ms", elapsedMs < 5_000L)

        // Page 1 retains the margin mark from auto-crop.
        val page1Bitmap = BitmapFactory.decodeFile(firstFile.path)
        val p1Pixels = IntArray(page1Bitmap.width * page1Bitmap.height)
        page1Bitmap.getPixels(p1Pixels, 0, page1Bitmap.width, 0, 0, page1Bitmap.width, page1Bitmap.height)
        assertTrue("Expected page 1 red margin mark > 100px", p1Pixels.count { Color.red(it) > 180 && Color.green(it) < 90 } > 100)

        // Page 60 renders lazily through Coil on demand and keeps its green margin mark.
        val coilResult = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity)
                .data(lastFile)
                .allowHardware(false)
                .build(),
        )
        assertTrue("Expected Coil to materialize lazy page 60, got $coilResult", coilResult is SuccessResult)
        assertTrue("Expected page 60 PNG on disk after Coil load", lastFile.isFile)
        val page60Bitmap = BitmapFactory.decodeFile(lastFile.path)
        val p60Pixels = IntArray(page60Bitmap.width * page60Bitmap.height)
        page60Bitmap.getPixels(p60Pixels, 0, page60Bitmap.width, 0, 0, page60Bitmap.width, page60Bitmap.height)
        assertTrue("Expected page 60 green margin mark > 100px", p60Pixels.count { Color.green(it) > 180 && Color.red(it) < 90 } > 100)

        // Cached reload still hits even while intermediate pages remain lazy.
        BookContentCache.save(cache, pdfFile, extracted, null)
        assertNotNull("Expected BookContentCache hit for lazy PDF", BookContentCache.load(cache, pdfFile, null))
    }

    @Test
    fun failedLazyRenderShowsWarningWithPageNumberAndRecoversOnRetry() {
        val dir = rule.activity.cacheDir
        val pdfFile = File(dir, "h3_fail_retry.pdf")
        val doc = PdfDocument()
        val paint = Paint().apply { textSize = 14f; color = Color.BLACK }
        for (i in 1..3) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            page.canvas.drawText("Page $i content", 60f, 100f, paint)
            doc.finishPage(page)
        }
        pdfFile.outputStream().use(doc::writeTo)
        doc.close()

        val cache = File(dir, "h3_fail_retry_cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val extracted = checkNotNull(ComicAndPdfExtractor.extractPdf(pdfFile, cache))
        val page2Seg = extracted.sentences[1]
        val page2File = checkNotNull(page2Seg.imageFile)
        val outDir = checkNotNull(page2File.parentFile)

        // Force lazy render write failure on page 2
        assertTrue(outDir.setWritable(false))
        try {
            val item = ReaderSentenceItem(
                elementId = page2Seg.elementId,
                textHref = page2Seg.textHref,
                text = "",
                clipBeginMs = 0L,
                clipEndMs = 0L,
                imagePath = page2File.absolutePath,
                imageWidth = page2Seg.imageWidth,
                imageHeight = page2Seg.imageHeight,
                isFullPageImage = true,
            )
            rule.setContent {
                Box(Modifier.size(360.dp, 600.dp)) {
                    ReaderImageBlock(
                        sentence = item,
                        isFullPage = true,
                        isEInk = false,
                        isColorEInk = false,
                        isDarkPage = false,
                        zoomState = ComicZoomState(),
                        isRtl = false,
                        pageGestures = object : ReaderTextGestures {
                            override fun onTap(positionInWindow: Offset) {}
                            override fun onDoubleTap(sentence: ReaderSentenceItem) {}
                            override fun onSelectionStart(sentence: ReaderSentenceItem, offset: Int) {}
                            override fun onSelectionExtend(sentence: ReaderSentenceItem, offset: Int) {}
                            override fun onSelectionEnd(sentence: ReaderSentenceItem, anchorInWindow: Rect) {}
                        },
                    )
                }
            }

            // Warning with page number ("⚠ 2") and Retry button must appear instead of a blank page
            rule.waitUntil(10_000) {
                rule.onAllNodesWithText("\u26A0 2", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Retry").assertExists()

            // Restore writability and tap Retry: lazy page must render and warning must clear
            assertTrue(outDir.setWritable(true))
            rule.onNodeWithText("Retry").performClick()
            rule.waitUntil(15_000) {
                page2File.isFile && rule.onAllNodesWithText("\u26A0 2", substring = true).fetchSemanticsNodes().isEmpty()
            }
            assertTrue("Page 2 PNG should exist after Retry", page2File.isFile)
        } finally {
            outDir.setWritable(true)
        }
    }

    @Test
    fun twoThousandPageOpenCancelsUnder300MsAndParallelLoadsSucceed() = runBlocking {
        val dir = rule.activity.cacheDir
        val bigPdf = File(dir, "h3_2000pages.pdf")
        val doc = PdfDocument()
        val paint = Paint().apply { textSize = 11f; color = Color.BLACK }
        for (i in 1..2000) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            page.canvas.drawText("Page $i", 40f, 60f, paint)
            doc.finishPage(page)
        }
        bigPdf.outputStream().use(doc::writeTo)
        doc.close()

        val cancelCache = File(dir, "h3_cancel_cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val job = launch(Dispatchers.Default) {
            runInterruptible(Dispatchers.IO) {
                ComicAndPdfExtractor.extractPdf(bigPdf, cancelCache)
            }
        }
        delay(200)
        val tCancel = System.nanoTime()
        job.cancelAndJoin()
        val cancelMs = (System.nanoTime() - tCancel) / 1_000_000L
        assertTrue("Expected cancel-then-join under 300ms, took ${cancelMs}ms", cancelMs < 300L)
        assertEquals("Cancelled open must not cache partial result", null, BookContentCache.load(cancelCache, bigPdf, null))

        // 24 parallel lazy page loads must all succeed without OOM (capped by Semaphore(2))
        val parPdf = File(dir, "h3_25pages.pdf")
        val parDoc = PdfDocument()
        for (i in 1..25) {
            val page = parDoc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            for (l in 0 until 20) page.canvas.drawText("Parallel page $i line $l", 40f, 50f + l * 14f, paint)
            parDoc.finishPage(page)
        }
        parPdf.outputStream().use(parDoc::writeTo)
        parDoc.close()

        val parCache = File(dir, "h3_parallel_cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val extracted = checkNotNull(ComicAndPdfExtractor.extractPdf(parPdf, parCache))
        val results = extracted.sentences.drop(1).map { seg ->
            async(Dispatchers.Default) {
                rule.activity.imageLoader.execute(
                    ImageRequest.Builder(rule.activity)
                        .data(checkNotNull(seg.imageFile))
                        .allowHardware(false)
                        .size(2048, 3072)
                        .build(),
                ) is SuccessResult
            }
        }.awaitAll()
        assertEquals("All 24 parallel lazy PDF renders must succeed", 24, results.count { it })
    }
}

package org.hello.reader.core.engine.smil

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** B8: through the real PdfRenderer, auto-crop keeps small marks in the margins. */
@RunWith(AndroidJUnit4::class)
class PdfAutoCropTest {

    @Test
    fun marginMarksSurviveAutoCrop() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File(dir, "crop.pdf")
        val document = PdfDocument()
        val ink = Paint().apply { textSize = 11f }
        val red = Paint().apply { color = Color.RED }
        val blue = Paint().apply { color = Color.BLUE }
        val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
        for (line in 0 until 40) page.canvas.drawText("The lighthouse keeper woke before the tide $line", 110f, 130f + line * 14f, ink)
        page.canvas.drawRect(50f, 400f, 74f, 406f, red) // a note in the left margin
        page.canvas.drawRect(560f, 611f, 563f, 614f, blue) // a speck in the right margin
        document.finishPage(page)
        file.outputStream().use(document::writeTo)
        document.close()

        val cache = File(dir, "crop-cache").apply {
            deleteRecursively()
            mkdirs()
        }
        val image = checkNotNull(ComicAndPdfExtractor.extractPdf(file, cache)).sentences.single().imageFile
        val bitmap = BitmapFactory.decodeFile(checkNotNull(image).path)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("red note", pixels.count { Color.red(it) > 180 && Color.green(it) < 90 } > 100)
        assertTrue("blue speck", pixels.count { Color.blue(it) > 180 && Color.red(it) < 90 } > 4)
    }
}

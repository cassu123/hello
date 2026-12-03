package org.hello.reader.core.engine.smil

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** M6: through the real PdfRenderer, one bad page or a password doesn't fail silently. */
@RunWith(AndroidJUnit4::class)
class PdfFailureTest {

    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    /** A PDF whose middle page, of three, points at an object that isn't a page. */
    private fun pdfWithBadMiddlePage(): ByteArray {
        val objects = listOf(
            "<</Type/Catalog/Pages 2 0 R>>",
            "<</Type/Pages/Count 3/Kids[3 0 R 9 0 R 4 0 R]>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 120 160]>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 120 160]>>",
        )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body ->
            out.length.also { out.append("${i + 1} 0 obj").append(body).append("endobj\n") }
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append("%010d 00000 n \n".format(it)) }
        out.append("trailer<</Root 1 0 R/Size ${objects.size + 1}>>\nstartxref\n$xref\n%%EOF")
        return out.toString().toByteArray()
    }

    @Test
    fun oneBadPageKeepsItsPlace() {
        val file = File(dir, "bad-page.pdf").apply { writeBytes(pdfWithBadMiddlePage()) }
        val book = ComicAndPdfExtractor.extractPdf(file, File(dir, "bad-page-cache").apply { deleteRecursively(); mkdirs() })
        assertNotNull(book)
        val pages = book!!.sentences
        assertEquals(listOf("pdf_1", "pdf_2", "pdf_3"), pages.map { it.elementId })
        assertNotNull(pages[0].imageFile)
        assertTrue(pages[1].text.contains("2"))
        assertNotNull(pages[2].imageFile)
    }

    @Test
    fun passwordIsReported() {
        val file = File(dir, "locked.pdf").apply { writeBytes(Base64.decode("JVBERi0xLjMKJeLjz9MKMSAwIG9iago8PAovUHJvZHVjZXIgPDgyYjc5ODhmYzg+Cj4+CmVuZG9iagoyIDAgb2JqCjw8Ci9UeXBlIC9QYWdlcwovQ291bnQgMQovS2lkcyBbIDQgMCBSIF0KPj4KZW5kb2JqCjMgMCBvYmoKPDwKL1R5cGUgL0NhdGFsb2cKL1BhZ2VzIDIgMCBSCj4+CmVuZG9iago0IDAgb2JqCjw8Ci9UeXBlIC9QYWdlCi9SZXNvdXJjZXMgPDwKPj4KL01lZGlhQm94IFsgMC4wIDAuMCAxMjAgMTYwIF0KL1BhcmVudCAyIDAgUgo+PgplbmRvYmoKNSAwIG9iago8PAovViAyCi9SIDMKL0xlbmd0aCAxMjgKL1AgNDI5NDk2NzI5MgovRmlsdGVyIC9TdGFuZGFyZAovTyA8MGU1MjI5MjVhM2U0ZTg3NGMzY2ZhY2JlZjUxMWE3M2FjNGVjMmJkODY1ZGNkM2Q0NjI3NjE0OTE3YWJmZDdlND4KL1UgPGNiYjZjNjUwYmFjOWI1NTk1YzJkOTJlOTUwZjlmZTAxMjhiZjRlNWU0ZTc1OGE0MTY0MDA0ZTU2ZmZmYTAxMDg+Cj4+CmVuZG9iagp4cmVmCjAgNgowMDAwMDAwMDAwIDY1NTM1IGYgCjAwMDAwMDAwMTUgMDAwMDAgbiAKMDAwMDAwMDA1OSAwMDAwMCBuIAowMDAwMDAwMTE4IDAwMDAwIG4gCjAwMDAwMDAxNjcgMDAwMDAgbiAKMDAwMDAwMDI2MSAwMDAwMCBuIAp0cmFpbGVyCjw8Ci9TaXplIDYKL1Jvb3QgMyAwIFIKL0luZm8gMSAwIFIKL0lEIFsgPDM2NjQ2NjYyNjYzMzM5MzEzMzM4MzMzMTM1MzQ2MzYzMzgzMTM3MzI2NTYxMzAzMjM3MzIzNTM2MzkzMzMzNjE+IDwzNjY0NjY2MjY2MzMzOTMxMzMzODMzMzEzNTM0NjM2MzM4MzEzNzMyNjU2MTMwMzIzNzMyMzUzNjM5MzMzMzYxPiBdCi9FbmNyeXB0IDUgMCBSCj4+CnN0YXJ0eHJlZgo0NzYKJSVFT0YK", Base64.DEFAULT)) }
        assertThrows(IOException::class.java) { ComicAndPdfExtractor.extractPdf(file, dir) }
    }
}

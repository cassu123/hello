package org.hello.reader.core.data

import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Base64
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.hello.reader.core.database.HelloDatabase
import org.hello.reader.core.model.Book
import org.hello.reader.core.util.BookContentException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** M2 and M3: real imports through MediaMetadataRetriever and PdfRenderer. */
@RunWith(AndroidJUnit4::class)
class LocalImportNamingTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, HelloDatabase::class.java).build()
    private val importer = LocalBookImporter(context, database.bookDao())

    @After
    fun close() = database.close()

    private fun import(file: File): Book = runBlocking {
        importer.importFromUri(Uri.fromFile(file)).getOrThrow().also { importer.deleteLocalBook(it) }
    }

    /** One second of silent MP3 under an ID3v2.3 tag. */
    private fun mp3(vararg tags: Pair<String, String>): ByteArray {
        val frames = ByteArrayOutputStream()
        for ((id, value) in tags) {
            val body = byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)
            frames.write(id.toByteArray())
            frames.write(byteArrayOf(0, 0, 0, body.size.toByte(), 0, 0))
            frames.write(body)
        }
        val size = frames.size()
        val header = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, (size shr 7).toByte(), (size and 0x7F).toByte())
        val audioFrame = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0) + ByteArray(413)
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(frames.toByteArray())
        repeat(40) { out.write(audioFrame) }
        return out.toByteArray()
    }

    private fun audioZip(name: String, vararg tracks: ByteArray): File {
        val file = File(context.cacheDir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            tracks.forEachIndexed { i, bytes ->
                zip.putNextEntry(ZipEntry("%02d.mp3".format(i + 1)))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun audioZipIsNamedByItsAlbum() {
        val file = audioZip(
            "album.zip",
            mp3("TALB" to "The Long Walk", "TIT2" to "Chapter 1"),
            mp3("TALB" to "The Long Walk", "TIT2" to "Chapter 2"),
        )
        assertEquals("The Long Walk", import(file).title)
    }

    @Test
    fun audioZipWithoutAlbumIsNamedByItsFile() {
        val file = audioZip("River Journey.zip", mp3("TIT2" to "Chapter 1"), mp3("TIT2" to "Chapter 2"))
        assertEquals("River Journey", import(file).title)
    }

    @Test
    fun lockedAndBrokenPdfsAreRefusedWithAReason() = runBlocking {
        val locked = File(context.cacheDir, "locked-import.pdf").apply { writeBytes(Base64.decode("JVBERi0xLjMKJeLjz9MKMSAwIG9iago8PAovUHJvZHVjZXIgPDgyYjc5ODhmYzg+Cj4+CmVuZG9iagoyIDAgb2JqCjw8Ci9UeXBlIC9QYWdlcwovQ291bnQgMQovS2lkcyBbIDQgMCBSIF0KPj4KZW5kb2JqCjMgMCBvYmoKPDwKL1R5cGUgL0NhdGFsb2cKL1BhZ2VzIDIgMCBSCj4+CmVuZG9iago0IDAgb2JqCjw8Ci9UeXBlIC9QYWdlCi9SZXNvdXJjZXMgPDwKPj4KL01lZGlhQm94IFsgMC4wIDAuMCAxMjAgMTYwIF0KL1BhcmVudCAyIDAgUgo+PgplbmRvYmoKNSAwIG9iago8PAovViAyCi9SIDMKL0xlbmd0aCAxMjgKL1AgNDI5NDk2NzI5MgovRmlsdGVyIC9TdGFuZGFyZAovTyA8MGU1MjI5MjVhM2U0ZTg3NGMzY2ZhY2JlZjUxMWE3M2FjNGVjMmJkODY1ZGNkM2Q0NjI3NjE0OTE3YWJmZDdlND4KL1UgPGNiYjZjNjUwYmFjOWI1NTk1YzJkOTJlOTUwZjlmZTAxMjhiZjRlNWU0ZTc1OGE0MTY0MDA0ZTU2ZmZmYTAxMDg+Cj4+CmVuZG9iagp4cmVmCjAgNgowMDAwMDAwMDAwIDY1NTM1IGYgCjAwMDAwMDAwMTUgMDAwMDAgbiAKMDAwMDAwMDA1OSAwMDAwMCBuIAowMDAwMDAwMTE4IDAwMDAwIG4gCjAwMDAwMDAxNjcgMDAwMDAgbiAKMDAwMDAwMDI2MSAwMDAwMCBuIAp0cmFpbGVyCjw8Ci9TaXplIDYKL1Jvb3QgMyAwIFIKL0luZm8gMSAwIFIKL0lEIFsgPDM2NjQ2NjYyNjYzMzM5MzEzMzM4MzMzMTM1MzQ2MzYzMzgzMTM3MzI2NTYxMzAzMjM3MzIzNTM2MzkzMzMzNjE+IDwzNjY0NjY2MjY2MzMzOTMxMzMzODMzMzEzNTM0NjM2MzM4MzEzNzMyNjU2MTMwMzIzNzMyMzUzNjM5MzMzMzYxPiBdCi9FbmNyeXB0IDUgMCBSCj4+CnN0YXJ0eHJlZgo0NzYKJSVFT0YK", Base64.DEFAULT)) }
        val broken = File(context.cacheDir, "broken-import.pdf").apply { writeText("%PDF-1.4\nnot really a PDF") }
        assertTrue(importer.importFromUri(Uri.fromFile(locked)).exceptionOrNull() is BookContentException)
        assertTrue(importer.importFromUri(Uri.fromFile(broken)).exceptionOrNull() is InvalidBookFileException)
    }

    @Test
    fun pdfHasNoInventedAuthor() {
        val file = File(context.cacheDir, "plain.pdf")
        val document = PdfDocument()
        document.finishPage(document.startPage(PdfDocument.PageInfo.Builder(120, 160, 1).create()))
        file.outputStream().use(document::writeTo)
        document.close()
        assertEquals(emptyList<String>(), import(file).authors)
    }
}

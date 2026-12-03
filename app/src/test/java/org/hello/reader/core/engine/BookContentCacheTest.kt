package org.hello.reader.core.engine

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.EpubSentenceSegment
import org.hello.reader.core.engine.smil.ExtractedEpubContent
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.util.ReaderCacheUtils
import org.hello.reader.regression.SettledTemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class BookContentCacheTest {

    @get:Rule
    val tempFolder = SettledTemporaryFolder()

    @Test
    fun serializationRoundTrip_preservesAllContent() {
        val audioFile1 = tempFolder.newFile("track1.mp3").apply { writeText("audio content 1") }
        val audioFile2 = tempFolder.newFile("track2.mp3").apply { writeText("audio content 2 longer") }
        val comicImage = tempFolder.newFile("page01.png").apply { writeText("png-image-bytes") }

        val original = ExtractedEpubContent(
            smilNodes = listOf(
                SmilParNode("par_1", "text/ch1.xhtml", "p_1", "audio/1.mp3", 0L, 1500L),
                SmilParNode("par_2", "text/ch1.xhtml", "p_2", "audio/1.mp3", 1500L, 3500L),
            ),
            sentences = listOf(
                EpubSentenceSegment(
                    elementId = "p_1",
                    textHref = "text/ch1.xhtml",
                    text = "First sentence of the book.",
                    audioSrc = "audio/1.mp3",
                    clipBeginMs = 0L,
                    clipEndMs = 1500L,
                    isChapterStart = true,
                    chapterTitle = "Chapter One",
                    rawHtmlId = "h1_1",
                    footnoteText = "Footnote explanation here.",
                    footnoteLabel = "1",
                ),
                EpubSentenceSegment(
                    elementId = "p_2",
                    textHref = "text/ch1.xhtml",
                    text = "Second sentence of the book.",
                    audioSrc = "audio/1.mp3",
                    clipBeginMs = 1500L,
                    clipEndMs = 3500L,
                    isChapterStart = false,
                    chapterTitle = null,
                    rawHtmlId = null,
                ),
                EpubSentenceSegment(
                    elementId = "img_1",
                    textHref = "text/page01.xhtml",
                    text = "",
                    audioSrc = "",
                    clipBeginMs = 0L,
                    clipEndMs = 0L,
                    isChapterStart = true,
                    chapterTitle = "Comic Page 1",
                    imageFile = comicImage,
                    imageWidth = 800,
                    imageHeight = 1200,
                    isFullPageImage = true,
                    imageAlt = "Splash page",
                ),
            ),
            extractedAudioFile = audioFile1,
            tocTitles = mapOf("text/ch1.xhtml" to "Chapter 1", "text/ch2.xhtml" to "Chapter 2"),
            audioTracks = listOf(
                AudioTrackItem(file = audioFile1, audioSrc = "audio/1.mp3", startOffsetMs = 0L, durationMs = 10000L),
                AudioTrackItem(file = audioFile2, audioSrc = "audio/2.mp3", startOffsetMs = 10000L, durationMs = 12000L),
            ),
            isFixedLayoutOrComic = true,
            pageProgressionDirection = "rtl",
        )

        val bos = ByteArrayOutputStream()
        BookContentCache.serialize(original, bos)
        val bis = ByteArrayInputStream(bos.toByteArray())
        val restored = checkNotNull(BookContentCache.deserialize(bis))
        assertEquals(original.smilNodes, restored.smilNodes)
        assertEquals(original.sentences, restored.sentences)
        assertEquals(original.tocTitles, restored.tocTitles)
        assertEquals(original.isFixedLayoutOrComic, restored.isFixedLayoutOrComic)
        assertEquals(original.pageProgressionDirection, restored.pageProgressionDirection)
        assertEquals(comicImage.absolutePath, restored.sentences[2].imageFile?.absolutePath)
        assertEquals(800, restored.sentences[2].imageWidth)
        assertEquals(1200, restored.sentences[2].imageHeight)
        assertTrue(restored.sentences[2].isFullPageImage)
        assertEquals("Splash page", restored.sentences[2].imageAlt)
        assertEquals("Footnote explanation here.", restored.sentences[0].footnoteText)
        assertEquals("1", restored.sentences[0].footnoteLabel)
        assertEquals(original.extractedAudioFile?.absolutePath, restored.extractedAudioFile?.absolutePath)
        assertEquals(original.audioTracks.size, restored.audioTracks.size)
        for (i in original.audioTracks.indices) {
            val origTrack = original.audioTracks[i]
            val restTrack = restored.audioTracks[i]
            assertEquals(origTrack.file.absolutePath, restTrack.file.absolutePath)
            assertEquals(origTrack.audioSrc, restTrack.audioSrc)
            assertEquals(origTrack.startOffsetMs, restTrack.startOffsetMs)
            assertEquals(origTrack.durationMs, restTrack.durationMs)
        }
    }

    @Test
    fun computeKey_invalidatesOnFileModificationOrSizeChange() {
        val epub = tempFolder.newFile("sample.epub").apply {
            writeText("dummy epub content")
        }

        val key1 = BookContentCache.computeKey(epub)

        // Modify length
        epub.writeText("dummy epub content with additional bytes appended")
        val key2 = BookContentCache.computeKey(epub)
        assertNotEquals(key1, key2)

        // Modify last modified timestamp
        epub.setLastModified(epub.lastModified() + 10_000L)
        val key3 = BookContentCache.computeKey(epub)
        assertNotEquals(key2, key3)
    }

    @Test
    fun staleAudioTrack_treatedAsCacheMissWhenFileMissing() {
        val trackFile = tempFolder.newFile("track.mp3").apply { writeText("audio bytes") }
        val content = ExtractedEpubContent(
            smilNodes = emptyList(),
            sentences = listOf(
                EpubSentenceSegment("p_1", "c.xhtml", "Text", "t.mp3", 0L, 1000L)
            ),
            extractedAudioFile = trackFile,
            tocTitles = emptyMap(),
            audioTracks = listOf(
                AudioTrackItem(file = trackFile, audioSrc = "t.mp3", startOffsetMs = 0L, durationMs = 1000L)
            ),
        )

        val bos = ByteArrayOutputStream()
        BookContentCache.serialize(content, bos)

        // Delete track file so it is now missing
        trackFile.delete()

        val restored = BookContentCache.deserialize(ByteArrayInputStream(bos.toByteArray()))
        assertNull("Missing audio track file must trigger cache miss (return null)", restored)
    }

    @Test
    fun staleAudioTrack_treatedAsCacheMissWhenFileSizeMismatches() {
        val trackFile = tempFolder.newFile("track_mismatch.mp3").apply { writeText("original length") }
        val content = ExtractedEpubContent(
            smilNodes = emptyList(),
            sentences = listOf(
                EpubSentenceSegment("p_1", "c.xhtml", "Text", "t.mp3", 0L, 1000L)
            ),
            extractedAudioFile = null,
            tocTitles = emptyMap(),
            audioTracks = listOf(
                AudioTrackItem(file = trackFile, audioSrc = "t.mp3", startOffsetMs = 0L, durationMs = 1000L)
            ),
        )

        val bos = ByteArrayOutputStream()
        BookContentCache.serialize(content, bos)

        // Change file size
        trackFile.writeText("longer text causing size mismatch")

        val restored = BookContentCache.deserialize(ByteArrayInputStream(bos.toByteArray()))
        assertNull("Modified audio track size must trigger cache miss (return null)", restored)
    }

    @Test
    fun staleImageFile_treatedAsCacheMissWhenMissingOrModified() {
        val imageFile = tempFolder.newFile("comic_panel.png").apply { writeText("original-image-bytes") }
        val content = ExtractedEpubContent(
            smilNodes = emptyList(),
            sentences = listOf(
                EpubSentenceSegment(
                    elementId = "img_1",
                    textHref = "comic.xhtml",
                    text = "",
                    audioSrc = "",
                    clipBeginMs = 0L,
                    clipEndMs = 0L,
                    imageFile = imageFile,
                    imageWidth = 800,
                    imageHeight = 1200,
                    isFullPageImage = true,
                ),
            ),
        )

        val bos = ByteArrayOutputStream()
        BookContentCache.serialize(content, bos)
        val cachedBytes = bos.toByteArray()

        // Valid while file matches size
        assertNotNull(BookContentCache.deserialize(ByteArrayInputStream(cachedBytes)))

        // Modified size -> cache miss
        imageFile.writeText("different-length-image-bytes-here")
        assertNull("Modified image file size must trigger cache miss", BookContentCache.deserialize(ByteArrayInputStream(cachedBytes)))

        // Deleted file -> cache miss
        imageFile.delete()
        assertNull("Missing image file must trigger cache miss", BookContentCache.deserialize(ByteArrayInputStream(cachedBytes)))
    }

    @Test
    fun corruptedCache_recoversGracefullyWithoutCrash() {
        val truncatedBytes = byteArrayOf(0x48, 0x45, 0x4C, 0x43, 0x00, 0x00, 0x00, 0x01, 0x00)
        val restoredTruncated = BookContentCache.deserialize(ByteArrayInputStream(truncatedBytes))
        assertNull("Truncated stream must return null without crashing", restoredTruncated)

        val wrongMagic = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01)
        val restoredWrongMagic = BookContentCache.deserialize(ByteArrayInputStream(wrongMagic))
        assertNull("Wrong magic must return null", restoredWrongMagic)
    }

    @Test
    fun cacheEviction_keepsNewest20Files() {
        val cacheDir = tempFolder.newFolder("reader-cache")
        // Create 25 files with increasing lastModified timestamps
        val files = (1..25).map { i ->
            File(cacheDir, "content_test_$i.bin").apply {
                writeText("data $i")
                setLastModified(1000L * i)
            }
        }

        BookContentCache.evictOldFiles(cacheDir, maxFiles = 20)

        val remaining = cacheDir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals(20, remaining.size)

        // The 5 oldest (1..5) must have been deleted, the 20 newest (6..25) must remain
        for (i in 1..5) {
            assertFalse("Old file content_test_$i.bin should have been evicted", File(cacheDir, "content_test_$i.bin").exists())
        }
        for (i in 6..25) {
            assertTrue("Newer file content_test_$i.bin should remain", File(cacheDir, "content_test_$i.bin").exists())
        }
    }

    @Test
    fun nullCacheDir_returnsNullGracefully() {
        val epub = tempFolder.newFile("book.epub").apply { writeText("content") }
        assertNull(BookContentCache.load(null, epub))
        assertNull(BookContentCache.resolveCacheDir(null))
    }

    @Test
    fun audioOutputDir_includedInKey_andPreventsCrossHitsBothDirections() {
        val epub = tempFolder.newFile("test_audio.epub").apply { writeText("epub data") }
        val outputDir = tempFolder.newFolder("audio-output")

        val keyWithNull = BookContentCache.computeKey(epub, audioOutputDir = null)
        val keyWithDir = BookContentCache.computeKey(epub, audioOutputDir = outputDir)
        assertNotEquals("audioOutputDir null vs non-null must produce different keys", keyWithNull, keyWithDir)

        val content = ExtractedEpubContent(
            smilNodes = emptyList(),
            sentences = listOf(EpubSentenceSegment("p_1", "t.xhtml", "Text", "", 0L, 1000L)),
            extractedAudioFile = null,
            tocTitles = emptyMap(),
            audioTracks = emptyList(),
        )

        val cacheDir = tempFolder.newFolder("reader-cache-output-dir")

        // 1. Save with audioOutputDir
        BookContentCache.save(cacheDir, epub, content, audioOutputDir = outputDir)

        // Loading with null must be a miss
        val missNull = BookContentCache.load(cacheDir, epub, audioOutputDir = null)
        assertNull("Saved with outputDir must miss when loaded with null", missNull)

        // Loading with outputDir must hit
        val hitDir = BookContentCache.load(cacheDir, epub, audioOutputDir = outputDir)
        assertNotNull("Saved with outputDir must hit when loaded with outputDir", hitDir)

        // 2. Save another entry with audioOutputDir = null
        val epub2 = tempFolder.newFile("test_audio2.epub").apply { writeText("epub2 data") }
        BookContentCache.save(cacheDir, epub2, content, audioOutputDir = null)

        // Loading with outputDir must be a miss
        val missDir = BookContentCache.load(cacheDir, epub2, audioOutputDir = outputDir)
        assertNull("Saved with null must miss when loaded with outputDir", missDir)

        // Loading with null must hit
        val hitNull = BookContentCache.load(cacheDir, epub2, audioOutputDir = null)
        assertNotNull("Saved with null must hit when loaded with null", hitNull)
    }

    @Test
    fun eviction_prefixIsolated_and_lruTouchPreservesRecentlyAccessedFile() {
        val cacheDir = tempFolder.newFolder("reader-cache-prefix-test")

        // Create 25 content_ files
        for (i in 1..25) {
            File(cacheDir, "content_key_$i.bin").apply {
                writeText("content $i")
                setLastModified(1000L * i)
            }
        }

        // Create 5 pages_ files
        for (i in 1..5) {
            File(cacheDir, "pages_key_$i.bin").apply {
                writeText("page $i")
                setLastModified(1000L * i)
            }
        }

        // Touch the 2nd oldest content file so it becomes newest in access order
        val touchedFile = File(cacheDir, "content_key_2.bin")
        touchedFile.setLastModified(100_000L)

        // Evict content_ files
        BookContentCache.evictOldFiles(cacheDir, maxFiles = 20)

        // 1. Prefix isolation: ALL 5 pages_ files must remain untouched
        for (i in 1..5) {
            assertTrue("pages_ file $i must not be evicted by content eviction", File(cacheDir, "pages_key_$i.bin").exists())
        }

        // 2. LRU behavior: the touched file (content_key_2.bin) must survive, while content_key_1 and content_key_3..6 are evicted
        assertTrue("Touched content_key_2.bin must survive eviction", touchedFile.exists())
        assertFalse("Old untouched content_key_1.bin must be evicted", File(cacheDir, "content_key_1.bin").exists())
        assertFalse("Old untouched content_key_3.bin must be evicted", File(cacheDir, "content_key_3.bin").exists())
    }

    @Test
    fun saveAsync_usesReaderCacheUtilsWriteScopeByDefault() = runTest {
        val cacheDir = tempFolder.newFolder("reader-cache")
        val epubFile = tempFolder.newFile("dummy.epub").apply { writeText("dummy epub") }
        val content = ExtractedEpubContent(emptyList(), emptyList())
        val originalScope = ReaderCacheUtils.writeScope
        var writeScopeDispatched = false
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                writeScopeDispatched = true
                Dispatchers.IO.dispatch(context, block)
            }
        }
        val testScope = CoroutineScope(SupervisorJob() + trackingDispatcher)
        try {
            ReaderCacheUtils.writeScope = testScope
            val job = BookContentCache.saveAsync(
                cacheDir = cacheDir,
                epubFile = epubFile,
                content = content,
            )
            val nonNullJob = checkNotNull(job) { "saveAsync should return a non-null Job" }
            nonNullJob.join()
            assertTrue(
                "saveAsync without explicit scope must dispatch onto ReaderCacheUtils.writeScope",
                writeScopeDispatched,
            )
            val files = checkNotNull(cacheDir.listFiles { f -> f.name.startsWith(BookContentCache.PREFIX_CONTENT) })
            assertEquals("Cache file must be created on disk", 1, files.size)
        } finally {
            ReaderCacheUtils.writeScope = originalScope
        }
    }
}

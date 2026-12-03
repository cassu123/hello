package org.hello.reader.feature.reader

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.hello.reader.core.util.ReaderCacheUtils
import org.hello.reader.core.util.ReaderPerfTracker
import org.hello.reader.regression.SettledTemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

class ReaderPaginationCacheTest {

    @get:Rule
    val tempFolder = SettledTemporaryFolder()

    private val sampleSentences = listOf(
        ReaderSentenceItem(
            elementId = "p_1",
            textHref = "ch1.xhtml",
            text = "It was the best of times, it was the worst of times.",
            clipBeginMs = 0L,
            clipEndMs = 2000L,
            isChapterStart = true,
            chapterTitle = "Chapter 1",
        ),
        ReaderSentenceItem(
            elementId = "p_2",
            textHref = "ch1.xhtml",
            text = "It was the age of wisdom, it was the age of foolishness.",
            clipBeginMs = 2000L,
            clipEndMs = 4500L,
            isChapterStart = false,
        ),
        ReaderSentenceItem(
            elementId = "p_3",
            textHref = "ch1.xhtml",
            text = "It was the epoch of belief, it was the epoch of incredulity.",
            clipBeginMs = 4500L,
            clipEndMs = 7000L,
            isChapterStart = false,
        ),
    )

    private val samplePages = listOf(
        ReaderPage(
            fragments = listOf(
                PageFragment(sentence = sampleSentences[0], start = 0, end = 25),
                PageFragment(sentence = sampleSentences[0], start = 25, end = sampleSentences[0].text.length),
                PageFragment(sentence = sampleSentences[1], start = 0, end = sampleSentences[1].text.length),
            )
        ),
        ReaderPage(
            fragments = listOf(
                PageFragment(sentence = sampleSentences[2], start = 0, end = 27),
                PageFragment(sentence = sampleSentences[2], start = 27, end = sampleSentences[2].text.length),
            )
        ),
    )

    @Test
    fun binarySerialization_roundTrip_and_freshCachedPageEquality() {
        val bos = ByteArrayOutputStream()
        ReaderPaginationCache.serialize(samplePages, sampleSentences, bos)

        val bis = ByteArrayInputStream(bos.toByteArray())
        val restored = checkNotNull(ReaderPaginationCache.deserialize(bis, sampleSentences))
        // Fresh vs cached page equality
        assertEquals(samplePages, restored)
        assertEquals(2, restored.size)
        assertEquals(3, restored[0].fragments.size)
        assertEquals(2, restored[1].fragments.size)
        assertEquals("It was the best of times,", restored[0].fragments[0].text)
    }

    @Test
    fun duplicateElementIdsAcrossDocuments_mapsToCorrectSentenceInstance() {
        // Two sentences in different chapters sharing the same elementId "p_1"
        val sentenceCh1 = ReaderSentenceItem(
            elementId = "p_1",
            textHref = "text/ch1.xhtml",
            text = "Text from Chapter 1.",
            clipBeginMs = 0L,
            clipEndMs = 1000L,
        )
        val sentenceCh2 = ReaderSentenceItem(
            elementId = "p_1", // duplicate id across documents!
            textHref = "text/ch2.xhtml",
            text = "Text from Chapter 2 is completely distinct.",
            clipBeginMs = 1000L,
            clipEndMs = 2500L,
        )
        val sentences = listOf(sentenceCh1, sentenceCh2)

        val pages = listOf(
            ReaderPage(listOf(PageFragment(sentenceCh1, 0, sentenceCh1.text.length))),
            ReaderPage(listOf(PageFragment(sentenceCh2, 0, sentenceCh2.text.length))),
        )

        val bos = ByteArrayOutputStream()
        ReaderPaginationCache.serialize(pages, sentences, bos)

        val restored = checkNotNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(bos.toByteArray()), sentences))
        assertEquals(2, restored.size)

        // Must resolve to the exact sentence instance, not the first one matching elementId
        assertSame("Fragment 0 must map to sentenceCh1", sentenceCh1, restored[0].fragments[0].sentence)
        assertEquals("Text from Chapter 1.", restored[0].fragments[0].text)

        assertSame("Fragment 1 must map to sentenceCh2", sentenceCh2, restored[1].fragments[0].sentence)
        assertEquals("Text from Chapter 2 is completely distinct.", restored[1].fragments[0].text)
    }

    @Test
    fun fileSaveAndLoad_worksCorrectly() {
        val cacheDir = tempFolder.newFolder("reader-cache")
        val key = "test_key_123"

        ReaderPaginationCache.save(cacheDir, key, samplePages, sampleSentences)
        val loaded = ReaderPaginationCache.load(cacheDir, key, sampleSentences)

        assertNotNull(loaded)
        assertEquals(samplePages, loaded)
    }

    @Test
    fun computeContentFingerprint_changesOnAnySentenceElementOrTextChange() {
        val s1 = ReaderSentenceItem("p_1", "ch1.xhtml", "Original text", 0L, 1000L)
        val baseFp = ReaderPaginationCache.computeContentFingerprint(listOf(s1))

        // Text change
        val textChangedFp = ReaderPaginationCache.computeContentFingerprint(listOf(s1.copy(text = "Modified text")))
        assertNotEquals(baseFp, textChangedFp)

        // Href change
        val hrefChangedFp = ReaderPaginationCache.computeContentFingerprint(listOf(s1.copy(textHref = "ch2.xhtml")))
        assertNotEquals(baseFp, hrefChangedFp)

        // ElementId change
        val idChangedFp = ReaderPaginationCache.computeContentFingerprint(listOf(s1.copy(elementId = "p_2")))
        assertNotEquals(baseFp, idChangedFp)
    }

    @Test
    fun computeKey_invalidatesOnEveryStyleLayoutFingerprintAndEnvironmentChange() {
        val base = PaginationCacheParams(
            contentFingerprint = "fingerprint_1",
            sentenceCount = 100,
            textWidthPx = 800,
            pageHeightPx = 1200f,
            paragraphSpacingPx = 16f,
            density = 2.5f,
            fontScale = 1.0f,
            fontFamilyName = "Literata",
            customFontUri = "",
            fontSizeSp = 18f,
            lineHeightSp = 26f,
            letterSpacingEm = 0.02f,
            fontWeight = 400,
            textAlign = "Start",
            hyphens = "None",
            lineBreak = "Simple",
            appVersionCode = 10L,
            buildFingerprint = "google/pixel/device:14/...",
        )
        val baseKey = ReaderPaginationCache.computeKey(base)

        // 1. contentFingerprint
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(contentFingerprint = "fingerprint_2")))
        // 2. sentenceCount
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(sentenceCount = 101)))
        // 3. textWidthPx
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(textWidthPx = 799)))
        // 4. pageHeightPx
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(pageHeightPx = 1199f)))
        // 5. paragraphSpacingPx
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(paragraphSpacingPx = 18f)))
        // 6. density
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(density = 3.0f)))
        // 7. fontScale
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(fontScale = 1.15f)))
        // 8. fontFamilyName
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(fontFamilyName = "Inter")))
        // 9. customFontUri
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(customFontUri = "content://font.ttf")))
        // 10. fontSizeSp
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(fontSizeSp = 20f)))
        // 11. lineHeightSp
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(lineHeightSp = 28f)))
        // 12. letterSpacingEm
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(letterSpacingEm = 0.05f)))
        // 13. fontWeight
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(fontWeight = 600)))
        // 14. textAlign
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(textAlign = "Justify")))
        // 15. hyphens
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(hyphens = "Auto")))
        // 16. lineBreak
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(lineBreak = "Paragraph")))
        // 17. appVersionCode (app update)
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(appVersionCode = 11L)))
        // 18. buildFingerprint (OS update / system font change)
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(buildFingerprint = "google/pixel/device:15/...")))
        // 19. localeTags (hyphenation and dictionary rules)
        assertNotEquals(baseKey, ReaderPaginationCache.computeKey(base.copy(localeTags = "de-DE")))
    }

    @Test
    fun computeKey_distinguishesLocalesAndMatchesIdenticalParams() {
        val baseEn = PaginationCacheParams(
            contentFingerprint = "fingerprint_locale",
            sentenceCount = 50,
            textWidthPx = 800,
            pageHeightPx = 1200f,
            paragraphSpacingPx = 16f,
            density = 2.5f,
            fontScale = 1.0f,
            fontFamilyName = "Literata",
            customFontUri = "",
            fontSizeSp = 18f,
            lineHeightSp = 26f,
            letterSpacingEm = 0.02f,
            fontWeight = 400,
            textAlign = "Start",
            hyphens = "Auto",
            lineBreak = "Simple",
            localeTags = "en-US",
            appVersionCode = 10L,
            buildFingerprint = "test-fingerprint",
        )
        val baseDe = baseEn.copy(localeTags = "de-DE")
        val identicalEn = baseEn.copy()

        val keyEn = ReaderPaginationCache.computeKey(baseEn)
        val keyDe = ReaderPaginationCache.computeKey(baseDe)
        val keyIdentical = ReaderPaginationCache.computeKey(identicalEn)

        assertNotEquals("Different locales (en-US vs de-DE) must produce different cache keys", keyEn, keyDe)
        assertEquals("Identical parameters must produce identical cache keys", keyEn, keyIdentical)
    }

    @Test
    fun saveAsync_usesReaderCacheUtilsWriteScopeByDefault() = runTest {
        val cacheDir = tempFolder.newFolder("reader-cache")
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
            val job = ReaderPaginationCache.saveAsync(
                cacheDir = cacheDir,
                key = "scope_test_key",
                pages = emptyList(),
                sentences = emptyList(),
            )
            val nonNullJob = checkNotNull(job) { "saveAsync should return a non-null Job" }
            nonNullJob.join()
            assertTrue(
                "saveAsync without explicit scope must dispatch onto ReaderCacheUtils.writeScope",
                writeScopeDispatched,
            )
            val files = checkNotNull(cacheDir.listFiles { f -> f.name.startsWith(ReaderPaginationCache.PREFIX_PAGES) })
            assertEquals("Cache file must be created on disk", 1, files.size)
        } finally {
            ReaderCacheUtils.writeScope = originalScope
        }
    }

    @Test
    fun corruptedCache_recoversGracefullyWithoutCrashing() {
        // Truncated data
        val truncated = byteArrayOf(0x50, 0x41, 0x47, 0x45, 0x00, 0x00, 0x00, 0x01, 0x00)
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(truncated), sampleSentences))

        // Wrong magic
        val wrongMagic = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01)
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(wrongMagic), sampleSentences))

        // Sentence index out of bounds
        val bosOutOfBoundsSentence = ByteArrayOutputStream()
        DataOutputStream(bosOutOfBoundsSentence).apply {
            writeInt(0x50414745) // MAGIC
            writeInt(ReaderPaginationCache.CACHE_VERSION) // VERSION
            writeInt(1) // pageCount = 1
            writeInt(1) // fragmentCount = 1
            writeInt(999) // sentenceIndex out of bounds!
            writeInt(0)
            writeInt(10)
        }
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(bosOutOfBoundsSentence.toByteArray()), sampleSentences))

        // Text offset out of bounds (end > sentence text length)
        val bosOutOfBoundsOffset = ByteArrayOutputStream()
        DataOutputStream(bosOutOfBoundsOffset).apply {
            writeInt(0x50414745)
            writeInt(ReaderPaginationCache.CACHE_VERSION)
            writeInt(1)
            writeInt(1)
            writeInt(0) // sentenceIndex = 0
            writeInt(0)
            writeInt(999999) // end > sentence text length!
        }
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(bosOutOfBoundsOffset.toByteArray()), sampleSentences))

        // Start > End
        val bosInvertedOffsets = ByteArrayOutputStream()
        DataOutputStream(bosInvertedOffsets).apply {
            writeInt(0x50414745)
            writeInt(ReaderPaginationCache.CACHE_VERSION)
            writeInt(1)
            writeInt(1)
            writeInt(0)
            writeInt(20)
            writeInt(10) // start (20) > end (10)!
        }
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(bosInvertedOffsets.toByteArray()), sampleSentences))
    }

    @Test
    fun oldVersionCache_isTreatedAsCacheMiss() {
        val bosOldVersion = ByteArrayOutputStream()
        DataOutputStream(bosOldVersion).apply {
            writeInt(0x50414745) // MAGIC
            writeInt(1) // Old version 1 (current is 2)
            writeInt(1)
            writeInt(1)
            writeInt(0)
            writeInt(0)
            writeInt(10)
        }
        assertNull(ReaderPaginationCache.deserialize(ByteArrayInputStream(bosOldVersion.toByteArray()), sampleSentences))
    }

    @Test
    fun cacheEviction_prefixIsolated_and_lruTouchPreservesRecentlyAccessedFile() {
        val cacheDir = tempFolder.newFolder("reader-cache-pages")

        // Create 25 pages_ files
        for (i in 1..25) {
            File(cacheDir, "pages_key_$i.bin").apply {
                writeText("data $i")
                setLastModified(1000L * i)
            }
        }

        // Create 5 content_ files
        for (i in 1..5) {
            File(cacheDir, "content_key_$i.bin").apply {
                writeText("content $i")
                setLastModified(1000L * i)
            }
        }

        // Touch the 2nd oldest pages_ file so its access timestamp becomes newest
        val touchedPagesFile = File(cacheDir, "pages_key_2.bin")
        touchedPagesFile.setLastModified(100_000L)

        // Evict pages_ files
        ReaderPaginationCache.evictOldFiles(cacheDir, maxFiles = 20)

        // 1. Prefix isolation: ALL 5 content_ files must remain intact
        for (i in 1..5) {
            assertTrue("content_ file $i must not be evicted by pages eviction", File(cacheDir, "content_key_$i.bin").exists())
        }

        // 2. LRU: touched pages_key_2.bin must survive, while pages_key_1 and pages_key_3..6 are deleted
        assertTrue("Touched pages_key_2.bin must survive", touchedPagesFile.exists())
        assertFalse("Old untouched pages_key_1.bin must be evicted", File(cacheDir, "pages_key_1.bin").exists())
        assertFalse("Old untouched pages_key_3.bin must be evicted", File(cacheDir, "pages_key_3.bin").exists())
    }

    @Test
    fun parallelPagination_withBlankSentencesMidList_equalsSequentialPagination() = runBlocking {
        // List with blank and non-blank sentences in various positions
        val sentences = listOf(
            ReaderSentenceItem("p_1", "ch1.xhtml", "Beginning non-blank sentence.", 0L, 1000L),
            ReaderSentenceItem("p_2", "ch1.xhtml", "   ", 1000L, 1000L), // whitespace blank
            ReaderSentenceItem("p_3", "ch1.xhtml", "Middle non-blank sentence one.", 1000L, 2000L),
            ReaderSentenceItem("p_4", "ch1.xhtml", "", 2000L, 2000L), // empty blank
            ReaderSentenceItem("p_5", "ch1.xhtml", "\n\t", 2000L, 2000L), // whitespace blank
            ReaderSentenceItem("p_6", "ch1.xhtml", "Middle non-blank sentence two after consecutive blanks.", 2000L, 3500L),
            ReaderSentenceItem("p_7", "ch1.xhtml", "Trailing non-blank sentence.", 3500L, 4500L),
            ReaderSentenceItem("p_8", "ch1.xhtml", "   ", 4500L, 4500L), // trailing blank
        )

        fun measureSentence(s: ReaderSentenceItem): List<MeasuredLine> {
            if (s.text.isBlank()) return emptyList()
            // Split sentence into simulated lines
            val words = s.text.split(" ")
            return words.mapIndexed { idx, w ->
                val start = idx * 6
                val end = minOf(s.text.length, start + w.length)
                MeasuredLine(start = start, end = end, height = 25f)
            }
        }

        val pageHeight = 100f
        val paragraphSpacing = 12f

        // 1. Sequential pagination
        val sequentialPages = ReaderPaginator.paginate(sentences, pageHeight, paragraphSpacing) { sentence ->
            measureSentence(sentence)
        }

        // 2. Parallel pagination using pure pipeline
        val parallelPages = ReaderPaginator.paginateParallel(
            sentences = sentences,
            pageHeightPx = pageHeight,
            paragraphSpacingPx = paragraphSpacing,
            maxWorkers = 4,
        ) { chunk ->
            chunk.map { measureSentence(it) }
        }

        // Output must equal sequential pagination
        assertEquals(sequentialPages.size, parallelPages.size)
        assertEquals(sequentialPages, parallelPages)

        // Every fragment must contain valid non-blank text matching its sentence bounds
        for (page in parallelPages) {
            for (fragment in page.fragments) {
                assertTrue("Fragment end must be >= start", fragment.end >= fragment.start)
                assertTrue("Fragment end must be <= sentence text length", fragment.end <= fragment.sentence.text.length)
                val fragmentText = fragment.text
                assertFalse("Fragments should not contain blank sentences", fragment.sentence.text.isBlank())
                assertEquals(fragment.sentence.text.substring(fragment.start, fragment.end), fragmentText)
            }
        }
    }

    @Test
    fun readerPerfTracker_transitionsFirstInProcessFlag() {
        ReaderPerfTracker.resetForTesting(isFirst = true)
        assertTrue("Initially should be first load in process", ReaderPerfTracker.isFirstLoadInProcess())

        val logs = mutableListOf<String>()
        ReaderPerfTracker.logHandler = { tag, msg -> logs.add("$tag: $msg") }

        ReaderPerfTracker.onSessionOpen()
        ReaderPerfTracker.logContentLoad(durationMs = 45L, hit = true)
        ReaderPerfTracker.logPagination(durationMs = 120L, hit = false)
        ReaderPerfTracker.logFirstPagesReady()

        assertFalse("After first pages ready, firstInProcess should transition to false", ReaderPerfTracker.isFirstLoadInProcess())

        // Second book open
        ReaderPerfTracker.onSessionOpen()
        ReaderPerfTracker.logContentLoad(durationMs = 20L, hit = true)
        ReaderPerfTracker.logPagination(durationMs = 15L, hit = true)
        ReaderPerfTracker.logFirstPagesReady()

        assertFalse(ReaderPerfTracker.isFirstLoadInProcess())

        // Verify logs don't contain any book text and contain timing & hit/miss
        assertTrue(logs.any { it.contains("Content load:") && it.contains("firstInProcess=true") && it.contains("HIT") })
        assertTrue(logs.any { it.contains("Pagination:") && it.contains("firstInProcess=true") && it.contains("MISS") })
        assertTrue(logs.any { it.contains("First pages ready:") && it.contains("firstInProcess=true") })
        assertTrue(logs.any { it.contains("firstInProcess=false") })

        ReaderPerfTracker.logHandler = null
    }
}

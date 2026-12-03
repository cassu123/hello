package org.hello.reader.feature.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.hello.reader.core.util.ReaderCacheUtils
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Parameters used to compute the cache key for pagination.
 *
 * Captures all visual, geometrical layout, content fingerprint, and runtime environment inputs
 * that determine line wrapping and page breaks:
 * content fingerprint, sentence count, page bounds, paragraph spacing, density, font styling,
 * alignment, app version code, and OS build fingerprint.
 *
 * NOTE: Intentionally avoids [androidx.compose.ui.text.TextStyle.hashCode] which is unstable across processes.
 */
data class PaginationCacheParams(
    val contentFingerprint: String,
    val sentenceCount: Int,
    val textWidthPx: Int,
    val pageHeightPx: Float,
    val paragraphSpacingPx: Float,
    val density: Float,
    val fontScale: Float = 1f,
    val fontFamilyName: String,
    val customFontUri: String = "",
    val fontSizeSp: Float,
    val lineHeightSp: Float,
    val letterSpacingEm: Float,
    val fontWeight: Int,
    val textAlign: String,
    val hyphens: String,
    val lineBreak: String,
    val localeTags: String = "default",
    val appVersionCode: Long = 1L,
    val buildFingerprint: String = "default",
)

/**
 * Compact binary disk cache for [List<ReaderPage>].
 *
 * Stored under `context.cacheDir/reader-cache/pages_<hash>.bin`.
 *
 * Requirements:
 * - Binary format: page count, then per page fragment count, then per fragment: sentenceIndex, start, end.
 * - Validation on load: sentenceIndex in range, start >= 0, end <= text.length, start <= end.
 * - Any corruption or EOFException returns null (cache miss, never crashes).
 * - Atomic writes via .tmp file and rename.
 * - Eviction scoped to pages_ prefix keeping newest 20 files.
 * - Touches lastModified on hit for true LRU eviction.
 */
object ReaderPaginationCache {

    const val CACHE_VERSION = 6
    const val PREFIX_PAGES = "pages_"
    private const val MAGIC = 0x50414745 // "PAGE"
    const val MAX_CACHE_FILES = ReaderCacheUtils.MAX_CACHE_FILES

    fun computeContentFingerprint(sentences: List<ReaderSentenceItem>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (sentence in sentences) {
            digest.update(sentence.elementId.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(sentence.textHref.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(sentence.text.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            if (!sentence.footnoteText.isNullOrBlank()) digest.update(1.toByte()) // its button takes height
            if (sentence.hasImage) {
                digest.update(sentence.imagePath.orEmpty().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update((sentence.imageWidth ?: 0).toString().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update((sentence.imageHeight ?: 0).toString().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update((if (sentence.isFullPageImage) "1" else "0").toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeKey(params: PaginationCacheParams): String {
        val raw = buildString {
            append("fp=").append(params.contentFingerprint).append(';')
            append("count=").append(params.sentenceCount).append(';')
            append("w=").append(params.textWidthPx).append(';')
            append("h=").append(params.pageHeightPx).append(';')
            append("spacing=").append(params.paragraphSpacingPx).append(';')
            append("density=").append(params.density).append(';')
            append("fontScale=").append(params.fontScale).append(';')
            append("fontFamily=").append(params.fontFamilyName).append(';')
            append("customUri=").append(params.customFontUri).append(';')
            append("size=").append(params.fontSizeSp).append(';')
            append("lh=").append(params.lineHeightSp).append(';')
            append("ls=").append(params.letterSpacingEm).append(';')
            append("weight=").append(params.fontWeight).append(';')
            append("align=").append(params.textAlign).append(';')
            append("hyphens=").append(params.hyphens).append(';')
            append("lb=").append(params.lineBreak).append(';')
            append("locale=").append(params.localeTags).append(';')
            append("vCode=").append(params.appVersionCode).append(';')
            append("bFp=").append(params.buildFingerprint).append(';')
            // No CACHE_VERSION bump needed: the key naturally changes with the addition of locale.
            append("v=").append(CACHE_VERSION)
        }
        return ReaderCacheUtils.sha256(raw)
    }

    fun resolveCacheDir(baseDir: File?): File? = ReaderCacheUtils.resolveCacheDir(baseDir)

    fun load(
        cacheDir: File?,
        key: String,
        sentences: List<ReaderSentenceItem>,
    ): List<ReaderPage>? {
        val resolved = resolveCacheDir(cacheDir) ?: return null
        val targetFile = File(resolved, "${PREFIX_PAGES}$key.bin")
        if (!targetFile.isFile) return null
        val pages = runCatching {
            targetFile.inputStream().buffered().use { input ->
                deserialize(input, sentences)
            }
        }.getOrNull()
        if (pages != null) {
            // Touch access timestamp on hit for true LRU eviction
            ReaderCacheUtils.touch(targetFile)
        }
        return pages
    }

    fun save(
        cacheDir: File,
        key: String,
        pages: List<ReaderPage>,
        sentences: List<ReaderSentenceItem>,
    ) {
        val resolved = resolveCacheDir(cacheDir) ?: cacheDir
        val targetFile = File(resolved, "${PREFIX_PAGES}$key.bin")
        ReaderCacheUtils.atomicWrite(targetFile) { out ->
            serialize(pages, sentences, out)
        }
    }

    fun saveAsync(
        cacheDir: File?,
        key: String,
        pages: List<ReaderPage>,
        sentences: List<ReaderSentenceItem>,
        scope: CoroutineScope = ReaderCacheUtils.writeScope,
    ): Job? {
        val resolved = resolveCacheDir(cacheDir) ?: return null
        return scope.launch {
            try {
                save(resolved, key, pages, sentences)
                evictOldFiles(resolved, maxFiles = MAX_CACHE_FILES)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun evictOldFiles(cacheDir: File, maxFiles: Int = MAX_CACHE_FILES) {
        ReaderCacheUtils.evictOldFiles(cacheDir, prefix = PREFIX_PAGES, maxFiles = maxFiles)
    }

    fun atomicWrite(targetFile: File, writeBlock: (OutputStream) -> Unit) {
        ReaderCacheUtils.atomicWrite(targetFile, writeBlock)
    }

    fun serialize(
        pages: List<ReaderPage>,
        sentences: List<ReaderSentenceItem>,
        output: OutputStream,
    ) {
        val dos = DataOutputStream(output)
        dos.writeInt(MAGIC)
        dos.writeInt(CACHE_VERSION)

        // Build sentence instance identity mapping to index in sentences
        val indexBySentence = IdentityHashMap<ReaderSentenceItem, Int>(sentences.size)
        for (i in sentences.indices) {
            indexBySentence[sentences[i]] = i
        }

        dos.writeInt(pages.size)
        for (page in pages) {
            dos.writeInt(page.fragments.size)
            for (fragment in page.fragments) {
                val idx = indexBySentence[fragment.sentence]
                    ?: sentences.indexOf(fragment.sentence)
                require(idx >= 0) { "Sentence instance elementId=${fragment.sentence.elementId} not found in sentence list" }
                dos.writeInt(idx)
                dos.writeInt(fragment.start)
                dos.writeInt(fragment.end)
            }
        }
        dos.flush()
    }

    fun deserialize(
        input: InputStream,
        sentences: List<ReaderSentenceItem>,
    ): List<ReaderPage>? {
        return try {
            val dis = DataInputStream(input)
            val magic = dis.readInt()
            if (magic != MAGIC) return null
            val version = dis.readInt()
            if (version != CACHE_VERSION) return null

            val pageCount = dis.readInt()
            if (pageCount < 0 || pageCount > 500_000) return null
            val pages = ArrayList<ReaderPage>(pageCount)

            for (p in 0 until pageCount) {
                val fragmentCount = dis.readInt()
                if (fragmentCount < 0 || fragmentCount > 100_000) return null
                val fragments = ArrayList<PageFragment>(fragmentCount)
                for (f in 0 until fragmentCount) {
                    val sentenceIndex = dis.readInt()
                    val start = dis.readInt()
                    val end = dis.readInt()

                    // Bounds validation
                    if (sentenceIndex !in sentences.indices) return null
                    val sentence = sentences[sentenceIndex]
                    val textLength = sentence.text.length
                    if (start < 0 || end > textLength || start > end) return null

                    fragments.add(PageFragment(sentence, start, end))
                }
                pages.add(ReaderPage(fragments))
            }

            pages
        } catch (e: Exception) {
            null
        }
    }
}

package org.hello.reader.core.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.EpubSentenceSegment
import org.hello.reader.core.engine.smil.ExtractedEpubContent
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.ReaderCacheUtils
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Persists and restores [ExtractedEpubContent] under `context.cacheDir/reader-cache/`.
 *
 * Caching rules:
 * - Keyed by EPUB path + length + lastModified + audioOutputDir + [CACHE_VERSION].
 * - On hit: touches file timestamp for LRU and skips duration extraction and XHTML/SMIL parsing.
 * - Stale asset detection: verifies referenced track files and extracted image files exist and
 *   match expected size; treats missing or modified assets as a cache miss.
 * - Atomic writes via .tmp file and rename.
 * - Eviction scoped to content_ prefix keeping newest 20 files.
 * - Pure JVM testable.
 */
object BookContentCache {

    const val CACHE_VERSION = 8
    const val PREFIX_CONTENT = "content_"
    private const val TAG = "BookContentCache"
    private const val MAGIC = 0x48454C43 // "HELC" (Hello Content)
    const val MAX_CACHE_FILES = ReaderCacheUtils.MAX_CACHE_FILES

    fun computeKey(epubFile: File, audioOutputDir: File? = null): String {
        val outputKey = audioOutputDir?.absolutePath ?: "none"
        val raw = "${epubFile.absolutePath}:${epubFile.length()}:${epubFile.lastModified()}:$outputKey:$CACHE_VERSION"
        return ReaderCacheUtils.sha256(raw)
    }

    fun resolveCacheDir(baseDir: File?): File? = ReaderCacheUtils.resolveCacheDir(baseDir)

    fun load(cacheDir: File?, epubFile: File, audioOutputDir: File? = null): ExtractedEpubContent? {
        val resolved = resolveCacheDir(cacheDir) ?: return null
        val key = computeKey(epubFile, audioOutputDir)
        val targetFile = File(resolved, "${PREFIX_CONTENT}$key.bin")
        if (!targetFile.isFile) return null
        val content = runCatching {
            targetFile.inputStream().buffered().use { input ->
                deserialize(input)
            }
        }.onFailure { AppLog.w(TAG, "Cached book is unreadable", it) }.getOrNull()
        if (content != null) {
            ReaderCacheUtils.touch(targetFile)
            content.sentences.firstNotNullOfOrNull { it.imageFile?.parentFile }?.let { dir ->
                if (dir.isDirectory) ReaderCacheUtils.touch(dir)
            }
        }
        return content
    }

    /**
     * Records the source book path inside [bookImagesDir] and evicts oldest sibling image
     * extraction folders under [imagesRoot] beyond [maxDirs].
     */
    fun recordAndEvictImageCacheDir(
        imagesRoot: File,
        bookImagesDir: File,
        sourceFile: File,
        maxDirs: Int = MAX_CACHE_FILES,
    ) {
        runCatching {
            val canonicalSource = runCatching { sourceFile.canonicalPath }.getOrDefault(sourceFile.absolutePath)
            File(bookImagesDir, ".source_path").writeText("${sourceFile.absolutePath}\n$canonicalSource")
            ReaderCacheUtils.touch(bookImagesDir)
            val dirs = imagesRoot.listFiles()?.filter { it.isDirectory } ?: return@runCatching
            if (dirs.size <= maxDirs) return@runCatching
            val toRemove = dirs.size - maxDirs
            val bookCanonical = runCatching { bookImagesDir.canonicalPath }.getOrDefault(bookImagesDir.absolutePath)
            dirs.filter {
                runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) != bookCanonical
            }
                .sortedBy { it.lastModified() }
                .take(toRemove)
                .forEach { oldDir ->
                    if (!oldDir.deleteRecursively()) {
                        AppLog.w(TAG, "Failed to evict old image cache directory ${oldDir.name}")
                    }
                }
        }.onFailure { AppLog.w(TAG, "Failed to update image cache LRU", it) }
    }

    /** Deletes `epub_images` extraction directories associated with any source path in [paths]. */
    fun evictForSourcePaths(paths: Iterable<String?>, vararg baseDirs: File?) {
        val targetPaths = LinkedHashSet<String>()
        val targetBookKeys = LinkedHashSet<String>()
        for (raw in paths) {
            if (raw.isNullOrBlank()) continue
            targetPaths += raw
            val file = File(raw)
            if (file.isFile) {
                targetBookKeys += ReaderCacheUtils.sha256("${file.absolutePath}:${file.length()}:${file.lastModified()}").take(12)
            }
            runCatching { file.canonicalPath }.getOrNull()?.let { canonical ->
                targetPaths += canonical
                val cf = File(canonical)
                if (cf.isFile) {
                    targetBookKeys += ReaderCacheUtils.sha256("${cf.absolutePath}:${cf.length()}:${cf.lastModified()}").take(12)
                }
            }
        }
        if (targetPaths.isEmpty()) return

        val candidateRoots = LinkedHashSet<File>()
        for (base in baseDirs) {
            if (base == null) continue
            candidateRoots += File(base, "epub_images")
            candidateRoots += File(base, "books/epub_images")
        }
        for (root in candidateRoots) {
            if (!root.isDirectory) continue
            val isLegacyBooksImagesRoot = root.name == "epub_images" && root.parentFile?.name == "books"
            val subDirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
            for (dir in subDirs) {
                val recorded = ArrayList<String>()
                val sourceFile = File(dir, ".source_path")
                if (sourceFile.isFile) {
                    runCatching { recorded.addAll(sourceFile.readLines()) }
                        .onFailure { AppLog.w(TAG, "Failed reading .source_path in ${dir.name}", it) }
                }
                val pdfSourceFile = File(dir, ".pdf_source")
                if (pdfSourceFile.isFile) {
                    runCatching { recorded.add(pdfSourceFile.readText().trim()) }
                        .onFailure { AppLog.w(TAG, "Failed reading .pdf_source in ${dir.name}", it) }
                }
                val isUnmarkedLegacy = isLegacyBooksImagesRoot && !sourceFile.isFile && !pdfSourceFile.isFile
                if (isUnmarkedLegacy || dir.name in targetBookKeys || recorded.any { it.isNotBlank() && it in targetPaths }) {
                    if (!dir.deleteRecursively()) {
                        AppLog.w(TAG, "Failed deleting image cache directory ${dir.name}")
                    }
                }
            }
            if (isLegacyBooksImagesRoot && root.listFiles().isNullOrEmpty()) {
                root.delete()
            }
        }
    }

    fun save(cacheDir: File, epubFile: File, content: ExtractedEpubContent, audioOutputDir: File? = null) {
        val resolved = resolveCacheDir(cacheDir) ?: cacheDir
        val key = computeKey(epubFile, audioOutputDir)
        val targetFile = File(resolved, "${PREFIX_CONTENT}$key.bin")
        ReaderCacheUtils.atomicWrite(targetFile) { out ->
            serialize(content, out)
        }
    }

    fun saveAsync(
        cacheDir: File?,
        epubFile: File,
        content: ExtractedEpubContent,
        audioOutputDir: File? = null,
        scope: CoroutineScope = ReaderCacheUtils.writeScope,
    ): Job? {
        val resolved = resolveCacheDir(cacheDir) ?: return null
        return scope.launch {
            try {
                save(resolved, epubFile, content, audioOutputDir)
                evictOldFiles(resolved, maxFiles = MAX_CACHE_FILES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "The book couldn't be cached", e)
            }
        }
    }

    fun evictOldFiles(cacheDir: File, maxFiles: Int = MAX_CACHE_FILES) {
        ReaderCacheUtils.evictOldFiles(cacheDir, prefix = PREFIX_CONTENT, maxFiles = maxFiles)
    }

    fun atomicWrite(targetFile: File, writeBlock: (OutputStream) -> Unit) {
        ReaderCacheUtils.atomicWrite(targetFile, writeBlock)
    }

    fun serialize(content: ExtractedEpubContent, output: OutputStream) {
        val dos = DataOutputStream(output)
        dos.writeInt(MAGIC)
        dos.writeInt(CACHE_VERSION)

        // 1. Audio tracks
        dos.writeInt(content.audioTracks.size)
        for (track in content.audioTracks) {
            dos.writeLargeUtf(track.file.absolutePath)
            dos.writeLong(if (track.file.isFile) track.file.length() else -1L)
            dos.writeLargeUtf(track.audioSrc)
            dos.writeLong(track.startOffsetMs)
            dos.writeLong(track.durationMs)
        }

        // 2. Extracted primary audio file
        val audioFile = content.extractedAudioFile
        dos.writeBoolean(audioFile != null)
        if (audioFile != null) {
            dos.writeLargeUtf(audioFile.absolutePath)
            dos.writeLong(if (audioFile.isFile) audioFile.length() else -1L)
        }

        // 3. SMIL nodes
        dos.writeInt(content.smilNodes.size)
        for (node in content.smilNodes) {
            dos.writeLargeUtf(node.id)
            dos.writeLargeUtf(node.textHref)
            dos.writeLargeUtf(node.fragmentId)
            dos.writeLargeUtf(node.audioSrc)
            dos.writeLong(node.clipBeginMs)
            dos.writeLong(node.clipEndMs)
        }

        // 4. Sentences & image metadata
        dos.writeInt(content.sentences.size)
        for (sentence in content.sentences) {
            dos.writeLargeUtf(sentence.elementId)
            dos.writeLargeUtf(sentence.textHref)
            dos.writeLargeUtf(sentence.text)
            dos.writeLargeUtf(sentence.audioSrc)
            dos.writeLong(sentence.clipBeginMs)
            dos.writeLong(sentence.clipEndMs)
            dos.writeBoolean(sentence.isChapterStart)
            val title = sentence.chapterTitle
            dos.writeBoolean(title != null)
            if (title != null) dos.writeLargeUtf(title)
            val rawId = sentence.rawHtmlId
            dos.writeBoolean(rawId != null)
            if (rawId != null) dos.writeLargeUtf(rawId)

            val imageFile = sentence.imageFile
            dos.writeBoolean(imageFile != null)
            if (imageFile != null) {
                dos.writeLargeUtf(imageFile.absolutePath)
                dos.writeLong(if (imageFile.isFile) imageFile.length() else -1L)
            }
            val imgWidth = sentence.imageWidth
            dos.writeBoolean(imgWidth != null)
            if (imgWidth != null) dos.writeInt(imgWidth)
            val imgHeight = sentence.imageHeight
            dos.writeBoolean(imgHeight != null)
            if (imgHeight != null) dos.writeInt(imgHeight)
            dos.writeBoolean(sentence.isFullPageImage)
            val alt = sentence.imageAlt
            dos.writeBoolean(alt != null)
            if (alt != null) dos.writeLargeUtf(alt)
            val fnText = sentence.footnoteText
            dos.writeBoolean(fnText != null)
            if (fnText != null) dos.writeLargeUtf(fnText)
            val fnLabel = sentence.footnoteLabel
            dos.writeBoolean(fnLabel != null)
            if (fnLabel != null) dos.writeLargeUtf(fnLabel)
            dos.writeInt(sentence.aliases.size)
            sentence.aliases.forEach { dos.writeLargeUtf(it) }
            dos.writeInt(sentence.noteIds.size)
            sentence.noteIds.forEach { dos.writeLargeUtf(it) }
            dos.writeInt(sentence.savedTexts.size)
            for ((id, text) in sentence.savedTexts) {
                dos.writeLargeUtf(id)
                dos.writeLargeUtf(text)
            }
        }

        // 5. TOC titles
        dos.writeInt(content.tocTitles.size)
        for ((href, title) in content.tocTitles) {
            dos.writeLargeUtf(href)
            dos.writeLargeUtf(title)
        }

        // 6. Fixed layout / comic & reading direction metadata
        dos.writeBoolean(content.isFixedLayoutOrComic)
        dos.writeLargeUtf(content.pageProgressionDirection)

        dos.flush()
    }

    fun deserialize(input: InputStream): ExtractedEpubContent? {
        return try {
            val dis = DataInputStream(input)
            val magic = dis.readInt()
            if (magic != MAGIC) return null
            val version = dis.readInt()
            if (version != CACHE_VERSION) return null

            // 1. Audio tracks
            val trackCount = dis.readInt()
            if (trackCount < 0 || trackCount > 10_000) return null
            val tracks = ArrayList<AudioTrackItem>(trackCount)
            for (i in 0 until trackCount) {
                val path = dis.readLargeUtf()
                val expectedSize = dis.readLong()
                val audioSrc = dis.readLargeUtf()
                val startOffset = dis.readLong()
                val duration = dis.readLong()
                val file = File(path)
                if (!file.isFile || file.length() != expectedSize) {
                    return null
                }
                tracks.add(
                    AudioTrackItem(
                        file = file,
                        audioSrc = audioSrc,
                        startOffsetMs = startOffset,
                        durationMs = duration,
                    ),
                )
            }

            // 2. Extracted audio file
            val hasAudio = dis.readBoolean()
            val extractedAudio = if (hasAudio) {
                val path = dis.readLargeUtf()
                val expectedSize = dis.readLong()
                val file = File(path)
                if (!file.isFile || file.length() != expectedSize) {
                    return null
                }
                file
            } else null

            // 3. SMIL nodes
            val nodeCount = dis.readInt()
            if (nodeCount < 0 || nodeCount > 200_000) return null
            val smilNodes = ArrayList<SmilParNode>(nodeCount)
            for (i in 0 until nodeCount) {
                val id = dis.readLargeUtf()
                val textHref = dis.readLargeUtf()
                val fragmentId = dis.readLargeUtf()
                val audioSrc = dis.readLargeUtf()
                val clipBeginMs = dis.readLong()
                val clipEndMs = dis.readLong()
                smilNodes.add(
                    SmilParNode(
                        id = id,
                        textHref = textHref,
                        fragmentId = fragmentId,
                        audioSrc = audioSrc,
                        clipBeginMs = clipBeginMs,
                        clipEndMs = clipEndMs,
                    ),
                )
            }

            // 4. Sentences & image metadata
            val sentenceCount = dis.readInt()
            if (sentenceCount < 0 || sentenceCount > 200_000) return null
            val sentences = ArrayList<EpubSentenceSegment>(sentenceCount)
            for (i in 0 until sentenceCount) {
                val elementId = dis.readLargeUtf()
                val textHref = dis.readLargeUtf()
                val text = dis.readLargeUtf()
                val audioSrc = dis.readLargeUtf()
                val clipBeginMs = dis.readLong()
                val clipEndMs = dis.readLong()
                val isChapterStart = dis.readBoolean()
                val hasTitle = dis.readBoolean()
                val chapterTitle = if (hasTitle) dis.readLargeUtf() else null
                val hasRawId = dis.readBoolean()
                val rawHtmlId = if (hasRawId) dis.readLargeUtf() else null

                val hasImage = dis.readBoolean()
                val imageFile = if (hasImage) {
                    val imgPath = dis.readLargeUtf()
                    val expectedImgSize = dis.readLong()
                    val file = File(imgPath)
                    val isLazyPdfPage = expectedImgSize == -1L &&
                        file.name.startsWith("pdf_page_") &&
                        file.parentFile?.let { File(it, ".pdf_source").isFile } == true
                    if (!isLazyPdfPage && (!file.isFile || file.length() != expectedImgSize)) {
                        return null
                    }
                    file
                } else null
                val hasWidth = dis.readBoolean()
                val imageWidth = if (hasWidth) dis.readInt() else null
                val hasHeight = dis.readBoolean()
                val imageHeight = if (hasHeight) dis.readInt() else null
                val isFullPageImage = dis.readBoolean()
                val hasAlt = dis.readBoolean()
                val imageAlt = if (hasAlt) dis.readLargeUtf() else null
                val hasFnText = dis.readBoolean()
                val footnoteText = if (hasFnText) dis.readLargeUtf() else null
                val hasFnLabel = dis.readBoolean()
                val footnoteLabel = if (hasFnLabel) dis.readLargeUtf() else null
                val aliasCount = dis.readInt()
                if (aliasCount < 0 || aliasCount > 200_000) return null
                val aliases = if (aliasCount == 0) emptyList() else List(aliasCount) { dis.readLargeUtf() }
                val noteIdCount = dis.readInt()
                if (noteIdCount < 0 || noteIdCount > 200_000) return null
                val noteIds = if (noteIdCount == 0) emptyList() else List(noteIdCount) { dis.readLargeUtf() }
                val savedCount = dis.readInt()
                if (savedCount < 0 || savedCount > 200_000) return null
                val savedTexts = if (savedCount == 0) emptyMap() else (0 until savedCount).associate { dis.readLargeUtf() to dis.readLargeUtf() }

                sentences.add(
                    EpubSentenceSegment(
                        elementId = elementId,
                        textHref = textHref,
                        text = text,
                        audioSrc = audioSrc,
                        clipBeginMs = clipBeginMs,
                        clipEndMs = clipEndMs,
                        isChapterStart = isChapterStart,
                        chapterTitle = chapterTitle,
                        rawHtmlId = rawHtmlId,
                        imageFile = imageFile,
                        imageWidth = imageWidth,
                        imageHeight = imageHeight,
                        isFullPageImage = isFullPageImage,
                        imageAlt = imageAlt,
                        footnoteText = footnoteText,
                        footnoteLabel = footnoteLabel,
                        aliases = aliases,
                        savedTexts = savedTexts,
                        noteIds = noteIds,
                    ),
                )
            }

            // 5. TOC titles
            val tocCount = dis.readInt()
            if (tocCount < 0 || tocCount > 10_000) return null
            val tocTitles = HashMap<String, String>(tocCount)
            for (i in 0 until tocCount) {
                val href = dis.readLargeUtf()
                val title = dis.readLargeUtf()
                tocTitles[href] = title
            }

            // 6. Fixed layout / comic & reading direction metadata
            val isFixedLayoutOrComic = dis.readBoolean()
            val pageProgressionDirection = dis.readLargeUtf()

            ExtractedEpubContent(
                smilNodes = smilNodes,
                sentences = sentences,
                extractedAudioFile = extractedAudio,
                tocTitles = tocTitles,
                audioTracks = tracks,
                isFixedLayoutOrComic = isFixedLayoutOrComic,
                pageProgressionDirection = pageProgressionDirection,
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "Cached book is damaged", e)
            null
        }
    }

    private fun DataOutputStream.writeLargeUtf(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readLargeUtf(): String {
        val len = readInt()
        if (len < 0 || len > 50_000_000) throw IllegalArgumentException("String length out of bounds: $len")
        val bytes = ByteArray(len)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}

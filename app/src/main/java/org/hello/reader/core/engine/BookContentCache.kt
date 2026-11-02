package org.hello.reader.core.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.EpubSentenceSegment
import org.hello.reader.core.engine.smil.ExtractedEpubContent
import org.hello.reader.core.engine.smil.SmilParNode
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
 * - Stale track detection: verifies referenced track files exist and match expected size;
 *   treats missing or modified tracks as a cache miss.
 * - Atomic writes via .tmp file and rename.
 * - Eviction scoped to content_ prefix keeping newest 20 files.
 * - Pure JVM testable.
 */
object BookContentCache {

    const val CACHE_VERSION = 1
    const val PREFIX_CONTENT = "content_"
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
        }.getOrNull()
        if (content != null) {
            // Update LRU access timestamp on hit
            ReaderCacheUtils.touch(targetFile)
        }
        return content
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
        scope: CoroutineScope = CoroutineScope(Dispatchers.IO),
    ): Job? {
        val resolved = resolveCacheDir(cacheDir) ?: return null
        return scope.launch {
            runCatching {
                save(resolved, epubFile, content, audioOutputDir)
                evictOldFiles(resolved, maxFiles = MAX_CACHE_FILES)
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

        // 4. Sentences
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
        }

        // 5. TOC titles
        dos.writeInt(content.tocTitles.size)
        for ((href, title) in content.tocTitles) {
            dos.writeLargeUtf(href)
            dos.writeLargeUtf(title)
        }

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
                // Stale track detection: track file must exist and match size
                if (!file.isFile || file.length() != expectedSize) {
                    return null // cache miss
                }
                tracks.add(
                    AudioTrackItem(
                        file = file,
                        audioSrc = audioSrc,
                        startOffsetMs = startOffset,
                        durationMs = duration,
                    )
                )
            }

            // 2. Extracted audio file
            val hasAudio = dis.readBoolean()
            val extractedAudio = if (hasAudio) {
                val path = dis.readLargeUtf()
                val expectedSize = dis.readLong()
                val file = File(path)
                if (!file.isFile || file.length() != expectedSize) {
                    return null // cache miss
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
                    )
                )
            }

            // 4. Sentences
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
                    )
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

            ExtractedEpubContent(
                smilNodes = smilNodes,
                sentences = sentences,
                extractedAudioFile = extractedAudio,
                tocTitles = tocTitles,
                audioTracks = tracks,
            )
        } catch (e: Exception) {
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

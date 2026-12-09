package org.hello.reader.core.engine

import android.media.MediaMetadataRetriever
import java.io.File
import java.util.Locale
import org.hello.reader.core.engine.smil.AudioTrackItem
import org.hello.reader.core.engine.smil.BookChapters
import org.hello.reader.core.engine.smil.ChapterParagraph
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubOverlayExtractor
import org.hello.reader.core.engine.smil.NarrationAnchors
import org.hello.reader.core.engine.smil.SmilParNode
import org.hello.reader.core.engine.smil.SmilSyncEngine
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.SyncCheckpoint
import org.hello.reader.core.util.NaturalFileOrder
import org.hello.reader.feature.reader.ReaderSentenceItem

data class LoadedBookContent(
    val smilNodes: List<SmilParNode>,
    val sentences: List<ReaderSentenceItem>,
    val audioFile: File?,
    val audioTracks: List<AudioTrackItem> = emptyList(),
    val tocTitles: Map<String, String> = emptyMap(),
    val chapters: BookChapters = BookChapters.EMPTY,
    val isFixedLayoutOrComic: Boolean = false,
    val pageProgressionDirection: String = "ltr",
)

object BookContentLoader {
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4b", "m4a", "aac", "ogg", "opus", "flac", "wav")

    fun resolveAudioTracks(path: String?): List<File> {
        if (path.isNullOrBlank()) return emptyList()
        val target = File(path)
        if (!target.exists()) return emptyList()
        return if (target.isDirectory) {
            target.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
                .sortedWith(NaturalFileOrder)
                .toList()
        } else if (target.isFile && target.extension.lowercase() in AUDIO_EXTENSIONS) {
            listOf(target)
        } else {
            emptyList()
        }
    }

    fun buildAudioTrackItems(files: List<File>, baseDir: File?, totalDurationSeconds: Long): List<AudioTrackItem> {
        if (files.isEmpty()) return emptyList()
        var currentOffsetMs = 0L
        val items = mutableListOf<AudioTrackItem>()
        for (file in files) {
            val durationMs = getAudioDurationMs(file)
            val relPath = if (baseDir != null) {
                file.relativeToOrNull(baseDir)?.path?.replace('\\', '/') ?: file.name
            } else {
                file.name
            }
            items += AudioTrackItem(
                file = file,
                audioSrc = relPath,
                startOffsetMs = currentOffsetMs,
                durationMs = durationMs,
            )
            currentOffsetMs += durationMs
        }
        if (items.size == 1 && items[0].durationMs == 0L && totalDurationSeconds > 0) {
            return listOf(items[0].copy(durationMs = totalDurationSeconds * 1_000L))
        }
        return items
    }

    fun getAudioDurationMs(file: File): Long {
        return runCatching {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(file.absolutePath)
            val timeString = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            retriever.release()
            timeString?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    fun loadBookContent(
        book: Book,
        textPath: String? = book.localFilePath,
        audioPath: String? = book.localAudioPath,
        cacheDir: File? = null,
        checkCancelled: () -> Unit = {},
    ): LoadedBookContent? {
        val standaloneTracks = resolveAudioTracks(audioPath)
        val standaloneAudio = standaloneTracks.firstOrNull()

        val sourceFile = textPath
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isFile }
        val lowerName = sourceFile?.name?.lowercase().orEmpty()

        if (sourceFile != null && (lowerName.endsWith(".epub") || lowerName.endsWith(".cbz") || lowerName.endsWith(".pdf"))) {
            val extracted = when {
                lowerName.endsWith(".epub") -> EpubOverlayExtractor.extract(
                    epubFile = sourceFile,
                    audioOutputDir = if (standaloneAudio == null) sourceFile.parentFile else null,
                    cacheDir = cacheDir,
                )
                lowerName.endsWith(".cbz") -> ComicAndPdfExtractor.extractCbz(
                    cbzFile = sourceFile,
                    cacheDir = cacheDir,
                    checkCancelled = checkCancelled,
                )
                lowerName.endsWith(".pdf") -> ComicAndPdfExtractor.extractPdf(
                    pdfFile = sourceFile,
                    cacheDir = cacheDir,
                    checkCancelled = checkCancelled,
                )
                else -> null
            }
            if (extracted != null && extracted.sentences.isNotEmpty()) {
                val items = extracted.sentences.map { seg ->
                    ReaderSentenceItem(
                        elementId = seg.elementId,
                        textHref = seg.textHref,
                        text = seg.text,
                        clipBeginMs = seg.clipBeginMs,
                        clipEndMs = seg.clipEndMs,
                        isChapterStart = seg.isChapterStart,
                        chapterTitle = seg.chapterTitle,
                        rawHtmlId = seg.rawHtmlId,
                        imagePath = seg.imageFile?.absolutePath,
                        imageWidth = seg.imageWidth,
                        imageHeight = seg.imageHeight,
                        isFullPageImage = seg.isFullPageImage,
                        imageAlt = seg.imageAlt,
                        footnoteText = seg.footnoteText,
                        footnoteLabel = seg.footnoteLabel,
                        aliases = seg.aliases,
                        savedTexts = seg.savedTexts,
                        noteIds = seg.noteIds,
                    )
                }
                val primaryAudio = standaloneAudio ?: extracted.extractedAudioFile
                val audioDir = audioPath?.let(::File)?.takeIf { it.isDirectory }
                val tracks = if (extracted.audioTracks.isNotEmpty()) {
                    extracted.audioTracks
                } else if (standaloneTracks.isNotEmpty()) {
                    buildAudioTrackItems(standaloneTracks, audioDir, book.durationSeconds)
                } else if (primaryAudio != null) {
                    val durationMs = if (book.durationSeconds > 0) book.durationSeconds * 1_000L else getAudioDurationMs(primaryAudio)
                    listOf(AudioTrackItem(primaryAudio, primaryAudio.name, 0L, durationMs))
                } else {
                    emptyList()
                }
                // A comic or PDF opens with the book's title unless it names its first page itself. The file
                // can't name it: Hello stores it under the book's id.
                val tocTitles = if (lowerName.endsWith(".epub")) {
                    extracted.tocTitles
                } else {
                    val firstPage = items.first().textHref
                    if (firstPage in extracted.tocTitles) extracted.tocTitles else mapOf(firstPage to book.title) + extracted.tocTitles
                }
                val chapters = BookChapters.build(
                    paragraphs = items.map {
                        ChapterParagraph(
                            elementId = it.elementId,
                            textHref = it.textHref,
                            text = it.text,
                            clipBeginMs = it.clipBeginMs,
                            clipEndMs = it.clipEndMs,
                            isChapterStart = it.isChapterStart,
                            chapterTitle = it.chapterTitle,
                        )
                    },
                    tocTitles = tocTitles,
                    timed = (primaryAudio != null || tracks.isNotEmpty()) && book.mediaType != BookMediaType.EBOOK_ONLY,
                )
                return LoadedBookContent(
                    smilNodes = extracted.smilNodes,
                    sentences = items,
                    audioFile = primaryAudio,
                    audioTracks = tracks,
                    tocTitles = tocTitles,
                    chapters = chapters,
                    isFixedLayoutOrComic = extracted.isFixedLayoutOrComic,
                    pageProgressionDirection = extracted.pageProgressionDirection,
                )
            }
        } else if (standaloneTracks.isNotEmpty() && (book.mediaType == BookMediaType.AUDIO_ONLY || book.hasAudiobook)) {
            val audioDir = audioPath?.let(::File)?.takeIf { it.isDirectory }
            val tracks = buildAudioTrackItems(standaloneTracks, audioDir, book.durationSeconds)
            val chapters = BookChapters.buildFromTracks(tracks, book.title)
            return LoadedBookContent(
                smilNodes = emptyList(),
                sentences = emptyList(),
                audioFile = standaloneTracks.first(),
                audioTracks = tracks,
                tocTitles = emptyMap(),
                chapters = chapters,
            )
        }

        return null
    }

    /** Records the Readium locator for the track containing the absolute playback position. */
    internal fun withAudioTrackLocator(checkpoint: SyncCheckpoint, tracks: List<AudioTrackItem>): SyncCheckpoint {
        val track = tracks.lastOrNull { it.startOffsetMs <= checkpoint.audioPositionMs } ?: return checkpoint
        val offsetMs = checkpoint.audioPositionMs - track.startOffsetMs
        return checkpoint.copy(
            readingCfi = track.audioSrc,
            activeSentenceId = String.format(Locale.US, "t=%.3f", offsetMs / 1000.0),
            chapterProgression = track.durationMs.takeIf { it > 0L }
                ?.let { (offsetMs.toFloat() / it).coerceIn(0f, 1f) },
        )
    }

    /** Resolves an absolute playback position from an audio clock, track locator, or SMIL location. */
    fun resolveCheckpointAudioPosition(
        checkpoint: SyncCheckpoint?,
        content: LoadedBookContent,
    ): Long {
        if (checkpoint == null) return 0L
        val rawPosMs = checkpoint.audioPositionMs
        val sentenceId = checkpoint.activeSentenceId
        val cfi = checkpoint.readingCfi

        if (sentenceId != null && sentenceId.startsWith("t=")) {
            val trackPosMs = sentenceId.removePrefix("t=").toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let { (it * 1000.0).toLong() }
            val track = if (cfi == null) null else {
                content.audioTracks.firstOrNull { it.audioSrc == cfi || it.file.path == cfi }
                    ?: content.audioTracks.firstOrNull { it.audioSrc.endsWith("/$cfi") || cfi.endsWith("/" + it.audioSrc) }
                    ?: content.audioTracks.filter { it.file.name == cfi || it.file.name == cfi.substringAfterLast('/') }.singleOrNull()
            }
            // Storyteller's v2 locator can carry the track-relative timestamp in audioPositionMs.
            // A different positive clock was saved as an absolute position and takes precedence.
            if (track != null && trackPosMs != null && trackPosMs <= Long.MAX_VALUE - track.startOffsetMs &&
                (rawPosMs <= 0L || (checkpoint.totalDurationMs == 0L && rawPosMs == trackPosMs))
            ) {
                return track.startOffsetMs + trackPosMs
            }
        }
        if (rawPosMs > 0L) return rawPosMs

        if (sentenceId != null && content.smilNodes.isNotEmpty()) {
            val smilEngine = SmilSyncEngine(content.smilNodes)
            val directRange = smilEngine.lookupTimeRange(sentenceId, cfi)
            if (directRange != null) return directRange.clipBeginMs

            val matchedSentence = content.sentences.firstOrNull {
                it.elementId == sentenceId || (it.rawHtmlId != null && it.rawHtmlId == sentenceId)
            } ?: content.sentences.firstOrNull { sentenceId in it.aliases }
            if (matchedSentence != null) {
                val sentenceRange = smilEngine.lookupTimeRange(matchedSentence.elementId, matchedSentence.textHref)
                if (sentenceRange != null) return sentenceRange.clipBeginMs
                if (matchedSentence.clipBeginMs > 0L) return matchedSentence.clipBeginMs
                // Pictures and front matter have no narration of their own.
                val anchors = NarrationAnchors(content.sentences.map { it.elementId to it.textHref }, content.smilNodes)
                anchors.nodeFor(matchedSentence.elementId)?.let { return it.clipBeginMs }
            }
        }

        val totalMs = checkpoint.totalDurationMs.takeIf { it > 0L }
            ?: content.smilNodes.maxOfOrNull { it.clipEndMs }?.takeIf { it > 0L }
            ?: 0L
        if (checkpoint.progressPercent > 0f && totalMs > 0L) {
            return ((checkpoint.progressPercent / 100f) * totalMs).toLong()
        }
        return 0L
    }
}

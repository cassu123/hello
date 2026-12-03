package org.hello.reader.core.engine.smil

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.core.util.BookContentException
import org.hello.reader.core.util.InsufficientSpaceException
import org.hello.reader.core.util.ReaderPerfTracker

data class FootnoteRef(
    val label: String,
    val targetHref: String,
)

/**
 * A block element (p, h1-h6, blockquote, li, pre, figcaption, leaf div, tr, img, svg-image) extracted from XHTML.
 */
data class ParsedHtmlBlock(
    val tag: String,
    val id: String?,
    val text: String,
    val imageSrc: String? = null,
    val imageAlt: String? = null,
    val svgDimensions: EpubImageDimensionParser.ImageDimensions? = null,
    val isSvgWrapped: Boolean = false,
    val footnoteRefs: List<FootnoteRef> = emptyList(),
    val footnoteAsideId: String? = null,
)

/**
 * A single synchronized or standalone sentence/paragraph/image extracted from an EPUB 3 archive.
 */
data class EpubSentenceSegment(
    val elementId: String,
    val textHref: String,
    val text: String,
    val audioSrc: String,
    val clipBeginMs: Long,
    val clipEndMs: Long,
    val isChapterStart: Boolean = false,
    val chapterTitle: String? = null,
    val rawHtmlId: String? = null,
    val imageFile: File? = null,
    val imageWidth: Int? = null,
    val imageHeight: Int? = null,
    val isFullPageImage: Boolean = false,
    val imageAlt: String? = null,
    val footnoteText: String? = null,
    val footnoteLabel: String? = null,
    /** Other ids this place has been saved under, such as 1.6 paragraph numbers merged into a table row. */
    val aliases: List<String> = emptyList(),
    /** Where the text now differs from what 1.6 showed: that text by saved id, for placing saved offsets. */
    val savedTexts: Map<String, String> = emptyMap(),
    /** The [aliases] that were footnotes, now opened by this paragraph's note button. */
    val noteIds: List<String> = emptyList(),
)

/**
 * A single audio track referenced in an EPUB 3 SMIL overlay, along with its start offset
 * and duration on the unified playback timeline.
 */
data class AudioTrackItem(
    val file: File,
    val audioSrc: String,
    val startOffsetMs: Long,
    val durationMs: Long,
)

/**
 * Complete overlay, text & image payload extracted from a local `.epub` container.
 */
data class ExtractedEpubContent(
    val smilNodes: List<SmilParNode>,
    val sentences: List<EpubSentenceSegment>,
    val extractedAudioFile: File? = null,
    /** Table-of-contents labels by spine document path (fragment stripped), from the EPUB 3 nav or the NCX. */
    val tocTitles: Map<String, String> = emptyMap(),
    /** All extracted audio tracks across spine chapters in playback order. */
    val audioTracks: List<AudioTrackItem> = emptyList(),
    val isFixedLayoutOrComic: Boolean = false,
    val pageProgressionDirection: String = "ltr",
)

/**
 * Pure-Kotlin EPUB 3 Media Overlay (`.smil`), XHTML/SVG image & comic, and text extractor.
 *
 * - Supports multi-rendition/multi-package OPFs, fixed-layout/pre-paginated comic metadata,
 *   direct image spine entries, `<svg><image/></svg>` wrappers, and `<img>` elements.
 * - Extracts `.smil` `<par>` timing nodes, resolving relative `textHref` / `audioSrc` paths
 *   and merging non-SMIL spine documents & unattached images in spine/DOM reading order.
 * - Extracts chapter titles from EPUB 3 navigation (`epub:type="toc"` or `role="doc-toc"`)
 *   and EPUB 2 NCX, supporting nested `<nav>` structures.
 */
object EpubOverlayExtractor {

    private val attrRegex = Markup.attributeRegex
    private val percentEscapeRegex = Regex("""(?:%[0-9A-Fa-f]{2})++""")

    private val whitespaceRegex = Regex("""\s+""")
    private val numericEntityRegex = Regex("""&#(x?[0-9A-Fa-f]+);""")

    private val TEXT_BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "li", "pre", "figcaption")
    private val CONTAINER_TAGS = setOf("div", "section", "article", "aside", "figure", "ul", "ol", "table", "thead", "tbody", "tfoot", "nav", "header", "footer", "main")
    private val ID_LENDING_CONTAINERS = setOf("div", "figure", "section", "article", "aside")
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg")
    private val FOOTNOTE_ASIDE_TYPE_REGEX = Regex("""\b(?:footnote|endnote|rearnote)\b""", RegexOption.IGNORE_CASE)
    private val FOOTNOTE_ASIDE_ROLE_REGEX = Regex("""\bdoc-(?:footnote|endnote)\b""", RegexOption.IGNORE_CASE)
    private val TOC_TYPE_REGEX = Regex("""\btoc\b""", RegexOption.IGNORE_CASE)
    private val DOC_TOC_ROLE_REGEX = Regex("""\bdoc-toc\b""", RegexOption.IGNORE_CASE)
    private val NOTEREF_TYPE_REGEX = Regex("""\bnoteref\b""", RegexOption.IGNORE_CASE)
    private val NOTEREF_ROLE_REGEX = Regex("""\bdoc-noteref\b""", RegexOption.IGNORE_CASE)
    private val FOOTNOTE_FRAGMENT_REGEX = Regex("""^(?:fn|note|footnote|endnote|rearnote)""", RegexOption.IGNORE_CASE)
    private val NUMBERED_NOTE_FRAGMENT_REGEX =
        Regex("""^(?:fn|note|footnote|endnote|rearnote)[-_.:]?\d+[a-z]?(?:[-_.:]\d+)*$""", RegexOption.IGNORE_CASE)
    private val NOTE_BACKLINK_REGEX = Regex("""ref|back""", RegexOption.IGNORE_CASE)
    private val NOTE_MARKER_REGEX =
        Regex("""^(?:note\s+)?(?:\d{1,4}[a-z]?|[ivx]{1,6}|[*†‡§¶#¹²³⁰⁴-⁹]+)$""", RegexOption.IGNORE_CASE)
    private val LETTERED_NOTE_FRAGMENT_REGEX =
        Regex("""^(?:fn|note|footnote|endnote|rearnote)[-_.:]?[a-z]$""", RegexOption.IGNORE_CASE)
    private val GUESSED_HEADING_TAGS = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6")
    private const val TAG = "EpubOverlayExtractor"

    internal data class ParsedFragmentDetail(
        val text: String,
        val imageSrc: String? = null,
        val imageAlt: String? = null,
        val svgDimensions: EpubImageDimensionParser.ImageDimensions? = null,
        val isSvgWrapped: Boolean = false,
        /** What 1.6 showed, when that differs from [text]. */
        val savedText: String? = null,
    )

    private data class ExtractedImageInfo(
        val file: File,
        val dimensions: EpubImageDimensionParser.ImageDimensions?,
    )

    private data class BlockWithPrecedingId(
        val block: ParsedHtmlBlock,
        val precedingId: String?,
        /** Where the block came from in the file. */
        val start: Int,
        val endExclusive: Int,
        val precedingIdCount: Int = 0,
    )

    private data class ParsedDocBlocks(
        val placedBlocks: List<BlockWithPrecedingId>,
        val seenIds: List<String>,
    )

    /** Deeper nesting than any real book has; past it, elements are flattened to keep parsing linear. */
    private const val MAX_OPEN_ELEMENTS = 256

    fun extract(
        epubFile: File,
        audioOutputDir: File? = null,
        cacheDir: File? = null,
    ): ExtractedEpubContent? {
        if (!epubFile.isFile) return null
        val startTime = ReaderPerfTracker.nowMs()
        if (cacheDir != null) {
            val cached = BookContentCache.load(cacheDir, epubFile, audioOutputDir)
            if (cached != null) {
                val durationMs = (ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L)
                ReaderPerfTracker.logContentLoad(durationMs, hit = true)
                return cached
            }
        }
        val extracted = runCatching {
            ZipFile(epubFile).use { zip ->
                val rawEntries = zip.entries().asSequence()
                    .take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1)
                    .toList()
                if (rawEntries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) {
                    throw BookContentException(BookContentException.Reason.TOO_MANY_FILES)
                }
                val entriesByName = rawEntries
                    .filterNot { it.isDirectory }
                    .associateBy { normalizeEntryPath(it.name) }

                val smilEntries = entriesByName.keys
                    .filter { it.endsWith(".smil", ignoreCase = true) }
                    .sorted()

                fun readEntry(path: String): String? =
                    entriesByName[path]?.let { entry ->
                        zip.getInputStream(entry).use { ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES) }
                    }

                val rawPackage = readPackage(entriesByName.keys, ::readEntry)
                val resolveDocument = DocumentResolver(entriesByName.keys)
                // Books often disagree with their own zip about case or folders: use the real entry names.
                val packageDoc = rawPackage.copy(
                    spine = rawPackage.spine.map(resolveDocument::resolve).distinct(),
                    spineItemMediaTypes = rawPackage.spineItemMediaTypes.mapKeys { resolveDocument.resolve(it.key) },
                    spinePrePaginatedHrefs = rawPackage.spinePrePaginatedHrefs.map(resolveDocument::resolve).toSet(),
                )
                val spineIndex = packageDoc.spine.withIndex().associate { (i, href) -> href to i }
                fun spinePosition(href: String): Int = spineIndex[href] ?: Int.MAX_VALUE
                // The audio timeline follows the first package's spine as written, as it always has:
                // any other order would move every saved audio position.
                val timelineIndex = rawPackage.primarySpine.withIndex().associate { (i, href) -> href to i }
                val rawTocTitles = readTocTitles(entriesByName.keys, rawPackage, ::readEntry)
                val tocTitles = LinkedHashMap(rawTocTitles).apply {
                    for ((href, title) in rawTocTitles) putIfAbsent(resolveDocument.resolve(href), title)
                }
                val tocAnchors = readTocFragmentAnchors(entriesByName.keys, rawPackage, ::readEntry)
                // The book's own panels (EPUB 3 region-based navigation), by page document.
                val authoredRegions: Map<String, List<AuthoredPanel>> = runCatching {
                    packageDoc.navPaths.fold(LinkedHashMap<String, List<AuthoredPanel>>()) { acc, navPath ->
                        val html = readEntry(navPath) ?: return@fold acc
                        for ((doc, regions) in AuthoredPanels.parseRegionNav(html, { href -> resolveDocument.resolve(resolveRelativePath(navPath, href)) })) {
                            acc.putIfAbsent(doc, regions)
                        }
                        acc
                    }
                }.onFailure { AppLog.w(TAG, "Region-based navigation is ignored", it) }.getOrDefault(emptyMap())
                // A book that lists its chapters is believed; only without contents are they guessed from the words.
                val contentsListChapters = rawTocTitles.size >= 2 || tocAnchors.values.toSet().size >= 2

                val imageOutputBaseDir = cacheDir ?: audioOutputDir ?: epubFile.parentFile
                val bookImagesDir = imageOutputBaseDir?.let { base ->
                    val bookKey = sha256Short("${epubFile.absolutePath}:${epubFile.length()}:${epubFile.lastModified()}")
                    val imagesRoot = File(base, "epub_images")
                    File(imagesRoot, bookKey).apply { mkdirs() }.also { dir ->
                        BookContentCache.recordAndEvictImageCacheDir(imagesRoot, dir, epubFile)
                    }
                }
                val extractedImageCache = mutableMapOf<String, ExtractedImageInfo?>()
                val unshownImages = mutableSetOf<String>()
                val maxImageBytes = ArchiveSecurity.maxExtractedImageBytes(epubFile.length())
                var totalExtractedImageBytes = 0L

                fun extractImageEntry(
                    resolvedPath: String,
                    rawHref: String? = null,
                    baseDocPath: String = "",
                ): ExtractedImageInfo? {
                    if (rawHref != null && !ArchiveSecurity.isSafeRelativeArchiveHref(rawHref, baseEntryPath = baseDocPath)) {
                        return null
                    }
                    if (!ArchiveSecurity.isSafeEntryName(resolvedPath)) return null
                    if (resolvedPath in extractedImageCache) return extractedImageCache[resolvedPath]
                    val zipEntryPath = resolveEntryPath(entriesByName.keys, resolvedPath)
                        ?: return null.also { extractedImageCache[resolvedPath] = null }
                    val zipEntry = entriesByName[zipEntryPath]
                        ?: return null.also { extractedImageCache[resolvedPath] = null }

                    val bytes = runCatching {
                        zip.getInputStream(zipEntry).use {
                            ArchiveSecurity.readBytesBounded(it, ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES)
                        }
                    }.onFailure { AppLog.w(TAG, "An image couldn't be read", it) }.getOrNull()
                    val dims = bytes?.let { EpubImageDimensionParser.parse(it, zipEntryPath) }
                    if (bytes == null ||
                        totalExtractedImageBytes + bytes.size > maxImageBytes ||
                        (dims != null && !ArchiveSecurity.isSafeImageDimensions(dims.width, dims.height))
                    ) {
                        AppLog.w(TAG, "An image is left out: unreadable or over the limits")
                        unshownImages += resolvedPath
                        extractedImageCache[resolvedPath] = null
                        return null
                    }
                    bookImagesDir?.let { ArchiveSecurity.requireSpace(it, bytes.size.toLong()) }
                    totalExtractedImageBytes += bytes.size

                    val targetFile = if (bookImagesDir != null) {
                        val ext = zipEntryPath.substringAfterLast('.', "").lowercase()
                            .filter { it.isLetterOrDigit() }
                            .take(8)
                        val baseName = zipEntryPath.substringAfterLast('/').substringBeforeLast('.')
                            .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
                            .trim('_')
                            .take(40)
                            .ifBlank { "img" }
                        val pathHash = sha256Short(zipEntryPath)
                        val fileName = if (ext.isNotEmpty()) "${pathHash}_$baseName.$ext" else "${pathHash}_$baseName"
                        val candidate = File(bookImagesDir, fileName)
                        val isContained = runCatching {
                            val baseCanonical = bookImagesDir.canonicalPath
                            val targetCanonical = candidate.canonicalPath
                            targetCanonical.startsWith(baseCanonical + File.separator)
                        }.onFailure { AppLog.w(TAG, "An unpack path couldn't be checked", it) }.getOrDefault(false)
                        if (isContained) {
                            if (!candidate.isFile || candidate.length() != bytes.size.toLong()) {
                                val tmpFile = File(bookImagesDir, "$fileName.tmp")
                                tmpFile.writeBytes(bytes)
                                if (!tmpFile.renameTo(candidate)) {
                                    candidate.writeBytes(bytes)
                                    tmpFile.delete()
                                }
                            }
                            candidate
                        } else null
                    } else null

                    val info = targetFile?.let { ExtractedImageInfo(it, dims) }
                    extractedImageCache[resolvedPath] = info
                    return info
                }

                /** What stands where an image that exists but couldn't be used would be. */
                fun unshownLabel(resolvedPath: String): String? =
                    if (resolvedPath in unshownImages) "\u26A0 ${resolvedPath.substringAfterLast('/')}" else null

                fun computeIsFullPageImage(
                    docPath: String,
                    isSvgWrapped: Boolean,
                    isImageDominantDoc: Boolean,
                    dims: EpubImageDimensionParser.ImageDimensions?,
                ): Boolean {
                    val isPrePaginated = packageDoc.isFixedLayoutOrComic || (docPath in packageDoc.spinePrePaginatedHrefs)
                    val isSmallOrnament = dims != null && dims.hasIntrinsicSize && (dims.width < 240 || dims.height < 180)
                    return isPrePaginated ||
                        isSvgWrapped ||
                        (isImageDominantDoc && !isSmallOrnament) ||
                        (dims != null && dims.hasIntrinsicSize && dims.width >= 500 && dims.height >= 650)
                }

                fun isDirectImageEntry(path: String): Boolean {
                    val mediaType = packageDoc.spineItemMediaTypes[path]
                    if (mediaType != null) {
                        return mediaType.startsWith("image/", ignoreCase = true)
                    }
                    val ext = path.substringAfterLast('.', "").lowercase()
                    return ext in IMAGE_EXTENSIONS
                }

                // H8: cache parsed HTML blocks per chapter so footnote attachment never re-parses the book.
                val parsedBlocksCache = HashMap<String, ParsedDocBlocks>()
                fun getParsedDocBlocks(docPath: String): ParsedDocBlocks? {
                    parsedBlocksCache[docPath]?.let { return it }
                    val raw = readEntry(docPath) ?: return null
                    return extractReadableBlocksWithSeenIds(raw).also { parsedBlocksCache[docPath] = it }
                }

                // Which footnote each parsed segment came out of, by the segment's id.
                val asideKeyBySegmentId = HashMap<String, String>()

                // Ids are [legacyParagraphs] where 1.6 had them, and [idPrefix] + document + position for
                // blocks it didn't have, so new kinds of block can never renumber old ones.
                fun extractDocumentSegments(
                    docPath: String,
                    counterStart: Int,
                    idPrefix: String,
                    segmentDurationMs: Long,
                    legacyParagraphs: List<LegacyParagraphIds.Paragraph> = emptyList(),
                    homeless: MutableList<String> = mutableListOf(),
                ): Pair<List<EpubSentenceSegment>, Int> {
                    var counter = counterStart
                    val ownIdPrefix = "$idPrefix${sha256Short(docPath)}"
                    val out = mutableListOf<EpubSentenceSegment>()
                    if (isDirectImageEntry(docPath)) {
                        val isSvg = docPath.endsWith(".svg", ignoreCase = true) ||
                            packageDoc.spineItemMediaTypes[docPath].equals("image/svg+xml", ignoreCase = true)
                        var targetImagePath = docPath
                        var svgDims: EpubImageDimensionParser.ImageDimensions? = null
                        if (isSvg) {
                            val svgXml = readEntry(docPath)
                            if (svgXml != null) {
                                svgDims = EpubImageDimensionParser.parseSvgAttributes(svgXml)
                                val embeddedHref = extractSvgEmbeddedImageHref(svgXml)
                                if (!embeddedHref.isNullOrBlank()) {
                                    if (!ArchiveSecurity.isSafeRelativeArchiveHref(embeddedHref, baseEntryPath = docPath)) {
                                        return emptyList<EpubSentenceSegment>() to counter
                                    }
                                    targetImagePath = resolveRelativePath(docPath, embeddedHref)
                                }
                            }
                        }
                        val imgInfo = extractImageEntry(targetImagePath)
                        val dims = imgInfo?.dimensions ?: svgDims
                        if (imgInfo != null) {
                            if (authoredRegions.isNotEmpty()) AuthoredPanels.writeSidecar(imgInfo.file, authoredRegions[docPath])
                            val idx = counter++
                            val elemId = "${ownIdPrefix}_1"
                            val startMs = idx * segmentDurationMs
                            val endMs = startMs + segmentDurationMs
                            out += EpubSentenceSegment(
                                elementId = elemId,
                                textHref = docPath,
                                text = "",
                                audioSrc = "",
                                clipBeginMs = startMs,
                                clipEndMs = endMs,
                                isChapterStart = true,
                                chapterTitle = tocTitles[docPath],
                                imageFile = imgInfo.file,
                                imageWidth = dims?.width,
                                imageHeight = dims?.height,
                                isFullPageImage = true,
                            )
                        }
                        return out to counter
                    }

                    val placedBlocks = getParsedDocBlocks(docPath)?.placedBlocks ?: return emptyList<EpubSentenceSegment>() to counter
                    val blocks = placedBlocks.map { it.block }
                    val textBlocks = blocks.filter { it.imageSrc == null && it.text.isNotBlank() }
                    val imageBlocks = blocks.filter { it.imageSrc != null }
                    val isImageDominantDoc = imageBlocks.isNotEmpty() && (
                        textBlocks.isEmpty() ||
                            (textBlocks.size == 1 && textBlocks[0].text.length <= 80 && textBlocks[0].tag in setOf("h1", "h2", "h3", "title"))
                        )
                    val docTitle = tocTitles[docPath]
                    var previousBlockWasHeading = false

                    val pendingBlocks = mutableListOf<Pair<BlockWithPrecedingId, EpubSentenceSegment>>()
                    for ((bIdx, block) in blocks.withIndex()) {
                        val imgInfo = block.imageSrc?.let { src ->
                            extractImageEntry(
                                resolvedPath = resolveRelativePath(docPath, src),
                                rawHref = src,
                                baseDocPath = docPath,
                            )
                        }
                        val blockText = block.text.ifBlank {
                            block.imageSrc?.takeIf { imgInfo == null }?.let { unshownLabel(resolveRelativePath(docPath, it)) }.orEmpty()
                        }
                        if (blockText.isBlank() && imgInfo == null) continue

                        val idx = counter++
                        val elemId = "${ownIdPrefix}_${pendingBlocks.size + 1}"
                        val startMs = idx * segmentDurationMs
                        val endMs = startMs + segmentDurationMs

                        val targetHref = if (!block.id.isNullOrBlank()) "$docPath#${block.id}" else null
                        val matchedTocTitle = targetHref?.let { tocAnchors[it] } ?: block.id?.let { tocAnchors[it] }
                        val isHeadingTag = block.imageSrc == null && block.tag in setOf("h1", "h2")
                        val isHeadingText = !contentsListChapters && block.imageSrc == null &&
                            block.tag in GUESSED_HEADING_TAGS && isChapterHeadingText(block.text)
                        val isHeadingBlock = isHeadingTag || isHeadingText

                        val isStart = if (bIdx == 0 || pendingBlocks.isEmpty()) {
                            true
                        } else if (previousBlockWasHeading && isHeadingBlock && matchedTocTitle == null) {
                            false
                        } else {
                            matchedTocTitle != null || isHeadingBlock
                        }

                        val chapterTitle = matchedTocTitle
                            ?: (if (bIdx == 0 || pendingBlocks.isEmpty()) docTitle else null)
                            ?: (if (isHeadingBlock) block.text else null)

                        previousBlockWasHeading = isHeadingBlock

                        val dims = imgInfo?.dimensions ?: block.svgDimensions
                        val isFullPage = if (imgInfo != null) {
                            computeIsFullPageImage(docPath, block.isSvgWrapped, isImageDominantDoc, dims)
                        } else {
                            false
                        }
                        // A fixed-layout page is its image: the book's regions for the page are the image's panels.
                        if (isFullPage && imgInfo != null && authoredRegions.isNotEmpty()) {
                            AuthoredPanels.writeSidecar(imgInfo.file, authoredRegions[docPath])
                        }

                        pendingBlocks += placedBlocks[bIdx] to EpubSentenceSegment(
                            elementId = elemId,
                            textHref = docPath,
                            text = blockText,
                            audioSrc = "",
                            clipBeginMs = startMs,
                            clipEndMs = endMs,
                            isChapterStart = isStart,
                            chapterTitle = if (isStart) chapterTitle else null,
                            rawHtmlId = block.id?.ifBlank { null },
                            imageFile = imgInfo?.file,
                            imageWidth = dims?.width,
                            imageHeight = dims?.height,
                            isFullPageImage = isFullPage,
                            imageAlt = block.imageAlt,
                        )
                    }
                    val assignment = LegacyParagraphIds.assign(
                        legacyParagraphs,
                        pendingBlocks.map { (placed, _) ->
                            LegacyParagraphIds.Block(
                                start = placed.start,
                                endExclusive = placed.endExclusive,
                                hasText = placed.block.imageSrc == null,
                                htmlId = placed.block.id,
                                text = placed.block.text,
                            )
                        },
                    )
                    homeless += assignment.homeless
                    pendingBlocks.forEachIndexed { i, (placed, segment) ->
                        val id = assignment.ids[i] ?: segment.elementId
                        placed.block.footnoteAsideId?.let { asideKeyBySegmentId[id] = "$docPath#$it" }
                        out += segment.copy(
                            elementId = id,
                            aliases = assignment.aliases[i].orEmpty(),
                            savedTexts = assignment.savedTexts[i].orEmpty(),
                        )
                    }
                    return out to counter
                }

                fun attachFootnotesAndFilterAsides(
                    rawSegments: List<EpubSentenceSegment>,
                    docEntries: List<String>,
                ): List<EpubSentenceSegment> {
                    if (rawSegments.isEmpty()) return rawSegments

                    val blocksByDoc = mutableMapOf<String, List<ParsedHtmlBlock>>()
                    val asideDefsByKey = mutableMapOf<String, String>()
                    val asidePartsByKey = linkedMapOf<String, MutableList<String>>()
                    val asideDefsById = mutableMapOf<String, String>()
                    val asideKeysById = mutableMapOf<String, String>()
                    val fragmentCache = mutableMapOf<String, Map<String, ParsedFragmentDetail>>()

                    fun loadFragments(path: String): Map<String, ParsedFragmentDetail> {
                        fragmentCache[path]?.let { return it }
                        val html = readEntry(path) ?: return emptyMap<String, ParsedFragmentDetail>().also {
                            fragmentCache[path] = it
                        }
                        return parseIdFragmentDetails(html).also { fragmentCache[path] = it }
                    }

                    for (docPath in docEntries) {
                        if (isDirectImageEntry(docPath)) continue
                        val blocks = getParsedDocBlocks(docPath)?.placedBlocks?.map { it.block } ?: continue
                        blocksByDoc[docPath] = blocks
                        for (b in blocks) {
                            val asideId = b.footnoteAsideId ?: continue
                            if (b.text.isNotBlank()) {
                                val key = "$docPath#$asideId"
                                asidePartsByKey.getOrPut(key) { mutableListOf() } += b.text
                                asideDefsById.putIfAbsent(asideId, b.text)
                                asideKeysById.putIfAbsent(asideId, key)
                            }
                        }
                    }
                    for ((key, parts) in asidePartsByKey) asideDefsByKey[key] = parts.joinToString("\n\n")

                    // Map (docPath, blockId/text) -> footnoteRefs
                    val refsByDocAndRawId = mutableMapOf<Pair<String, String>, List<FootnoteRef>>()
                    val refsByDocAndText = mutableMapOf<Pair<String, String>, List<FootnoteRef>>()
                    for ((docPath, blocks) in blocksByDoc) {
                        for (b in blocks) {
                            if (b.footnoteRefs.isNotEmpty()) {
                                b.id?.let { refsByDocAndRawId[docPath to it] = b.footnoteRefs }
                                if (b.text.isNotBlank()) {
                                    refsByDocAndText[docPath to b.text] = b.footnoteRefs
                                }
                            }
                        }
                    }

                    val resolvedAsideKeys = mutableSetOf<String>()
                    val referrerByAsideKey = mutableMapOf<String, String>()
                    val enriched = rawSegments.map { seg ->
                        val refs = seg.rawHtmlId?.let { refsByDocAndRawId[seg.textHref to it] }
                            ?: refsByDocAndRawId[seg.textHref to seg.elementId]
                            ?: refsByDocAndText[seg.textHref to seg.text]
                        if (refs.isNullOrEmpty()) {
                            seg
                        } else {
                            val resolvedNotes = mutableListOf<Pair<String, String>>()
                            for (ref in refs) {
                                val target = ref.targetHref.trim()
                                val isAllowed = target.startsWith("#") ||
                                    ArchiveSecurity.isSafeRelativeArchiveHref(target, baseEntryPath = seg.textHref)
                                if (!isAllowed) continue

                                val pathPart = target.substringBefore('#')
                                val frag = target.substringAfter('#', "")
                                if (frag.isBlank()) continue
                                val targetDoc = if (pathPart.isBlank()) seg.textHref else resolveRelativePath(seg.textHref, pathPart)
                                var key = "$targetDoc#$frag"
                                var noteText = asideDefsByKey[key]
                                    ?: loadFragments(targetDoc)[frag]?.text?.takeIf { it.isNotBlank() }
                                if (noteText == null) {
                                    // Found in another document: that's the note to take out of the text.
                                    noteText = asideDefsById[frag]
                                    key = asideKeysById[frag] ?: key
                                }
                                if (!noteText.isNullOrBlank()) {
                                    resolvedAsideKeys += key
                                    referrerByAsideKey.putIfAbsent(key, seg.elementId)
                                    resolvedNotes += ref.label to noteText
                                }
                            }
                            if (resolvedNotes.isEmpty()) {
                                seg
                            } else if (resolvedNotes.size == 1) {
                                seg.copy(
                                    footnoteLabel = resolvedNotes[0].first,
                                    footnoteText = resolvedNotes[0].second,
                                )
                            } else {
                                seg.copy(
                                    footnoteLabel = resolvedNotes.joinToString(", ") { it.first },
                                    footnoteText = resolvedNotes.joinToString("\n\n") { (lbl, txt) -> "[$lbl] $txt" },
                                )
                            }
                        }
                    }

                    if (resolvedAsideKeys.isEmpty()) return enriched
                    val kept = mutableListOf<EpubSentenceSegment>()
                    val movedIds = mutableMapOf<String, MutableList<String>>()
                    val strayIds = mutableListOf<String>()
                    for (seg in enriched) {
                        // Matched by where it was parsed from, never by its words: body text can repeat a note's.
                        val key = asideKeyBySegmentId[seg.elementId]
                        // Narrated text always stays: the audio reads it aloud.
                        if (seg.audioSrc.isBlank() && key != null && key in resolvedAsideKeys) {
                            val referrer = referrerByAsideKey[key]
                            val target = if (referrer != null) movedIds.getOrPut(referrer) { mutableListOf() } else strayIds
                            target += seg.elementId
                            target += seg.aliases
                            seg.rawHtmlId?.let { target += it }
                        } else {
                            kept += seg
                        }
                    }
                    if (kept.isEmpty()) return enriched
                    val keptIds = kept.mapTo(HashSet()) { it.elementId }
                    // What was saved on a note leads to the paragraph whose button now opens it.
                    for ((referrer, ids) in movedIds) if (referrer !in keptIds) strayIds += ids
                    return kept.mapIndexed { i, seg ->
                        val gained = movedIds[seg.elementId].orEmpty() + (if (i == 0) strayIds else emptyList())
                        if (gained.isEmpty()) seg else seg.copy(aliases = seg.aliases + gained, noteIds = gained)
                    }
                }

                val excludedNavPaths = (packageDoc.navPaths + packageDoc.ncxPaths).toSet()

                /** An e-book's documents: the spine, plus everything 1.6 showed. */
                fun orderedDocumentEntries(legacyDocuments: List<String>): List<String> {
                    val legacy = legacyDocuments.toSet()
                    val primary = if (packageDoc.spine.isNotEmpty()) {
                        packageDoc.spine.filter { it in entriesByName && (it in legacy || it !in excludedNavPaths) }
                    } else {
                        entriesByName.keys
                            .filter {
                                it in legacy || (
                                    (it.endsWith(".xhtml", ignoreCase = true) || it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true)) &&
                                        it !in excludedNavPaths && !isLikelyNavOrTocFile(it)
                                    )
                            }
                            .sortedWith(compareBy<String> { spinePosition(it) }.thenBy { it })
                    }
                    val included = primary.toSet()
                    // 1.6 showed these, so leaving them out would lose chapters.
                    return primary + legacyDocuments.filter { it !in included }
                }

                if (smilEntries.isNotEmpty()) {
                    val xhtmlFragmentDetailsByEntry = mutableMapOf<String, Map<String, ParsedFragmentDetail>>()
                    val globalFragmentDetails = mutableMapOf<String, ParsedFragmentDetail>()

                    fun loadFragmentDetailsForXhtml(entryPath: String): Map<String, ParsedFragmentDetail> {
                        xhtmlFragmentDetailsByEntry[entryPath]?.let { return it }
                        val zipEntry = entriesByName[entryPath] ?: return emptyMap()
                        val rawXml = zip.getInputStream(zipEntry).use {
                            ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
                        }
                        val map = parseIdFragmentDetails(rawXml)
                        xhtmlFragmentDetailsByEntry[entryPath] = map
                        for ((k, v) in map) {
                            globalFragmentDetails.putIfAbsent(k, v)
                        }
                        return map
                    }

                    val unorderedNodes = mutableListOf<SmilParNode>()
                    for (smilPath in smilEntries) {
                        val smilEntry = entriesByName[smilPath] ?: continue
                        val smilXml = zip.getInputStream(smilEntry).use {
                            ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
                        }
                        val parsed = SmilParser.parse(smilXml)
                        for (node in parsed) {
                            val resolvedTextHref = resolveRelativePath(smilPath, node.textHref)
                            val resolvedAudioSrc = resolveRelativePath(smilPath, node.audioSrc)
                            unorderedNodes += node.copy(
                                textHref = resolvedTextHref,
                                audioSrc = resolvedAudioSrc,
                            )
                        }
                    }
                    // Stable: clips of one document keep their SMIL order.
                    val resolvedNodes = unorderedNodes.sortedBy { timelineIndex[it.textHref] ?: Int.MAX_VALUE }

                    // Preload referenced XHTML files
                    resolvedNodes.map { it.textHref }.distinct().forEach { href ->
                        if (href in entriesByName) {
                            loadFragmentDetailsForXhtml(href)
                        } else {
                            val fallback = entriesByName.keys.firstOrNull {
                                it.endsWith("/${href.substringAfterLast('/')}", ignoreCase = true) ||
                                    it.equals(href.substringAfterLast('/'), ignoreCase = true)
                            }
                            if (fallback != null) loadFragmentDetailsForXhtml(fallback)
                        }
                    }

                    // Map multiple audio tracks to a continuous timeline
                    val distinctAudioSources = resolvedNodes.map { it.audioSrc }.distinct()
                    val audioTracks = mutableListOf<AudioTrackItem>()
                    val trackOffsetsByAudioSrc = mutableMapOf<String, Long>()
                    var runningOffsetMs = 0L

                    audioOutputDir?.mkdirs()

                    for ((index, audioSrc) in distinctAudioSources.withIndex()) {
                        val zipEntryPath = resolveAudioZipEntry(entriesByName.keys, audioSrc)
                        val zipEntry = zipEntryPath?.let { zip.getEntry(it) }
                        val fileName = zipEntryPath?.substringAfterLast('/')
                        val candidateFile = if (audioOutputDir != null && fileName != null) {
                            File(audioOutputDir, "audio_${index}_$fileName")
                        } else null
                        val isContained = if (audioOutputDir != null && candidateFile != null) {
                            runCatching {
                                val baseCanonical = audioOutputDir.canonicalPath
                                val targetCanonical = candidateFile.canonicalPath
                                targetCanonical == baseCanonical || targetCanonical.startsWith(baseCanonical + File.separator)
                            }.onFailure { AppLog.w(TAG, "An unpack path couldn't be checked", it) }.getOrDefault(false)
                        } else false

                        val extractedFile = if (zipEntry != null && candidateFile != null && isContained) {
                            if (!candidateFile.isFile || candidateFile.length() != zipEntry.size) {
                                val freeBytes = candidateFile.parentFile?.let(ArchiveSecurity::freeBytes) ?: 0L
                                var copied = false
                                try {
                                    zip.getInputStream(zipEntry).use { input ->
                                        candidateFile.outputStream().use { output ->
                                            ArchiveSecurity.copyEntry(input, output, zipEntry.compressedSize, freeBytes)
                                        }
                                    }
                                    copied = true
                                } finally {
                                    if (!copied) candidateFile.delete()
                                }
                            }
                            candidateFile
                        } else {
                            null
                        }

                        val trackNodes = resolvedNodes.filter { it.audioSrc == audioSrc }
                        val smilMaxMs = trackNodes.maxOfOrNull { it.clipEndMs } ?: 0L
                        val smilMinMs = trackNodes.minOfOrNull { it.clipBeginMs } ?: 0L
                        val fileDurationMs = extractedFile?.let { extractAudioDuration(it) } ?: smilMaxMs
                        val trackDurationMs = maxOf(fileDurationMs, smilMaxMs)

                        val needsOffset = (runningOffsetMs > 0L) && (smilMinMs < runningOffsetMs - 1_000L)
                        val effectiveOffset = if (needsOffset) runningOffsetMs else 0L

                        if (extractedFile != null) {
                            audioTracks += AudioTrackItem(
                                file = extractedFile,
                                audioSrc = audioSrc,
                                startOffsetMs = effectiveOffset,
                                durationMs = trackDurationMs,
                            )
                        }

                        trackOffsetsByAudioSrc[audioSrc] = effectiveOffset
                        runningOffsetMs = maxOf(runningOffsetMs + trackDurationMs, effectiveOffset + trackDurationMs)
                    }

                    val timelineNodes = resolvedNodes.map { node ->
                        val offset = trackOffsetsByAudioSrc[node.audioSrc] ?: 0L
                        if (offset != 0L) {
                            node.copy(
                                clipBeginMs = node.clipBeginMs + offset,
                                clipEndMs = node.clipEndMs + offset,
                            )
                        } else {
                            node
                        }
                    }

                    // Narrated sentences keep exactly the timeline's order. Documents without narration
                    // are slotted in between by their place in the spine.
                    val runs = mutableListOf<MutableList<SmilParNode>>()
                    for (node in timelineNodes) {
                        if (runs.lastOrNull()?.first()?.textHref == node.textHref) runs.last() += node else runs += mutableListOf(node)
                    }
                    val narratedDocuments = runs.map { resolveDocument.resolve(it.first().textHref) }.toSet()
                    val unnarrated = ArrayDeque(
                        packageDoc.spine.filter { it in entriesByName && it !in excludedNavPaths && it !in narratedDocuments },
                    )
                    val mergeOrder = mutableListOf<Pair<String, List<SmilParNode>?>>()
                    for (run in runs) {
                        val document = resolveDocument.resolve(run.first().textHref)
                        spineIndex[document]?.let { position ->
                            while (unnarrated.isNotEmpty() && spinePosition(unnarrated.first()) < position) {
                                mergeOrder += unnarrated.removeFirst() to null
                            }
                        }
                        mergeOrder += document to run
                    }
                    unnarrated.forEach { mergeOrder += it to null }

                    val mergedSentences = mutableListOf<EpubSentenceSegment>()
                    val documentsWithImagesPlaced = mutableSetOf<String>()
                    var previousHref: String? = null
                    var extraCounter = 0

                    for ((docPath, docSmilNodes) in mergeOrder) {
                        if (docSmilNodes != null) {
                            // A document narrated in two stretches gets its loose images only once.
                            val docParsed = if (documentsWithImagesPlaced.add(docPath)) getParsedDocBlocks(docPath) else null
                            val blocksWithIds = docParsed?.placedBlocks.orEmpty()
                            val textBlocks = blocksWithIds.filter { it.block.imageSrc == null && it.block.text.isNotBlank() }
                            val imageBlocks = blocksWithIds.filter { it.block.imageSrc != null }
                            val isImageDominantDoc = imageBlocks.isNotEmpty() && (
                                textBlocks.isEmpty() ||
                                    (textBlocks.size == 1 && textBlocks[0].block.text.length <= 80 && textBlocks[0].block.tag in setOf("h1", "h2", "h3", "title"))
                                )

                            val attachedResolvedImagePaths = mutableSetOf<String>()
                            val smilSegments = docSmilNodes.map { node ->
                                val detail = xhtmlFragmentDetailsByEntry[node.textHref]?.get(node.fragmentId)
                                    ?: globalFragmentDetails[node.fragmentId]
                                val text = detail?.text ?: ""
                                val resolvedImgPath = detail?.imageSrc?.let { resolveRelativePath(docPath, it) }
                                val imgInfo = if (detail?.imageSrc != null && resolvedImgPath != null) {
                                    extractImageEntry(
                                        resolvedPath = resolvedImgPath,
                                        rawHref = detail.imageSrc,
                                        baseDocPath = docPath,
                                    )
                                } else null
                                if (resolvedImgPath != null && imgInfo != null) {
                                    attachedResolvedImagePaths += resolvedImgPath
                                }
                                val dims = imgInfo?.dimensions ?: detail?.svgDimensions
                                // Only a picture on its own may take the page: the sentence has to be readable.
                                val isFullPage = if (imgInfo != null && text.isBlank()) {
                                    computeIsFullPageImage(
                                        docPath = docPath,
                                        isSvgWrapped = detail?.isSvgWrapped == true,
                                        isImageDominantDoc = isImageDominantDoc,
                                        dims = dims,
                                    )
                                } else {
                                    false
                                }

                                val targetHref = "${node.textHref}#${node.fragmentId}"
                                val matchedTocTitle = tocAnchors[targetHref] ?: tocAnchors[node.fragmentId]
                                val isTocTarget = matchedTocTitle != null
                                val isNewChapter = previousHref == null || node.textHref != previousHref || isTocTarget
                                previousHref = node.textHref
                                val chapterTitle = matchedTocTitle ?: if (isNewChapter) tocTitles[node.textHref] else null

                                EpubSentenceSegment(
                                    elementId = node.fragmentId,
                                    textHref = node.textHref,
                                    text = text,
                                    audioSrc = node.audioSrc,
                                    clipBeginMs = node.clipBeginMs,
                                    clipEndMs = node.clipEndMs,
                                    isChapterStart = isNewChapter,
                                    chapterTitle = if (isNewChapter) chapterTitle else null,
                                    imageFile = imgInfo?.file,
                                    imageWidth = dims?.width,
                                    imageHeight = dims?.height,
                                    isFullPageImage = isFullPage,
                                    imageAlt = detail?.imageAlt,
                                    savedTexts = detail?.savedText?.let { mapOf(node.fragmentId to it) }.orEmpty(),
                                )
                            }

                            // Collect any non-SMIL image blocks inside this SMIL document
                            val docSeenIds = docParsed?.seenIds.orEmpty()
                            val unattachedImages = imageBlocks.mapNotNull { bw ->
                                val src = bw.block.imageSrc ?: return@mapNotNull null
                                val resolvedPath = resolveRelativePath(docPath, src)
                                if (resolvedPath in attachedResolvedImagePaths) return@mapNotNull null
                                val imgInfo = extractImageEntry(
                                    resolvedPath = resolvedPath,
                                    rawHref = src,
                                    baseDocPath = docPath,
                                )
                                val label = if (imgInfo == null) unshownLabel(resolvedPath) ?: return@mapNotNull null else ""
                                val dims = imgInfo?.dimensions ?: bw.block.svgDimensions
                                val isFullPage = imgInfo != null && computeIsFullPageImage(
                                    docPath = docPath,
                                    isSvgWrapped = bw.block.isSvgWrapped,
                                    isImageDominantDoc = isImageDominantDoc,
                                    dims = dims,
                                )
                                bw to EpubSentenceSegment(
                                    elementId = "i${sha256Short(docPath)}_${++extraCounter}",
                                    textHref = docPath,
                                    text = label,
                                    audioSrc = "",
                                    clipBeginMs = 0L,
                                    clipEndMs = 0L,
                                    isChapterStart = false,
                                    chapterTitle = null,
                                    rawHtmlId = bw.block.id?.ifBlank { null },
                                    imageFile = imgInfo?.file,
                                    imageWidth = dims?.width,
                                    imageHeight = dims?.height,
                                    isFullPageImage = isFullPage,
                                    imageAlt = bw.block.imageAlt,
                                )
                            }

                            if (unattachedImages.isEmpty()) {
                                mergedSentences += smilSegments
                            } else {
                                val smilIdsInDoc = smilSegments.map { it.elementId }.toSet()
                                val pendingByAnchor = mutableMapOf<String?, MutableList<EpubSentenceSegment>>()
                                // H5: track the last narrated id seen before each position in one O(N) pass.
                                val lastNarratedBefore = arrayOfNulls<String>(docSeenIds.size + 1)
                                var latestNarrated: String? = null
                                for (i in docSeenIds.indices) {
                                    val candidate = docSeenIds[i]
                                    if (candidate in smilIdsInDoc) latestNarrated = candidate
                                    lastNarratedBefore[i + 1] = latestNarrated
                                }
                                for ((bw, imgSeg) in unattachedImages) {
                                    val limit = minOf(bw.precedingIdCount, docSeenIds.size)
                                    val anchorKey = lastNarratedBefore[limit]
                                        ?: bw.precedingId?.takeIf { it in smilIdsInDoc }
                                    pendingByAnchor.getOrPut(anchorKey) { mutableListOf() }.add(imgSeg)
                                }
                                pendingByAnchor.remove(null)?.let { mergedSentences += it }
                                for (seg in smilSegments) {
                                    mergedSentences += seg
                                    pendingByAnchor.remove(seg.elementId)?.let { mergedSentences += it }
                                }
                                pendingByAnchor.values.forEach { mergedSentences += it }
                            }
                        } else {
                            // Non-SMIL spine document in the same EPUB (frontmatter, comic pages, extra chapter)
                            val (docSegments, nextCounter) = extractDocumentSegments(
                                docPath = docPath,
                                counterStart = extraCounter,
                                idPrefix = "x",
                                segmentDurationMs = 0L,
                            )
                            extraCounter = nextCounter
                            if (docSegments.isNotEmpty()) {
                                mergedSentences += docSegments
                                previousHref = docPath
                            }
                        }
                    }

                    ExtractedEpubContent(
                        smilNodes = timelineNodes,
                        sentences = attachFootnotesAndFilterAsides(mergedSentences, mergeOrder.map { it.first }.distinct()),
                        extractedAudioFile = audioTracks.firstOrNull()?.file,
                        tocTitles = tocTitles,
                        audioTracks = audioTracks,
                        isFixedLayoutOrComic = packageDoc.isFixedLayoutOrComic,
                        pageProgressionDirection = packageDoc.pageProgressionDirection,
                    )
                } else {
                    // EBOOK_ONLY / Comic fallback: extract readable blocks & images from spine files
                    val legacy = LegacyParagraphIds.number(entriesByName.keys, rawPackage.primarySpine, ::readEntry)
                    val docEntries = orderedDocumentEntries(legacy.documents)
                    val homeless = mutableListOf<String>()
                    val segments = mutableListOf<EpubSentenceSegment>()
                    val syntheticNodes = mutableListOf<SmilParNode>()
                    var counter = 0
                    val segmentDurationMs = 5_000L

                    for (docPath in docEntries) {
                        val (docSegments, nextCounter) = extractDocumentSegments(
                            docPath = docPath,
                            counterStart = counter,
                            idPrefix = "n",
                            segmentDurationMs = segmentDurationMs,
                            legacyParagraphs = legacy.paragraphsIn(docPath),
                            homeless = homeless,
                        )
                        counter = nextCounter
                        for (parsed in docSegments) {
                            // Old paragraphs of a document that shows nothing now lead to what follows it.
                            val seg = if (homeless.isEmpty()) parsed else parsed.copy(aliases = parsed.aliases + homeless)
                            homeless.clear()
                            segments += seg
                            syntheticNodes += SmilParNode(
                                id = "par_${syntheticNodes.size + 1}",
                                textHref = seg.textHref,
                                fragmentId = seg.elementId,
                                audioSrc = "",
                                clipBeginMs = seg.clipBeginMs,
                                clipEndMs = seg.clipEndMs,
                            )
                        }
                    }

                    if (homeless.isNotEmpty() && segments.isNotEmpty()) {
                        segments[segments.lastIndex] = segments.last().let { it.copy(aliases = it.aliases + homeless) }
                    }
                    val enrichedSegments = attachFootnotesAndFilterAsides(segments, docEntries)
                    val remainingIds = enrichedSegments.map { it.elementId }.toSet()
                    ExtractedEpubContent(
                        smilNodes = syntheticNodes.filter { it.fragmentId in remainingIds },
                        sentences = enrichedSegments,
                        extractedAudioFile = null,
                        tocTitles = tocTitles,
                        isFixedLayoutOrComic = packageDoc.isFixedLayoutOrComic,
                        pageProgressionDirection = packageDoc.pageProgressionDirection,
                    )
                }
            }
        }.getOrElse {
            if (it is InsufficientSpaceException || it is BookContentException) throw it
            AppLog.w(TAG, "The book couldn't be read", it)
            null
        }

        val durationMs = (ReaderPerfTracker.nowMs() - startTime).coerceAtLeast(0L)
        ReaderPerfTracker.logContentLoad(durationMs, hit = false)

        if (extracted != null && cacheDir != null) {
            BookContentCache.saveAsync(cacheDir, epubFile, extracted, audioOutputDir)
        }

        return extracted
    }

    internal data class PackageTocSource(
        val navPath: String?,
        val ncxPath: String?,
    )

    /** The OPF's spine (resolved entry paths, in reading order) and where its navigation documents are. */
    internal data class PackageDocument(
        val spine: List<String>,
        val navPath: String?,
        val ncxPath: String?,
        val isFixedLayoutOrComic: Boolean = false,
        val pageProgressionDirection: String = "ltr",
        val tocSources: List<PackageTocSource> = listOfNotNull(
            if (navPath != null || ncxPath != null) PackageTocSource(navPath, ncxPath) else null,
        ),
        val spineItemMediaTypes: Map<String, String> = emptyMap(),
        val spinePrePaginatedHrefs: Set<String> = emptySet(),
        /** The first package's spine as written, repeats included. Audio timelines and 1.6 ids are ordered by it. */
        val primarySpine: List<String> = spine,
    ) {
        val navPaths: List<String> get() = tocSources.mapNotNull { it.navPath }.distinct()
        val ncxPaths: List<String> get() = tocSources.mapNotNull { it.ncxPath }.distinct()
    }

    internal fun readPackage(entryNames: Set<String>, read: (String) -> String?): PackageDocument {
        val containerPaths = read("META-INF/container.xml")
            ?.let { container ->
                Markup.openTags(container, "rootfile")
                    .mapNotNull { parseAttributes(it.attributes)["full-path"]?.let(::normalizeEntryPath) }
                    .filter { it.isNotBlank() }
                    .toList()
            }
            .orEmpty()
        val opfPaths = containerPaths.ifEmpty {
            entryNames.filter { it.endsWith(".opf", ignoreCase = true) }.sorted()
        }
        if (opfPaths.isEmpty()) return PackageDocument(emptyList(), null, null)

        val mergedSpine = mutableListOf<String>()
        val mergedSpineSet = HashSet<String>()
        val mergedMediaTypes = mutableMapOf<String, String>()
        val mergedPrePaginatedHrefs = mutableSetOf<String>()
        val tocSources = mutableListOf<PackageTocSource>()
        var isFixedLayoutOrComic = false
        var pageProgressionDirection = "ltr"
        // 1.6 read only this package, and without a container took the zip's first .opf.
        val primaryOpf = containerPaths.firstOrNull() ?: entryNames.first { it.endsWith(".opf", ignoreCase = true) }
        var primarySpine = emptyList<String>()

        for (opfPath in opfPaths) {
            val opf = read(opfPath) ?: continue
            if (declaresFixedLayoutOrComic(opf)) {
                isFixedLayoutOrComic = true
            }

            val spineAttrs = Markup.openTags(opf, "spine").firstOrNull()?.let { parseAttributes(it.attributes) }.orEmpty()
            val dir = spineAttrs["page-progression-direction"]?.trim()?.lowercase()
            if (dir == "rtl") {
                pageProgressionDirection = "rtl"
            }

            data class Item(val href: String, val mediaType: String, val properties: String)
            val items = Markup.openTags(opf, "item").mapNotNull { tag ->
                val attrs = parseAttributes(tag.attributes)
                val id = attrs["id"] ?: return@mapNotNull null
                val href = attrs["href"]?.let { resolveRelativePath(opfPath, decodePercent(it.substringBefore('#'))) }
                    ?: return@mapNotNull null
                id to Item(href, attrs["media-type"].orEmpty(), attrs["properties"].orEmpty())
            }.toMap()

            val packageSpine = mutableListOf<String>()
            Markup.openTags(opf, "itemref").forEach { tag ->
                val attrs = parseAttributes(tag.attributes)
                val idref = attrs["idref"] ?: return@forEach
                val item = items[idref] ?: return@forEach
                packageSpine += item.href
                if (mergedSpineSet.add(item.href)) {
                    mergedSpine += item.href
                }
                if (item.mediaType.isNotBlank()) {
                    mergedMediaTypes.putIfAbsent(item.href, item.mediaType)
                }
                val combinedProps = "${item.properties} ${attrs["properties"].orEmpty()}".lowercase()
                if (combinedProps.contains("pre-paginated")) {
                    mergedPrePaginatedHrefs += item.href
                }
            }

            if (opfPath == primaryOpf) primarySpine = packageSpine

            val navPath = items.values.firstOrNull {
                it.properties.split(whitespaceRegex).any { prop -> prop.equals("nav", ignoreCase = true) }
            }?.href
            val spineTocId = spineAttrs["toc"]
            val ncxPath = spineTocId?.let { items[it]?.href }
                ?: items.values.firstOrNull { it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) }?.href
            if (navPath != null || ncxPath != null) {
                tocSources += PackageTocSource(navPath, ncxPath)
            }
        }

        if (tocSources.isEmpty()) {
            val fallbackNcx = entryNames.firstOrNull { it.endsWith(".ncx", ignoreCase = true) }
            if (fallbackNcx != null) {
                tocSources += PackageTocSource(null, fallbackNcx)
            }
        } else if (tocSources.none { it.ncxPath != null }) {
            val fallbackNcx = entryNames.firstOrNull { it.endsWith(".ncx", ignoreCase = true) }
            if (fallbackNcx != null) {
                tocSources += PackageTocSource(null, fallbackNcx)
            }
        }

        return PackageDocument(
            spine = mergedSpine,
            navPath = tocSources.firstNotNullOfOrNull { it.navPath },
            ncxPath = tocSources.firstNotNullOfOrNull { it.ncxPath },
            isFixedLayoutOrComic = isFixedLayoutOrComic,
            pageProgressionDirection = pageProgressionDirection,
            tocSources = tocSources,
            spineItemMediaTypes = mergedMediaTypes,
            spinePrePaginatedHrefs = mergedPrePaginatedHrefs,
            primarySpine = primarySpine,
        )
    }

    internal fun extractTocNavBodies(html: String): List<String> {
        val bodies = mutableListOf<String>()
        val openBodies = ArrayDeque<Int?>()
        for (tag in Markup.tags(html)) {
            if (tag.name != "nav") continue
            if (tag.isClosing) {
                val bodyStart = openBodies.removeLastOrNull() ?: continue
                bodies += html.substring(bodyStart, tag.start)
            } else {
                val attrs = parseAttributes(tag.attributes)
                val epubType = attrs["epub:type"] ?: attrs["type"] ?: ""
                val role = attrs["role"] ?: ""
                val isTocNav = TOC_TYPE_REGEX.containsMatchIn(epubType) || DOC_TOC_ROLE_REGEX.containsMatchIn(role)
                openBodies.addLast(if (isTocNav) tag.endExclusive else null)
            }
        }
        return bodies
    }

    /** First TOC label per spine document, preferring the EPUB 3 nav over the NCX. */
    internal fun readTocTitles(
        entryNames: Set<String>,
        packageDoc: PackageDocument,
        read: (String) -> String?,
    ): Map<String, String> {
        val titles = linkedMapOf<String, String>()

        val fallbackNavPath = entryNames.firstOrNull { path ->
            (path.endsWith(".xhtml", ignoreCase = true) || path.endsWith(".html", ignoreCase = true)) &&
                path.substringAfterLast('/').contains("nav", ignoreCase = true)
        }
        val sources = packageDoc.tocSources.ifEmpty {
            listOf(PackageTocSource(fallbackNavPath, packageDoc.ncxPath))
        }

        for (source in sources) {
            val navPath = source.navPath ?: fallbackNavPath
            var readAnyFromNav = false
            navPath?.let(read)?.let { navDoc ->
                for (toc in extractTocNavBodies(navDoc)) {
                    for ((rawHref, labelHtml) in tocLinks(toc)) {
                        val pathPart = rawHref.substringBefore('#')
                        val label = cleanHtmlText(labelHtml)
                        if (pathPart.isNotBlank() && label.isNotEmpty()) {
                            val resolvedPath = resolveRelativePath(navPath, decodePercent(pathPart))
                            titles.putIfAbsent(resolvedPath, label)
                            readAnyFromNav = true
                        }
                    }
                }
            }
            if (!readAnyFromNav) {
                val ncxPath = source.ncxPath
                ncxPath?.let(read)?.let { ncx ->
                    for ((rawHref, labelHtml) in ncxLinks(ncx)) {
                        val label = cleanHtmlText(labelHtml)
                        val pathPart = rawHref.substringBefore('#')
                        if (pathPart.isNotBlank() && label.isNotEmpty()) {
                            val resolvedPath = resolveRelativePath(ncxPath, decodePercent(pathPart))
                            titles.putIfAbsent(resolvedPath, label)
                        }
                    }
                }
            }
        }
        return titles
    }

    /** Explicit anchor targets (#id) in the TOC, for detecting chapter starts inside a document. */
    internal fun readTocFragmentAnchors(
        entryNames: Set<String>,
        packageDoc: PackageDocument,
        read: (String) -> String?,
    ): Map<String, String> {
        val anchors = linkedMapOf<String, String>()

        val fallbackNavPath = entryNames.firstOrNull { path ->
            (path.endsWith(".xhtml", ignoreCase = true) || path.endsWith(".html", ignoreCase = true)) &&
                path.substringAfterLast('/').contains("nav", ignoreCase = true)
        }
        val sources = packageDoc.tocSources.ifEmpty {
            listOf(PackageTocSource(fallbackNavPath, packageDoc.ncxPath))
        }

        for (source in sources) {
            val navPath = source.navPath ?: fallbackNavPath
            var readAnyFromNav = false
            navPath?.let(read)?.let { navDoc ->
                for (toc in extractTocNavBodies(navDoc)) {
                    for ((rawHref, labelHtml) in tocLinks(toc)) {
                        val pathPart = rawHref.substringBefore('#')
                        val fragment = rawHref.substringAfter('#', "").takeIf { it.isNotEmpty() }
                        val label = cleanHtmlText(labelHtml)
                        if (pathPart.isNotBlank() && fragment != null && label.isNotEmpty()) {
                            val resolvedPath = resolveRelativePath(navPath, decodePercent(pathPart))
                            anchors.putIfAbsent("$resolvedPath#$fragment", label)
                            anchors.putIfAbsent(fragment, label)
                            readAnyFromNav = true
                        }
                    }
                }
            }
            if (!readAnyFromNav) {
                val ncxPath = source.ncxPath
                ncxPath?.let(read)?.let { ncx ->
                    for ((rawHref, labelHtml) in ncxLinks(ncx)) {
                        val label = cleanHtmlText(labelHtml)
                        val pathPart = rawHref.substringBefore('#')
                        val fragment = rawHref.substringAfter('#', "").takeIf { it.isNotEmpty() }
                        if (pathPart.isNotBlank() && fragment != null && label.isNotEmpty()) {
                            val resolvedPath = resolveRelativePath(ncxPath, decodePercent(pathPart))
                            anchors.putIfAbsent("$resolvedPath#$fragment", label)
                            anchors.putIfAbsent(fragment, label)
                        }
                    }
                }
            }
        }
        return anchors
    }

    /** `href` to label markup for each link of a nav. */
    private fun tocLinks(toc: String): Sequence<Pair<String, String>> =
        Markup.elements(toc, "a").mapNotNull { link ->
            parseAttributesLower(link.attributes)["href"]?.takeIf { it.isNotEmpty() }?.let { it to link.body }
        }

    /** `src` to label markup for each NCX point: a `navLabel` directly followed by its `content`. */
    private fun ncxLinks(ncx: String): Sequence<Pair<String, String>> =
        Markup.elements(ncx, "navLabel").mapNotNull { label ->
            val text = Markup.elements(label.body, "text").firstOrNull() ?: return@mapNotNull null
            var at = label.endExclusive
            while (at < ncx.length && ncx[at].isWhitespace()) at++
            if (!ncx.regionMatches(at, "<content", 0, "<content".length, ignoreCase = true)) return@mapNotNull null
            val end = ncx.indexOf('>', at)
            if (end < 0) return@mapNotNull null
            val src = parseAttributesLower(ncx.substring(at, end))["src"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            src to text.body
        }

    private fun declaresFixedLayoutOrComic(opf: String): Boolean {
        for (tag in Markup.openTags(opf, "meta")) {
            val attrs = parseAttributesLower(tag.attributes)
            val content = attrs["content"].orEmpty()
            when {
                attrs["property"].equals("rendition:layout", ignoreCase = true) -> {
                    val end = opf.indexOf('<', tag.endExclusive)
                    if (end >= 0 && opf.substring(tag.endExclusive, end).trim().equals("pre-paginated", ignoreCase = true)) return true
                }
                attrs["name"].equals("fixed-layout", ignoreCase = true) && content.equals("true", ignoreCase = true) -> return true
                attrs["name"].equals("book-type", ignoreCase = true) && content.equals("comic", ignoreCase = true) -> return true
            }
        }
        return false
    }

    private fun parseAttributes(raw: String): Map<String, String> =
        attrRegex.findAll(raw).associate { it.groupValues[1] to it.groupValues[2] }

    private fun parseAttributesLower(raw: String): Map<String, String> =
        attrRegex.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    /** `%20`-style escapes in OPF and nav hrefs; a literal `+` stays a plus. */
    internal fun decodePercent(href: String): String =
        percentEscapeRegex.replace(href) { match ->
            val bytes = match.value.split('%').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
            String(bytes, Charsets.UTF_8)
        }

    /**
     * Extracts a map of `id -> cleaned plain text` from an XHTML/HTML string.
     * Recursively traverses any nested elements (such as Storyteller inline span segments,
     * ruby text, headers, and paragraphs) so any element with an `id` or `xml:id` is captured.
     */
    internal fun parseIdFragments(xhtml: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for ((id, detail) in parseIdFragmentDetails(xhtml)) {
            result[id] = detail.text
        }
        return result
    }

    internal fun parseIdFragmentDetails(xhtml: String): Map<String, ParsedFragmentDetail> {
        val result = linkedMapOf<String, ParsedFragmentDetail>()
        class OpenElement(
            val tagName: String,
            val id: String?,
            val attrsRaw: String,
            val textBuilder: StringBuilder = StringBuilder(),
            var imageSrc: String? = null,
            var imageAlt: String? = null,
            var svgDimensions: EpubImageDimensionParser.ImageDimensions? = null,
            var isSvgWrapped: Boolean = false,
        )

        val stack = mutableListOf<OpenElement>()
        var lastIndex = 0

        for (tag in Markup.tags(xhtml)) {
            val textBetween = xhtml.substring(lastIndex, tag.start)
            if (textBetween.isNotEmpty() && stack.isNotEmpty()) {
                for (elem in stack) {
                    elem.textBuilder.append(textBetween)
                }
            }
            lastIndex = tag.endExclusive

            val isClosing = tag.isClosing
            val tagName = tag.name
            val rawAttrs = tag.attributes
            val isSelfClosing = tag.isSelfClosed || isVoidTag(tagName)

            if (isClosing) {
                val targetIndex = stack.indexOfLast { it.tagName == tagName }
                if (targetIndex >= 0) {
                    while (stack.size > targetIndex) {
                        val popped = stack.removeAt(stack.size - 1)
                        if (!popped.id.isNullOrBlank()) {
                            val raw = popped.textBuilder.toString()
                            val cleaned = cleanHtmlText(raw)
                            if (cleaned.isNotEmpty() || popped.imageSrc != null) {
                                result.putIfAbsent(
                                    popped.id,
                                    ParsedFragmentDetail(
                                        text = cleaned,
                                        savedText = savedTextOf(raw, cleaned),
                                        imageSrc = popped.imageSrc,
                                        imageAlt = popped.imageAlt,
                                        svgDimensions = popped.svgDimensions,
                                        isSvgWrapped = popped.isSvgWrapped,
                                    ),
                                )
                            }
                        }
                    }
                }
            } else {
                val attrs = parseAttributesLower(rawAttrs)
                val id = (attrs["id"] ?: attrs["xml:id"])?.trim()?.ifBlank { null }

                if (tagName == "img") {
                    val src = (attrs["src"] ?: attrs["data-src"])?.trim()?.ifBlank { null }
                    val alt = (attrs["alt"] ?: attrs["title"])?.trim()?.ifBlank { null }
                    if (src != null) {
                        for (elem in stack) {
                            if (elem.imageSrc == null) {
                                elem.imageSrc = src
                                elem.imageAlt = alt
                                elem.isSvgWrapped = false
                            }
                        }
                    }
                    if (id != null) {
                        result.putIfAbsent(
                            id,
                            ParsedFragmentDetail(text = "", imageSrc = src, imageAlt = alt, isSvgWrapped = false),
                        )
                    }
                } else if (tagName == "image") {
                    val href = (attrs["xlink:href"] ?: attrs["href"])?.trim()?.ifBlank { null }
                    val alt = (attrs["alt"] ?: attrs["title"] ?: attrs["aria-label"])?.trim()?.ifBlank { null }
                    val openSvg = stack.lastOrNull { it.tagName == "svg" }
                    val svgDims = openSvg?.let { EpubImageDimensionParser.parseSvgAttributes("<svg ${it.attrsRaw}>") }
                    if (href != null) {
                        for (elem in stack) {
                            if (elem.imageSrc == null) {
                                elem.imageSrc = href
                                elem.imageAlt = alt
                                elem.svgDimensions = svgDims
                                elem.isSvgWrapped = openSvg != null
                            }
                        }
                    }
                    if (isSelfClosing) {
                        if (id != null) {
                            result.putIfAbsent(
                                id,
                                ParsedFragmentDetail(
                                    text = "",
                                    imageSrc = href,
                                    imageAlt = alt,
                                    svgDimensions = svgDims,
                                    isSvgWrapped = openSvg != null,
                                ),
                            )
                        }
                    } else if (stack.size < MAX_OPEN_ELEMENTS) {
                        stack.add(
                            OpenElement(
                                tagName = tagName,
                                id = id,
                                attrsRaw = rawAttrs,
                                imageSrc = href,
                                imageAlt = alt,
                                svgDimensions = svgDims,
                                isSvgWrapped = openSvg != null,
                            ),
                        )
                    }
                } else if (isSelfClosing) {
                    if (id != null) {
                        result.putIfAbsent(id, ParsedFragmentDetail(text = ""))
                    }
                } else if (stack.size < MAX_OPEN_ELEMENTS) {
                    stack.add(OpenElement(tagName = tagName, id = id, attrsRaw = rawAttrs))
                }
            }
        }

        while (stack.isNotEmpty()) {
            val popped = stack.removeAt(stack.size - 1)
            if (!popped.id.isNullOrBlank()) {
                val raw = popped.textBuilder.toString()
                val cleaned = cleanHtmlText(raw)
                if (cleaned.isNotEmpty() || popped.imageSrc != null) {
                    result.putIfAbsent(
                        popped.id,
                        ParsedFragmentDetail(
                            text = cleaned,
                            savedText = savedTextOf(raw, cleaned),
                            imageSrc = popped.imageSrc,
                            imageAlt = popped.imageAlt,
                            svgDimensions = popped.svgDimensions,
                            isSvgWrapped = popped.isSvgWrapped,
                        ),
                    )
                }
            }
        }

        return result
    }

    // Only entities can make the two differ here.
    private fun savedTextOf(raw: String, cleaned: String): String? =
        if ('&' in raw) LegacyParagraphIds.textAsShown(raw).takeIf { it != cleaned } else null

    private fun isVoidTag(tagName: String): Boolean =
        tagName in setOf("br", "hr", "img", "input", "meta", "link", "col", "base", "area", "wbr")

    internal fun extractReadableBlocks(xhtml: String): List<ParsedHtmlBlock> =
        extractReadableBlocksWithSeenIds(xhtml).placedBlocks.map { it.block }

    private fun extractReadableBlocksWithPrecedingIds(xhtml: String): List<BlockWithPrecedingId> =
        extractReadableBlocksWithSeenIds(xhtml).placedBlocks

    private fun extractReadableBlocksWithSeenIds(xhtml: String): ParsedDocBlocks {
        val cleaned = Markup.blankNonContent(xhtml)

        class PendingNoteref(
            val href: String,
            val declared: Boolean,
            val labelBuilder: StringBuilder = StringBuilder(),
        )

        class BlockElement(
            val start: Int,
            val tagName: String,
            val id: String?,
            val attrsRaw: String,
            val isFootnoteAside: Boolean = false,
            val textBuilder: StringBuilder = StringBuilder(),
            var hasChildBlock: Boolean = false,
            var idConsumed: Boolean = false,
            val rowCells: MutableList<String> = mutableListOf(),
            val footnoteRefs: MutableList<FootnoteRef> = mutableListOf(),
        )

        val blocks = mutableListOf<BlockWithPrecedingId>()
        val stack = mutableListOf<BlockElement>()
        val seenIds = mutableListOf<String>()
        var openNoteref: PendingNoteref? = null
        var lastSeenId: String? = null
        var lastIndex = 0

        fun consumeContainerId(): String? {
            for (i in stack.lastIndex downTo 0) {
                val elem = stack[i]
                if (elem.tagName in ID_LENDING_CONTAINERS || elem.tagName == "svg") {
                    if (!elem.id.isNullOrBlank() && !elem.idConsumed) {
                        elem.idConsumed = true
                        return elem.id
                    }
                } else {
                    break
                }
            }
            return null
        }

        fun inSvg(): Boolean = stack.any { it.tagName == "svg" }

        fun currentFootnoteAsideId(): String? = stack.lastOrNull { it.isFootnoteAside }?.id

        fun emitPoppedBlock(popped: BlockElement, endExclusive: Int) {
            if (popped.tagName == "th" || popped.tagName == "td") {
                val cellText = cleanHtmlText(popped.textBuilder.toString())
                val parentTr = stack.lastOrNull { it.tagName == "tr" }
                if (parentTr != null) {
                    if (cellText.isNotEmpty()) {
                        parentTr.rowCells += cellText
                    }
                    parentTr.footnoteRefs += popped.footnoteRefs
                }
                return
            }

            if (popped.tagName == "tr") {
                val rowText = popped.rowCells.joinToString(" | ").trim()
                if (rowText.isNotEmpty()) {
                    blocks += BlockWithPrecedingId(
                        block = ParsedHtmlBlock(
                            tag = "tr",
                            id = popped.id,
                            text = rowText,
                            footnoteRefs = popped.footnoteRefs.toList(),
                            footnoteAsideId = currentFootnoteAsideId(),
                        ),
                        precedingId = lastSeenId,
                        start = popped.start,
                        endExclusive = endExclusive,
                    )
                }
                return
            }

            val shouldEmit = when {
                popped.tagName in TEXT_BLOCK_TAGS -> !popped.hasChildBlock || popped.textBuilder.isNotEmpty()
                popped.tagName == "div" -> !popped.hasChildBlock
                popped.tagName == "aside" && popped.isFootnoteAside -> !popped.hasChildBlock
                else -> false
            }
            if (!shouldEmit) return

            val text = cleanHtmlText(popped.textBuilder.toString())
            if (text.isEmpty()) return

            val enclosingCell = stack.lastOrNull { it.tagName == "th" || it.tagName == "td" }
            if (enclosingCell != null) {
                if (enclosingCell.textBuilder.isNotEmpty()) enclosingCell.textBuilder.append(' ')
                enclosingCell.textBuilder.append(text)
                enclosingCell.footnoteRefs += popped.footnoteRefs
                return
            }

            val asideId = if (popped.isFootnoteAside) popped.id else currentFootnoteAsideId()
            blocks += BlockWithPrecedingId(
                block = ParsedHtmlBlock(
                    tag = popped.tagName,
                    id = popped.id,
                    text = text,
                    footnoteRefs = popped.footnoteRefs.toList(),
                    footnoteAsideId = asideId,
                ),
                precedingId = lastSeenId,
                start = popped.start,
                endExclusive = endExclusive,
            )
        }

        val cellOrTextBlockTags = TEXT_BLOCK_TAGS + setOf("div", "th", "td")

        for (tag in Markup.tags(cleaned)) {
            val textBetween = cleaned.substring(lastIndex, tag.start).replace(Markup.FILLER.toString(), "")
            if (textBetween.isNotEmpty() && !inSvg()) {
                openNoteref?.labelBuilder?.append(textBetween)
                val top = stack.lastOrNull()
                if (top != null && (top.tagName in cellOrTextBlockTags || (top.tagName == "aside" && top.isFootnoteAside))) {
                    top.textBuilder.append(textBetween)
                } else {
                    // A container inside a paragraph, like a quote's <footer>, is still that paragraph's text.
                    stack.lastOrNull { it.tagName in cellOrTextBlockTags && it.tagName in TEXT_BLOCK_TAGS }?.textBuilder?.append(textBetween)
                }
            }
            lastIndex = tag.endExclusive

            val isClosing = tag.isClosing
            val tagName = tag.name
            val rawAttrs = tag.attributes
            val isSelfClosing = tag.isSelfClosed || isVoidTag(tagName)

            if (isClosing) {
                if (tagName == "a" && openNoteref != null) {
                    val label = cleanHtmlText(openNoteref!!.labelBuilder.toString())
                        .trim('[', ']', '(', ')')
                        .ifBlank { "*" }
                    if (openNoteref!!.declared || looksLikeNoteLink(openNoteref!!.href, label)) {
                        val targetBlock = stack.lastOrNull { it.tagName in cellOrTextBlockTags }
                        targetBlock?.footnoteRefs?.add(FootnoteRef(label = label, targetHref = openNoteref!!.href))
                    }
                    openNoteref = null
                    continue
                }
                if (tagName in TEXT_BLOCK_TAGS || tagName in CONTAINER_TAGS || tagName in setOf("svg", "tr", "th", "td")) {
                    val targetIndex = stack.indexOfLast { it.tagName == tagName }
                    if (targetIndex >= 0) {
                        while (stack.size > targetIndex) {
                            val popped = stack.removeAt(stack.size - 1)
                            emitPoppedBlock(popped, tag.endExclusive)
                        }
                    }
                }
                continue
            }

            val attrs = parseAttributesLower(rawAttrs)
            val id = (attrs["id"] ?: attrs["xml:id"])?.trim()?.ifBlank { null }
            val priorSeenId = lastSeenId
            val priorSeenCount = seenIds.size
            if (id != null) {
                lastSeenId = id
                seenIds += id
            }

            when {
                tagName == "br" -> {
                    val top = stack.lastOrNull()
                    if (top != null && (top.tagName in cellOrTextBlockTags || (top.tagName == "aside" && top.isFootnoteAside)) && !inSvg()) {
                        top.textBuilder.append(' ')
                    }
                }
                tagName == "a" -> {
                    val href = attrs["href"]?.trim()?.ifBlank { null }
                    if (href != null && !isSelfClosing) {
                        val epubType = attrs["epub:type"] ?: ""
                        val role = attrs["role"] ?: ""
                        val fragment = href.substringAfter('#', "")
                        val declared = NOTEREF_TYPE_REGEX.containsMatchIn(epubType) || NOTEREF_ROLE_REGEX.containsMatchIn(role)
                        // Only a candidate: whether it really is a note also depends on the link's words.
                        if (declared || FOOTNOTE_FRAGMENT_REGEX.containsMatchIn(fragment)) {
                            openNoteref = PendingNoteref(href = href, declared = declared)
                        }
                    }
                }
                tagName == "img" -> {
                    val src = (attrs["src"] ?: attrs["data-src"])?.trim()?.ifBlank { null }
                    val alt = (attrs["alt"] ?: attrs["title"])?.trim()?.ifBlank { null }
                    if (src != null) {
                        blocks += BlockWithPrecedingId(
                            block = ParsedHtmlBlock(
                                tag = "img",
                                id = id ?: consumeContainerId(),
                                text = "",
                                imageSrc = src,
                                imageAlt = alt,
                                isSvgWrapped = false,
                            ),
                            precedingId = priorSeenId,
                            start = tag.start,
                            endExclusive = tag.endExclusive,
                            precedingIdCount = priorSeenCount,
                        )
                    }
                }
                tagName == "image" -> {
                    val href = (attrs["xlink:href"] ?: attrs["href"])?.trim()?.ifBlank { null }
                    val alt = (attrs["alt"] ?: attrs["title"] ?: attrs["aria-label"])?.trim()?.ifBlank { null }
                    val openSvg = stack.lastOrNull { it.tagName == "svg" }
                    val svgDims = openSvg?.let { EpubImageDimensionParser.parseSvgAttributes("<svg ${it.attrsRaw}>") }
                    if (href != null) {
                        blocks += BlockWithPrecedingId(
                            block = ParsedHtmlBlock(
                                tag = "svg-image",
                                id = id ?: consumeContainerId(),
                                text = "",
                                imageSrc = href,
                                imageAlt = alt,
                                svgDimensions = svgDims,
                                isSvgWrapped = openSvg != null,
                            ),
                            precedingId = priorSeenId,
                            start = tag.start,
                            endExclusive = tag.endExclusive,
                            precedingIdCount = priorSeenCount,
                        )
                    }
                }
                tagName in TEXT_BLOCK_TAGS || tagName in CONTAINER_TAGS || tagName in setOf("svg", "tr", "th", "td") -> {
                    if (!isSelfClosing) {
                        // As in HTML, a new <p> closes one left open, so unclosed tags can't pile up.
                        if (tagName == "p" && stack.lastOrNull()?.tagName == "p") {
                            emitPoppedBlock(stack.removeAt(stack.size - 1), tag.start)
                        }
                        if (stack.size >= MAX_OPEN_ELEMENTS) continue
                        stack.lastOrNull()?.hasChildBlock = true
                        val isFootnoteAside = tagName == "aside" && (
                            FOOTNOTE_ASIDE_TYPE_REGEX.containsMatchIn(attrs["epub:type"].orEmpty()) ||
                                FOOTNOTE_ASIDE_ROLE_REGEX.containsMatchIn(attrs["role"].orEmpty())
                            )
                        stack.add(
                            BlockElement(
                                start = tag.start,
                                tagName = tagName,
                                id = id,
                                attrsRaw = rawAttrs,
                                isFootnoteAside = isFootnoteAside,
                            ),
                        )
                    }
                }
            }
        }

        while (stack.isNotEmpty()) {
            val popped = stack.removeAt(stack.size - 1)
            emitPoppedBlock(popped, cleaned.length)
        }

        return ParsedDocBlocks(blocks, seenIds)
    }

    /** A link not marked as a note is one if its target is a numbered note, or if its words are a note mark. */
    private fun looksLikeNoteLink(href: String, label: String): Boolean {
        val fragment = href.substringAfter('#', "")
        if (NOTE_BACKLINK_REGEX.containsMatchIn(fragment)) return false
        if (NUMBERED_NOTE_FRAGMENT_REGEX.matches(fragment) || NOTE_MARKER_REGEX.matches(label)) return true
        // A lone letter is also a word ("a"), so it only counts for a note lettered the same.
        return label.length == 1 && label[0].isLetter() && fragment.endsWith(label, ignoreCase = true) &&
            LETTERED_NOTE_FRAGMENT_REGEX.matches(fragment)
    }

    private fun extractSvgEmbeddedImageHref(svgXml: String): String? {
        for (tag in Markup.openTags(svgXml, "image")) {
            val attrs = parseAttributesLower(tag.attributes)
            val href = (attrs["xlink:href"] ?: attrs["href"])?.trim()?.ifBlank { null }
            if (href != null) return href
        }
        return null
    }

    internal fun cleanHtmlText(rawHtml: String): String {
        val withoutTags = Markup.stripTags(rawHtml)
        val decoded = decodeHtmlEntities(withoutTags)
        return whitespaceRegex.replace(decoded, " ").trim()
    }

    internal fun decodeHtmlEntities(input: String): String {
        val named = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&#39;", "'")
            .replace("&#8217;", "’")
            .replace("&#8216;", "‘")
            .replace("&#8220;", "“")
            .replace("&#8221;", "”")
            .replace("&#8212;", "—")
            .replace("&#8211;", "–")
        return numericEntityRegex.replace(named) { match ->
            val raw = match.groupValues[1]
            val codePoint = if (raw.startsWith("x", ignoreCase = true)) {
                raw.substring(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull(10)
            }
            if (codePoint != null && codePoint in 1..0x10FFFF) {
                if (codePoint == 160) " " else String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
    }

    internal fun resolveRelativePath(baseEntryPath: String, relativeHref: String): String {
        val decoded = decodePercent(relativeHref)
        val cleanHref = decoded.trim().replace('\\', '/')
        if (cleanHref.isEmpty()) return ""
        if (cleanHref.startsWith("/")) return normalizeEntryPath(cleanHref)

        val baseDir = baseEntryPath.substringBeforeLast('/', missingDelimiterValue = "")
        val combined = if (baseDir.isEmpty()) cleanHref else "$baseDir/$cleanHref"
        return normalizeEntryPath(combined)
    }

    internal fun normalizeEntryPath(path: String): String {
        val segments = path.trim().replace('\\', '/').split('/')
        val stack = ArrayDeque<String>()
        for (segment in segments) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return stack.joinToString("/")
    }

    /**
     * The zip entry a book means by a document path: exact, else the same path in another case, else
     * the only document with that file name.
     */
    private class DocumentResolver(entries: Set<String>) {
        private val exact = entries
        private val byLowerPath = entries.groupBy { it.lowercase() }
        private val byLowerName = entries
            .filter {
                it.endsWith(".xhtml", ignoreCase = true) || it.endsWith(".html", ignoreCase = true) || it.endsWith(".htm", ignoreCase = true)
            }
            .groupBy { it.substringAfterLast('/').lowercase() }

        fun resolve(path: String): String = when {
            path in exact -> path
            else -> byLowerPath[path.lowercase()]?.singleOrNull()
                ?: byLowerName[path.substringAfterLast('/').lowercase()]?.singleOrNull()
                ?: path
        }
    }

    private fun isLikelyNavOrTocFile(path: String): Boolean {
        val fileName = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
        return fileName == "nav" ||
            fileName == "toc" ||
            fileName.startsWith("nav-") ||
            fileName.startsWith("nav_") ||
            fileName.endsWith("-nav") ||
            fileName.endsWith("_nav") ||
            fileName.startsWith("toc-") ||
            fileName.startsWith("toc_") ||
            fileName.endsWith("-toc") ||
            fileName.endsWith("_toc")
    }

    private fun resolveEntryPath(entryKeys: Set<String>, path: String): String? {
        if (path in entryKeys) return path
        val clean = path.trimStart('.', '/').replace('\\', '/')
        if (clean.isNotBlank()) {
            val match = entryKeys.firstOrNull {
                it.equals(clean, ignoreCase = true) || it.endsWith("/$clean", ignoreCase = true)
            }
            if (match != null) return match
        }
        val base = path.substringAfterLast('/')
        if (base.isNotBlank()) {
            return entryKeys.firstOrNull {
                it.equals(base, ignoreCase = true) || it.endsWith("/$base", ignoreCase = true)
            }
        }
        return null
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun extractAudioDuration(file: File): Long? {
        return runCatching {
            val retriever = android.media.MediaMetadataRetriever()
            retriever.setDataSource(file.absolutePath)
            val timeString = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            retriever.release()
            timeString?.toLongOrNull()
        }.onFailure { AppLog.w(TAG, "A track's length couldn't be read", it) }.getOrNull()
    }

    private fun resolveAudioZipEntry(entryKeys: Set<String>, src: String): String? {
        if (src in entryKeys) return src
        val cleanSrc = src.trimStart('.', '/').replace('\\', '/')
        if (cleanSrc.isNotBlank()) {
            val pathMatch = entryKeys.firstOrNull {
                it.equals(cleanSrc, ignoreCase = true) || it.endsWith("/$cleanSrc", ignoreCase = true)
            }
            if (pathMatch != null) return pathMatch
        }
        val candidate = entryKeys.firstOrNull {
            it.endsWith("/${src.substringAfterLast('/')}", ignoreCase = true) ||
                it.equals(src.substringAfterLast('/'), ignoreCase = true)
        }
        if (candidate != null) return candidate
        return entryKeys.firstOrNull {
            it.endsWith(".mp4", ignoreCase = true) ||
                it.endsWith(".m4a", ignoreCase = true) ||
                it.endsWith(".m4b", ignoreCase = true) ||
                it.endsWith(".mp3", ignoreCase = true) ||
                it.endsWith(".ogg", ignoreCase = true)
        }
    }
}

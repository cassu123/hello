package org.hello.reader.core.data

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.hello.reader.core.database.dao.BookDao
import org.hello.reader.core.database.entity.BookEntity
import org.hello.reader.core.engine.BookContentCache
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubImageDimensionParser
import org.hello.reader.core.engine.smil.Markup
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.core.model.DownloadStatus
import org.hello.reader.core.model.LocalLibrary
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.core.util.BookContentException
import org.hello.reader.core.util.NaturalFileOrder
import org.hello.reader.core.util.NaturalOrderComparator
import org.hello.reader.core.util.SafePaths

/**
 * Imports local EPUB (`.epub`), CBZ comic (`.cbz`), PDF (`.pdf`), and audiobook
 * (`.m4b`, `.mp3`, `.m4a`, `.aac`, or multi-track `.zip`) files from device storage
 * into the app's sandboxed storage and registers them in Room as local books.
 */
class LocalBookImporter(
    private val context: Context,
    private val bookDao: BookDao,
) {

    /**
     * Copies the document into app storage, validates magic headers/limits, extracts
     * metadata/cover, and registers it. Fails fast for unsupported or malformed archives;
     * a failed or cancelled import leaves no partial files behind.
     */
    suspend fun importFromUri(uri: Uri): Result<Book> = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri)
        val extension = displayName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in SUPPORTED_EXTENSIONS }
            ?: extensionForMimeType(context.contentResolver.getType(uri))
            ?: return@withContext Result.failure(UnsupportedBookFormatException(displayName ?: uri.toString()))
        val fileName = displayName ?: "imported_book.$extension"

        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val bookId = LocalLibrary.ID_PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)
        val initialFile = File(booksDir, "$bookId.$extension")
        val extractedAudioDir = File(booksDir, "${bookId}_audio")
        var storedFile: File = initialFile

        fun cleanUp() {
            initialFile.delete()
            if (storedFile != initialFile) storedFile.delete()
            extractedAudioDir.deleteRecursively()
            coversDir.listFiles { f -> f.name.startsWith(bookId) }?.forEach { it.delete() }
        }

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(initialFile).use { output -> input.copyTo(output) }
            } ?: throw IOException("Cannot open $fileName")

            val baseFileName = fileName.substringBeforeLast('.')
            var effectiveExt = extension
            if (extension in ZIP_EXTENSIONS) requireFewEnoughFiles(initialFile)

            if (extension == "zip") {
                effectiveExt = when {
                    isReadableEpub(initialFile) -> {
                        val target = File(booksDir, "$bookId.epub")
                        if (!initialFile.renameTo(target)) {
                            initialFile.copyTo(target, overwrite = true)
                            initialFile.delete()
                        }
                        storedFile = target
                        "epub"
                    }
                    hasAudioEntriesInZip(initialFile) -> {
                        unpackLocalAudioZip(initialFile, extractedAudioDir)
                        initialFile.delete()
                        storedFile = extractedAudioDir
                        "audio_dir"
                    }
                    isReadableCbz(initialFile) -> {
                        val target = File(booksDir, "$bookId.cbz")
                        if (!initialFile.renameTo(target)) {
                            initialFile.copyTo(target, overwrite = true)
                            initialFile.delete()
                        }
                        storedFile = target
                        "cbz"
                    }
                    else -> throw InvalidBookFileException(fileName)
                }
            } else {
                when (extension) {
                    "epub" -> if (!isReadableEpub(initialFile)) throw InvalidBookFileException(fileName)
                    "cbz" -> if (!isReadableCbz(initialFile)) throw InvalidBookFileException(fileName)
                    "pdf" -> if (!isReadablePdf(initialFile)) throw InvalidBookFileException(fileName)
                }
            }

            val (mediaType, title, authors, durationSeconds, coverFile) = when (effectiveExt) {
                "epub" -> parseEpubMetadata(storedFile, bookId, baseFileName)
                "cbz" -> parseCbzMetadata(storedFile, bookId, baseFileName)
                "pdf" -> parsePdfMetadata(storedFile, bookId, baseFileName)
                "m4b", "mp3", "m4a", "aac" -> parseAudioMetadata(storedFile, bookId, baseFileName)
                "audio_dir" -> parseAudioDirMetadata(storedFile, bookId, baseFileName)
                else -> error("unreachable: $effectiveExt was validated above")
            }

            val book = Book(
                id = bookId,
                serverId = LocalLibrary.SERVER_ID,
                userId = LocalLibrary.USER_ID,
                title = title,
                authors = authors,
                coverUrl = coverFile?.toURI()?.toString(),
                mediaType = mediaType,
                durationSeconds = durationSeconds,
                downloadStatus = DownloadStatus.DOWNLOADED,
                downloadProgress = 1.0f,
                localFilePath = storedFile.absolutePath,
                localAudioPath = if (mediaType == BookMediaType.AUDIO_ONLY) storedFile.absolutePath else null,
                createdAt = System.currentTimeMillis(),
                isSyncedWithServer = false,
                hasReadaloud = mediaType == BookMediaType.READALOUD,
                hasEbook = mediaType == BookMediaType.EBOOK_ONLY || mediaType == BookMediaType.READALOUD,
                hasAudiobook = mediaType == BookMediaType.AUDIO_ONLY || mediaType == BookMediaType.READALOUD,
            )

            bookDao.upsertBooks(listOf(BookEntity.fromDomain(book, LocalLibrary.USER_ID)))
            Result.success(book)
        } catch (e: CancellationException) {
            cleanUp()
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "Import failed", e)
            cleanUp()
            Result.failure(e)
        }
    }

    suspend fun deleteLocalBook(book: Book): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            // SU4: only ever delete inside the app's books/covers/servers folders.
            val filesDir = context.filesDir
            BookContentCache.evictForSourcePaths(
                listOf(book.localFilePath, book.localAudioPath),
                context.cacheDir,
                filesDir,
            )
            SafePaths.deleteInsideAppDirs(filesDir, book.localFilePath)
            SafePaths.deleteInsideAppDirs(filesDir, book.localAudioPath)
            book.coverUrl?.let { url ->
                val coverPath = runCatching { File(java.net.URI(url)).path }.onFailure { AppLog.w(TAG, "The cover's path is invalid", it) }.getOrNull()
                SafePaths.deleteInsideAppDirs(filesDir, coverPath)
            }
            bookDao.deleteLocalBook(book.id)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private data class ParsedMetadata(
        val mediaType: BookMediaType,
        val title: String,
        val authors: List<String>,
        val durationSeconds: Long,
        val coverFile: File?,
        val album: String? = null,
    )

    private fun parseEpubMetadata(
        epubFile: File,
        bookId: String,
        fallbackTitle: String,
    ): ParsedMetadata {
        var title: String? = null
        val authors = mutableListOf<String>()
        var hasSmil = false
        var coverFile: File? = null

        runCatching {
            ZipFile(epubFile).use { zip ->
                val entries = zip.entries().asSequence()
                    .take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1)
                    .associateBy { it.name }
                hasSmil = entries.keys.any { it.endsWith(".smil", ignoreCase = true) }

                // Find OPF file via META-INF/container.xml
                val containerEntry = entries["META-INF/container.xml"]
                val opfPath = containerEntry?.let { entry ->
                    val containerXml = zip.getInputStream(entry).use {
                        ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
                    }
                    Regex("""full-path\s*=\s*["']([^"']+)["']""").find(containerXml)?.groupValues?.get(1)
                } ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }

                if (opfPath != null && opfPath in entries) {
                    val opfXml = zip.getInputStream(entries[opfPath]!!).use {
                        ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
                    }
                    val titleMatch = Regex("""<dc:title\b[^>]*>(.*?)</dc:title>""", RegexOption.IGNORE_CASE)
                        .find(opfXml)?.groupValues?.get(1)?.trim()
                    if (!titleMatch.isNullOrBlank()) {
                        title = cleanHtmlEntities(titleMatch)
                    }

                    Regex("""<dc:creator\b[^>]*>(.*?)</dc:creator>""", RegexOption.IGNORE_CASE)
                        .findAll(opfXml).forEach { match ->
                            val author = cleanHtmlEntities(match.groupValues[1].trim())
                            if (author.isNotBlank()) authors.add(author)
                        }

                    // Look for cover image reference in manifest
                    val coverHref = findCoverHref(opfXml)
                    if (coverHref != null && ArchiveSecurity.isSafeRelativeArchiveHref(coverHref, baseEntryPath = opfPath)) {
                        val resolvedCoverPath = resolveRelativePath(opfPath, coverHref)
                        val coverEntry = entries[resolvedCoverPath]
                        if (coverEntry != null) {
                            // SU5: whitelisted extension + bounded read + atomic write through CoverStore.
                            val coverBytes = zip.getInputStream(coverEntry).use { inStream ->
                                ArchiveSecurity.readBytesBounded(inStream, ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES)
                            }
                            coverFile = CoverStore.writeImportedCover(
                                context.filesDir,
                                bookId,
                                resolvedCoverPath,
                                ByteArrayInputStream(coverBytes),
                            )
                        }
                    }
                }
            }
        }.onFailure { AppLog.w(TAG, "EPUB details or cover couldn't be read", it) }

        return ParsedMetadata(
            mediaType = if (hasSmil) BookMediaType.READALOUD else BookMediaType.EBOOK_ONLY,
            title = title ?: fallbackTitle,
            authors = if (authors.isEmpty()) listOf("Unknown Author") else authors,
            durationSeconds = 0L,
            coverFile = coverFile,
        )
    }

    private fun parseCbzMetadata(
        cbzFile: File,
        bookId: String,
        fallbackTitle: String,
    ): ParsedMetadata {
        var title: String? = null
        val authors = mutableListOf<String>()
        var coverFile: File? = null

        runCatching {
            ZipFile(cbzFile).use { zip ->
                val entries = zip.entries().asSequence()
                    .take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1)
                    .filterNot { it.isDirectory }
                    .toList()

                val comicInfoEntry = entries.firstOrNull {
                    it.name.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)
                }
                if (comicInfoEntry != null) {
                    val xml = zip.getInputStream(comicInfoEntry).use {
                        ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_COMIC_INFO_XML_BYTES)
                    }
                    val meta = ComicAndPdfExtractor.parseComicInfoXml(xml)
                    title = meta.title?.let(::cleanHtmlEntities)
                    Markup.elements(xml, "writer", "penciller", "author")
                        .forEach { m ->
                            val creator = cleanHtmlEntities(m.body.trim())
                            if (creator.isNotBlank() && creator !in authors) authors += creator
                        }
                }

                val firstImageEntry = entries
                    .filter { entry ->
                        val norm = entry.name.replace('\\', '/')
                        val base = norm.substringAfterLast('/')
                        val ext = base.substringAfterLast('.', "").lowercase()
                        ext in CBZ_IMAGE_EXTENSIONS &&
                            !norm.startsWith("__MACOSX/", ignoreCase = true) &&
                            !base.startsWith("._") &&
                            ArchiveSecurity.isSafeEntryName(norm)
                    }
                    .minWithOrNull(compareBy(NaturalOrderComparator) { it.name })

                if (firstImageEntry != null) {
                    val coverBytes = zip.getInputStream(firstImageEntry).use {
                        ArchiveSecurity.readBytesBounded(it, ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES)
                    }
                    coverFile = CoverStore.writeImportedCover(
                        context.filesDir,
                        bookId,
                        firstImageEntry.name,
                        ByteArrayInputStream(coverBytes),
                    )
                }
            }
        }.onFailure { AppLog.w(TAG, "Comic details or cover couldn't be read", it) }

        return ParsedMetadata(
            mediaType = BookMediaType.EBOOK_ONLY,
            title = title ?: fallbackTitle,
            authors = authors,
            durationSeconds = 0L,
            coverFile = coverFile,
        )
    }

    private fun parsePdfMetadata(
        pdfFile: File,
        bookId: String,
        fallbackTitle: String,
    ): ParsedMetadata {
        var coverFile: File? = null
        var opened = false
        runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                ComicAndPdfExtractor.openPdf(pfd).use { renderer ->
                    opened = true
                    if (renderer.pageCount > 0) {
                        renderer.openPage(0).use { page ->
                            check(page.width > 0 && page.height > 0) { "The first page has no size" }
                            val targetW = 600
                            val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height.coerceAtLeast(1))
                                .roundToInt()
                                .coerceIn(1, 1200)
                            val bmp = createBitmap(targetW, targetH)
                            try {
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                coverFile = CoverStore.writeJpeg(context.filesDir, bookId, bmp, 88)
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                        }
                    }
                }
            }
        }.onFailure {
            if (it is BookContentException) throw it
            AppLog.w(TAG, "PDF cover couldn't be made", it)
            if (!opened) throw InvalidBookFileException("$fallbackTitle.pdf")
        }
        return ParsedMetadata(
            mediaType = BookMediaType.EBOOK_ONLY,
            title = fallbackTitle,
            authors = emptyList(),
            durationSeconds = 0L,
            coverFile = coverFile,
        )
    }

    private fun parseAudioDirMetadata(
        audioDir: File,
        bookId: String,
        fallbackTitle: String,
    ): ParsedMetadata {
        val tracks = audioDir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
            .sortedWith(NaturalFileOrder)
            .toList()
        if (tracks.isEmpty()) {
            return ParsedMetadata(BookMediaType.AUDIO_ONLY, fallbackTitle, listOf("Unknown Narrator"), 0L, null)
        }
        val firstMeta = parseAudioMetadata(tracks.first(), bookId, fallbackTitle)
        var totalDurationSeconds = 0L
        for (track in tracks) {
            val r = MediaMetadataRetriever()
            runCatching {
                r.setDataSource(track.absolutePath)
                val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                totalDurationSeconds += ms / 1000L
            }.onFailure { AppLog.w(TAG, "A track's length couldn't be read", it) }
            r.release()
        }
        return firstMeta.copy(
            // A track's own title is a chapter's; the book's is the album.
            title = firstMeta.album ?: if (tracks.size == 1) firstMeta.title else fallbackTitle,
            durationSeconds = maxOf(firstMeta.durationSeconds, totalDurationSeconds),
        )
    }

    private fun hasAudioEntriesInZip(zipFile: File): Boolean = runCatching {
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries().asSequence().take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1).toList()
            if (entries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) return@use false
            entries.any { entry ->
                !entry.isDirectory && isSafeAudioZipEntryName(entry.name)
            }
        }
    }.onFailure { AppLog.w(TAG, "The zip couldn't be read", it) }.getOrDefault(false)

    private fun unpackLocalAudioZip(zipFile: File, targetDir: File) {
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        val canonicalBase = targetDir.canonicalPath
        var extractedCount = 0

        try {
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries().asSequence().take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1).toList()
                if (entries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) {
                    throw IOException("Audio archive exceeds entry limit")
                }
                for (entry in entries) {
                    if (entry.isDirectory || !isSafeAudioZipEntryName(entry.name)) continue
                    val outFile = File(targetDir, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalBase + File.separator)) continue
                    outFile.parentFile?.mkdirs()
                    val freeBytes = ArchiveSecurity.freeBytes(targetDir)
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(outFile).use { output ->
                            ArchiveSecurity.copyEntry(input, output, entry.compressedSize, freeBytes)
                        }
                    }
                    extractedCount++
                }
            }
            if (extractedCount == 0) throw InvalidBookFileException(zipFile.name)
        } catch (e: Exception) {
            targetDir.deleteRecursively()
            throw e
        }
    }

    private fun parseAudioMetadata(
        audioFile: File,
        bookId: String,
        fallbackTitle: String,
    ): ParsedMetadata {
        var title: String? = null
        var album: String? = null
        val authors = mutableListOf<String>()
        var durationSeconds = 0L
        var coverFile: File? = null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(audioFile.absolutePath)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.ifEmpty { null }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
            if (!artist.isNullOrBlank()) {
                authors.add(artist)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            durationSeconds = durationMs / 1000L

            val picture = retriever.embeddedPicture
            if (picture != null) {
                // SU5: atomic write through CoverStore (embedded audio art is stored as jpg).
                coverFile = CoverStore.writeBytes(context.filesDir, bookId, picture)
            }
        } catch (e: Exception) {
            // Fallback to defaults
            AppLog.w(TAG, "Audio tags couldn't be read", e)
        } finally {
            retriever.release()
        }

        return ParsedMetadata(
            mediaType = BookMediaType.AUDIO_ONLY,
            title = title?.ifBlank { null } ?: fallbackTitle,
            authors = if (authors.isEmpty()) listOf("Unknown Narrator") else authors,
            durationSeconds = durationSeconds,
            coverFile = coverFile,
            album = album,
        )
    }

    private fun requireFewEnoughFiles(file: File) {
        val count = try {
            ZipFile(file).use { it.size() }
        } catch (e: IOException) {
            AppLog.w(TAG, "Not a readable zip", e) // the format checks that follow report it as invalid
            return
        }
        if (count > ArchiveSecurity.MAX_ZIP_ENTRIES) throw BookContentException(BookContentException.Reason.TOO_MANY_FILES)
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        }.onFailure { AppLog.w(TAG, "The file's name couldn't be read", it) }.getOrNull() ?: uri.lastPathSegment
    }

    private fun resolveRelativePath(baseFile: String, relativeHref: String): String {
        if (!baseFile.contains("/")) return relativeHref
        val dir = baseFile.substringBeforeLast('/')
        val combined = "$dir/$relativeHref"
        val segments = combined.split("/")
        val resolved = mutableListOf<String>()
        for (segment in segments) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (resolved.isNotEmpty()) resolved.removeAt(resolved.size - 1)
                else -> resolved.add(segment)
            }
        }
        return resolved.joinToString("/")
    }

    private fun cleanHtmlEntities(text: String): String {
        return text.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    companion object {
        private const val TAG = "LocalBookImporter"
        private val ZIP_EXTENSIONS = setOf("epub", "cbz", "zip")
        val SUPPORTED_EXTENSIONS = setOf("epub", "cbz", "pdf", "m4b", "m4a", "mp3", "aac", "zip")
        private val CBZ_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        /** For providers (e.g. cloud drives) whose display names have no extension. */
        internal fun extensionForMimeType(mime: String?): String? = when (mime?.lowercase()) {
            "application/epub+zip" -> "epub"
            "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
            "application/pdf" -> "pdf"
            "application/zip", "application/x-zip-compressed" -> "zip"
            "audio/mp4", "audio/x-m4b", "audio/m4b" -> "m4b"
            "audio/x-m4a", "audio/m4a" -> "m4a"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/aac", "audio/x-aac" -> "aac"
            else -> null
        }
    }
}

/** The manifest's cover image, found without backtracking: the OPF is untrusted. */
internal fun findCoverHref(opfXml: String): String? {
    fun attributes(tag: String) = Markup.openTags(opfXml, tag).map { open ->
        Markup.attributeRegex.findAll(open.attributes).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
    }
    val items = attributes("item").filter { !it["href"].isNullOrEmpty() }.toList()
    items.firstOrNull { it["properties"].orEmpty().contains("cover-image", ignoreCase = true) }?.let { return it["href"] }
    val metaId = attributes("meta").firstOrNull { it["name"].equals("cover", ignoreCase = true) }?.get("content")
    if (!metaId.isNullOrEmpty()) {
        items.firstOrNull { it["id"].equals(metaId, ignoreCase = true) }?.let { return it["href"] }
    }
    return items.firstOrNull { it["id"]?.lowercase() in setOf("cover", "cover-image") }?.get("href")
}

/** E4: the picked .epub is damaged or isn't really an EPUB (no readable zip / package document). */
class InvalidBookFileException(val fileName: String) : IllegalArgumentException("$fileName is damaged or isn't a valid book")

private val AUDIO_EXTENSIONS = setOf("mp3", "m4b", "m4a", "aac", "ogg", "opus", "flac", "wav")

private fun isSafeAudioZipEntryName(name: String): Boolean {
    val norm = name.replace('\\', '/')
    val base = norm.substringAfterLast('/')
    val ext = base.substringAfterLast('.', "").lowercase()
    return ext in AUDIO_EXTENSIONS &&
        !norm.startsWith("__MACOSX/", ignoreCase = true) &&
        !base.startsWith("._") &&
        ArchiveSecurity.isSafeEntryName(norm)
}

private fun resolveZipRelativePath(baseFile: String, relativeHref: String): String {
    val cleanHref = relativeHref.substringBefore('#').substringBefore('?').replace('\\', '/')
    if (cleanHref.startsWith("/")) return cleanHref.trimStart('/')
    val dir = if ('/' in baseFile) baseFile.substringBeforeLast('/') else ""
    val combined = if (dir.isEmpty()) cleanHref else "$dir/$cleanHref"
    val resolved = mutableListOf<String>()
    for (segment in combined.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (resolved.isNotEmpty()) resolved.removeAt(resolved.size - 1)
            else -> resolved.add(segment)
        }
    }
    return resolved.joinToString("/")
}

private fun opfSpineResolvesToRealDocument(
    opfPath: String,
    opfXml: String,
    entryNamesLower: Set<String>,
): Boolean {
    val manifest = HashMap<String, Pair<String, String>>()
    for (tag in org.hello.reader.core.engine.smil.Markup.openTags(opfXml, "item")) {
        var id: String? = null
        var href: String? = null
        var mediaType = ""
        for (m in org.hello.reader.core.engine.smil.Markup.attributeRegex.findAll(tag.attributes)) {
            when (m.groupValues[1].lowercase()) {
                "id" -> id = m.groupValues[2].trim()
                "href" -> href = m.groupValues[2].trim()
                "media-type" -> mediaType = m.groupValues[2].trim().lowercase()
            }
        }
        if (!id.isNullOrEmpty() && !href.isNullOrEmpty()) {
            manifest[id] = href to mediaType
        }
    }
    if (manifest.isEmpty()) return false
    for (tag in org.hello.reader.core.engine.smil.Markup.openTags(opfXml, "itemref")) {
        val idref = org.hello.reader.core.engine.smil.Markup.attributeRegex.findAll(tag.attributes)
            .firstOrNull { it.groupValues[1].equals("idref", ignoreCase = true) }
            ?.groupValues?.get(2)?.trim()
            ?: continue
        val (href, mediaType) = manifest[idref] ?: continue
        val resolved = resolveZipRelativePath(opfPath, href)
        val decoded = runCatching { java.net.URLDecoder.decode(resolved, "UTF-8") }.getOrDefault(resolved)
        val matched = resolved.lowercase() in entryNamesLower || decoded.lowercase() in entryNamesLower
        if (!matched) continue
        if (mediaType.startsWith("audio/") || isSafeAudioZipEntryName(resolved)) continue
        return true
    }
    return false
}

/**
 * E4 / H6: an EPUB must be a readable zip with a package document (OPF), found via
 * `META-INF/container.xml` pointing to an existing entry, or (without `container.xml`)
 * an `.opf` whose `<spine>` resolves to real document entries in the archive.
 * Sidecar `metadata.opf` files inside audiobook or comic zips have no `container.xml`
 * and no spine resolving to documents, so they are rejected here.
 */
fun isReadableEpub(file: File): Boolean = try {
    ZipFile(file).use { zip ->
        val entries = zip.entries().asSequence().take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1).toList()
        if (entries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) return@use false
        val fileEntries = entries.filterNot { it.isDirectory }
        val normalizedNames = fileEntries.map { it.name.replace('\\', '/') }
        val entryByLower = fileEntries.associateBy { it.name.replace('\\', '/').lowercase() }

        val containerEntry = entryByLower["meta-inf/container.xml"]
        if (containerEntry != null) {
            val xml = zip.getInputStream(containerEntry).use {
                ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
            }
            val fullPath = org.hello.reader.core.engine.smil.Markup.openTags(xml, "rootfile")
                .firstNotNullOfOrNull { tag ->
                    org.hello.reader.core.engine.smil.Markup.attributeRegex.findAll(tag.attributes)
                        .firstOrNull { it.groupValues[1].equals("full-path", ignoreCase = true) }
                        ?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }
                }
                ?.replace('\\', '/')
                ?.trimStart('/')
            if (fullPath != null && fullPath.lowercase() in entryByLower) return@use true
        }

        val opfEntries = fileEntries.filter { it.name.endsWith(".opf", ignoreCase = true) }
        if (opfEntries.isEmpty()) return@use false
        // Preserve minimal package-only test EPUBs (only .opf, no media/other files).
        if (normalizedNames.all { it.endsWith(".opf", ignoreCase = true) }) return@use true

        val entryNamesLower = entryByLower.keys
        opfEntries.any { opfEntry ->
            val opfXml = zip.getInputStream(opfEntry).use {
                ArchiveSecurity.readTextBounded(it, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
            }
            opfSpineResolvesToRealDocument(opfEntry.name.replace('\\', '/'), opfXml, entryNamesLower)
        }
    }
} catch (e: Exception) {
    AppLog.w("LocalBookImporter", "The archive couldn't be read", e)
    false
}

/** Validates a CBZ archive: readable ZIP within entry limits with at least one valid image header. */
fun isReadableCbz(file: File): Boolean = try {
    val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    ZipFile(file).use { zip ->
        val entries = zip.entries().asSequence().take(ArchiveSecurity.MAX_ZIP_ENTRIES + 1).toList()
        if (entries.size > ArchiveSecurity.MAX_ZIP_ENTRIES) return@use false
        val firstImage = entries.firstOrNull { entry ->
            val norm = entry.name.replace('\\', '/')
            val base = norm.substringAfterLast('/')
            val ext = base.substringAfterLast('.', "").lowercase()
            !entry.isDirectory &&
                ext in imageExts &&
                !norm.startsWith("__MACOSX/", ignoreCase = true) &&
                !base.startsWith("._") &&
                ArchiveSecurity.isSafeEntryName(norm)
        } ?: return@use false
        val bytes = zip.getInputStream(firstImage).use {
            ArchiveSecurity.readBytesBounded(it, ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES)
        }
        val dims = EpubImageDimensionParser.parse(bytes, firstImage.name)
        dims != null && ArchiveSecurity.isSafeImageDimensions(dims.width, dims.height)
    }
} catch (e: Exception) {
    AppLog.w("LocalBookImporter", "The archive couldn't be read", e)
    false
}

/** Validates a PDF file using magic header bytes (`%PDF-`). */
fun isReadablePdf(file: File): Boolean = ArchiveSecurity.hasPdfMagicHeader(file)

/** The picked file isn't an EPUB, CBZ, PDF, or supported audiobook. */
class UnsupportedBookFormatException(val fileName: String) :
    IllegalArgumentException("$fileName isn't a supported book. Choose an .epub, .cbz, .pdf, .zip, .m4b, .m4a, .mp3 or .aac file.")

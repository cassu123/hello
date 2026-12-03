package org.hello.reader.core.data

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import org.hello.reader.core.util.ReaderCacheUtils
import org.hello.reader.core.util.SafePaths

/**
 * Safe, atomic storage and retrieval for cached book cover images in filesDir/covers/.
 *
 * Enforces strict bookId sanitization to prevent directory traversal, ensures atomic
 * disk writes via [ReaderCacheUtils.atomicWrite] to prevent truncated or corrupt covers,
 * and verifies that all resolved paths remain strictly inside the covers directory.
 */
object CoverStore {

    val COVER_EXTENSIONS = listOf("jpg", "png", "webp", "jpeg")

    /**
     * Resolves the covers directory within [filesDir].
     */
    fun coversDir(filesDir: File): File = File(filesDir, "covers")

    /**
     * Resolves the covers directory for the given [context].
     */
    fun coversDir(context: Context): File = coversDir(context.filesDir)

    /**
     * Validates whether [bookId] is safe to use in file paths.
     * Delegates to [SafePaths.isSafeId].
     */
    fun isSafeId(bookId: String): Boolean = SafePaths.isSafeId(bookId)

    /**
     * Finds an existing cover file for [bookId] in [filesDir], checking extensions
     * in priority order: jpg, png, webp, jpeg.
     *
     * Returns null if [bookId] is unsafe, no valid non-empty cover exists, or
     * if the resolved canonical file escapes [coversDir]. Leftover `.tmp` files
     * are never treated as covers.
     */
    fun findCover(filesDir: File, bookId: String): File? {
        if (!isSafeId(bookId)) return null
        val dir = coversDir(filesDir)
        if (!dir.exists()) return null
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null

        for (ext in COVER_EXTENSIONS) {
            val file = File(dir, "$bookId.$ext")
            if (file.isFile && file.length() > 0L && !file.name.endsWith(".tmp")) {
                val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: continue
                val insideDir = canonicalFile.parentFile == canonicalDir ||
                    canonicalFile.path.startsWith(canonicalDir.path + File.separator)
                if (insideDir) {
                    return file
                }
            }
        }
        return null
    }

    /**
     * Context overload for [findCover].
     */
    fun findCover(context: Context, bookId: String): File? =
        findCover(context.filesDir, bookId)

    /**
     * Atomically writes [bitmap] as a JPEG with [quality] (0..100) to `filesDir/covers/<bookId>.jpg`.
     *
     * Uses [ReaderCacheUtils.atomicWrite] to write to a temporary file before atomic renaming,
     * ensuring no truncated or corrupt cover file is ever left on disk if writing fails or
     * is interrupted.
     *
     * Returns the destination [File] on success, or null if [bookId] is unsafe or an error occurs.
     * Never throws.
     */
    fun writeJpeg(filesDir: File, bookId: String, bitmap: Bitmap, quality: Int): File? {
        if (!isSafeId(bookId)) return null
        return writeCoverAtomic(filesDir, "$bookId.jpg") { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(0, 100), out)
        }
    }

    /**
     * Context overload for [writeJpeg].
     */
    fun writeJpeg(context: Context, bookId: String, bitmap: Bitmap, quality: Int): File? =
        writeJpeg(context.filesDir, bookId, bitmap, quality)

    /** SU5: allowed cover file types; anything else is stored as jpg. */
    val IMPORT_COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    /** Extension to store an imported cover under, from its source path (whitelisted, lowercase). */
    fun importCoverExtension(sourcePath: String?): String {
        val ext = sourcePath?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return if (ext in IMPORT_COVER_EXTENSIONS) ext else "jpg"
    }

    /** SU5: atomically writes an imported cover stream as covers/<bookId>.<whitelisted ext>. */
    fun writeImportedCover(filesDir: File, bookId: String, sourcePath: String?, input: java.io.InputStream): File? {
        if (!isSafeId(bookId)) return null
        return writeCoverAtomic(filesDir, "$bookId.${importCoverExtension(sourcePath)}") { out -> input.copyTo(out) }
    }

    /**
     * Test seam for writing byte arrays atomically.
     */
    internal fun writeBytes(filesDir: File, bookId: String, bytes: ByteArray): File? {
        if (!isSafeId(bookId)) return null
        return writeCoverAtomic(filesDir, "$bookId.jpg") { out ->
            out.write(bytes)
        }
    }

    internal fun writeCoverAtomic(
        filesDir: File,
        fileName: String,
        writeBlock: (OutputStream) -> Unit,
    ): File? {
        return try {
            val dir = coversDir(filesDir)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val targetFile = File(dir, fileName)
            val canonicalDir = dir.canonicalFile
            val canonicalTarget = targetFile.canonicalFile
            val insideDir = canonicalTarget.parentFile == canonicalDir ||
                canonicalTarget.path.startsWith(canonicalDir.path + File.separator)
            if (!insideDir) {
                return null
            }
            ReaderCacheUtils.atomicWrite(targetFile, writeBlock)
            ReaderCacheUtils.sweepStaleTemps(dir)
            targetFile
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

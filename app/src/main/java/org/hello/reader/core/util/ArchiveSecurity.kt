package org.hello.reader.core.util

import android.annotation.SuppressLint
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The device is out of space. The message is what `ErrorMapper` recognizes as DiskFull. */
class InsufficientSpaceException : IOException("ENOSPC: no space left on device")

/**
 * Security bounds and validators for untrusted archive / document inputs (`.epub`, `.cbz`,
 * `.zip`, `.pdf`, and embedded images). Defends against zip bombs with spoofed header sizes,
 * directory traversal, dangerous external URI schemes, and decompression pixel floods.
 */
object ArchiveSecurity {

    const val MAX_ZIP_ENTRIES = 100_000
    const val MAX_SINGLE_IMAGE_BYTES = 32L * 1024L * 1024L
    const val MAX_XML_ENTRY_BYTES = 32L * 1024L * 1024L

    // Size alone never rejects a book: long audiobooks and omnibus comics are big. What gives a zip
    // bomb away is expanding far beyond its compressed size; the other limit is the free space.
    private const val ENTRY_EXPANSION_RATIO = 100L
    private const val ENTRY_EXPANSION_ALLOWANCE = 256L * 1024L * 1024L
    private const val IMAGES_EXPANSION_RATIO = 20L
    private const val IMAGES_EXPANSION_ALLOWANCE = 1024L * 1024L * 1024L
    private const val FREE_SPACE_RESERVE = 50L * 1024L * 1024L
    const val MAX_COMIC_INFO_XML_BYTES = 256L * 1024L
    const val MAX_IMAGE_DIMENSION_PX = 16_384
    const val MAX_IMAGE_TOTAL_PIXELS = 36_000_000L
    const val MAX_PDF_PAGES = 2_000

    private val SCHEME_PREFIX_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")
    private val DANGEROUS_SCHEMES = setOf(
        "http:", "https:", "file:", "content:", "javascript:",
        "data:", "ftp:", "jar:", "vbscript:",
    )

    /**
     * Copies at most [maxBytes] decompressed bytes from [input] to [output], throwing
     * [IOException] immediately if the stream exceeds [maxBytes]. Defeats zip bombs whose
     * declared `ZipEntry.size` is forged or `-1`.
     */
    fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        require(maxBytes >= 0L) { "maxBytes must be non-negative" }
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (total + read > maxBytes) {
                throw IOException("Archive entry exceeds maximum allowed size ($maxBytes bytes)")
            }
            output.write(buffer, 0, read)
            total += read
        }
        return total
    }

    /**
     * Copies one archive entry, however large. Fails if it expands like a bomb or if writing it
     * would fill the disk ([InsufficientSpaceException]).
     */
    fun copyEntry(input: InputStream, output: OutputStream, compressedBytes: Long, freeBytes: Long): Long {
        val spaceLimit = (freeBytes - FREE_SPACE_RESERVE).coerceAtLeast(0L)
        val expansionLimit = if (compressedBytes < 0L) {
            Long.MAX_VALUE
        } else {
            maxOf(ENTRY_EXPANSION_ALLOWANCE, compressedBytes * ENTRY_EXPANSION_RATIO)
        }
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) return total
            if (total + read > expansionLimit) throw IOException("Archive entry is corrupt: it expands too far")
            if (total + read > spaceLimit) throw InsufficientSpaceException()
            output.write(buffer, 0, read)
            total += read
        }
    }

    /** How much all the images taken from an archive of [archiveBytes] may add up to. */
    fun maxExtractedImageBytes(archiveBytes: Long): Long =
        maxOf(IMAGES_EXPANSION_ALLOWANCE, archiveBytes * IMAGES_EXPANSION_RATIO)

    /**
     * Space free to write in [dir]. StorageManager's allocatable bytes would also count other apps'
     * purgeable caches, but that needs an explicit allocation call; this is the conservative figure.
     */
    @SuppressLint("UsableSpace")
    fun freeBytes(dir: File): Long = dir.usableSpace

    fun requireSpace(dir: File, bytes: Long) {
        if (freeBytes(dir) < bytes + FREE_SPACE_RESERVE) throw InsufficientSpaceException()
    }

    /**
     * Whether [name] may be used as an entry of an archive. These are file names, not links, so
     * `%`, `#`, `?` and `:` are ordinary characters. Callers writing to disk also check canonical
     * containment.
     */
    fun isSafeEntryName(name: String): Boolean {
        if (name.isBlank() || name.any { it.code < 0x20 || it.code == 0x7F }) return false
        val path = name.replace('\\', '/')
        return !path.startsWith("/") && path.split('/').none { it == ".." }
    }

    /** Reads at most [maxBytes] from [input], throwing [IOException] if exceeded. */
    fun readBytesBounded(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream(minOf(maxBytes, 65_536L).toInt().coerceAtLeast(256))
        copyBounded(input, out, maxBytes)
        return out.toByteArray()
    }

    /** Reads UTF-8 text bounded by [maxBytes] from [input], throwing [IOException] if exceeded. */
    fun readTextBounded(input: InputStream, maxBytes: Long = MAX_XML_ENTRY_BYTES): String =
        String(readBytesBounded(input, maxBytes), Charsets.UTF_8)

    /**
     * Returns true iff [href] is a safe, relative archive reference that stays inside the archive
     * root relative to [baseEntryPath], contains no control/NUL characters, and uses no external
     * or executable URI scheme (`http:`, `https:`, `file:`, `content:`, `javascript:`, `data:`, etc.).
     */
    fun isSafeRelativeArchiveHref(href: String, baseEntryPath: String = ""): Boolean {
        if (href.isBlank()) return false
        val trimmed = href.trim()

        // Reject control characters / NUL bytes before and after percent-decoding
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return false
        val decodedOnce = decodePercentLenient(trimmed)
        val decodedTwice = decodePercentLenient(decodedOnce)
        for (candidate in listOf(trimmed, decodedOnce, decodedTwice)) {
            if (candidate.any { it.code < 0x20 || it.code == 0x7F }) return false
            val lower = candidate.trimStart().lowercase()
            if (lower.startsWith("//") || lower.startsWith("\\\\")) return false
            if (DANGEROUS_SCHEMES.any { lower.startsWith(it) }) return false
            val pathBeforeSlash = lower.substringBefore('/').substringBefore('\\')
            if (SCHEME_PREFIX_REGEX.containsMatchIn(pathBeforeSlash)) return false
        }

        // Split before decoding: an escaped %23 is a '#' in the file name, not a fragment.
        val pathPart = decodePercentLenient(trimmed.substringBefore('#').substringBefore('?')).trim().replace('\\', '/')
        if (pathPart.isEmpty()) return false

        // Compute directory depth from baseEntryPath; absolute leading '/' starts at depth 0
        var depth = if (pathPart.startsWith("/")) {
            0
        } else {
            val baseDir = baseEntryPath.trim().replace('\\', '/').substringBeforeLast('/', "")
            if (baseDir.isEmpty()) {
                0
            } else {
                baseDir.split('/').count { it.isNotEmpty() && it != "." }
            }
        }

        for (seg in pathPart.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    depth--
                    if (depth < 0) return false
                }
                else -> depth++
            }
        }
        return true
    }

    /** Validates image dimensions against per-axis limits and total pixel budget (36 MP). */
    fun isSafeImageDimensions(width: Int, height: Int): Boolean {
        if (width !in 1..MAX_IMAGE_DIMENSION_PX || height !in 1..MAX_IMAGE_DIMENSION_PX) {
            return false
        }
        val pixels = width.toLong() * height.toLong()
        return pixels in 1L..MAX_IMAGE_TOTAL_PIXELS
    }

    /** Verifies that [file] starts with a `%PDF-` header within its first 1024 bytes. */
    fun hasPdfMagicHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 5L) return false
        return runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(1024)
                val read = input.read(buf)
                if (read < 5) return@use false
                val prefix = String(buf, 0, read, Charsets.US_ASCII)
                prefix.contains("%PDF-")
            }
        }.onFailure { AppLog.w("ArchiveSecurity", "The PDF header couldn't be read", it) }.getOrDefault(false)
    }

    /** Decodes `%XX`; a stray `%` ("50%.png") and a `+` stay as they are. */
    private fun decodePercentLenient(input: String): String {
        if ('%' !in input) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == '%' && i + 2 < input.length) {
                val high = Character.digit(input[i + 1], 16)
                val low = Character.digit(input[i + 2], 16)
                if (high >= 0 && low >= 0) {
                    out.write(high * 16 + low)
                    i += 3
                    continue
                }
            }
            val next = input.indexOf('%', i + 1).let { if (it < 0) input.length else it }
            out.write(input.substring(i, next).toByteArray(Charsets.UTF_8))
            i = next
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

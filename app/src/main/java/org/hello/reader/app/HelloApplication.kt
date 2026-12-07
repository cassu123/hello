package org.hello.reader.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.Decoder
import coil.decode.SvgDecoder
import coil.fetch.SourceResult
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import coil.request.Options
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.hello.reader.BuildConfig
import org.hello.reader.core.engine.smil.ComicAndPdfExtractor
import org.hello.reader.core.engine.smil.EpubImageDimensionParser
import org.hello.reader.core.util.AppLog
import org.hello.reader.core.util.ArchiveSecurity
import org.hello.reader.core.util.CrashLog
import org.hello.reader.feature.widget.ContinueReadingWidgetUpdater
import org.hello.reader.feature.widget.DownloadedBooksWidgetUpdater

class HelloApplication : Application(), ImageLoaderFactory {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(filesDir, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        // SU11: a restored library copy (opt-in backup) is moved into place before Room opens.
        org.hello.reader.core.backup.LibraryBackup.applyRestoredCopy(
            filesDir,
            getDatabasePath(org.hello.reader.core.database.HelloDatabase.DATABASE_NAME),
        )
        ContinueReadingWidgetUpdater.initialize(
            context = this,
            scope = container.applicationScope,
            vaultProvider = { container.vault },
            playbackSessionProvider = { container.playbackSession },
            skipLengthsProvider = { container.readerPreferencesRepository.playbackSkipLengths },
        )
        container.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            container.localRouteMonitor.start() // SU9 (touches the vault: off the main thread)
        }
        DownloadedBooksWidgetUpdater.initialize(
            context = this,
            scope = container.applicationScope,
            vaultProvider = { container.vault },
            bookRepositoryProvider = { container.bookRepository },
        )
    }

    /**
     * Covers are served by the user's Storyteller server and require its Bearer
     * token, so Coil shares the app's OkHttpClient (and its ServerAuthInterceptor).
     * The interceptor only attaches the token for URLs within the active server's scope.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { container.okHttpClient }
        .components {
            add(LazyPdfPageInterceptor())
            add(StorytellerCoverFallbackInterceptor())
            add(SafeSvgDecoderFactory())
        }
        .crossfade(true)
        .build()
}

private const val PARAM_COVER_FALLBACK = "hello_cover_fallback"

private val STORYTELLER_COVER_URL_REGEX =
    Regex("""^(https?://.+?/api(?:/v2)?/books/[^/?#]+/cover)(?:\?([^#]*))?$""", RegexOption.IGNORE_CASE)

/**
 * The other Storyteller cover to try when a cover request gets HTTP 404, or null when [url] is not a
 * Storyteller cover URL.
 *
 * Storyteller's cover route returns the ebook or readaloud cover by default and the audiobook cover
 * with the `audio` search param, and 404s when the book has no cover of the asked kind. A book whose
 * only cover came with its audiobook therefore needs `?audio`. The fallback stays on the same origin
 * and path, so [org.hello.reader.core.network.ServerAuthInterceptor] scopes auth exactly as before.
 */
internal fun storytellerCoverFallback(url: String): String? {
    val match = STORYTELLER_COVER_URL_REGEX.matchEntire(url.trim()) ?: return null
    val path = match.groupValues[1]
    val params = match.groupValues[2].split('&').filter { it.isNotEmpty() }
    val isAudio: (String) -> Boolean = { it == "audio" || it.startsWith("audio=") }
    val toggled = if (params.any(isAudio)) params.filterNot(isAudio) else params + "audio"
    return if (toggled.isEmpty()) path else "$path?${toggled.joinToString("&")}"
}

/** Retries a Storyteller cover that 404s with the other cover kind (see [storytellerCoverFallback]). */
internal class StorytellerCoverFallbackInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val initial = chain.proceed(chain.request)
        if (initial !is ErrorResult) return initial
        if (chain.request.parameters.value<Boolean>(PARAM_COVER_FALLBACK) == true) return initial
        val httpError = initial.throwable as? coil.network.HttpException
        if (httpError?.response?.code != 404) return initial
        val url = chain.request.data as? String ?: return initial
        val fallback = storytellerCoverFallback(url) ?: return initial
        val retry = chain.proceed(
            chain.request.newBuilder()
                .data(fallback)
                .setParameter(PARAM_COVER_FALLBACK, true, memoryCacheKey = null)
                .build(),
        )
        return if (retry is ErrorResult) initial else retry
    }
}

/** Materializes lazy PDF page images on demand before Coil opens them from disk. */
private class LazyPdfPageInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val file = chain.request.data as? File
        if (file != null && !file.isFile && file.name.startsWith("pdf_page_") && file.name.endsWith(".png")) {
            try {
                runInterruptible(Dispatchers.IO) {
                    ComicAndPdfExtractor.renderPdfPageOrThrow(file)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLog.w("LazyPdfPageInterceptor", "Failed lazy render for ${file.name}", e)
                return ErrorResult(drawable = null, request = chain.request, throwable = e)
            }
        }
        return chain.proceed(chain.request)
    }
}

private val SVG_DANGEROUS_SCHEMES = listOf(
    "http:", "https:", "file:", "content:", "javascript:",
    "data:", "ftp:", "jar:", "vbscript:",
)
private val DANGEROUS_SVG_TAGS = setOf("script", "iframe", "embed", "object", "applet", "base")

private val ALLOWED_RASTER_DATA_HEADERS = setOf(
    "data:image/png;base64",
    "data:image/jpeg;base64",
    "data:image/jpg;base64",
    "data:image/gif;base64",
    "data:image/webp;base64",
)

internal fun isSafeSvgBytes(rawBytes: ByteArray): Boolean {
    val text = decodeSvgText(rawBytes) ?: return false
    return isSafeSvgMarkup(text)
}

/**
 * Validates that an SVG document contains no dangerous DTD/ENTITY/script tags or external resource
 * URLs in linear time.
 *
 * Limit: legacy Illustrator SVGs that declare custom namespaces via internal DTD `<!ENTITY>`
 * substitutions stay blocked.
 */
internal fun isSafeSvgMarkup(svg: String): Boolean {
    if ('\u0000' in svg) return false
    return hasOnlySafeSvgMarkup(svg) && hasOnlySafeCssReferences(svg)
}

private fun decodeSvgText(rawBytes: ByteArray): String? {
    if (rawBytes.isEmpty()) return null
    val bytes = if (rawBytes.size >= 2 && rawBytes[0] == 0x1F.toByte() && rawBytes[1] == 0x8B.toByte()) {
        runCatching {
            GZIPInputStream(rawBytes.inputStream()).use { gz ->
                ArchiveSecurity.readBytesBounded(gz, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
            }
        }.getOrNull() ?: return null
    } else {
        rawBytes
    }
    if (bytes.isEmpty()) return null
    val text = when {
        bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0xFE.toByte() && bytes[3] == 0xFF.toByte() ->
            decodeCharsetOrNull(bytes, 4, "UTF-32BE")
        bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x00.toByte() ->
            decodeCharsetOrNull(bytes, 4, "UTF-32LE")
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte() ->
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x3C.toByte() ->
            decodeCharsetOrNull(bytes, 0, "UTF-32BE")
        bytes.size >= 4 && bytes[0] == 0x3C.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x00.toByte() ->
            decodeCharsetOrNull(bytes, 0, "UTF-32LE")
        bytes.size >= 2 && bytes[0] == 0x00.toByte() && bytes[1] == 0x3C.toByte() ->
            String(bytes, Charsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0x3C.toByte() && bytes[1] == 0x00.toByte() ->
            String(bytes, Charsets.UTF_16LE)
        looksLikeUtf16Be(bytes) -> String(bytes, Charsets.UTF_16BE)
        looksLikeUtf16Le(bytes) -> String(bytes, Charsets.UTF_16LE)
        else -> String(bytes, Charsets.UTF_8)
    } ?: return null
    return if ('\u0000' in text) null else text
}

private fun decodeCharsetOrNull(bytes: ByteArray, offset: Int, charsetName: String): String? =
    runCatching { String(bytes, offset, bytes.size - offset, Charset.forName(charsetName)) }.getOrNull()

private fun looksLikeUtf16Be(bytes: ByteArray): Boolean =
    bytes.size >= 4 && (0 until minOf(bytes.size, 64) step 2).all { bytes[it] == 0.toByte() }

private fun looksLikeUtf16Le(bytes: ByteArray): Boolean =
    bytes.size >= 4 && (1 until minOf(bytes.size, 64) step 2).all { bytes[it] == 0.toByte() }

private fun isSvgIdentChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '-'

private fun isSafeSvgRefValue(raw: String): Boolean {
    val trimmed = raw.trim().trim('"', '\'').trim()
    if (trimmed.isEmpty()) return true
    if ('\\' in trimmed || "&#" in trimmed) return false
    val condensed = trimmed.filterNot { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }
    if (condensed.isEmpty()) return true
    if (condensed.startsWith("#")) return true
    val lower = condensed.lowercase()
    val dotNormalized = lower.replace("%2e", ".")
    if (lower.startsWith("//") || dotNormalized.contains("..")) return false
    if (SVG_DANGEROUS_SCHEMES.any { lower.startsWith(it) }) return false
    if (lower.substringBefore('/').contains(':')) return false
    return true
}

private const val MAX_SVG_ELEMENTS = 10_000
private const val MAX_SVG_EXPANDED_ELEMENTS = 10_000L
private const val MAX_SVG_NESTING_DEPTH = 512

private fun decodeBase64Strict(payload: String, maxDecodedBytes: Long): ByteArray? {
    val out = java.io.ByteArrayOutputStream(minOf(payload.length, 4096))
    var acc = 0
    var bits = 0
    var seenPad = false
    for (ch in payload) {
        if (ch.isWhitespace()) continue
        if (ch == '=') {
            seenPad = true
            continue
        }
        if (seenPad) return null
        val v = when (ch) {
            in 'A'..'Z' -> ch - 'A'
            in 'a'..'z' -> ch - 'a' + 26
            in '0'..'9' -> ch - '0' + 52
            '+' -> 62
            '/' -> 63
            else -> return null
        }
        acc = (acc shl 6) or v
        bits += 6
        if (bits >= 8) {
            bits -= 8
            if (out.size() >= maxDecodedBytes) return null
            out.write((acc ushr bits) and 0xFF)
        }
    }
    val bytes = out.toByteArray()
    return bytes.takeIf { it.isNotEmpty() }
}

private fun embeddedRasterPixelCount(raw: String): Long? {
    val trimmed = raw.trim()
    if ('\\' in trimmed || "&#" in trimmed) return null
    val comma = trimmed.indexOf(',')
    if (comma <= 0) return null
    val header = trimmed.substring(0, comma).filterNot { it.isWhitespace() }.lowercase()
    if (header !in ALLOWED_RASTER_DATA_HEADERS) return null
    val decoded = decodeBase64Strict(trimmed.substring(comma + 1), ArchiveSecurity.MAX_SINGLE_IMAGE_BYTES) ?: return null
    val dims = EpubImageDimensionParser.parse(decoded, "embedded.bin") ?: return null
    if (!ArchiveSecurity.isSafeImageDimensions(dims.width, dims.height)) return null
    return dims.width.toLong() * dims.height.toLong()
}

private class SvgAttrScanResult(
    val safe: Boolean,
    val id: String? = null,
    val useTargetId: String? = null,
    val embeddedPixels: Long = 0L,
)

private fun isSelfClosingTag(svg: String, nameEnd: Int, tagEnd: Int): Boolean {
    var i = tagEnd - 1
    while (i >= nameEnd && svg[i].isWhitespace()) i--
    return i >= nameEnd && svg[i] == '/'
}

private fun hasOnlySafeSvgMarkup(svg: String): Boolean {
    val children = ArrayList<MutableList<Int>>()
    val hasParent = ArrayList<Boolean>()
    val idToNode = HashMap<String, Int>()
    val useRefs = ArrayList<Pair<Int, String>>()
    val openStack = ArrayList<Pair<Int, String>>()
    var totalEmbeddedPixels = 0L

    var pos = 0
    while (pos < svg.length) {
        val open = svg.indexOf('<', pos)
        if (open < 0 || open + 1 >= svg.length) break
        when {
            svg.startsWith("<!--", open) -> {
                val end = svg.indexOf("-->", open + 4)
                if (end < 0) return false
                pos = end + 3
            }
            svg.startsWith("<![CDATA[", open, ignoreCase = true) -> {
                val end = svg.indexOf("]]>", open + 9)
                if (end < 0) return false
                // CDATA holds character data (not nested XML tags); CSS inside <style> CDATA is scanned linearly below.
                pos = end + 3
            }
            svg.startsWith("<?", open) -> {
                val end = svg.indexOf("?>", open + 2)
                if (end < 0) return false
                var nameEnd = open + 2
                while (nameEnd < end && (isSvgIdentChar(svg[nameEnd]) || svg[nameEnd] == ':')) nameEnd++
                val target = svg.substring(open + 2, nameEnd).lowercase()
                if (target == "xml-stylesheet" && !scanSvgAttributes(svg, nameEnd, end, target).safe) return false
                pos = end + 2
            }
            svg.startsWith("<!", open) -> {
                var kwEnd = open + 2
                while (kwEnd < svg.length && svg[kwEnd].isLetter()) kwEnd++
                val kw = svg.substring(open + 2, kwEnd).lowercase()
                if (kw != "doctype") return false
                val doctypeEnd = validateDoctypeEnd(svg, open)
                if (doctypeEnd < 0) return false
                pos = doctypeEnd + 1
            }
            else -> {
                val isClosing = svg[open + 1] == '/'
                val nameStart = if (isClosing) open + 2 else open + 1
                if (nameStart >= svg.length || (!svg[nameStart].isLetter() && svg[nameStart] != '_')) {
                    pos = open + 1
                    continue
                }
                var nameEnd = nameStart + 1
                while (nameEnd < svg.length && (isSvgIdentChar(svg[nameEnd]) || svg[nameEnd] in ":.")) nameEnd++
                val tagName = svg.substring(nameStart, nameEnd).lowercase()
                if (!isClosing && tagName in DANGEROUS_SVG_TAGS) return false
                val tagEnd = findTagEnd(svg, nameEnd)
                if (tagEnd < 0) {
                    if (!isClosing && !scanSvgAttributes(svg, nameEnd, svg.length, tagName).safe) return false
                    break
                }
                if (isClosing) {
                    val matchIdx = openStack.indexOfLast { it.second == tagName }
                    if (matchIdx >= 0) {
                        while (openStack.size > matchIdx) openStack.removeAt(openStack.size - 1)
                    }
                } else {
                    val scan = scanSvgAttributes(svg, nameEnd, tagEnd, tagName)
                    if (!scan.safe) return false
                    totalEmbeddedPixels += scan.embeddedPixels
                    if (totalEmbeddedPixels > ArchiveSecurity.MAX_IMAGE_TOTAL_PIXELS) return false

                    val nodeId = children.size
                    if (nodeId >= MAX_SVG_ELEMENTS) return false
                    children.add(ArrayList())
                    val parent = openStack.lastOrNull()?.first
                    hasParent.add(parent != null)
                    if (parent != null) children[parent].add(nodeId)
                    scan.id?.let { idToNode.putIfAbsent(it, nodeId) }
                    scan.useTargetId?.let { useRefs.add(nodeId to it) }
                    if (!isSelfClosingTag(svg, nameEnd, tagEnd)) {
                        if (openStack.size >= MAX_SVG_NESTING_DEPTH) return false
                        openStack.add(nodeId to tagName)
                    }
                }
                pos = tagEnd + 1
            }
        }
    }

    // Resolve <use href="#id"> edges and bound total expanded element count linearly in O(V + E).
    for ((nodeId, targetId) in useRefs) {
        val targetNode = idToNode[targetId] ?: continue
        children[nodeId].add(targetNode)
    }
    return isExpandedSvgCountWithinLimit(children, hasParent)
}

private fun isExpandedSvgCountWithinLimit(
    children: List<List<Int>>,
    hasParent: List<Boolean>,
): Boolean {
    val n = children.size
    if (n == 0) return true
    val state = ByteArray(n) // 0 = unvisited, 1 = visiting, 2 = done
    val memo = LongArray(n)
    val nodeStack = IntArray(n + 1)
    val edgeIdxStack = IntArray(n + 1)
    val accStack = LongArray(n + 1)

    var totalExpanded = 0L
    for (root in 0 until n) {
        if (hasParent[root]) continue
        if (state[root] == 0.toByte()) {
            var sp = 0
            nodeStack[0] = root
            edgeIdxStack[0] = 0
            accStack[0] = 1L
            state[root] = 1
            while (sp >= 0) {
                val u = nodeStack[sp]
                val edges = children[u]
                val idx = edgeIdxStack[sp]
                if (idx < edges.size) {
                    edgeIdxStack[sp] = idx + 1
                    val v = edges[idx]
                    when (state[v].toInt()) {
                        1 -> return false // cycle in <use>
                        2 -> {
                            accStack[sp] += memo[v]
                            if (accStack[sp] > MAX_SVG_EXPANDED_ELEMENTS) return false
                        }
                        else -> {
                            sp++
                            if (sp >= nodeStack.size) return false
                            nodeStack[sp] = v
                            edgeIdxStack[sp] = 0
                            accStack[sp] = 1L
                            state[v] = 1
                        }
                    }
                } else {
                    val count = accStack[sp]
                    if (count > MAX_SVG_EXPANDED_ELEMENTS) return false
                    memo[u] = count
                    state[u] = 2
                    sp--
                    if (sp >= 0) {
                        accStack[sp] += count
                        if (accStack[sp] > MAX_SVG_EXPANDED_ELEMENTS) return false
                    }
                }
            }
        }
        totalExpanded += memo[root]
        if (totalExpanded > MAX_SVG_EXPANDED_ELEMENTS) return false
    }
    return true
}

private fun validateDoctypeEnd(svg: String, doctypeStart: Int): Int {
    var i = doctypeStart + "<!DOCTYPE".length
    val quotedLiterals = mutableListOf<String>()
    var quote: Char? = null
    var literalStart = -1
    while (i < svg.length) {
        val ch = svg[i]
        if (quote != null) {
            if (ch == quote) {
                quotedLiterals.add(svg.substring(literalStart, i))
                quote = null
            }
        } else {
            when (ch) {
                '"', '\'' -> {
                    quote = ch
                    literalStart = i + 1
                }
                '[', ']', '<' -> return -1
                '>' -> {
                    if (quotedLiterals.any { !isAllowedDoctypeLiteral(it) }) return -1
                    val headerChunk = svg.substring(doctypeStart, i)
                    if (headerChunk.contains("SYSTEM", ignoreCase = true) && quotedLiterals.none(::isAllowedW3cSvgDtdUrl)) {
                        return -1
                    }
                    return i
                }
            }
        }
        i++
    }
    return -1
}

private fun isAllowedDoctypeLiteral(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.startsWith("-//W3C//DTD SVG", ignoreCase = true) || isAllowedW3cSvgDtdUrl(trimmed)
}

private fun isAllowedW3cSvgDtdUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    val lower = trimmed.lowercase()
    if ('\\' in trimmed || ".." in trimmed || '?' in trimmed || '#' in trimmed || trimmed.any { it.isWhitespace() }) {
        return false
    }
    val validPrefix = lower.startsWith("http://www.w3.org/graphics/svg/") ||
        lower.startsWith("https://www.w3.org/graphics/svg/") ||
        lower.startsWith("http://www.w3.org/tr/") ||
        lower.startsWith("https://www.w3.org/tr/")
    return validPrefix && lower.contains("svg") && lower.endsWith(".dtd")
}

private fun findTagEnd(svg: String, start: Int): Int {
    var i = start
    var quote: Char? = null
    while (i < svg.length) {
        val ch = svg[i]
        if (quote != null) {
            if (ch == quote) quote = null
        } else {
            when (ch) {
                '"', '\'' -> quote = ch
                '>' -> return i
            }
        }
        i++
    }
    return -1
}

private fun scanSvgAttributes(svg: String, start: Int, end: Int, tagName: String): SvgAttrScanResult {
    val isAnchorTag = tagName == "a" || tagName.endsWith(":a")
    val isImageTag = tagName == "image" || tagName.endsWith(":image")
    val isUseTag = tagName == "use" || tagName.endsWith(":use")
    var foundId: String? = null
    var useTargetId: String? = null
    var embeddedPixels = 0L
    var i = start
    while (i < end) {
        while (i < end && (svg[i].isWhitespace() || svg[i] == '/')) i++
        if (i >= end) break
        val nameStart = i
        while (i < end && !svg[i].isWhitespace() && svg[i] != '=' && svg[i] != '/') i++
        val attrName = svg.substring(nameStart, i).lowercase()
        while (i < end && svg[i].isWhitespace()) i++
        if (i >= end || svg[i] != '=') continue
        i++ // skip '='
        while (i < end && svg[i].isWhitespace()) i++
        if (i >= end) break
        val valStart: Int
        val valEnd: Int
        if (svg[i] == '"' || svg[i] == '\'') {
            val q = svg[i++]
            valStart = i
            while (i < end && svg[i] != q) i++
            valEnd = i
            if (i < end) i++
        } else {
            valStart = i
            while (i < end && !svg[i].isWhitespace() && svg[i] != '/') i++
            valEnd = i
        }
        val value = svg.substring(valStart, valEnd)
        if (attrName == "id" || attrName == "xml:id") {
            val trimmedId = value.trim()
            if (trimmedId.isNotEmpty()) foundId = trimmedId
            continue
        }
        val isHrefAttr = attrName == "href" || attrName.endsWith(":href")
        if (isAnchorTag && isHrefAttr) continue
        if (isUseTag && isHrefAttr) {
            val trimmed = value.trim()
            if (trimmed.isNotEmpty()) {
                if (!trimmed.startsWith("#") || !isSafeSvgRefValue(trimmed)) return SvgAttrScanResult(safe = false)
                useTargetId = trimmed.substring(1).trim().ifEmpty { null }
            }
            continue
        }
        val isRefAttr = isHrefAttr || attrName == "src" || attrName == "action" ||
            attrName == "formaction" || attrName == "poster" || attrName == "data"
        if (isRefAttr) {
            if (isImageTag && isHrefAttr && value.trimStart().startsWith("data:", ignoreCase = true)) {
                val pixels = embeddedRasterPixelCount(value) ?: return SvgAttrScanResult(safe = false)
                embeddedPixels += pixels
                if (embeddedPixels > ArchiveSecurity.MAX_IMAGE_TOTAL_PIXELS) return SvgAttrScanResult(safe = false)
            } else if (!isSafeSvgRefValue(value)) {
                return SvgAttrScanResult(safe = false)
            }
        }
    }
    return SvgAttrScanResult(safe = true, id = foundId, useTargetId = useTargetId, embeddedPixels = embeddedPixels)
}

private fun hasOnlySafeCssReferences(svg: String): Boolean {
    var pos = 0
    while (pos < svg.length) {
        val at = svg.indexOf("@import", pos, ignoreCase = true)
        if (at < 0) break
        var p = at + "@import".length
        if (at == 0 || !isSvgIdentChar(svg[at - 1])) {
            while (p < svg.length && svg[p].isWhitespace()) p++
            if (p < svg.length && (svg[p] == '"' || svg[p] == '\'')) {
                val q = svg[p++]
                val start = p
                while (p < svg.length && svg[p] != q) {
                    if (svg[p] == '\\' && p + 1 < svg.length) p += 2 else p++
                }
                if (!isSafeSvgRefValue(svg.substring(start, minOf(p, svg.length)))) return false
                if (p < svg.length) p++
            }
        }
        pos = p.coerceAtLeast(at + 1)
    }

    pos = 0
    while (pos < svg.length) {
        val u = svg.indexOf("url", pos, ignoreCase = true)
        if (u < 0) break
        val afterWord = u + 3
        if (u > 0 && isSvgIdentChar(svg[u - 1])) {
            pos = afterWord
            continue
        }
        var p = afterWord
        while (p < svg.length && svg[p].isWhitespace()) p++
        if (p >= svg.length || svg[p] != '(') {
            pos = p.coerceAtLeast(afterWord)
            continue
        }
        var argStart = p + 1
        while (argStart < svg.length && svg[argStart].isWhitespace()) argStart++
        if (argStart >= svg.length) break

        if (svg[argStart] == '"' || svg[argStart] == '\'') {
            val q = svg[argStart]
            var qEnd = argStart + 1
            while (qEnd < svg.length && svg[qEnd] != q) {
                if (svg[qEnd] == '\\' && qEnd + 1 < svg.length) qEnd += 2 else qEnd++
            }
            if (!isSafeSvgRefValue(svg.substring(argStart + 1, minOf(qEnd, svg.length)))) return false
            pos = if (qEnd < svg.length) qEnd + 1 else svg.length
        } else {
            var j = argStart
            var hitDelimiter = false
            while (j < svg.length) {
                val ch = svg[j]
                if (ch == ')') {
                    if (!isSafeSvgRefValue(svg.substring(argStart, j))) return false
                    pos = j + 1
                    hitDelimiter = true
                    break
                }
                if (ch == '(' || ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == ';' || ch == '\n' || ch == '\r') {
                    pos = if (ch == '(' && j - 3 >= argStart) j - 3 else j + 1
                    hitDelimiter = true
                    break
                }
                j++
            }
            if (!hitDelimiter) break
        }
    }
    return true
}

/** Coil [Decoder.Factory] that decodes local self-contained SVGs while blocking external or entity refs. */
internal class SafeSvgDecoderFactory : Decoder.Factory {
    private val delegate = SvgDecoder.Factory()

    override fun create(
        result: SourceResult,
        options: Options,
        imageLoader: ImageLoader,
    ): Decoder? {
        val inner = delegate.create(result, options, imageLoader) ?: return null
        return Decoder {
            val bytes = result.source.source().peek().inputStream().use { stream ->
                ArchiveSecurity.readBytesBounded(stream, ArchiveSecurity.MAX_XML_ENTRY_BYTES)
            }
            if (!isSafeSvgBytes(bytes)) {
                throw IOException("Blocked unsafe external or entity references inside SVG")
            }
            inner.decode()
        }
    }
}

/** Resolves the [AppContainer] inside a `viewModelFactory { initializer { ... } }` block. */
val CreationExtras.appContainer: AppContainer
    get() = (checkNotNull(this[APPLICATION_KEY]) as HelloApplication).container

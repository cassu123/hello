package org.hello.reader.core.engine.smil

import java.io.File
import org.hello.reader.core.util.AppLog

/** A panel the book itself defines, in reading order, as a share (0..1) of the page image. */
data class AuthoredPanel(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Part A of the Guided Panels engine plan: panels a book ships itself.
 *
 * - **ACBF** (Advanced Comic Book Format) inside a CBZ: `<page>`/`<coverpage>` elements, each with
 *   an `<image href>` and `<frame points="x,y x,y …">` polygons in image pixels, in reading order.
 * - **EPUB 3 Region-Based Navigation:** a `<nav epub:type="region-based">` whose links point at
 *   page regions as media fragments: `page.xhtml#xywh=percent:x,y,w,h` (or pixels: `xywh=x,y,w,h`
 *   with the page's size). A fixed-layout comic page is its image, so a share of the page is taken
 *   as the same share of the image.
 *
 * During extraction the panels are written to a small side file next to the page image
 * ([sidecarFor]); the panel detector reads it first and skips detection for that page. Book
 * content is untrusted: everything is bounded and validated, and a bad entry is dropped.
 */
object AuthoredPanels {

    private const val TAG = "AuthoredPanels"
    private const val SIDECAR_SUFFIX = ".panels"
    private const val SIDECAR_HEADER = "hello-panels v1"
    const val MAX_PANELS_PER_PAGE = 64
    private const val MAX_POINTS_PER_FRAME = 256
    private const val MIN_SIZE = 0.01f

    fun sidecarFor(image: File): File = File(image.parentFile, image.name + SIDECAR_SUFFIX)

    /** Writes [panels] next to [image], or removes a stale side file when there are none. */
    fun writeSidecar(image: File, panels: List<AuthoredPanel>?) {
        val file = sidecarFor(image)
        val valid = panels.orEmpty().filter(::isValid).take(MAX_PANELS_PER_PAGE)
        try {
            if (valid.isEmpty()) {
                if (file.exists()) file.delete()
                return
            }
            val text = buildString {
                appendLine(SIDECAR_HEADER)
                for (p in valid) appendLine("${p.left} ${p.top} ${p.right} ${p.bottom}")
            }
            if (file.isFile && file.readText() == text) return
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't save the book's own panels for ${image.name}", e)
        }
    }

    /** The book's own panels for [image], or null when it has none (or the side file is bad). */
    fun readSidecar(image: File): List<AuthoredPanel>? {
        val file = sidecarFor(image)
        if (!file.isFile || file.length() > 16_384L) return null
        return runCatching {
            val lines = file.readLines()
            if (lines.firstOrNull() != SIDECAR_HEADER) return null
            lines.drop(1).filter { it.isNotBlank() }.take(MAX_PANELS_PER_PAGE).mapNotNull { line ->
                val v = line.trim().split(' ').mapNotNull { it.toFloatOrNull() }
                if (v.size != 4) null else AuthoredPanel(v[0], v[1], v[2], v[3]).takeIf(::isValid)
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun isValid(p: AuthoredPanel): Boolean =
        listOf(p.left, p.top, p.right, p.bottom).all { it.isFinite() && it in 0f..1f } &&
            p.right - p.left >= MIN_SIZE && p.bottom - p.top >= MIN_SIZE

    /**
     * ACBF frames by page image path (as written in the ACBF, `\` turned into `/`): each frame is
     * the bounding box of its polygon, in image pixels, in the order the ACBF lists them.
     */
    fun parseAcbfFrames(xml: String): Map<String, List<FloatArray>> {
        val out = LinkedHashMap<String, List<FloatArray>>()
        for (page in Markup.elements(xml, "page", "coverpage")) {
            val href = Markup.openTags(page.body, "image").firstNotNullOfOrNull { tag ->
                attributes(tag.attributes).let { it["href"] ?: it["xlink:href"] ?: it["l:href"] }
            }?.replace('\\', '/')?.trimStart('#')?.takeIf { it.isNotBlank() } ?: continue
            val frames = Markup.openTags(page.body, "frame").mapNotNull { tag ->
                attributes(tag.attributes)["points"]?.let(::polygonBounds)
            }.take(MAX_PANELS_PER_PAGE).toList()
            if (frames.isNotEmpty()) out.putIfAbsent(href, frames)
        }
        return out
    }

    /** Pixel boxes ([left, top, right, bottom]) normalized by the image's size. */
    fun normalize(boxes: List<FloatArray>, imageWidth: Int, imageHeight: Int): List<AuthoredPanel> {
        if (imageWidth <= 0 || imageHeight <= 0) return emptyList()
        return boxes.map { b ->
            AuthoredPanel(
                (b[0] / imageWidth).coerceIn(0f, 1f),
                (b[1] / imageHeight).coerceIn(0f, 1f),
                (b[2] / imageWidth).coerceIn(0f, 1f),
                (b[3] / imageHeight).coerceIn(0f, 1f),
            )
        }.filter(::isValid)
    }

    /** Bounding box of an ACBF `points` list ("x,y x,y …"), or null when it isn't a polygon. */
    internal fun polygonBounds(points: String): FloatArray? {
        // The limit keeps a hostile attribute from allocating every token: past the cap, the rest stays
        // in one last element and the size check below rejects it.
        val pairs = points.trim().split(Regex("\\s+"), limit = MAX_POINTS_PER_FRAME + 1)
        if (pairs.size < 3 || pairs.size > MAX_POINTS_PER_FRAME) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (pair in pairs) {
            val xy = pair.split(',')
            if (xy.size != 2) return null
            val x = xy[0].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return null
            val y = xy[1].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return null
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        return if (maxX > minX && maxY > minY) floatArrayOf(minX, minY, maxX, maxY) else null
    }

    /**
     * Region-based navigation: page document path → its regions in reading order, as shares of
     * the page. [resolve] turns a link (relative to the nav document) into a book entry path.
     * Pixel fragments need the page's size: [pageSize] returns it for a document path, or null.
     */
    fun parseRegionNav(
        navHtml: String,
        resolve: (href: String) -> String,
        pageSize: (docPath: String) -> Pair<Int, Int>? = { null },
    ): Map<String, List<AuthoredPanel>> {
        val out = LinkedHashMap<String, MutableList<AuthoredPanel>>()
        for (nav in Markup.elements(navHtml, "nav")) {
            val type = attributes(nav.attributes).let { it["epub:type"] ?: it["type"] ?: "" }
            if (!type.split(Regex("\\s+")).any { it.equals("region-based", ignoreCase = true) }) continue
            for (a in Markup.openTags(nav.body, "a")) {
                val href = attributes(a.attributes)["href"] ?: continue
                val hash = href.indexOf('#')
                if (hash <= 0) continue
                val doc = resolve(href.substring(0, hash))
                val region = parseXywh(href.substring(hash + 1)) { pageSize(doc) } ?: continue
                val list = out.getOrPut(doc) { ArrayList() }
                if (list.size < MAX_PANELS_PER_PAGE) list += region
            }
        }
        return out
    }

    /** A media fragment `xywh=percent:x,y,w,h` or `xywh=[pixel:]x,y,w,h` as shares of the page. */
    internal fun parseXywh(fragment: String, pageSize: () -> Pair<Int, Int>?): AuthoredPanel? {
        val value = fragment.split('&').firstOrNull { it.startsWith("xywh=") }?.removePrefix("xywh=") ?: return null
        val isPercent = value.startsWith("percent:")
        val numbers = value.removePrefix("percent:").removePrefix("pixel:").split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (numbers.size != 4 || numbers.any { !it.isFinite() || it < 0f }) return null
        val (x, y, w, h) = numbers
        val panel = if (isPercent) {
            AuthoredPanel(x / 100f, y / 100f, (x + w) / 100f, (y + h) / 100f)
        } else {
            val (pw, ph) = pageSize() ?: return null
            if (pw <= 0 || ph <= 0) return null
            AuthoredPanel(x / pw, y / ph, (x + w) / pw, (y + h) / ph)
        }
        val clamped = AuthoredPanel(
            panel.left.coerceIn(0f, 1f),
            panel.top.coerceIn(0f, 1f),
            panel.right.coerceIn(0f, 1f),
            panel.bottom.coerceIn(0f, 1f),
        )
        return clamped.takeIf(::isValid)
    }

    private fun attributes(raw: String): Map<String, String> =
        Markup.attributeRegex.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
}

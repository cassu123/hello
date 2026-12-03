package org.hello.reader.feature.reader.panelbench

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.hello.reader.feature.reader.NormalizedPanelRect

@Serializable
data class RealPanelAnnotation(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isOverview: Boolean = false,
) {
    fun toNormalized(): NormalizedPanelRect = NormalizedPanelRect(
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        isOverview = isOverview,
    )
}

@Serializable
data class RealPageAnnotationFile(
    val id: String,
    val width: Int,
    val height: Int,
    val isRtl: Boolean = false,
    val layoutClass: String,
    val rgbFile: String? = null,
    val panels: List<RealPanelAnnotation>,
)

/**
 * Loads locally annotated real comic pages from `~/.cache/hello-review/panel-bench/real/`
 * (or the directory specified by the `HELLO_PANEL_BENCH_REAL_DIR` system property / env var).
 *
 * Owner books stay strictly outside the git repository and are never committed or uploaded.
 * When the folder is missing (e.g. on a clean checkout or CI), [loadAll] returns an empty list
 * so the real-page test skips cleanly via `Assume`.
 *
 * Validation is strict: any malformed JSON, unknown or missing `layoutClass`, missing `.rgb` file,
 * byte-size mismatch, empty `panels`, or out-of-range/inverted coordinates throws
 * [IllegalArgumentException] naming the offending file and reason so annotation mistakes are never
 * silently dropped or mislabeled.
 *
 * ## File Layout & JSON Schema
 *
 * Each annotated page consists of a pair of files in the real-page directory:
 * - `<name>.json`: annotation metadata (see schema below). `baseline.json` is reserved for the
 *   local real-page baseline and is ignored by [loadAll].
 * - `<name>.rgb`: raw 8-bit RGB24 pixels in row-major order (top-to-bottom, left-to-right,
 *   3 bytes `R, G, B` per pixel; total size must equal `width * height * 3` bytes).
 *
 * ```json
 * {
 *   "id": "kickdown-p09",
 *   "width": 480,
 *   "height": 738,
 *   "isRtl": false,
 *   "layoutClass": "DARK_ART_ON_DARK_GUTTER",
 *   "rgbFile": "kickdown-p09.rgb",
 *   "panels": [
 *     { "left": 0.03, "top": 0.02, "right": 0.97, "bottom": 0.32 },
 *     { "left": 0.03, "top": 0.34, "right": 0.49, "bottom": 0.65 },
 *     { "left": 0.51, "top": 0.34, "right": 0.97, "bottom": 0.65 }
 *   ]
 * }
 * ```
 *
 * Field rules:
 * - `id` (required, non-blank): unique string identifier for the page.
 * - `width`, `height` (required): positive integers matching the `.rgb` dimensions.
 * - `isRtl` (optional, default `false`): true for right-to-left manga pages.
 * - `layoutClass` (required): must exactly match a [ComicLayoutClass] enum name.
 * - `rgbFile` (optional): relative filename of the raw RGB24 file; defaults to `<name>.rgb`.
 * - `panels` (required, non-empty): ordered list of ground-truth panels in **true reading order**,
 *   each with `0 <= left < right <= 1` and `0 <= top < bottom <= 1`, and optional `isOverview`.
 */
object RealPageSet {

    const val BASELINE_FILENAME = "baseline.json"
    private val json = Json { ignoreUnknownKeys = true }

    fun defaultDirectory(): File {
        val override = System.getProperty("HELLO_PANEL_BENCH_REAL_DIR")
            ?: System.getenv("HELLO_PANEL_BENCH_REAL_DIR")
        if (!override.isNullOrBlank()) return File(override)
        return File(System.getProperty("user.home"), ".cache/hello-review/panel-bench/real")
    }

    fun localBaselineFile(dir: File = defaultDirectory()): File = File(dir, BASELINE_FILENAME)

    fun loadAll(dir: File = defaultDirectory()): List<BenchmarkPage> {
        if (!dir.isDirectory) return emptyList()
        val jsonFiles = dir.listFiles { f ->
            f.isFile &&
                f.name.endsWith(".json", ignoreCase = true) &&
                !f.name.equals(BASELINE_FILENAME, ignoreCase = true)
        }?.sortedBy { it.name } ?: return emptyList()

        return jsonFiles.map { metaFile -> loadSingle(metaFile) }
    }

    internal fun loadSingle(metaFile: File): BenchmarkPage {
        val label = metaFile.name
        val meta = try {
            json.decodeFromString(RealPageAnnotationFile.serializer(), metaFile.readText())
        } catch (e: Exception) {
            throw IllegalArgumentException("$label: failed to parse annotation JSON: ${e.message}", e)
        }

        if (meta.id.isBlank()) {
            throw IllegalArgumentException("$label: 'id' must not be blank")
        }
        if (meta.width <= 0 || meta.height <= 0) {
            throw IllegalArgumentException("$label: width (${meta.width}) and height (${meta.height}) must be > 0")
        }
        val layoutClass = try {
            ComicLayoutClass.valueOf(meta.layoutClass)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(
                "$label: unknown layoutClass '${meta.layoutClass}' (valid: ${ComicLayoutClass.entries.joinToString()})",
                e,
            )
        }
        if (meta.panels.isEmpty()) {
            throw IllegalArgumentException("$label: 'panels' must not be empty")
        }

        meta.panels.forEachIndexed { idx, p ->
            val validX = !p.left.isNaN() && !p.right.isNaN() && p.left >= 0f && p.left < p.right && p.right <= 1f
            val validY = !p.top.isNaN() && !p.bottom.isNaN() && p.top >= 0f && p.top < p.bottom && p.bottom <= 1f
            if (!validX || !validY) {
                throw IllegalArgumentException(
                    "$label: panel[$idx] has invalid coordinates " +
                        "(left=${p.left}, top=${p.top}, right=${p.right}, bottom=${p.bottom}); " +
                        "expected 0 <= left < right <= 1 and 0 <= top < bottom <= 1",
                )
            }
        }

        val rgbFile = meta.rgbFile?.let { File(metaFile.parentFile, it) }
            ?: File(metaFile.parentFile, metaFile.nameWithoutExtension + ".rgb")
        if (!rgbFile.isFile) {
            throw IllegalArgumentException("$label: missing RGB file '${rgbFile.name}'")
        }

        val expectedBytes = meta.width.toLong() * meta.height.toLong() * 3L
        val raw = rgbFile.readBytes()
        if (raw.size.toLong() != expectedBytes) {
            throw IllegalArgumentException(
                "$label: RGB file '${rgbFile.name}' size ${raw.size} bytes != expected $expectedBytes " +
                    "(${meta.width}x${meta.height}x3)",
            )
        }

        val pixels = IntArray(meta.width * meta.height)
        var byteIdx = 0
        for (i in pixels.indices) {
            val r = raw[byteIdx].toInt() and 0xFF
            val g = raw[byteIdx + 1].toInt() and 0xFF
            val b = raw[byteIdx + 2].toInt() and 0xFF
            byteIdx += 3
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        return BenchmarkPage(
            id = meta.id,
            layoutClass = layoutClass,
            width = meta.width,
            height = meta.height,
            isRtl = meta.isRtl,
            groundTruthPanels = meta.panels.map { it.toNormalized() },
            pixels = pixels,
        )
    }
}

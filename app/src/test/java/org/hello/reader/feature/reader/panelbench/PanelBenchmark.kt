package org.hello.reader.feature.reader.panelbench

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.NormalizedPanelRect

/**
 * Recorded baseline thresholds for one [ComicLayoutClass] or an entire benchmark suite.
 *
 * - [f1At50], [areaCoverage], and [readingOrderAccuracy] are lower bounds (higher is better).
 * - [wrongZoomRate] is an upper bound (lower is better; wrong zooms must not rise).
 */
@Serializable
data class BaselineFloor(
    val f1At50: Float,
    val areaCoverage: Float,
    val readingOrderAccuracy: Float,
    val wrongZoomRate: Float,
)

/**
 * Serialized baseline file stored in `app/src/test/resources/panel-bench/baseline.json` (synthetic)
 * or `~/.cache/hello-review/panel-bench/real/baseline.json` (local real pages).
 */
@Serializable
data class BenchmarkBaseline(
    val detectorVersion: String,
    val pagesPerClass: Int,
    val seedBase: Long,
    val overall: BaselineFloor,
    val byClass: Map<String, BaselineFloor>,
)

/** Complete benchmark run result across all pages, broken down by [ComicLayoutClass]. */
data class BenchmarkReport(
    val name: String,
    val pagesPerClass: Int,
    val seedBase: Long,
    val overall: AggregateMetrics,
    val byClass: Map<ComicLayoutClass, AggregateMetrics>,
    val pages: List<PageMetrics>,
    val totalElapsedMs: Double,
)

/**
 * Runner, gate checker, and baseline serializer for the Part E panel benchmark.
 *
 * ## Recording new baselines
 * Baselines must only be updated deliberately, in the same change that improves the detector or
 * intentionally updates the benchmark suite. To re-record `baseline.json` (and the local real-page
 * baseline if real pages are present):
 * ```bash
 * HELLO_PANEL_BENCH_RECORD=1 ./gradlew testDebugUnitTest --tests '*PanelBenchmarkGateTest*'
 * ```
 */
object PanelBenchmark {

    const val SYNTHETIC_BASELINE_RESOURCE = "/panel-bench/baseline.json"
    const val SYNTHETIC_HOLDOUT_BASELINE_RESOURCE = "/panel-bench/baseline-holdout.json"
    const val RECORD_ENV_VAR = "HELLO_PANEL_BENCH_RECORD"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun isRecordMode(): Boolean = System.getenv(RECORD_ENV_VAR) == "1"

    /** Runs [detector] over a lazy [Sequence] of [pages] so large suites stay bounded in heap. */
    fun run(
        name: String,
        pages: Sequence<BenchmarkPage>,
        pagesPerClass: Int = 0,
        seedBase: Long = 0L,
        detector: (BenchmarkPage) -> DetectionResult,
    ): BenchmarkReport {
        val suiteStartNs = System.nanoTime()
        val pageMetrics = ArrayList<PageMetrics>()
        for (page in pages) {
            val startNs = System.nanoTime()
            val result = detector(page)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            pageMetrics += PanelMetrics.evaluatePage(page = page, result = result, elapsedMs = elapsedMs)
        }
        val totalElapsedMs = (System.nanoTime() - suiteStartNs) / 1_000_000.0
        val byClass = ComicLayoutClass.entries.mapNotNull { cls ->
            val clsPages = pageMetrics.filter { it.layoutClass == cls }
            if (clsPages.isEmpty()) null else cls to PanelMetrics.aggregate(clsPages)
        }.toMap()

        return BenchmarkReport(
            name = name,
            pagesPerClass = pagesPerClass,
            seedBase = seedBase,
            overall = PanelMetrics.aggregate(pageMetrics),
            byClass = byClass,
            pages = pageMetrics,
            totalElapsedMs = totalElapsedMs,
        )
    }

    /** Runs [detector] over [pages] and returns aggregate and per-class metrics. */
    fun run(
        name: String,
        pages: List<BenchmarkPage>,
        pagesPerClass: Int = 0,
        seedBase: Long = 0L,
        detector: (BenchmarkPage) -> DetectionResult,
    ): BenchmarkReport = run(
        name = name,
        pages = pages.asSequence(),
        pagesPerClass = pagesPerClass,
        seedBase = seedBase,
        detector = detector,
    )

    /** Label stored in baselines recorded by the gate: detector v2 with the Step 4 confidence gate. */
    const val CURRENT_DETECTOR_VERSION = "v2-step4"

    /**
     * Runs the production detector (`ComicPanelDetector.detectDetailed`) and reports its confidence.
     * A single overview rect (low confidence or no layout) is tagged `FallbackKind.FULL_PAGE`, and
     * the fixed two-half spread split `FallbackKind.SPREAD_HALVES`.
     */
    fun runProductionDetector(
        name: String,
        pages: Sequence<BenchmarkPage>,
        pagesPerClass: Int = 0,
        seedBase: Long = 0L,
    ): BenchmarkReport = run(
        name = name,
        pages = pages,
        pagesPerClass = pagesPerClass,
        seedBase = seedBase,
    ) { page ->
        val detection = ComicPanelDetector.detectDetailed(
            width = page.width,
            height = page.height,
            isRtl = page.isRtl,
            pixelRgbAt = page::pixelRgbAt,
        )
        val detected = detection.panels
        val fallback = when {
            detected.size == 1 && detected[0].isOverview -> FallbackKind.FULL_PAGE
            isSpreadHalvesFallback(detected) -> FallbackKind.SPREAD_HALVES
            else -> null
        }
        DetectionResult(panels = detected, confidence = detection.confidence, fallback = fallback)
    }

    /** Matches `ComicPanelDetector.fallbackSingleOrSpread`'s exact 2-half geometry (LTR or RTL order). */
    internal fun isSpreadHalvesFallback(panels: List<NormalizedPanelRect>): Boolean {
        if (panels.size != 2) return false
        fun matches(r: NormalizedPanelRect, l: Float, t: Float, ri: Float, b: Float): Boolean =
            abs(r.left - l) <= 1e-4f && abs(r.top - t) <= 1e-4f &&
                abs(r.right - ri) <= 1e-4f && abs(r.bottom - b) <= 1e-4f
        val isLtr = matches(panels[0], 0f, 0f, 0.52f, 1f) && matches(panels[1], 0.48f, 0f, 1f, 1f)
        val isRtl = matches(panels[0], 0.48f, 0f, 1f, 1f) && matches(panels[1], 0f, 0f, 0.52f, 1f)
        return isLtr || isRtl
    }

    fun runProductionDetector(
        name: String,
        pages: List<BenchmarkPage>,
        pagesPerClass: Int = 0,
        seedBase: Long = 0L,
    ): BenchmarkReport = runProductionDetector(
        name = name,
        pages = pages.asSequence(),
        pagesPerClass = pagesPerClass,
        seedBase = seedBase,
    )

    /**
     * Checks [report] against [baseline]. Returns a list of human-readable regression violations.
     *
     * Fails loudly if:
     * - [BenchmarkBaseline.pagesPerClass] or [BenchmarkBaseline.seedBase] differs from [report].
     * - Any class name in [BenchmarkBaseline.byClass] is unknown.
     * - Any baselined class is missing from [report].
     * - `f1At50`, `areaCoverage`, or `readingOrderAccuracy` drops below `floor - epsilon`.
     * - `wrongZoomRate` rises above `floor + epsilon`.
     */
    fun checkGate(
        report: BenchmarkReport,
        baseline: BenchmarkBaseline,
        epsilon: Float = 0.01f,
    ): List<String> {
        val failures = ArrayList<String>()

        if (report.pagesPerClass != baseline.pagesPerClass) {
            failures += "Suite config mismatch: pagesPerClass=${report.pagesPerClass} != baseline ${baseline.pagesPerClass}"
        }
        if (report.seedBase != baseline.seedBase) {
            failures += "Suite config mismatch: seedBase=${report.seedBase} != baseline ${baseline.seedBase}"
        }

        fun checkOne(label: String, actual: AggregateMetrics, floor: BaselineFloor) {
            if (actual.f1At50 + epsilon < floor.f1At50) {
                failures += "$label F1@50 dropped: ${fmt3(actual.f1At50)} < ${fmt3(floor.f1At50)} (eps=$epsilon)"
            }
            if (actual.areaCoverage + epsilon < floor.areaCoverage) {
                failures += "$label areaCoverage dropped: ${fmt3(actual.areaCoverage)} < ${fmt3(floor.areaCoverage)} (eps=$epsilon)"
            }
            if (actual.readingOrderAccuracy + epsilon < floor.readingOrderAccuracy) {
                failures += "$label readingOrderAccuracy dropped: ${fmt3(actual.readingOrderAccuracy)} < ${fmt3(floor.readingOrderAccuracy)} (eps=$epsilon)"
            }
            if (actual.wrongZoomRate - epsilon > floor.wrongZoomRate) {
                failures += "$label wrongZoomRate rose: ${fmt3(actual.wrongZoomRate)} > ${fmt3(floor.wrongZoomRate)} (eps=$epsilon)"
            }
        }

        checkOne("OVERALL", report.overall, baseline.overall)
        for ((className, floor) in baseline.byClass) {
            val cls = runCatching { ComicLayoutClass.valueOf(className) }.getOrNull()
            if (cls == null) {
                failures += "Unknown layoutClass in baseline: '$className'"
                continue
            }
            val actual = report.byClass[cls]
            if (actual == null) {
                failures += "Baselined layoutClass missing from report: '$className'"
                continue
            }
            if (baseline.pagesPerClass > 0 && actual.pageCount != baseline.pagesPerClass) {
                failures += "${cls.name} pageCount=${actual.pageCount} != baseline pagesPerClass=${baseline.pagesPerClass}"
            }
            checkOne(cls.name, actual, floor)
        }
        return failures
    }

    fun loadBaselineFromResource(resourcePath: String = SYNTHETIC_BASELINE_RESOURCE): BenchmarkBaseline {
        val stream = requireNotNull(PanelBenchmark::class.java.getResourceAsStream(resourcePath)) {
            "Missing benchmark baseline resource: $resourcePath"
        }
        val text = stream.bufferedReader().use { it.readText() }
        return json.decodeFromString(BenchmarkBaseline.serializer(), text)
    }

    fun loadBaselineFromFile(file: File): BenchmarkBaseline? {
        if (!file.isFile) return null
        return json.decodeFromString(BenchmarkBaseline.serializer(), file.readText())
    }

    fun resolveSyntheticBaselineFile(filename: String = "baseline.json"): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val direct = File(cwd, "src/test/resources/panel-bench/$filename")
        if (direct.parentFile?.parentFile?.isDirectory == true) return direct
        return File(cwd, "app/src/test/resources/panel-bench/$filename")
    }

    fun writeBaselineToFile(file: File, baseline: BenchmarkBaseline) {
        file.parentFile?.mkdirs()
        file.writeText(toJson(baseline) + "\n")
    }

    fun buildBaselineFromReport(
        detectorVersion: String,
        report: BenchmarkReport,
    ): BenchmarkBaseline = BenchmarkBaseline(
        detectorVersion = detectorVersion,
        pagesPerClass = report.pagesPerClass,
        seedBase = report.seedBase,
        overall = BaselineFloor(
            f1At50 = round3(report.overall.f1At50),
            areaCoverage = round3(report.overall.areaCoverage),
            readingOrderAccuracy = round3(report.overall.readingOrderAccuracy),
            wrongZoomRate = round3(report.overall.wrongZoomRate),
        ),
        byClass = report.byClass.entries.associate { (cls, m) ->
            cls.name to BaselineFloor(
                f1At50 = round3(m.f1At50),
                areaCoverage = round3(m.areaCoverage),
                readingOrderAccuracy = round3(m.readingOrderAccuracy),
                wrongZoomRate = round3(m.wrongZoomRate),
            )
        },
    )

    fun toJson(baseline: BenchmarkBaseline): String =
        json.encodeToString(BenchmarkBaseline.serializer(), baseline)

    fun formatReport(report: BenchmarkReport): String {
        val sb = StringBuilder()
        sb.appendLine(
            "=== Panel Benchmark Report: ${report.name} (${report.overall.pageCount} pages, " +
                "${fmt1(report.totalElapsedMs)} ms total, mean=${fmt2(report.overall.meanElapsedMs.toFloat())} ms, " +
                "p95=${fmt2(report.overall.p95ElapsedMs.toFloat())} ms) ===",
        )
        sb.appendLine(
            String.format(
                Locale.US,
                "%-26s %3s %6s %6s %6s %6s %6s %6s %6s %6s %4s %4s %8s %7s",
                "CLASS", "N", "R@50", "P@50", "F1@50", "F1@75", "ORDER", "COVER", "FALLBK", "WRONGZ", "OVR", "UND", "CONF", "MS",
            ),
        )
        for ((cls, m) in report.byClass) {
            sb.appendLine(formatRow(cls.name, m))
        }
        sb.appendLine("-".repeat(120))
        sb.appendLine(formatRow("OVERALL", report.overall))
        return sb.toString()
    }

    private fun formatRow(label: String, m: AggregateMetrics): String {
        val confStr = if (m.meanConfidenceOnGoodPages == null && m.meanConfidenceOnBadPages == null) {
            "n/a"
        } else {
            val g = m.meanConfidenceOnGoodPages?.let { fmt2(it) } ?: "-"
            val b = m.meanConfidenceOnBadPages?.let { fmt2(it) } ?: "-"
            "$g/$b"
        }
        return String.format(
            Locale.US,
            "%-26s %3d %6.3f %6.3f %6.3f %6.3f %6.3f %6.3f %6.3f %6.3f %4d %4d %8s %7.2f",
            label,
            m.pageCount,
            m.recallAt50,
            m.precisionAt50,
            m.f1At50,
            m.f1At75,
            m.readingOrderAccuracy,
            m.areaCoverage,
            m.fallbackRate,
            m.wrongZoomRate,
            m.totalOverSplits,
            m.totalUnderSplits,
            confStr,
            m.meanElapsedMs,
        )
    }

    private fun round3(v: Float): Float = kotlin.math.round(v * 1000f) / 1000f
    private fun fmt3(v: Float): String = String.format(Locale.US, "%.3f", v)
    private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
}

package org.hello.reader.feature.reader.panelbench

import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.NormalizedPanelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Part E benchmark gate tests for the Guided Panels engine.
 *
 * To intentionally re-record `app/src/test/resources/panel-bench/baseline.json` (and the local
 * real-page baseline if real pages exist in `~/.cache/hello-review/panel-bench/real/`):
 * ```bash
 * HELLO_PANEL_BENCH_RECORD=1 ./gradlew testDebugUnitTest --tests '*PanelBenchmarkGateTest*'
 * ```
 */
class PanelBenchmarkGateTest {

    companion object {
        private const val PAGES_PER_CLASS = 24
        private const val MAX_RUNTIME_MS = 60_000.0
    }

    @Test
    fun syntheticBenchmarkMeetsBaselineWithinTimeBudget() {
        val pages = SyntheticPageGenerator.generateSuiteSequence(
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.EVAL_SEED_BASE,
        )
        val report = PanelBenchmark.runProductionDetector(
            name = "synthetic-eval",
            pages = pages,
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.EVAL_SEED_BASE,
        )
        println(PanelBenchmark.formatReport(report))

        assertTrue(
            "Benchmark exceeded 60s JVM budget: ${report.totalElapsedMs} ms",
            report.totalElapsedMs <= MAX_RUNTIME_MS,
        )

        if (PanelBenchmark.isRecordMode()) {
            val outFile = PanelBenchmark.resolveSyntheticBaselineFile()
            val recorded = PanelBenchmark.buildBaselineFromReport(detectorVersion = PanelBenchmark.CURRENT_DETECTOR_VERSION, report = report)
            PanelBenchmark.writeBaselineToFile(outFile, recorded)
            println("Recorded synthetic baseline to ${outFile.absolutePath}")
            return
        }

        val baseline = PanelBenchmark.loadBaselineFromResource()
        val violations = PanelBenchmark.checkGate(report = report, baseline = baseline)
        assertTrue(
            "Synthetic benchmark regressed below baseline:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun syntheticHoldoutBenchmarkMeetsBaselineWithinTimeBudget() {
        val pages = SyntheticPageGenerator.generateSuiteSequence(
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.HOLDOUT_SEED_BASE,
        )
        val report = PanelBenchmark.runProductionDetector(
            name = "synthetic-holdout",
            pages = pages,
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.HOLDOUT_SEED_BASE,
        )
        println(PanelBenchmark.formatReport(report))

        assertTrue(
            "Holdout benchmark exceeded 60s JVM budget: ${report.totalElapsedMs} ms",
            report.totalElapsedMs <= MAX_RUNTIME_MS,
        )

        if (PanelBenchmark.isRecordMode()) {
            val outFile = PanelBenchmark.resolveSyntheticBaselineFile("baseline-holdout.json")
            val recorded = PanelBenchmark.buildBaselineFromReport(detectorVersion = PanelBenchmark.CURRENT_DETECTOR_VERSION, report = report)
            PanelBenchmark.writeBaselineToFile(outFile, recorded)
            println("Recorded synthetic holdout baseline to ${outFile.absolutePath}")
            return
        }

        val baseline = PanelBenchmark.loadBaselineFromResource(PanelBenchmark.SYNTHETIC_HOLDOUT_BASELINE_RESOURCE)
        val violations = PanelBenchmark.checkGate(report = report, baseline = baseline)
        assertTrue(
            "Synthetic holdout benchmark regressed below baseline:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun degradedDetectorFailsBenchmarkGate() {
        val pages = SyntheticPageGenerator.generateSuiteSequence(
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.EVAL_SEED_BASE,
        )
        val baseline = PanelBenchmark.loadBaselineFromResource()
        val degradedReport = PanelBenchmark.run(
            name = "degraded-overview-only",
            pages = pages,
            pagesPerClass = PAGES_PER_CLASS,
            seedBase = SyntheticPageGenerator.EVAL_SEED_BASE,
        ) {
            DetectionResult(
                panels = listOf(ComicPanelDetector.FULL_PAGE_OVERVIEW),
                confidence = null,
                fallback = FallbackKind.FULL_PAGE,
            )
        }
        val violations = PanelBenchmark.checkGate(report = degradedReport, baseline = baseline)
        assertTrue(
            "Expected degraded detector to fail benchmark gate, but it passed!",
            violations.isNotEmpty(),
        )
    }

    @Test
    fun checkGate_failsWhenWrongZoomRateRises() {
        val baseFloor = BaselineFloor(
            f1At50 = 0.80f,
            areaCoverage = 0.95f,
            readingOrderAccuracy = 0.90f,
            wrongZoomRate = 0.10f,
        )
        val baseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = baseFloor,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT.name to baseFloor),
        )
        val agg = AggregateMetrics(
            pageCount = 4,
            recallAt50 = 0.85f,
            precisionAt50 = 0.85f,
            f1At50 = 0.85f,
            recallAt75 = 0.80f,
            precisionAt75 = 0.80f,
            f1At75 = 0.80f,
            readingOrderAccuracy = 0.95f,
            areaCoverage = 0.98f,
            totalOverSplits = 0,
            totalUnderSplits = 0,
            fallbackRate = 0.0f,
            wrongZoomRate = 0.25f, // rose above 0.10 + 0.01
            meanConfidenceOnGoodPages = null,
            meanConfidenceOnBadPages = null,
            meanElapsedMs = 1.0,
            p95ElapsedMs = 1.0,
        )
        val report = BenchmarkReport(
            name = "wz-rise",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = agg,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT to agg),
            pages = emptyList(),
            totalElapsedMs = 4.0,
        )
        val violations = PanelBenchmark.checkGate(report, baseline)
        assertTrue(
            "Expected wrongZoomRate violation, got: $violations",
            violations.any { it.contains("wrongZoomRate rose") },
        )
    }

    @Test
    fun checkGate_failsOnMissingClassUnknownClassAndConfigMismatch() {
        val floor = BaselineFloor(0.5f, 0.5f, 0.5f, 0.5f)
        val okAgg = AggregateMetrics(
            pageCount = 4,
            recallAt50 = 1f,
            precisionAt50 = 1f,
            f1At50 = 1f,
            recallAt75 = 1f,
            precisionAt75 = 1f,
            f1At75 = 1f,
            readingOrderAccuracy = 1f,
            areaCoverage = 1f,
            totalOverSplits = 0,
            totalUnderSplits = 0,
            fallbackRate = 0f,
            wrongZoomRate = 0f,
            meanConfidenceOnGoodPages = null,
            meanConfidenceOnBadPages = null,
            meanElapsedMs = 1.0,
            p95ElapsedMs = 1.0,
        )

        // (a) Baselined class missing from report
        val missingClassBaseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = floor,
            byClass = mapOf(
                ComicLayoutClass.CLEAN_GRID_LIGHT.name to floor,
                ComicLayoutClass.MANGA_RTL.name to floor,
            ),
        )
        val reportMissingManga = BenchmarkReport(
            name = "missing",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = okAgg,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT to okAgg),
            pages = emptyList(),
            totalElapsedMs = 4.0,
        )
        val vMissing = PanelBenchmark.checkGate(reportMissingManga, missingClassBaseline)
        assertTrue("Expected missing class violation, got: $vMissing", vMissing.any { it.contains("missing from report") })

        // (b) Unknown class name in baseline
        val unknownClassBaseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = floor,
            byClass = mapOf("DOES_NOT_EXIST" to floor),
        )
        val vUnknown = PanelBenchmark.checkGate(reportMissingManga, unknownClassBaseline)
        assertTrue("Expected unknown class violation, got: $vUnknown", vUnknown.any { it.contains("Unknown layoutClass") })

        // (c) pagesPerClass mismatch
        val wrongPagesBaseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 24,
            seedBase = 100L,
            overall = floor,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT.name to floor),
        )
        val vPages = PanelBenchmark.checkGate(reportMissingManga, wrongPagesBaseline)
        assertTrue("Expected pagesPerClass mismatch violation, got: $vPages", vPages.any { it.contains("pagesPerClass") })

        // (d) seedBase mismatch
        val wrongSeedBaseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 4,
            seedBase = 999L,
            overall = floor,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT.name to floor),
        )
        val vSeed = PanelBenchmark.checkGate(reportMissingManga, wrongSeedBaseline)
        assertTrue("Expected seedBase mismatch violation, got: $vSeed", vSeed.any { it.contains("seedBase") })

        // (e) Class pageCount mismatch even when report.pagesPerClass matches baseline.pagesPerClass
        val shortClassReport = BenchmarkReport(
            name = "short-class",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = okAgg.copy(pageCount = 2),
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT to okAgg.copy(pageCount = 2)),
            pages = emptyList(),
            totalElapsedMs = 2.0,
        )
        val matchingConfigBaseline = BenchmarkBaseline(
            detectorVersion = "v1",
            pagesPerClass = 4,
            seedBase = 100L,
            overall = floor,
            byClass = mapOf(ComicLayoutClass.CLEAN_GRID_LIGHT.name to floor),
        )
        val vPageCount = PanelBenchmark.checkGate(shortClassReport, matchingConfigBaseline)
        assertTrue(
            "Expected per-class pageCount mismatch violation, got: $vPageCount",
            vPageCount.any { it.contains("pageCount=2 != baseline pagesPerClass=4") },
        )
    }

    @Test
    fun runProductionDetector_tagsSpreadHalvesFallbackAndNotWrongZoom() {
        val w = 840
        val h = 560
        val uniformGray = IntArray(w * h) { 0xFF808080.toInt() }
        val gtPanels = listOf(
            NormalizedPanelRect(0.05f, 0.05f, 0.45f, 0.45f),
            NormalizedPanelRect(0.05f, 0.55f, 0.45f, 0.95f),
            NormalizedPanelRect(0.55f, 0.05f, 0.95f, 0.45f),
            NormalizedPanelRect(0.55f, 0.55f, 0.95f, 0.95f),
        )
        val ltrSpread = BenchmarkPage(
            id = "featureless-spread-ltr",
            layoutClass = ComicLayoutClass.SPLASH_AND_SPREAD,
            width = w,
            height = h,
            isRtl = false,
            groundTruthPanels = gtPanels,
            pixels = uniformGray,
        )
        val rtlSpread = ltrSpread.copy(id = "featureless-spread-rtl", isRtl = true)

        val report = PanelBenchmark.runProductionDetector(
            name = "spread-fallback-check",
            pages = listOf(ltrSpread, rtlSpread),
        )
        assertEquals(2, report.pages.size)
        for (pm in report.pages) {
            assertTrue("Expected ${pm.pageId} to be tagged as fallback", pm.isFallback)
            assertFalse("Expected ${pm.pageId} fallback NOT to be counted as wrongZoom", pm.wrongZoom)
        }
        assertEquals(1.0f, report.overall.fallbackRate, 1e-6f)
        assertEquals(0.0f, report.overall.wrongZoomRate, 1e-6f)
    }

    @Test
    fun realPageBenchmarkReportedSeparately() {
        val realDir = RealPageSet.defaultDirectory()
        val realPages = RealPageSet.loadAll(realDir)
        Assume.assumeTrue(
            "No local real comic pages found in ${realDir.absolutePath} (skipping cleanly on clean checkout)",
            realPages.isNotEmpty(),
        )

        val report = PanelBenchmark.runProductionDetector(
            name = "real",
            pages = realPages,
            pagesPerClass = 0,
            seedBase = 0L,
        )
        println(PanelBenchmark.formatReport(report))

        val baselineFile = RealPageSet.localBaselineFile(realDir)
        if (PanelBenchmark.isRecordMode()) {
            val recorded = PanelBenchmark.buildBaselineFromReport(detectorVersion = PanelBenchmark.CURRENT_DETECTOR_VERSION, report = report)
            PanelBenchmark.writeBaselineToFile(baselineFile, recorded)
            println("Recorded local real-page baseline to ${baselineFile.absolutePath}")
            return
        }

        val localBaseline = PanelBenchmark.loadBaselineFromFile(baselineFile)
        if (localBaseline != null) {
            val violations = PanelBenchmark.checkGate(report = report, baseline = localBaseline)
            assertTrue(
                "Real-page benchmark regressed below local baseline:\n${violations.joinToString("\n")}",
                violations.isEmpty(),
            )
        }
    }
}

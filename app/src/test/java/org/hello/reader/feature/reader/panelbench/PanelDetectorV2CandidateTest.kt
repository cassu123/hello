package org.hello.reader.feature.reader.panelbench

import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.panels.CandidateMethod
import org.hello.reader.feature.reader.panels.PanelFeatureExtractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step 3 unit tests and candidate-method ablation (mutation) proofs.
 *
 * Each ablation test disables one new Part B2 candidate method and asserts that at least one
 * layout class drops materially in F1@50 on the train split (`TRAIN_SEED_BASE`), proving every
 * candidate generator earns its place.
 */
class PanelDetectorV2CandidateTest {

    private fun runWithMethods(
        pages: List<BenchmarkPage>,
        methods: Set<CandidateMethod>,
    ): BenchmarkReport = PanelBenchmark.run(
        name = "ablation-${methods.size}",
        pages = pages,
    ) { page ->
        // Candidate methods are judged on the layout the detector chooses, before the Step 4
        // confidence gate (which would turn most wrong dark-art layouts into the full page anyway).
        val detected = ComicPanelDetector.detectDetailed(
            width = page.width,
            height = page.height,
            isRtl = page.isRtl,
            enabledMethods = methods,
            applyConfidenceGate = false,
            pixelRgbAt = page::pixelRgbAt,
        ).chosenPanels
        val fallback = when {
            detected.size == 1 && detected[0].isOverview -> FallbackKind.FULL_PAGE
            PanelBenchmark.isSpreadHalvesFallback(detected) -> FallbackKind.SPREAD_HALVES
            else -> null
        }
        DetectionResult(panels = detected, confidence = null, fallback = fallback)
    }

    @Test
    fun softValleyXyCut_earnsItsPlace() {
        val pages = (0 until 12).map { i ->
            SyntheticPageGenerator.generatePage(
                ComicLayoutClass.NOISY_AND_SKEWED,
                SyntheticPageGenerator.TRAIN_SEED_BASE + 8_000L + i,
                index = i,
            )
        }
        val full = runWithMethods(pages, CandidateMethod.entries.toSet())
        val withoutSoft = runWithMethods(pages, CandidateMethod.entries.toSet() - CandidateMethod.SOFT_VALLEY_XY_CUT)
        println("Ablation SOFT_VALLEY_XY_CUT on NOISY_AND_SKEWED (train): full=${full.overall.f1At50}, without=${withoutSoft.overall.f1At50}")
        assertTrue(
            "Disabling SOFT_VALLEY_XY_CUT must drop NOISY_AND_SKEWED F1@50 " +
                "(full=${full.overall.f1At50}, without=${withoutSoft.overall.f1At50})",
            full.overall.f1At50 > withoutSoft.overall.f1At50 + 0.05f,
        )
    }

    @Test
    fun connectedComponents_earnsItsPlace() {
        val pages = (0 until 12).map { i ->
            SyntheticPageGenerator.generatePage(
                ComicLayoutClass.BORDERLESS_AND_SLANTED,
                SyntheticPageGenerator.TRAIN_SEED_BASE + 7_000L + i,
                index = i,
            )
        }
        val full = runWithMethods(pages, CandidateMethod.entries.toSet())
        val withoutCc = runWithMethods(pages, CandidateMethod.entries.toSet() - CandidateMethod.CONNECTED_COMPONENTS)
        println("Ablation CONNECTED_COMPONENTS on BORDERLESS_AND_SLANTED (train): full=${full.overall.f1At50}, without=${withoutCc.overall.f1At50}")
        assertTrue(
            "Disabling CONNECTED_COMPONENTS must drop BORDERLESS_AND_SLANTED F1@50 " +
                "(full=${full.overall.f1At50}, without=${withoutCc.overall.f1At50})",
            full.overall.f1At50 > withoutCc.overall.f1At50 + 0.02f,
        )
    }

    @Test
    fun borderLineBoxes_earnsItsPlace() {
        val pages = (0 until 12).map { i ->
            SyntheticPageGenerator.generatePage(
                ComicLayoutClass.DARK_ART_ON_DARK_GUTTER,
                SyntheticPageGenerator.TRAIN_SEED_BASE + 3_000L + i,
                index = i,
            )
        }
        val full = runWithMethods(pages, CandidateMethod.entries.toSet())
        val withoutBorder = runWithMethods(pages, CandidateMethod.entries.toSet() - CandidateMethod.BORDER_LINE_BOXES)
        println("Ablation BORDER_LINE_BOXES on DARK_ART_ON_DARK_GUTTER (train): full=${full.overall.f1At50}, without=${withoutBorder.overall.f1At50}")
        assertTrue(
            "Disabling BORDER_LINE_BOXES must drop DARK_ART_ON_DARK_GUTTER F1@50 " +
                "(full=${full.overall.f1At50}, without=${withoutBorder.overall.f1At50})",
            full.overall.f1At50 > withoutBorder.overall.f1At50 + 0.02f,
        )
    }

    @Test
    fun framedWhiteSky_doesNotSplitOnHoldoutSeed() {
        val pages = (0 until 24).map { i ->
            SyntheticPageGenerator.generatePage(
                ComicLayoutClass.FRAMED_WHITE_SKY,
                77_000L + ComicLayoutClass.FRAMED_WHITE_SKY.ordinal * 1_000L + i,
                index = i,
            )
        }
        val rep = runWithMethods(pages, CandidateMethod.entries.toSet())
        for (pm in rep.pages.filter { it.wrongZoom || it.f1At50 < 1.0f }) {
            val p = pages.first { it.id == pm.pageId }
            val f = PanelFeatureExtractor.extract(p.width, p.height, p::pixelRgbAt)
            val props = org.hello.reader.feature.reader.panels.PanelCandidateGenerators.generateAll(f, p.isRtl)
            println("FRAMED_WHITE_SKY fail ${pm.pageId}: gt=${pm.groundTruthCount} det=${pm.detectedCount} f1=${pm.f1At50} tol=${f.gutterTolerance} props=${props.map { "${it.method}:${it.panels.size}" }}")
        }
        assertTrue(
            "FRAMED_WHITE_SKY must keep F1@50 == 1.0 and wrongZoomRate == 0.0 (got F1=${rep.overall.f1At50}, wz=${rep.overall.wrongZoomRate})",
            rep.overall.f1At50 >= 0.999f && rep.overall.wrongZoomRate == 0f,
        )
    }

    @Test
    fun areaMaxPoolDownsampler_preservesThinOnePixelBorder() {
        val w = 480
        val h = 720
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val features = PanelFeatureExtractor.extract(w, h) { x, y ->
            if ((x == 60 || x == 420) && y in 60..660) black
            else if ((y == 60 || y == 660) && x in 60..420) black
            else white
        }
        val gxLeft = (60 * features.gw) / w
        val gyTop = (60 * features.gh) / h
        val gyBot = (660 * features.gh) / h
        var borderHits = 0
        var total = 0
        for (gy in gyTop..gyBot) {
            total++
            if (features.cellContrast[gy * features.gw + gxLeft] >= 200) borderHits++
        }
        assertTrue(
            "Max-pool contrast must preserve a 1-px vertical border across downsampling ($borderHits/$total)",
            borderHits >= (total * 0.90f).toInt(),
        )
    }

    @Test
    fun prosePreGuard_identifiesTextOnlyPageAndNotComicGrid() {
        val textPage = SyntheticPageGenerator.generatePage(
            ComicLayoutClass.TEXT_ONLY_PAGE,
            SyntheticPageGenerator.TRAIN_SEED_BASE + 12_000L,
            index = 0,
        )
        val textFeatures = PanelFeatureExtractor.extract(textPage.width, textPage.height, textPage::pixelRgbAt)
        assertTrue("Expected prose text page to trigger pre-guard", PanelFeatureExtractor.isProseTextPage(textFeatures))

        val comicPage = SyntheticPageGenerator.generatePage(
            ComicLayoutClass.CLEAN_GRID_LIGHT,
            SyntheticPageGenerator.TRAIN_SEED_BASE,
            index = 0,
        )
        val comicFeatures = PanelFeatureExtractor.extract(comicPage.width, comicPage.height, comicPage::pixelRgbAt)
        assertFalse("Comic grid must not trigger prose pre-guard", PanelFeatureExtractor.isProseTextPage(comicFeatures))
    }
}

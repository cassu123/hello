package org.hello.reader.feature.reader.panelbench

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.hello.reader.feature.reader.NormalizedPanelRect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PanelMetricsTest {

    @Test
    fun iou_handComputedExactValues() {
        val a = NormalizedPanelRect(0.0f, 0.0f, 0.5f, 0.5f) // area = 0.25
        val b = NormalizedPanelRect(0.3f, 0.0f, 0.8f, 0.5f) // area = 0.25; inter = 0.10; union = 0.40
        assertEquals(0.25f, PanelMetrics.iou(a, b), 1e-6f)

        assertEquals(1.0f, PanelMetrics.iou(a, a), 1e-6f)

        val disjoint = NormalizedPanelRect(0.6f, 0.6f, 0.9f, 0.9f)
        assertEquals(0.0f, PanelMetrics.iou(a, disjoint), 1e-6f)
    }

    @Test
    fun matchPanels_isStrictlyOneToOne_onGroundTruthSide() {
        val gt = listOf(NormalizedPanelRect(0.1f, 0.1f, 0.5f, 0.5f))
        val det = listOf(
            NormalizedPanelRect(0.1f, 0.1f, 0.5f, 0.5f),
            NormalizedPanelRect(0.11f, 0.11f, 0.49f, 0.49f),
        )
        val matches = PanelMetrics.matchPanels(gt, det, iouThreshold = 0.50f)
        assertEquals(1, matches.size)
        assertEquals(0 to 0, matches.first())
    }

    @Test
    fun matchPanels_isStrictlyOneToOne_onDetectionSide() {
        // Single detection overlaps BOTH ground-truth boxes at IoU >= 0.50; must match at most 1 GT.
        val gt = listOf(
            NormalizedPanelRect(0.00f, 0.0f, 0.50f, 1.0f),
            NormalizedPanelRect(0.05f, 0.0f, 0.55f, 1.0f),
        )
        val det = listOf(
            NormalizedPanelRect(0.02f, 0.0f, 0.52f, 1.0f),
        )
        assertTrue(PanelMetrics.iou(gt[0], det[0]) >= 0.50f)
        assertTrue(PanelMetrics.iou(gt[1], det[0]) >= 0.50f)

        val matches = PanelMetrics.matchPanels(gt, det, iouThreshold = 0.50f)
        assertEquals("A single detection must not match two ground-truth boxes", 1, matches.size)
        assertEquals(0 to 0, matches.first())
    }

    @Test
    fun readingOrderAccuracy_handComputedPairs() {
        assertEquals(1.0f, PanelMetrics.readingOrderAccuracy(listOf(0 to 0, 1 to 1, 2 to 2), 3), 1e-6f)
        assertEquals(2f / 3f, PanelMetrics.readingOrderAccuracy(listOf(0 to 0, 1 to 2, 2 to 1), 3), 1e-6f)
        assertEquals(0.0f, PanelMetrics.readingOrderAccuracy(listOf(0 to 2, 1 to 1, 2 to 0), 3), 1e-6f)
        assertEquals(1.0f, PanelMetrics.readingOrderAccuracy(listOf(0 to 0), 1), 1e-6f)
    }

    @Test
    fun areaCoverage_doesNotDoubleCountOverlappingDetections() {
        val gt = listOf(NormalizedPanelRect(0.0f, 0.0f, 1.0f, 1.0f))
        val det = listOf(
            NormalizedPanelRect(0.0f, 0.0f, 0.5f, 1.0f),
            NormalizedPanelRect(0.0f, 0.0f, 0.5f, 1.0f),
        )
        assertEquals(0.5f, PanelMetrics.areaCoverage(gt, det), 1e-6f)
    }

    @Test
    fun countSplits_detectsOverSplitsAndUnderSplits() {
        val gtSplit = listOf(NormalizedPanelRect(0.0f, 0.0f, 1.0f, 1.0f))
        val detTwoHalves = listOf(
            NormalizedPanelRect(0.0f, 0.0f, 0.48f, 1.0f),
            NormalizedPanelRect(0.52f, 0.0f, 1.0f, 1.0f),
        )
        assertEquals(1 to 0, PanelMetrics.countSplits(gtSplit, detTwoHalves))

        val gtTwoPanels = listOf(
            NormalizedPanelRect(0.0f, 0.0f, 0.48f, 1.0f),
            NormalizedPanelRect(0.52f, 0.0f, 1.0f, 1.0f),
        )
        val detMerged = listOf(NormalizedPanelRect(0.0f, 0.0f, 1.0f, 1.0f))
        assertEquals(0 to 1, PanelMetrics.countSplits(gtTwoPanels, detMerged))
    }

    @Test
    fun fallbackAndWrongZoom_handComputedValues() {
        val page = BenchmarkPage(
            id = "p-fb",
            layoutClass = ComicLayoutClass.CLEAN_GRID_LIGHT,
            width = 10,
            height = 10,
            isRtl = false,
            groundTruthPanels = listOf(
                NormalizedPanelRect(0.0f, 0.0f, 0.48f, 1.0f),
                NormalizedPanelRect(0.52f, 0.0f, 1.0f, 1.0f),
            ),
            pixels = IntArray(100),
        )

        // 1) Safe full-page fallback: F1@50 is 0, but isFallback=true so wrongZoom MUST be false.
        val mFallback = PanelMetrics.evaluatePage(
            page = page,
            result = DetectionResult(
                panels = listOf(NormalizedPanelRect(0f, 0f, 1f, 1f, isOverview = true)),
                fallback = FallbackKind.FULL_PAGE,
            ),
            elapsedMs = 1.0,
        )
        assertTrue(mFallback.isFallback)
        assertFalse(mFallback.wrongZoom)

        // 2) Confident wrong zoom: no fallback, bad F1@50 => wrongZoom=true.
        val mWrongF1 = PanelMetrics.evaluatePage(
            page = page,
            result = DetectionResult(
                panels = listOf(NormalizedPanelRect(0.0f, 0.0f, 1.0f, 1.0f)),
                fallback = null,
            ),
            elapsedMs = 1.0,
        )
        assertFalse(mWrongF1.isFallback)
        assertTrue(mWrongF1.wrongZoom)

        // 3) Low coverage (< 0.95) even if F1@50 == 1.0: two panels shrunk to 0.80 height => coverage ~0.80 => wrongZoom=true.
        val mLowCov = PanelMetrics.evaluatePage(
            page = page,
            result = DetectionResult(
                panels = listOf(
                    NormalizedPanelRect(0.0f, 0.0f, 0.48f, 0.80f),
                    NormalizedPanelRect(0.52f, 0.0f, 1.0f, 0.80f),
                ),
                fallback = null,
            ),
            elapsedMs = 1.0,
        )
        assertEquals(1.0f, mLowCov.f1At50, 1e-6f)
        assertTrue(mLowCov.areaCoverage < 0.95f)
        assertTrue(mLowCov.wrongZoom)

        // 4) Clean accurate detection: isFallback=false, wrongZoom=false.
        val mGood = PanelMetrics.evaluatePage(
            page = page,
            result = DetectionResult(
                panels = page.groundTruthPanels,
                fallback = null,
            ),
            elapsedMs = 1.0,
        )
        assertFalse(mGood.isFallback)
        assertFalse(mGood.wrongZoom)

        val agg = PanelMetrics.aggregate(listOf(mFallback, mWrongF1, mLowCov, mGood))
        assertEquals(0.25f, agg.fallbackRate, 1e-6f)
        assertEquals(0.50f, agg.wrongZoomRate, 1e-6f)
    }

    @Test
    fun aggregate_handlesNullAndPopulatedConfidence() {
        val dummyPage = BenchmarkPage(
            id = "p1",
            layoutClass = ComicLayoutClass.CLEAN_GRID_LIGHT,
            width = 10,
            height = 10,
            isRtl = false,
            groundTruthPanels = listOf(NormalizedPanelRect(0f, 0f, 1f, 1f)),
            pixels = IntArray(100),
        )
        val mNull = PanelMetrics.evaluatePage(
            dummyPage,
            DetectionResult(listOf(NormalizedPanelRect(0f, 0f, 1f, 1f)), confidence = null),
            elapsedMs = 1.0,
        )
        val aggNull = PanelMetrics.aggregate(listOf(mNull))
        assertNull(aggNull.meanConfidenceOnGoodPages)
        assertNull(aggNull.meanConfidenceOnBadPages)

        val mGood = PanelMetrics.evaluatePage(
            dummyPage,
            DetectionResult(listOf(NormalizedPanelRect(0f, 0f, 1f, 1f)), confidence = 0.9f),
            elapsedMs = 1.0,
        )
        val mBad = PanelMetrics.evaluatePage(
            dummyPage,
            DetectionResult(emptyList(), confidence = 0.2f),
            elapsedMs = 2.0,
        )
        val agg = PanelMetrics.aggregate(listOf(mGood, mBad))
        assertEquals(0.9f, agg.meanConfidenceOnGoodPages!!, 1e-5f)
        assertEquals(0.2f, agg.meanConfidenceOnBadPages!!, 1e-5f)
    }

    @Test
    fun evaluatePage_usesInjectedMetricFns() {
        val page = BenchmarkPage(
            id = "inj",
            layoutClass = ComicLayoutClass.CLEAN_GRID_LIGHT,
            width = 10,
            height = 10,
            isRtl = false,
            groundTruthPanels = listOf(
                NormalizedPanelRect(0.0f, 0.0f, 0.45f, 1.0f),
                NormalizedPanelRect(0.55f, 0.0f, 1.0f, 1.0f),
            ),
            pixels = IntArray(100),
        )
        val reversedDet = DetectionResult(
            panels = listOf(
                NormalizedPanelRect(0.55f, 0.0f, 1.0f, 1.0f),
                NormalizedPanelRect(0.0f, 0.0f, 0.45f, 1.0f),
            ),
            confidence = null,
        )
        val realMetrics = PanelMetrics.evaluatePage(page, reversedDet, elapsedMs = 0.5)
        assertEquals(1.0f, realMetrics.f1At50, 1e-6f)
        assertEquals(0.0f, realMetrics.readingOrderAccuracy, 1e-6f)

        val zeroIou = PanelMetrics.evaluatePage(
            page = page,
            result = reversedDet,
            elapsedMs = 0.5,
            iouFn = { _, _ -> 0.0f },
        )
        assertEquals(0.0f, zeroIou.f1At50, 1e-6f)

        val forcedOrder = PanelMetrics.evaluatePage(
            page = page,
            result = reversedDet,
            elapsedMs = 0.5,
            orderFn = { _, _ -> 1.0f },
        )
        assertEquals(1.0f, forcedOrder.readingOrderAccuracy, 1e-6f)
    }

    @Test
    fun realPageSet_loadsValidPairSkipsBaselineAndHandlesMissingDir() {
        val tempDir = makeReviewTempDir("real-page-valid")
        try {
            assertTrue(RealPageSet.loadAll(tempDir).isEmpty())

            tempDir.mkdirs()
            val rgbBytes = byteArrayOf(
                255.toByte(), 0, 0,
                0, 255.toByte(), 0,
                0, 0, 255.toByte(),
                255.toByte(), 255.toByte(), 255.toByte(),
            )
            File(tempDir, "sample.rgb").writeBytes(rgbBytes)
            File(tempDir, "sample.json").writeText(
                """
                {
                  "id": "sample-p01",
                  "width": 2,
                  "height": 2,
                  "isRtl": true,
                  "layoutClass": "MANGA_RTL",
                  "panels": [
                    { "left": 0.0, "top": 0.0, "right": 1.0, "bottom": 1.0 }
                  ]
                }
                """.trimIndent(),
            )
            File(tempDir, RealPageSet.BASELINE_FILENAME).writeText("""{"detectorVersion":"v1"}""")

            val loaded = RealPageSet.loadAll(tempDir)
            assertEquals(1, loaded.size)
            val page = loaded.first()
            assertEquals("sample-p01", page.id)
            assertEquals(ComicLayoutClass.MANGA_RTL, page.layoutClass)
            assertTrue(page.isRtl)
            assertEquals(0xFFFF0000.toInt(), page.pixelRgbAt(0, 0))
            assertEquals(0xFF00FF00.toInt(), page.pixelRgbAt(1, 0))
            assertEquals(0xFF0000FF.toInt(), page.pixelRgbAt(0, 1))
            assertEquals(0xFFFFFFFF.toInt(), page.pixelRgbAt(1, 1))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun realPageSet_rejectsMalformedAnnotationsWithFileAndReason() {
        val tempDir = makeReviewTempDir("real-page-malformed")
        tempDir.mkdirs()
        try {
            val validRgb = ByteArray(2 * 2 * 3)

            fun assertFailsWith(filename: String, jsonText: String, rgbBytes: ByteArray?, expectedSnippet: String) {
                val sub = File(tempDir, filename.removeSuffix(".json"))
                sub.mkdirs()
                val meta = File(sub, filename)
                meta.writeText(jsonText)
                if (rgbBytes != null) {
                    File(sub, filename.removeSuffix(".json") + ".rgb").writeBytes(rgbBytes)
                }
                try {
                    RealPageSet.loadAll(sub)
                    fail("Expected $filename to throw IllegalArgumentException containing '$expectedSnippet'")
                } catch (e: IllegalArgumentException) {
                    val msg = e.message.orEmpty()
                    assertTrue("Error should name file '$filename', got: $msg", msg.contains(filename))
                    assertTrue("Error should mention '$expectedSnippet', got: $msg", msg.contains(expectedSnippet, ignoreCase = true))
                }
            }

            // 1) Parse error
            assertFailsWith("bad_json.json", "{ not valid json", validRgb, "parse")

            // 2) Missing required layoutClass
            assertFailsWith(
                "missing_class.json",
                """{"id":"p1","width":2,"height":2,"panels":[{"left":0,"top":0,"right":1,"bottom":1}]}""",
                validRgb,
                "layoutClass",
            )

            // 3) Unknown layoutClass
            assertFailsWith(
                "unknown_class.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"BOGUS_CLASS","panels":[{"left":0,"top":0,"right":1,"bottom":1}]}""",
                validRgb,
                "BOGUS_CLASS",
            )

            // 4) Empty panels
            assertFailsWith(
                "empty_panels.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"MANGA_RTL","panels":[]}""",
                validRgb,
                "panels",
            )

            // 5) Inverted coordinates (left >= right)
            assertFailsWith(
                "inverted_coords.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"MANGA_RTL","panels":[{"left":0.6,"top":0.0,"right":0.4,"bottom":1.0}]}""",
                validRgb,
                "invalid coordinates",
            )

            // 6) Out-of-bounds coordinates (> 1.0)
            assertFailsWith(
                "oob_coords.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"MANGA_RTL","panels":[{"left":0.0,"top":0.0,"right":1.2,"bottom":1.0}]}""",
                validRgb,
                "invalid coordinates",
            )

            // 7) Missing .rgb file
            assertFailsWith(
                "missing_rgb.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"MANGA_RTL","panels":[{"left":0,"top":0,"right":1,"bottom":1}]}""",
                null,
                "missing RGB",
            )

            // 8) .rgb byte size mismatch
            assertFailsWith(
                "bad_size.json",
                """{"id":"p1","width":2,"height":2,"layoutClass":"MANGA_RTL","panels":[{"left":0,"top":0,"right":1,"bottom":1}]}""",
                ByteArray(5),
                "size",
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun syntheticPageGenerator_isDeterministicPerSeedAcrossAllClasses() {
        for ((idx, cls) in ComicLayoutClass.entries.withIndex()) {
            val seed = SyntheticPageGenerator.EVAL_SEED_BASE + idx * 100L
            val a = SyntheticPageGenerator.generatePage(cls, seed, index = 0)
            val b = SyntheticPageGenerator.generatePage(cls, seed, index = 0)
            assertEquals(a.id, b.id)
            assertEquals(a.groundTruthPanels, b.groundTruthPanels)
            assertArrayEquals("Pixels must be deterministic for $cls", a.pixels, b.pixels)
        }
    }

    @Test
    fun skewTransform_isExactInverseOfToSource() {
        val points = listOf(
            240.0 to 360.0,
            340.0 to 360.0,
            50.0 to 120.0,
            430.0 to 690.0,
        )
        for (angleDeg in listOf(1.2, -1.4, 30.0, -45.0)) {
            val t = SyntheticPageGenerator.SkewTransform(angleDeg * PI / 180.0, cx = 240.0, cy = 360.0)
            for ((px, py) in points) {
                val (dx, dy) = t.toDest(px, py)
                val (rx, ry) = t.toSource(dx, dy)
                assertEquals("toSource(toDest(x)) failed for angle=$angleDeg", px, rx, 1e-6)
                assertEquals("toSource(toDest(y)) failed for angle=$angleDeg", py, ry, 1e-6)

                val (sx, sy) = t.toSource(px, py)
                val (dx2, dy2) = t.toDest(sx, sy)
                assertEquals("toDest(toSource(x)) failed for angle=$angleDeg", px, dx2, 1e-6)
                assertEquals("toDest(toSource(y)) failed for angle=$angleDeg", py, dy2, 1e-6)
            }
        }
    }

    @Test
    fun skewTransform_rotatesInExpectedDirection() {
        // For theta = +30 deg, toSource samples R(+30) * (dest - c) + c, so the rendered image
        // rotates by -30 deg in math coordinates (+30 deg clockwise in y-down image coordinates).
        // A source point 100 px right of centre (340, 360) must land at (240 + 100*cos(30), 360 + 100*sin(30)).
        val theta = PI / 6.0
        val cx = 240.0
        val cy = 360.0
        val t = SyntheticPageGenerator.SkewTransform(theta, cx = cx, cy = cy)

        val (destX, destY) = t.toDest(cx + 100.0, cy)
        assertEquals(cx + 100.0 * cos(theta), destX, 1e-6)
        assertEquals(cy + 100.0 * sin(theta), destY, 1e-6)
        assertTrue("For theta > 0, point right of centre must move down (destY > cy)", destY > cy)
    }

    @Test
    fun syntheticPageGenerator_noisyAndSkewedRotatesGroundTruthBoxes() {
        val seed = SyntheticPageGenerator.EVAL_SEED_BASE + 55L
        val clean = SyntheticPageGenerator.generatePage(ComicLayoutClass.CLEAN_GRID_LIGHT, seed, index = 0)
        val skewed = SyntheticPageGenerator.generatePage(ComicLayoutClass.NOISY_AND_SKEWED, seed, index = 0)
        assertEquals(clean.groundTruthPanels.size, skewed.groundTruthPanels.size)
        assertNotEquals(
            "NOISY_AND_SKEWED ground truth boxes must reflect the rotation transform",
            clean.groundTruthPanels,
            skewed.groundTruthPanels,
        )
        // Rotated AABB of a rectangle must be strictly wider and taller than the unrotated rectangle
        val c0 = clean.groundTruthPanels.first()
        val s0 = skewed.groundTruthPanels.first()
        assertTrue((s0.right - s0.left) > (c0.right - c0.left))
        assertTrue((s0.bottom - s0.top) > (c0.bottom - c0.top))
    }

    @Test
    fun syntheticPageGenerator_insetOrderMatchesPositionRule() {
        val seed = SyntheticPageGenerator.EVAL_SEED_BASE + 77L
        // index 0 = bottom-right inset -> host (larger) first, then inset (smaller)
        val bottomRight = SyntheticPageGenerator.generatePage(ComicLayoutClass.STAGGERED_AND_INSET, seed, index = 0)
        val br0 = bottomRight.groundTruthPanels[0]
        val br1 = bottomRight.groundTruthPanels[1]
        assertTrue(
            "Bottom-right inset should come AFTER its larger host panel",
            (br0.right - br0.left) * (br0.bottom - br0.top) > (br1.right - br1.left) * (br1.bottom - br1.top),
        )

        // index 2 = top-left inset -> inset (smaller) first, then host (larger)
        val topLeft = SyntheticPageGenerator.generatePage(ComicLayoutClass.STAGGERED_AND_INSET, seed, index = 2)
        val tl0 = topLeft.groundTruthPanels[0]
        val tl1 = topLeft.groundTruthPanels[1]
        assertTrue(
            "Top-left inset should come BEFORE its larger host panel",
            (tl0.right - tl0.left) * (tl0.bottom - tl0.top) < (tl1.right - tl1.left) * (tl1.bottom - tl1.top),
        )
    }

    private fun makeReviewTempDir(prefix: String): File {
        val baseTmp = File(System.getProperty("user.home"), ".cache/hello-review/test-tmp")
        baseTmp.mkdirs()
        return File(baseTmp, "$prefix-${System.nanoTime()}")
    }
}

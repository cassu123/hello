package org.hello.reader.feature.reader.panelbench

import org.hello.reader.feature.reader.ComicPanelDetector
import org.hello.reader.feature.reader.panels.PanelConfidence
import org.junit.Assume
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/**
 * Fits PanelConfidence's weights and threshold on TRAIN pages only. Not part of the normal suite:
 * run with HELLO_PANEL_CONFIDENCE_FIT=1. Prints the constants to paste into PanelConfidence.
 */
class PanelConfidenceFitTool {
    private data class Row(val x: FloatArray, val good: Boolean)

    private fun rows(seedBase: Long, perClass: Int): List<Row> =
        SyntheticPageGenerator.generateSuiteSequence(perClass, seedBase).mapNotNull { page ->
            val d = ComicPanelDetector.detectDetailed(page.width, page.height, page.isRtl, applyConfidenceGate = false, pixelRgbAt = page::pixelRgbAt)
            val x = d.signals ?: return@mapNotNull null
            val m = PanelMetrics.evaluatePage(page, DetectionResult(d.chosenPanels), 0.0)
            Row(x, m.f1At50 >= 0.75f && m.areaCoverage >= 0.95f)
        }.toList()

    @Test
    fun fit() {
        Assume.assumeTrue(System.getenv("HELLO_PANEL_CONFIDENCE_FIT") == "1")
        val data = rows(SyntheticPageGenerator.TRAIN_SEED_BASE, 24) + rows(500_000L, 24)
        val k = data.first().x.size
        val w = DoubleArray(k)
        var b = 0.0
        val lr = 0.5
        val l2 = 1e-3
        repeat(20_000) {
            val gw = DoubleArray(k)
            var gb = 0.0
            for (r in data) {
                var z = b
                for (i in 0 until k) z += w[i] * r.x[i]
                val p = 1.0 / (1.0 + exp(-z))
                val e = p - (if (r.good) 1.0 else 0.0)
                for (i in 0 until k) gw[i] += e * r.x[i]
                gb += e
            }
            for (i in 0 until k) w[i] -= lr * (gw[i] / data.size + l2 * w[i])
            b -= lr * gb / data.size
        }
        val conf = data.map { r -> PanelConfidence.confidence(r.x, FloatArray(k) { w[it].toFloat() }, b.toFloat()) to r.good }
        val goods = conf.filter { it.second }.map { it.first }
        val bads = conf.filter { !it.second }.map { it.first }
        val auroc = goods.sumOf { g -> bads.sumOf { bd -> if (g > bd) 1.0 else if (g == bd) 0.5 else 0.0 } } / (goods.size.toDouble() * bads.size)
        var best = 0f to Double.MAX_VALUE
        val sweep = StringBuilder()
        for (ti in 5..95 step 5) {
            val t = ti / 100f
            val wz = bads.count { it >= t }.toDouble() / conf.size
            val ff = goods.count { it < t }.toDouble() / conf.size
            val cost = 2 * wz + ff
            sweep.append("t=%.2f wrongZoom=%.3f falseFallback=%.3f cost=%.3f\n".format(t, wz, ff, cost))
            if (cost < best.second) best = t to cost
        }
        val logLoss = -conf.sumOf { (p, g) -> if (g) ln(p.toDouble().coerceAtLeast(1e-9)) else ln((1 - p).toDouble().coerceAtLeast(1e-9)) } / conf.size
        println("FIT rows=${data.size} good=${goods.size} bad=${bads.size} auroc=%.3f logloss=%.3f".format(auroc, logLoss))
        println("FIT names=${PanelConfidence.SIGNAL_NAMES}")
        println("FIT BIAS = ${"%.4f".format(b)}f")
        println("FIT WEIGHTS = floatArrayOf(${w.joinToString { "%.4ff".format(it) }})")
        println("FIT THRESHOLD = ${best.first}f")
        println("FIT meanConf good=%.3f bad=%.3f".format(goods.average(), bads.average()))
        print(sweep.lines().joinToString("\n") { "FIT $it" })
    }
}

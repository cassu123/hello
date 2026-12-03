package org.hello.reader.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.imageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** H2 device verification: self-contained and SVG 1.1 DOCTYPE SVGs render non-blank pixels; XXE/external SVGs fail. */
@RunWith(AndroidJUnit4::class)
class SafeSvgDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersSelfContainedAndStandardSvg11AndBlocksAttackVectors() = runBlocking {
        val dir = rule.activity.cacheDir

        val simpleSvg = File(dir, "h2_simple.svg").apply {
            writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><rect width="100" height="100" fill="#FF0000"/></svg>""")
        }
        val simpleResult = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity)
                .data(simpleSvg)
                .allowHardware(false)
                .build(),
        )
        assertTrue("Expected simple SVG to succeed, got $simpleResult", simpleResult is SuccessResult)
        val simpleBitmap = drawableToBitmap((simpleResult as SuccessResult).drawable)
        assertTrue("Expected rendered red pixels in simple SVG", countRedPixels(simpleBitmap) > 100)

        val svg11File = File(dir, "h2_svg11.svg").apply {
            writeText(
                """<?xml version="1.0"?><!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd"><svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><rect width="100" height="100" fill="#FF0000"/></svg>""",
            )
        }
        val svg11Result = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity)
                .data(svg11File)
                .allowHardware(false)
                .build(),
        )
        assertTrue("Expected standard SVG 1.1 DOCTYPE to succeed, got $svg11Result", svg11Result is SuccessResult)
        val svg11Bitmap = drawableToBitmap((svg11Result as SuccessResult).drawable)
        assertTrue("Expected rendered red pixels in SVG 1.1", countRedPixels(svg11Bitmap) > 100)

        val bomb = """<!DOCTYPE svg [<!ENTITY a "aaaa">]><svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><text>&a;</text></svg>"""
        val afterCommentFile = File(dir, "h2_after_comment.svg").apply {
            writeText("<!--" + " ".repeat(70_000) + "-->" + bomb)
        }
        val afterCommentResult = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity).data(afterCommentFile).build(),
        )
        assertTrue("Expected ENTITY after 70KB comment to be blocked, got $afterCommentResult", afterCommentResult is ErrorResult)

        val utf16File = File(dir, "h2_utf16.svg").apply {
            writeBytes(("\uFEFF" + bomb).toByteArray(Charsets.UTF_16LE))
        }
        val utf16Result = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity).data(utf16File).build(),
        )
        assertTrue("Expected UTF-16LE ENTITY SVG to be blocked, got $utf16Result", utf16Result is ErrorResult)

        // Embedded base64 PNG cover with <a href="https://..."> credit link must render non-blank pixels.
        val coverPngBytes = ByteArrayOutputStream().also { out ->
            createBitmap(20, 20).also { it.eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val coverPngB64 = Base64.encodeToString(coverPngBytes, Base64.NO_WRAP)
        val embeddedCoverSvg = File(dir, "h2_cover_embedded.svg").apply {
            writeText(
                """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100"><a href="https://creativecommons.org/licenses/by/4.0/"><image width="100" height="100" xlink:href="data:image/png;base64,$coverPngB64"/></a></svg>""",
            )
        }
        val embeddedCoverResult = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity)
                .data(embeddedCoverSvg)
                .allowHardware(false)
                .build(),
        )
        assertTrue("Expected embedded base64 raster SVG cover to succeed, got $embeddedCoverResult", embeddedCoverResult is SuccessResult)
        val embeddedCoverBitmap = drawableToBitmap((embeddedCoverResult as SuccessResult).drawable)
        assertTrue("Expected rendered red pixels in embedded raster SVG cover", countRedPixels(embeddedCoverBitmap) > 100)
    }

    @Test
    fun blocksOversizedEmbeddedRasterAndUseFanOutBomb() = runBlocking {
        val dir = rule.activity.cacheDir

        fun syntheticPng(side: Int): ByteArray {
            val out = ByteArrayOutputStream()
            fun intBytes(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
            fun chunk(type: String, data: ByteArray) {
                val crc = java.util.zip.CRC32().apply { update(type.toByteArray()); update(data) }
                out.write(intBytes(data.size))
                out.write(type.toByteArray())
                out.write(data)
                out.write(intBytes(crc.value.toInt()))
            }
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            chunk("IHDR", intBytes(side) + intBytes(side) + byteArrayOf(1, 0, 0, 0, 0))
            val z = ByteArrayOutputStream()
            val row = ByteArray(1 + (side + 7) / 8)
            java.util.zip.DeflaterOutputStream(z).use { s -> repeat(side) { s.write(row) } }
            chunk("IDAT", z.toByteArray())
            chunk("IEND", ByteArray(0))
            return out.toByteArray()
        }

        // 20000x20000 embedded PNG (400 MP) must be blocked before AndroidSVG allocates native memory
        val hugeSvg = File(dir, "h2_huge_embedded.svg").apply {
            val b64 = Base64.encodeToString(syntheticPng(20_000), Base64.NO_WRAP)
            writeText("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100"><image width="100" height="100" xlink:href="data:image/png;base64,$b64"/></svg>""")
        }
        val beforeNative = android.os.Debug.getNativeHeapAllocatedSize()
        val hugeRes = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity).data(hugeSvg).allowHardware(false).build(),
        )
        val deltaMb = (android.os.Debug.getNativeHeapAllocatedSize() - beforeNative) / 1_048_576L
        assertTrue("20000x20000 embedded PNG must be rejected, got $hugeRes", hugeRes is ErrorResult)
        assertTrue("Expected negligible native heap growth (<50MB), got +${deltaMb}MB", deltaMb < 50L)

        // 2KB <use> billion-laughs fan-out bomb must be rejected quickly (<2s)
        val defs = StringBuilder("""<g id="l0"><rect width="1" height="1"/></g>""")
        for (l in 1..8) defs.append("<g id=\"l$l\">" + "<use xlink:href=\"#l${l - 1}\"/>".repeat(10) + "</g>")
        val bombSvg = File(dir, "h2_use_bomb.svg").apply {
            writeText("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100"><defs>$defs</defs><use xlink:href="#l8"/></svg>""")
        }
        val t0 = System.nanoTime()
        val bombRes = rule.activity.imageLoader.execute(
            ImageRequest.Builder(rule.activity).data(bombSvg).allowHardware(false).build(),
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("<use> fan-out bomb must be rejected, got $bombRes", bombRes is ErrorResult)
        assertTrue("Expected <use> fan-out rejection under 2000ms, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    private fun drawableToBitmap(drawable: android.graphics.drawable.Drawable): Bitmap {
        val w = drawable.intrinsicWidth.coerceAtLeast(100)
        val h = drawable.intrinsicHeight.coerceAtLeast(100)
        val bmp = createBitmap(w, h)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return bmp
    }

    private fun countRedPixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.red(it) > 200 && Color.green(it) < 50 && Color.blue(it) < 50 }
    }
}

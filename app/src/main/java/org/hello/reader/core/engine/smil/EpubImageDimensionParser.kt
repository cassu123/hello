package org.hello.reader.core.engine.smil

import org.hello.reader.core.util.ArchiveSecurity
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin parser for intrinsic image dimensions from image file headers (PNG, JPEG, GIF,
 * WebP, BMP) and SVG XML attributes (`viewBox`, `width`, `height`) without allocating bitmaps.
 */
object EpubImageDimensionParser {

    data class ImageDimensions(
        val width: Int,
        val height: Int,
        val hasIntrinsicSize: Boolean = true,
    )

    /** An SVG's size is on its opening tag, which sits at the top of the file. */
    private const val SVG_HEADER_LIMIT = 256 * 1024
    private const val SVG_VIEWBOX_FILL_WIDTH = 4096.0
    private const val SVG_VIEWBOX_MAX_PIXELS = 16_000_000.0

    fun parse(bytes: ByteArray, fileNameOrHref: String = ""): ImageDimensions? {
        if (bytes.isEmpty()) return null
        parsePng(bytes)?.let { return it }
        parseGif(bytes)?.let { return it }
        parseWebP(bytes)?.let { return it }
        parseBmp(bytes)?.let { return it }
        parseJpeg(bytes)?.let { return it }
        if (fileNameOrHref.endsWith(".svg", ignoreCase = true) || looksLikeSvg(bytes)) {
            return parseSvgAttributes(String(bytes, 0, minOf(bytes.size, SVG_HEADER_LIMIT), Charsets.UTF_8))
        }
        return null
    }

    fun parseSvgAttributes(svgXml: String): ImageDimensions? {
        val rawAttrs = Markup.openTags(svgXml.take(SVG_HEADER_LIMIT), "svg").firstOrNull()?.attributes ?: return null
        val attrs = Markup.attributeRegex.findAll(rawAttrs).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }

        val rawWidth = attrs["width"]
        val rawHeight = attrs["height"]
        val widthAttr = parseLengthPx(rawWidth)
        val heightAttr = parseLengthPx(rawHeight)
        if (widthAttr != null && heightAttr != null && widthAttr > 0 && heightAttr > 0) {
            return ImageDimensions(widthAttr, heightAttr, hasIntrinsicSize = true)
        }

        val viewBox = attrs["viewbox"] ?: return null
        val nums = viewBox.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull() }
        if (nums.size >= 4) {
            val vw = nums[2]
            val vh = nums[3]
            if (vw > 0f && vh > 0f) {
                if (widthAttr != null) {
                    val h = (widthAttr * (vh / vw)).roundToInt().coerceAtLeast(1)
                    return ImageDimensions(widthAttr, h, hasIntrinsicSize = true)
                }
                if (heightAttr != null && rawWidth.isNullOrBlank()) {
                    val w = (heightAttr * (vw / vh)).roundToInt().coerceAtLeast(1)
                    return ImageDimensions(w, heightAttr, hasIntrinsicSize = true)
                }
                // Percent or omitted width with only a viewBox has no intrinsic dp width: scale to fill the column at aspect ratio.
                val ratio = vh.toDouble() / vw.toDouble()
                var scaledW = SVG_VIEWBOX_FILL_WIDTH
                var scaledH = scaledW * ratio
                if (scaledH > ArchiveSecurity.MAX_IMAGE_DIMENSION_PX) {
                    scaledH = ArchiveSecurity.MAX_IMAGE_DIMENSION_PX.toDouble()
                    scaledW = scaledH / ratio
                }
                if (scaledW * scaledH > SVG_VIEWBOX_MAX_PIXELS) {
                    val s = sqrt(SVG_VIEWBOX_MAX_PIXELS / (scaledW * scaledH))
                    scaledW *= s
                    scaledH *= s
                }
                return ImageDimensions(
                    width = scaledW.roundToInt().coerceAtLeast(1),
                    height = scaledH.roundToInt().coerceAtLeast(1),
                    hasIntrinsicSize = false,
                )
            }
        }
        return null
    }

    private fun parseLengthPx(raw: String?): Int? {
        if (raw.isNullOrBlank() || raw.contains('%')) return null
        val cleaned = raw.trim().lowercase()
            .removeSuffix("px")
            .removeSuffix("pt")
            .trim()
        val value = cleaned.toFloatOrNull() ?: return null
        val rounded = value.roundToInt()
        return rounded.takeIf { it > 0 }
    }

    private fun looksLikeSvg(bytes: ByteArray): Boolean {
        val prefix = bytes.copyOfRange(0, minOf(bytes.size, 256)).toString(Charsets.UTF_8).trimStart()
        return prefix.startsWith("<svg", ignoreCase = true) ||
            (prefix.startsWith("<?xml", ignoreCase = true) && prefix.contains("<svg", ignoreCase = true))
    }

    private fun parsePng(bytes: ByteArray): ImageDimensions? {
        if (bytes.size < 24) return null
        if (bytes[0] != 0x89.toByte() || bytes[1] != 0x50.toByte() || bytes[2] != 0x4E.toByte() ||
            bytes[3] != 0x47.toByte() || bytes[4] != 0x0D.toByte() || bytes[5] != 0x0A.toByte() ||
            bytes[6] != 0x1A.toByte() || bytes[7] != 0x0A.toByte()
        ) {
            return null
        }
        if (bytes[12] != 'I'.code.toByte() || bytes[13] != 'H'.code.toByte() ||
            bytes[14] != 'D'.code.toByte() || bytes[15] != 'R'.code.toByte()
        ) {
            return null
        }
        val width = readInt32BE(bytes, 16)
        val height = readInt32BE(bytes, 20)
        return validDimensions(width, height)
    }

    private fun parseGif(bytes: ByteArray): ImageDimensions? {
        if (bytes.size < 10) return null
        val header = String(bytes, 0, 6, Charsets.US_ASCII)
        if (header != "GIF87a" && header != "GIF89a") return null
        val width = readUInt16LE(bytes, 6)
        val height = readUInt16LE(bytes, 8)
        return validDimensions(width, height)
    }

    private fun parseBmp(bytes: ByteArray): ImageDimensions? {
        if (bytes.size < 22) return null
        if (bytes[0] != 'B'.code.toByte() || bytes[1] != 'M'.code.toByte()) return null
        val dibSize = readInt32LE(bytes, 14)
        return if (dibSize == 12) {
            val width = readUInt16LE(bytes, 18)
            val height = readUInt16LE(bytes, 20)
            validDimensions(width, height)
        } else {
            if (bytes.size < 26) return null
            val width = readInt32LE(bytes, 18)
            val height = abs(readInt32LE(bytes, 22))
            validDimensions(width, height)
        }
    }

    private fun parseWebP(bytes: ByteArray): ImageDimensions? {
        if (bytes.size < 30) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP") return null
        val chunk = String(bytes, 12, 4, Charsets.US_ASCII)
        return when (chunk) {
            "VP8 " -> {
                if (bytes[23] != 0x9D.toByte() || bytes[24] != 0x01.toByte() || bytes[25] != 0x2A.toByte()) {
                    return null
                }
                val width = readUInt16LE(bytes, 26) and 0x3FFF
                val height = readUInt16LE(bytes, 28) and 0x3FFF
                validDimensions(width, height)
            }
            "VP8L" -> {
                if (bytes[20] != 0x2F.toByte()) return null
                val bits = readInt32LE(bytes, 21)
                val width = (bits and 0x3FFF) + 1
                val height = ((bits ushr 14) and 0x3FFF) + 1
                validDimensions(width, height)
            }
            "VP8X" -> {
                val width = readUInt24LE(bytes, 24) + 1
                val height = readUInt24LE(bytes, 27) + 1
                validDimensions(width, height)
            }
            else -> null
        }
    }

    private fun parseJpeg(bytes: ByteArray): ImageDimensions? {
        if (bytes.size < 4) return null
        if ((bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) return null
        var offset = 2
        while (offset + 1 < bytes.size) {
            while (offset < bytes.size && (bytes[offset].toInt() and 0xFF) != 0xFF) {
                offset++
            }
            while (offset < bytes.size && (bytes[offset].toInt() and 0xFF) == 0xFF) {
                offset++
            }
            if (offset >= bytes.size) break
            val marker = bytes[offset].toInt() and 0xFF
            offset++

            if (marker == 0x00 || marker == 0x01 || (marker in 0xD0..0xD8)) {
                continue
            }
            if (marker == 0xD9 || marker == 0xDA) {
                break
            }
            if (offset + 1 >= bytes.size) break
            val segmentLength = readUInt16BE(bytes, offset)
            if (segmentLength < 2 || offset + segmentLength > bytes.size) break

            val isSof = (marker in 0xC0..0xC3) ||
                (marker in 0xC5..0xC7) ||
                (marker in 0xC9..0xCB) ||
                (marker in 0xCD..0xCF)
            if (isSof) {
                if (offset + 7 > bytes.size) break
                val height = readUInt16BE(bytes, offset + 3)
                val width = readUInt16BE(bytes, offset + 5)
                return validDimensions(width, height)
            }
            offset += segmentLength
        }
        return null
    }

    private fun validDimensions(width: Int, height: Int): ImageDimensions? =
        if (width > 0 && height > 0) ImageDimensions(width, height) else null

    private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readUInt24LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}

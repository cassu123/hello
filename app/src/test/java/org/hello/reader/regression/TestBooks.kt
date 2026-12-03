package org.hello.reader.regression

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Small synthetic books for the 1.7.0 regression tests. */
internal object TestBooks {

    fun png(width: Int, height: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 73, 72, 68, 82,
        0, 0, (width shr 8).toByte(), width.toByte(), 0, 0, (height shr 8).toByte(), height.toByte(),
    )

    fun xhtml(body: String) = "<html><body>$body</body></html>"

    /** [pars] are text src to clip second; each clip lasts ten seconds. */
    fun smil(vararg pars: Pair<String, Int>, audio: String = "../a.mp3"): String =
        "<smil><body>" + pars.joinToString("") { (src, at) ->
            """<par><text src="$src"/><audio src="$audio" clipBegin="${at}s" clipEnd="${at + 10}s"/></par>"""
        } + "</body></smil>"

    fun zip(target: File, entries: Map<String, Any>): File {
        ZipOutputStream(target.outputStream()).use { zip ->
            entries.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(if (body is ByteArray) body else (body as String).toByteArray())
                zip.closeEntry()
            }
        }
        return target
    }

    fun epub(target: File, spine: List<String>, entries: Map<String, Any>): File {
        val manifest = spine.mapIndexed { i, href -> """<item id="i$i" href="$href" media-type="application/xhtml+xml"/>""" }.joinToString("")
        val itemrefs = spine.indices.joinToString("") { """<itemref idref="i$it"/>""" }
        return zip(
            target,
            linkedMapOf<String, Any>(
                "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="O/c.opf"/></rootfiles></container>""",
                "O/c.opf" to "<package><manifest>$manifest</manifest><spine>$itemrefs</spine></package>",
            ) + entries,
        )
    }
}

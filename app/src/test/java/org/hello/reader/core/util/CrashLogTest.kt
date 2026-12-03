package org.hello.reader.core.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Date

class CrashLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val original = Thread.getDefaultUncaughtExceptionHandler()

    @After
    fun restore() {
        Thread.setDefaultUncaughtExceptionHandler(original)
    }

    @Test
    fun `format includes header, version and the exception chain`() {
        val t = IllegalStateException("outer", RuntimeException("root cause"))
        val report = CrashLog.format("main", t, "1.1.4", 4, Date(0))
        assertTrue(report.startsWith("Hello Reader crash report"))
        assertTrue(report.contains("App: 1.1.4 (4)"))
        assertTrue(report.contains("Thread: main"))
        assertTrue(report.contains("java.lang.IllegalStateException: outer"))
        assertTrue(report.contains("Caused by: java.lang.RuntimeException: root cause"))
    }

    @Test
    fun `format is capped`() {
        val huge = RuntimeException("x".repeat(CrashLog.MAX_CHARS * 2))
        assertEquals(CrashLog.MAX_CHARS, CrashLog.format("t", huge, "v", 1, Date(0)).length)
    }

    @Test
    fun `write read clear round trip leaves no temp file`() {
        val dir = tmp.root
        assertNull(CrashLog.read(dir))
        CrashLog.write(dir, "first")
        CrashLog.write(dir, "second")
        assertEquals("second", CrashLog.read(dir))
        assertTrue(File(dir, "crash").listFiles()!!.none { it.name.endsWith(".tmp") })
        CrashLog.clear(dir)
        assertNull(CrashLog.read(dir))
    }

    @Test
    fun `installed handler writes the report and still calls the previous handler`() {
        var forwarded: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> forwarded = e }
        CrashLog.install(tmp.root, "1.1.4", 4)

        val boom = IllegalArgumentException("boom")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)

        assertSame(boom, forwarded)
        assertTrue(CrashLog.read(tmp.root)!!.contains("IllegalArgumentException: boom"))
    }

    @Test
    fun `a failing write never masks the original crash`() {
        var forwarded: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> forwarded = e }
        val notADir = tmp.newFile("blocker") // filesDir that is a file: mkdirs/write fail
        CrashLog.install(notADir, "v", 1)

        val boom = RuntimeException("boom")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)

        assertSame(boom, forwarded)
    }
}

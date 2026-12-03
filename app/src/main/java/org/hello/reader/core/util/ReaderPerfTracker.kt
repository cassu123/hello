package org.hello.reader.core.util

import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.hello.reader.BuildConfig

/**
 * Tracks and logs reader startup performance metrics.
 *
 * Performance logs are emitted to android.util.Log only in debug builds, or when explicitly
 * enabled via system properties on release devices:
 * `adb shell setprop log.tag.ReaderPerf DEBUG`
 *
 * Requirements:
 * - Tag: "ReaderPerf"
 * - Monotonic timing: Uses [System.nanoTime] / 1_000_000 to guard against wall-clock changes.
 * - Logs first load in process flag (true on first open, false thereafter).
 * - ms for content load (hit/miss)
 * - ms for pagination (hit/miss)
 * - total time from session open to first pages ready.
 * - Never logs book text, titles, ids, or user-identifying info.
 */
object ReaderPerfTracker {

    const val TAG = "ReaderPerf"
    private const val NO_SESSION = Long.MIN_VALUE

    private val isFirstLoad = AtomicBoolean(true)
    private val sessionStartTimeMs = AtomicLong(NO_SESSION)
    private val firstPagesReadyLogged = AtomicBoolean(false)

    private val defaultNowMs: () -> Long = { System.nanoTime() / 1_000_000L }

    private val defaultIsLoggingEnabled: () -> Boolean = {
        BuildConfig.DEBUG || runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false)
    }

    private val defaultLogSink: (tag: String, msg: String) -> Unit = { tag, msg ->
        runCatching { Log.i(tag, msg) }
    }

    @VisibleForTesting
    internal var nowMsProvider: () -> Long = defaultNowMs

    @VisibleForTesting
    internal var isLoggingEnabled: () -> Boolean = defaultIsLoggingEnabled

    @VisibleForTesting
    internal var logSink: (tag: String, msg: String) -> Unit = defaultLogSink

    @VisibleForTesting
    var logHandler: ((tag: String, msg: String) -> Unit)? = null

    /**
     * Monotonic current time in milliseconds based on [System.nanoTime].
     */
    fun nowMs(): Long = nowMsProvider()

    private fun log(tag: String, msg: String) {
        logHandler?.invoke(tag, msg)
        if (isLoggingEnabled()) {
            logSink(tag, msg)
        }
    }

    /**
     * Called when a book session open begins.
     */
    fun onSessionOpen() {
        sessionStartTimeMs.set(nowMs())
        firstPagesReadyLogged.set(false)
    }

    /**
     * True if this is the first book load in the current application process.
     */
    fun isFirstLoadInProcess(): Boolean = isFirstLoad.get()

    /**
     * Logs content loading time and cache hit/miss status.
     */
    fun logContentLoad(durationMs: Long, hit: Boolean) {
        val clampedMs = durationMs.coerceAtLeast(0L)
        val first = isFirstLoad.get()
        val hitMiss = if (hit) "HIT" else "MISS"
        log(TAG, "Content load: ${clampedMs}ms ($hitMiss, firstInProcess=$first)")
    }

    /**
     * Logs pagination time and cache hit/miss status.
     */
    fun logPagination(durationMs: Long, hit: Boolean) {
        val clampedMs = durationMs.coerceAtLeast(0L)
        val first = isFirstLoad.get()
        val hitMiss = if (hit) "HIT" else "MISS"
        log(TAG, "Pagination: ${clampedMs}ms ($hitMiss, firstInProcess=$first)")
    }

    /**
     * Logs total time from session open to first pages ready on screen.
     * Transitions [isFirstLoad] to false after the first open completes.
     */
    fun logFirstPagesReady() {
        if (firstPagesReadyLogged.compareAndSet(false, true)) {
            val start = sessionStartTimeMs.get()
            val totalMs = if (start != NO_SESSION) (nowMs() - start).coerceAtLeast(0L) else 0L
            val first = isFirstLoad.getAndSet(false)
            log(TAG, "First pages ready: ${totalMs}ms total from session open (firstInProcess=$first)")
        }
    }

    @VisibleForTesting
    fun resetForTesting(isFirst: Boolean = true) {
        isFirstLoad.set(isFirst)
        sessionStartTimeMs.set(NO_SESSION)
        firstPagesReadyLogged.set(false)
        nowMsProvider = defaultNowMs
        isLoggingEnabled = defaultIsLoggingEnabled
        logSink = defaultLogSink
        logHandler = null
    }
}

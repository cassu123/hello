package org.hello.reader.core.util

import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks and logs reader startup performance metrics.
 *
 * Requirements:
 * - Tag: "ReaderPerf"
 * - Logs first load in process flag (true on first open, false thereafter).
 * - ms for content load (hit/miss)
 * - ms for pagination (hit/miss)
 * - total time from session open to first pages ready.
 * - Never logs book text or user-identifying info.
 */
object ReaderPerfTracker {

    private val isFirstLoad = AtomicBoolean(true)
    private var sessionStartTimeMs: Long = 0L
    private val firstPagesReadyLogged = AtomicBoolean(false)

    @VisibleForTesting
    var logHandler: ((tag: String, msg: String) -> Unit)? = null

    private fun log(tag: String, msg: String) {
        logHandler?.invoke(tag, msg)
        runCatching {
            Log.i(tag, msg)
        }
    }

    /**
     * Called when a book session open begins.
     */
    fun onSessionOpen() {
        sessionStartTimeMs = System.currentTimeMillis()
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
        val first = isFirstLoad.get()
        val hitMiss = if (hit) "HIT" else "MISS"
        log("ReaderPerf", "Content load: ${durationMs}ms ($hitMiss, firstInProcess=$first)")
    }

    /**
     * Logs pagination time and cache hit/miss status.
     */
    fun logPagination(durationMs: Long, hit: Boolean) {
        val first = isFirstLoad.get()
        val hitMiss = if (hit) "HIT" else "MISS"
        log("ReaderPerf", "Pagination: ${durationMs}ms ($hitMiss, firstInProcess=$first)")
    }

    /**
     * Logs total time from session open to first pages ready on screen.
     * Transitions [isFirstLoad] to false after the first open completes.
     */
    fun logFirstPagesReady() {
        if (firstPagesReadyLogged.compareAndSet(false, true)) {
            val totalMs = if (sessionStartTimeMs > 0L) System.currentTimeMillis() - sessionStartTimeMs else 0L
            val first = isFirstLoad.getAndSet(false)
            log("ReaderPerf", "First pages ready: ${totalMs}ms total from session open (firstInProcess=$first)")
        }
    }

    @VisibleForTesting
    fun resetForTesting(isFirst: Boolean = true) {
        isFirstLoad.set(isFirst)
        sessionStartTimeMs = 0L
        firstPagesReadyLogged.set(false)
    }
}

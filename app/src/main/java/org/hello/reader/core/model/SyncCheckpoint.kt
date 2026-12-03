package org.hello.reader.core.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Bi-directional reading and audio playback checkpoint scoped by ([bookId], [serverId], [userId]).
 */
@Serializable
data class SyncCheckpoint(
    val bookId: String,
    val serverId: String,
    val userId: String,
    val readingCfi: String?,
    val chapterIndex: Int,
    val chapterTitle: String?,
    val audioPositionMs: Long,
    val totalDurationMs: Long,
    val progressPercent: Float,
    val activeSentenceId: String?,
    val updatedAt: Long = System.currentTimeMillis(),
    val isDirty: Boolean = false,
    val chapterProgression: Float? = null,
) {
    /**
     * True when this position and [remote] point at clearly different places in the book, so the
     * user should pick one. Compare absolute audio clocks when available, then estimate elapsed time
     * from book progress when a duration is known. A v2 audio locator's fragment is track-relative,
     * so subtracting it from an absolute playback position can report a conflict on every sync.
     */
    fun conflictsWith(remote: SyncCheckpoint, thresholdMs: Long = CONFLICT_THRESHOLD_MS): Boolean {
        if (bookId != remote.bookId || serverId != remote.serverId || userId != remote.userId) return false
        if (activeSentenceId != null && activeSentenceId == remote.activeSentenceId && readingCfi == remote.readingCfi) {
            return false
        }
        if (hasAbsoluteAudioClock && remote.hasAbsoluteAudioClock) {
            return abs(audioPositionMs.toDouble() - remote.audioPositionMs) > thresholdMs
        }
        val percentDifference = abs(progressPercent - remote.progressPercent)
        val duration = maxOf(totalDurationMs, remote.totalDurationMs)
        if (duration > 0L) {
            return (percentDifference.toDouble() / 100) * duration > thresholdMs
        }
        return percentDifference >= TEXT_ONLY_PROGRESS_THRESHOLD_PERCENT
    }

    private val hasAbsoluteAudioClock: Boolean
        get() = totalDurationMs > 0L || (audioPositionMs > 0L && activeSentenceId?.startsWith("t=") != true)

    companion object {
        const val CONFLICT_THRESHOLD_MS: Long = 60_000L
        const val TEXT_ONLY_PROGRESS_THRESHOLD_PERCENT: Float = 1.0f
    }
}

/**
 * Represents an unresolved difference between local and cloud positions awaiting the reader's choice.
 */
data class SyncConflict(
    val bookId: String,
    val local: SyncCheckpoint,
    val remote: SyncCheckpoint,
)

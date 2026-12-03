package org.hello.reader.core.error

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * E4: app-wide channel for playback failures, so "Play does nothing" always comes with a message.
 * Screens with a snackbar (reader, library) collect [errors].
 */
object PlaybackErrors {
    private val _errors = MutableSharedFlow<AppError.Playback>(extraBufferCapacity = 4)
    val errors: SharedFlow<AppError.Playback> = _errors.asSharedFlow()

    fun report(error: AppError.Playback) {
        _errors.tryEmit(error)
    }

    /** Pure mapping of Media3 error codes (unit-tested). */
    fun fromPlaybackErrorCode(code: Int): AppError.Playback = when (code) {
        in 2000..2999 -> AppError.Playback.SourceError // ERROR_CODE_IO_*: missing/unreadable file or stream
        in 3000..3999 -> AppError.Playback.DecoderError // ERROR_CODE_PARSING_*: damaged/unsupported container
        in 4000..4999 -> AppError.Playback.DecoderError // ERROR_CODE_DECODER_* / DECODING_*
        in 5000..5999 -> AppError.Playback.Generic // ERROR_CODE_AUDIO_TRACK_*: output device problem
        else -> AppError.Playback.Generic
    }

    fun from(error: PlaybackException): AppError.Playback = fromPlaybackErrorCode(error.errorCode)
}

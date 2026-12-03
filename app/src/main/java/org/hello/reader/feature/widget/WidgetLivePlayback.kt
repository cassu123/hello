package org.hello.reader.feature.widget

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.hello.reader.core.engine.audio.NowPlaying

/**
 * Glance re-runs only the composition (not the code before provideContent) while a widget
 * session is alive, so widgets must collect playback state inside provideContent.
 * Play state, book, chapter and speed changes pass through immediately; position is bucketed
 * so the progress bar refreshes at most every [POSITION_BUCKET_MS] (cheap RemoteViews updates).
 */
object WidgetLivePlayback {
    const val POSITION_BUCKET_MS = 15_000L

    fun bucket(nowPlaying: NowPlaying?): NowPlaying? =
        nowPlaying?.copy(positionMs = nowPlaying.positionMs / POSITION_BUCKET_MS * POSITION_BUCKET_MS)

    fun throttled(source: Flow<NowPlaying?>): Flow<NowPlaying?> = source.map(::bucket).distinctUntilChanged()
}

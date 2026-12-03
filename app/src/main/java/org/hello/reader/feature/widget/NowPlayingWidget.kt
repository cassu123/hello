package org.hello.reader.feature.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.hello.reader.R
import org.hello.reader.app.HelloApplication
import org.hello.reader.app.MainActivity
import org.hello.reader.core.engine.audio.NowPlaying

/** What the Now Playing widget shows: the live audio session if there is one, else the continue-reading book (paused). */
data class NowPlayingWidgetData(
    val bookId: String?,
    val title: String,
    val author: String,
    val chapter: String?,
    val coverBitmap: Bitmap?,
    val progress: Float,
    val speed: Float,
    val isPlaying: Boolean,
    val hasAudio: Boolean,
    val isEInk: Boolean,
    val isEmpty: Boolean,
) {
    companion object {
        val EMPTY = NowPlayingWidgetData(null, "", "", null, null, 0f, 1f, false, false, false, true)

        /**
         * Pure mapping, unit-tested. A live session wins over the continue-reading fallback;
         * the fallback only counts when it has audio (this is a player widget).
         */
        fun from(live: NowPlaying?, fallback: ContinueReadingWidgetData, cover: Bitmap?): NowPlayingWidgetData = when {
            live != null -> NowPlayingWidgetData(
                bookId = live.book.id,
                title = live.book.title,
                author = live.book.authors.joinToString(", "),
                chapter = cleanChapter(live.chapterTitle, live.book.id),
                coverBitmap = cover,
                progress = live.progress,
                speed = live.speed,
                isPlaying = live.isPlaying,
                hasAudio = true,
                isEInk = fallback.isEInk,
                isEmpty = false,
            )
            !fallback.isEmpty && fallback.hasAudio -> NowPlayingWidgetData(
                bookId = fallback.bookId,
                title = fallback.title,
                author = fallback.author,
                chapter = null,
                coverBitmap = fallback.coverBitmap,
                progress = (fallback.progressPercent / 100f).coerceIn(0f, 1f),
                speed = 1f,
                isPlaying = false,
                hasAudio = true,
                isEInk = fallback.isEInk,
                isEmpty = false,
            )
            else -> EMPTY.copy(isEInk = fallback.isEInk)
        }

        /** Hides blank chapter labels and fallbacks that are just the book's internal id (e.g. "local b18e…"). */
        fun cleanChapter(chapter: String?, bookId: String): String? {
            val c = chapter?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            fun norm(s: String) = s.lowercase().replace('_', ' ').replace('-', ' ').trim()
            return if (norm(c) == norm(bookId) || norm(c).contains(norm(bookId))) null else c
        }

        fun formatSpeed(speed: Float): String {
            val rounded = Math.round(speed * 100f) / 100f
            val text = if (rounded == rounded.toInt().toFloat()) rounded.toInt().toString() else rounded.toString().trimEnd('0')
            return "${text}×"
        }
    }
}

/**
 * Home-screen "Now Playing" audio widget (Jetpack Glance).
 * Small: cover + play/pause. Wide: cover, title, -30s, play/pause, +30s.
 * Large: adds chapter, progress bar and playback speed.
 * Shares opacity/theme config, the glass background and the play/pause action with the other widgets.
 */
class NowPlayingWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    companion object {
        val SMALL = DpSize(110.dp, 50.dp)
        val WIDE = DpSize(250.dp, 80.dp)
        val LARGE = DpSize(250.dp, 170.dp)
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = ContinueReadingWidgetUpdater.loadWidgetData(context)
        val app = context.applicationContext as? HelloApplication
        val live = app?.container?.playbackSession?.nowPlaying?.value
        val cover = when {
            live == null -> null
            live.book.id == fallback.bookId -> fallback.coverBitmap
            else -> try {
                ContinueReadingWidgetUpdater.loadCoverBitmap(context, live.book)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // no cover: the placeholder is shown
            }
        }
        val initial = NowPlayingWidgetData.from(live, fallback, cover)
        val liveFlow = app?.container?.playbackSession?.nowPlaying?.let(WidgetLivePlayback::throttled)

        provideContent {
            val current = liveFlow?.collectAsState(initial = WidgetLivePlayback.bucket(live))?.value
            // A newly started book has no pre-loaded cover yet: placeholder until the next session.
            val liveCover = if (current?.book?.id == initial.bookId) initial.coverBitmap else null
            val data = if (liveFlow == null) initial else NowPlayingWidgetData.from(current, fallback, liveCover)
            val prefs = currentState<Preferences>()
            val opacity = prefs.resolveOpacity()
            val themeMode = prefs.resolveThemeMode()
            val colors = when (themeMode) {
                WidgetThemeMode.DARK -> WidgetConfig.HelloWidgetForcedDarkColors
                WidgetThemeMode.LIGHT -> WidgetConfig.HelloWidgetForcedLightColors
                WidgetThemeMode.SYSTEM ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else WidgetConfig.HelloWidgetBrandColors
            }
            GlanceTheme(colors = colors) {
                WidgetBackground(context = context, opacity = opacity, themeMode = themeMode, isEInk = data.isEInk) {
                    val size = LocalSize.current
                    when {
                        data.isEmpty -> NowPlayingEmpty(context, data)
                        size.width < 200.dp -> NowPlayingSmall(context, data)
                        size.height >= 150.dp -> NowPlayingLarge(context, data, opacity)
                        else -> NowPlayingWide(context, data, opacity)
                    }
                }
            }
        }
    }
}

class SkipBack30Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? HelloApplication ?: return
        withContext(Dispatchers.Main) {
            // MediaController must be called on the main thread (Glance actions run off it).
            if (app.container.playbackSession.hasActivePlayback()) app.container.playbackSession.skipBy(-30_000L)
        }
        ContinueReadingWidgetUpdater.updateImmediately(context)
    }
}

class SkipForward30Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? HelloApplication ?: return
        withContext(Dispatchers.Main) {
            // MediaController must be called on the main thread (Glance actions run off it).
            if (app.container.playbackSession.hasActivePlayback()) app.container.playbackSession.skipBy(30_000L)
        }
        ContinueReadingWidgetUpdater.updateImmediately(context)
    }
}

private fun openBookIntent(context: Context, bookId: String?): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (bookId != null) putExtra(MainActivity.EXTRA_OPEN_BOOK_ID, bookId)
    }

@Composable
private fun textColor(data: NowPlayingWidgetData) =
    if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface

@Composable
private fun mutedColor(data: NowPlayingWidgetData, opacity: Float) = when {
    data.isEInk -> ColorProvider(Color.DarkGray)
    opacity < 0.40f -> GlanceTheme.colors.onSurface
    else -> GlanceTheme.colors.onSurfaceVariant
}

@Composable
private fun Cover(context: Context, data: NowPlayingWidgetData, width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp) {
    val modifier = GlanceModifier
        .size(width, height)
        .cornerRadius(6.dp)
        .clickable(actionStartActivity(openBookIntent(context, data.bookId)))
    val bitmap = data.coverBitmap
    if (bitmap != null) {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = data.title,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.background(
                if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.secondaryContainer,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_book),
                contentDescription = data.title,
                modifier = GlanceModifier.size(20.dp),
                colorFilter = ColorFilter.tint(
                    if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSecondaryContainer,
                ),
            )
        }
    }
}

@Composable
private fun ControlButton(
    context: Context,
    data: NowPlayingWidgetData,
    iconRes: Int,
    descRes: Int,
    size: androidx.compose.ui.unit.Dp,
    primary: Boolean,
    action: androidx.glance.action.Action,
) {
    val bg = when {
        data.isEInk -> ColorProvider(if (primary) Color.Black else Color.White)
        primary -> GlanceTheme.colors.primary
        else -> GlanceTheme.colors.secondaryContainer
    }
    val fg = when {
        data.isEInk -> ColorProvider(if (primary) Color.White else Color.Black)
        primary -> GlanceTheme.colors.onPrimary
        else -> GlanceTheme.colors.onSecondaryContainer
    }
    Box(
        modifier = GlanceModifier.size(size).cornerRadius(size / 2).background(bg).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = context.getString(descRes),
            modifier = GlanceModifier.size(size * 0.5f),
            colorFilter = ColorFilter.tint(fg),
        )
    }
}

@Composable
private fun PlayPause(context: Context, data: NowPlayingWidgetData, size: androidx.compose.ui.unit.Dp) {
    ControlButton(
        context, data,
        iconRes = if (data.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow,
        descRes = if (data.isPlaying) R.string.pause else R.string.play,
        size = size, primary = true,
        action = actionRunCallback<TogglePlayPauseAction>(),
    )
}

@Composable
private fun TransportRow(context: Context, data: NowPlayingWidgetData, playSize: androidx.compose.ui.unit.Dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ControlButton(context, data, R.drawable.ic_replay_30, R.string.rewind_30s, playSize * 0.8f, false, actionRunCallback<SkipBack30Action>())
        Spacer(GlanceModifier.width(10.dp))
        PlayPause(context, data, playSize)
        Spacer(GlanceModifier.width(10.dp))
        ControlButton(context, data, R.drawable.ic_forward_30, R.string.forward_30s, playSize * 0.8f, false, actionRunCallback<SkipForward30Action>())
    }
}

@Composable
private fun NowPlayingEmpty(context: Context, data: NowPlayingWidgetData) {
    Box(
        modifier = GlanceModifier.fillMaxSize().padding(10.dp).clickable(actionStartActivity(openBookIntent(context, null))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = context.getString(R.string.widget_now_playing_empty),
            maxLines = 2,
            style = TextStyle(color = textColor(data), fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun NowPlayingSmall(context: Context, data: NowPlayingWidgetData) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val h = (LocalSize.current.height - 16.dp).coerceIn(34.dp, 90.dp)
        Cover(context, data, h * 2 / 3, h)
        Spacer(GlanceModifier.width(10.dp))
        PlayPause(context, data, 40.dp)
    }
}

@Composable
private fun NowPlayingWide(context: Context, data: NowPlayingWidgetData, opacity: Float) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val h = (LocalSize.current.height - 20.dp).coerceIn(50.dp, 110.dp)
        Cover(context, data, h * 2 / 3, h)
        Spacer(GlanceModifier.width(12.dp))
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = data.title, maxLines = 1,
                style = TextStyle(color = textColor(data), fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Text(
                text = data.author, maxLines = 1,
                style = TextStyle(color = mutedColor(data, opacity), fontSize = 12.sp),
            )
            Spacer(GlanceModifier.height(6.dp))
            TransportRow(context, data, 38.dp)
        }
    }
}

@Composable
private fun NowPlayingLarge(context: Context, data: NowPlayingWidgetData, opacity: Float) {
    Column(modifier = GlanceModifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
            Cover(context, data, 64.dp, 96.dp)
            Spacer(GlanceModifier.width(12.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = data.title, maxLines = 2,
                    style = TextStyle(color = textColor(data), fontSize = 15.sp, fontWeight = FontWeight.Bold),
                )
                Text(
                    text = data.author, maxLines = 1,
                    style = TextStyle(color = mutedColor(data, opacity), fontSize = 12.sp),
                )
                data.chapter?.let {
                    Text(
                        text = it, maxLines = 1,
                        style = TextStyle(color = mutedColor(data, opacity), fontSize = 12.sp),
                    )
                }
            }
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
            LinearProgressIndicator(
                progress = data.progress,
                modifier = GlanceModifier.defaultWeight().height(4.dp),
                color = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.primary,
                backgroundColor = if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.surfaceVariant,
            )
            Spacer(GlanceModifier.width(8.dp))
            Text(
                text = NowPlayingWidgetData.formatSpeed(data.speed),
                style = TextStyle(color = mutedColor(data, opacity), fontSize = 12.sp, fontWeight = FontWeight.Medium),
            )
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            TransportRow(context, data, 46.dp)
        }
    }
}

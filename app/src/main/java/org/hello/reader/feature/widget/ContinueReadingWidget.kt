package org.hello.reader.feature.widget

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.Button
import androidx.glance.ButtonDefaults
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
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
import androidx.glance.layout.fillMaxHeight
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
import org.hello.reader.R
import org.hello.reader.app.MainActivity

/**
 * Home-screen "Continue Reading" widget built with Jetpack Glance.
 *
 * Features:
 * - Scoped strictly to the active server profile (never leaks other profiles).
 * - Friendly empty state when no book is in progress.
 * - Displays book cover thumbnail, title, author, progress bar, and percentage.
 * - "Resume" button deep-links directly into the reader via [MainActivity.EXTRA_OPEN_BOOK_ID].
 * - Play/Pause button for books with audio, toggling playback directly from the home screen.
 * - Monochrome high-contrast styling for E-ink devices.
 * - Responsive layouts: Small (2x2), Wide (3x2/4x2), Large (3x3/4x3+).
 * - Custom background transparency & theme via Glance state.
 */
class ContinueReadingWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    companion object {
        val SMALL = DpSize(140.dp, 100.dp)
        val WIDE = DpSize(260.dp, 100.dp)
        val LARGE = DpSize(260.dp, 200.dp)
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, WIDE, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val loaded = ContinueReadingWidgetUpdater.loadWidgetData(context)
        val playingFlow = (context.applicationContext as? org.hello.reader.app.HelloApplication)
            ?.container?.playbackSession?.nowPlaying
            ?.map { np -> np != null && np.book.id == loaded.bookId && np.isPlaying }
            ?.distinctUntilChanged()

        provideContent {
            // Live play state (Glance doesn't re-run the loading code above while the session lives).
            val isPlaying = playingFlow?.collectAsState(initial = loaded.isPlaying)?.value ?: loaded.isPlaying
            val data = loaded.copy(isPlaying = isPlaying)
            val prefs = currentState<Preferences>()
            val opacity = prefs.resolveOpacity()
            val themeMode = prefs.resolveThemeMode()

            val glanceColors = when (themeMode) {
                WidgetThemeMode.DARK -> WidgetConfig.HelloWidgetForcedDarkColors
                WidgetThemeMode.LIGHT -> WidgetConfig.HelloWidgetForcedLightColors
                WidgetThemeMode.SYSTEM -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        GlanceTheme.colors
                    } else {
                        WidgetConfig.HelloWidgetBrandColors
                    }
                }
            }

            GlanceTheme(colors = glanceColors) {
                WidgetBackground(
                    context = context,
                    opacity = opacity,
                    themeMode = themeMode,
                    isEInk = data.isEInk,
                ) {
                    val size = LocalSize.current
                    if (size.height >= 160.dp) {
                        LargeContinueReadingContent(context, data, opacity)
                    } else if (size.width < 200.dp) {
                        SmallContinueReadingContent(context, data, opacity)
                    } else {
                        WideContinueReadingContent(context, data, opacity)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SmallContinueReadingContent(
    context: Context,
    data: ContinueReadingWidgetData,
    opacity: Float = 0.80f,
) {
    val textColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface
    val textMutedColor = when {
        data.isEInk -> ColorProvider(Color.DarkGray)
        opacity < 0.40f -> GlanceTheme.colors.onSurface
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    val barColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.primary
    val barBgColor = if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.surfaceVariant

    if (data.isEmpty) {
        val launchAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(10.dp)
                .clickable(actionStartActivity(launchAppIntent)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(28.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
                Spacer(modifier = GlanceModifier.height(4.dp))
                Text(
                    text = context.getString(R.string.widget_continue_reading_name),
                    style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 12.sp),
                )
            }
        }
        return
    }

    val resumeIntent = Intent(context, MainActivity::class.java).apply {
        putExtra(MainActivity.EXTRA_OPEN_BOOK_ID, data.bookId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(8.dp)
            .clickable(actionStartActivity(resumeIntent)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (data.coverBitmap != null) {
            Image(
                provider = ImageProvider(data.coverBitmap),
                contentDescription = data.title,
                modifier = GlanceModifier
                    .width(46.dp)
                    .height(68.dp)
                    .cornerRadius(6.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = GlanceModifier
                    .width(46.dp)
                    .height(68.dp)
                    .background(if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(20.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
            }
        }

        Spacer(modifier = GlanceModifier.width(8.dp))

        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = data.title,
                maxLines = 2,
                style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 12.sp),
            )
            if (data.author.isNotBlank()) {
                Spacer(modifier = GlanceModifier.height(2.dp))
                Text(
                    text = data.author,
                    maxLines = 1,
                    style = TextStyle(color = textMutedColor, fontSize = 10.sp),
                )
            }
            Spacer(modifier = GlanceModifier.height(4.dp))
            LinearProgressIndicator(
                progress = (data.progressPercent / 100f).coerceIn(0f, 1f),
                modifier = GlanceModifier.fillMaxWidth().height(4.dp),
                color = barColor,
                backgroundColor = barBgColor,
            )
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = "${data.progressPercent.toInt()}%",
                style = TextStyle(color = textMutedColor, fontSize = 10.sp),
            )
        }
    }
}

@Composable
internal fun WideContinueReadingContent(
    context: Context,
    data: ContinueReadingWidgetData,
    opacity: Float = 0.80f,
) {
    val textColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface
    val textMutedColor = when {
        data.isEInk -> ColorProvider(Color.DarkGray)
        opacity < 0.40f -> GlanceTheme.colors.onSurface
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    val barColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.primary
    val barBgColor = if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.surfaceVariant

    if (data.isEmpty) {
        val launchAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(12.dp)
                .clickable(actionStartActivity(launchAppIntent)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(32.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
                Spacer(modifier = GlanceModifier.height(6.dp))
                Text(
                    text = context.getString(R.string.widget_empty_title),
                    style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 14.sp),
                )
                Spacer(modifier = GlanceModifier.height(2.dp))
                Text(
                    text = context.getString(R.string.widget_empty_subtitle),
                    style = TextStyle(color = textMutedColor, fontSize = 11.sp),
                )
            }
        }
        return
    }

    val resumeIntent = Intent(context, MainActivity::class.java).apply {
        putExtra(MainActivity.EXTRA_OPEN_BOOK_ID, data.bookId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(10.dp)
            .clickable(actionStartActivity(resumeIntent)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (data.coverBitmap != null) {
            Image(
                provider = ImageProvider(data.coverBitmap),
                contentDescription = data.title,
                modifier = GlanceModifier
                    .width(58.dp)
                    .height(86.dp)
                    .cornerRadius(6.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = GlanceModifier
                    .width(58.dp)
                    .height(86.dp)
                    .background(if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(24.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
            }
        }

        Spacer(modifier = GlanceModifier.width(10.dp))

        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = data.title,
                maxLines = 1,
                style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 14.sp),
            )
            if (data.author.isNotBlank()) {
                Spacer(modifier = GlanceModifier.height(2.dp))
                Text(
                    text = data.author,
                    maxLines = 1,
                    style = TextStyle(color = textMutedColor, fontSize = 11.sp),
                )
            }

            Spacer(modifier = GlanceModifier.height(6.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LinearProgressIndicator(
                    progress = (data.progressPercent / 100f).coerceIn(0f, 1f),
                    modifier = GlanceModifier.defaultWeight().height(5.dp),
                    color = barColor,
                    backgroundColor = barBgColor,
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                Text(
                    text = "${data.progressPercent.toInt()}%",
                    style = TextStyle(color = textMutedColor, fontSize = 11.sp),
                )
            }

            Spacer(modifier = GlanceModifier.height(8.dp))

            val resumeButtonColors = if (data.isEInk) {
                ButtonDefaults.buttonColors(
                    backgroundColor = ColorProvider(Color.Black),
                    contentColor = ColorProvider(Color.White),
                )
            } else {
                ButtonDefaults.buttonColors(
                    backgroundColor = GlanceTheme.colors.primary,
                    contentColor = GlanceTheme.colors.onPrimary,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    text = context.getString(R.string.widget_resume),
                    onClick = actionStartActivity(resumeIntent),
                    modifier = GlanceModifier.height(38.dp),
                    colors = resumeButtonColors,
                )

                if (data.hasAudio) {
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    val iconRes = if (data.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
                    Box(
                        modifier = GlanceModifier
                            .size(38.dp)
                            .cornerRadius(19.dp)
                            .background(if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.secondaryContainer)
                            .clickable(actionRunCallback<TogglePlayPauseAction>()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            provider = ImageProvider(iconRes),
                            contentDescription = context.getString(if (data.isPlaying) R.string.pause else R.string.play),
                            modifier = GlanceModifier.size(18.dp),
                            colorFilter = ColorFilter.tint(
                                if (data.isEInk) ColorProvider(Color.White) else GlanceTheme.colors.onSecondaryContainer,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LargeContinueReadingContent(
    context: Context,
    data: ContinueReadingWidgetData,
    opacity: Float = 0.80f,
) {
    val textColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface
    val textMutedColor = when {
        data.isEInk -> ColorProvider(Color.DarkGray)
        opacity < 0.40f -> GlanceTheme.colors.onSurface
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    val barColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.primary
    val barBgColor = if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.surfaceVariant

    if (data.isEmpty) {
        val launchAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(16.dp)
                .clickable(actionStartActivity(launchAppIntent)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(42.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
                Spacer(modifier = GlanceModifier.height(10.dp))
                Text(
                    text = context.getString(R.string.widget_empty_title),
                    style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 16.sp),
                )
                Spacer(modifier = GlanceModifier.height(4.dp))
                Text(
                    text = context.getString(R.string.widget_empty_subtitle),
                    style = TextStyle(color = textMutedColor, fontSize = 12.sp),
                )
                Spacer(modifier = GlanceModifier.height(12.dp))
                Button(
                    text = context.getString(R.string.widget_downloaded_open_app),
                    onClick = actionStartActivity(launchAppIntent),
                )
            }
        }
        return
    }

    val resumeIntent = Intent(context, MainActivity::class.java).apply {
        putExtra(MainActivity.EXTRA_OPEN_BOOK_ID, data.bookId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(14.dp)
            .clickable(actionStartActivity(resumeIntent)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (data.coverBitmap != null) {
            Image(
                provider = ImageProvider(data.coverBitmap),
                contentDescription = data.title,
                modifier = GlanceModifier
                    .width(82.dp)
                    .height(122.dp)
                    .cornerRadius(8.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = GlanceModifier
                    .width(82.dp)
                    .height(122.dp)
                    .background(if (data.isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_book),
                    contentDescription = null,
                    modifier = GlanceModifier.size(32.dp),
                    colorFilter = ColorFilter.tint(textColor),
                )
            }
        }

        Spacer(modifier = GlanceModifier.width(14.dp))

        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = data.title,
                maxLines = 2,
                style = TextStyle(color = textColor, fontWeight = FontWeight.Bold, fontSize = 16.sp),
            )
            if (data.author.isNotBlank()) {
                Spacer(modifier = GlanceModifier.height(2.dp))
                Text(
                    text = data.author,
                    maxLines = 1,
                    style = TextStyle(color = textMutedColor, fontSize = 12.sp),
                )
            }

            Spacer(modifier = GlanceModifier.height(8.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LinearProgressIndicator(
                    progress = (data.progressPercent / 100f).coerceIn(0f, 1f),
                    modifier = GlanceModifier.defaultWeight().height(6.dp),
                    color = barColor,
                    backgroundColor = barBgColor,
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Text(
                    text = "${data.progressPercent.toInt()}%",
                    style = TextStyle(color = textMutedColor, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
            }

            Spacer(modifier = GlanceModifier.height(12.dp))

            val resumeButtonColors = if (data.isEInk) {
                ButtonDefaults.buttonColors(
                    backgroundColor = ColorProvider(Color.Black),
                    contentColor = ColorProvider(Color.White),
                )
            } else {
                ButtonDefaults.buttonColors(
                    backgroundColor = GlanceTheme.colors.primary,
                    contentColor = GlanceTheme.colors.onPrimary,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    text = context.getString(R.string.widget_resume),
                    onClick = actionStartActivity(resumeIntent),
                    modifier = GlanceModifier.height(40.dp),
                    colors = resumeButtonColors,
                )

                if (data.hasAudio) {
                    Spacer(modifier = GlanceModifier.width(10.dp))
                    val iconRes = if (data.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
                    Box(
                        modifier = GlanceModifier
                            .size(40.dp)
                            .cornerRadius(20.dp)
                            .background(if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.secondaryContainer)
                            .clickable(actionRunCallback<TogglePlayPauseAction>()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            provider = ImageProvider(iconRes),
                            contentDescription = context.getString(if (data.isPlaying) R.string.pause else R.string.play),
                            modifier = GlanceModifier.size(20.dp),
                            colorFilter = ColorFilter.tint(
                                if (data.isEInk) ColorProvider(Color.White) else GlanceTheme.colors.onSecondaryContainer,
                            ),
                        )
                    }
                }
            }
        }
    }
}

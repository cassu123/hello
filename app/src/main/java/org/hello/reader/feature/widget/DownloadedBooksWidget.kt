package org.hello.reader.feature.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.glance.Button
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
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
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import org.hello.reader.R
import org.hello.reader.app.MainActivity

/**
 * Home-screen "Downloaded Books" widget built with Jetpack Glance.
 *
 * Features:
 * - Scrollable, responsive grid of book covers for downloaded books in the active server profile.
 * - Dynamic column/row scaling: when few books are downloaded, covers scale up to fill available space.
 * - Header with book count and browse shortcut at Large breakpoint.
 * - Distinct PendingIntent per book (via unique URI "hello://book/<id>") preventing Android intent collapsing.
 * - Monochrome high-contrast styling for E-ink devices.
 * - Graceful fallback title tile when cover is missing or timeout occurs.
 * - Empty state with direct launch to the app when no books are downloaded.
 * - Custom background transparency & theme via Glance state.
 */
class DownloadedBooksWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    companion object {
        val SMALL   = DpSize(140.dp, 110.dp)
        val COMPACT = DpSize(240.dp, 110.dp)
        val MEDIUM  = DpSize(240.dp, 170.dp)
        val LARGE   = DpSize(300.dp, 220.dp)

        fun createBookOpenUri(bookId: String): String = "hello://book/${Uri.encode(bookId)}"

        fun createBookOpenIntent(context: Context, bookId: String): Intent {
            return Intent(context, MainActivity::class.java).apply {
                data = createBookOpenUri(bookId).toUri()
                putExtra(MainActivity.EXTRA_OPEN_BOOK_ID, bookId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }

        fun createLaunchAppIntent(context: Context): Intent {
            return Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, COMPACT, MEDIUM, LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = DownloadedBooksWidgetUpdater.loadWidgetData(context)

        provideContent {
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
                    WidgetRoot(context, data, opacity)
                }
            }
        }
    }
}

@Composable
internal fun WidgetRoot(context: Context, data: DownloadedBooksWidgetData, opacity: Float = 0.80f) {
    if (data.isEmpty) {
        EmptyDownloadedBooksView(context, isEInk = data.isEInk)
        return
    }

    val size = LocalSize.current
    val isLarge = size.height >= 200.dp && size.width >= 280.dp

    val gridCalc = DownloadedBooksGridCalculator.compute(
        width = size.width,
        height = size.height,
        bookCount = data.books.size,
        isLarge = isLarge,
    )

    val textColor = if (data.isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface
    val textMutedColor = when {
        data.isEInk -> ColorProvider(Color.DarkGray)
        opacity < 0.40f -> GlanceTheme.colors.onSurface
        else -> GlanceTheme.colors.onSurfaceVariant
    }
    val launchAppIntent = DownloadedBooksWidget.createLaunchAppIntent(context)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(DownloadedBooksGridCalculator.GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (gridCalc.showHeader) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = context.getString(R.string.widget_downloaded_books_name),
                    style = TextStyle(
                        color = textColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                Text(
                    text = "(${data.books.size})",
                    style = TextStyle(
                        color = textMutedColor,
                        fontSize = 12.sp,
                    ),
                )
                Spacer(modifier = GlanceModifier.defaultWeight())
                Text(
                    text = context.getString(R.string.widget_browse_library),
                    modifier = GlanceModifier.clickable(actionStartActivity(launchAppIntent)),
                    style = TextStyle(
                        color = if (data.isEInk) textColor else GlanceTheme.colors.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            Spacer(modifier = GlanceModifier.height(4.dp))
        }

        val visibleBooks = data.books.take(gridCalc.maxVisibleBooks)
        val rows = visibleBooks.chunked(gridCalc.columns)

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            rows.forEachIndexed { rowIndex, rowBooks ->
                if (rowIndex > 0) {
                    Spacer(modifier = GlanceModifier.height(DownloadedBooksGridCalculator.GAP))
                }
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    rowBooks.forEachIndexed { colIndex, item ->
                        if (colIndex > 0) {
                            Spacer(modifier = GlanceModifier.width(DownloadedBooksGridCalculator.GAP))
                        }
                        DownloadedBookTile(
                            context = context,
                            item = item,
                            tileWidth = gridCalc.tileWidth,
                            tileHeight = gridCalc.tileHeight,
                            isEInk = data.isEInk,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadedBookTile(
    context: Context,
    item: DownloadedBookItem,
    tileWidth: Dp,
    tileHeight: Dp,
    isEInk: Boolean,
) {
    val openIntent = DownloadedBooksWidget.createBookOpenIntent(context, item.bookId)
    val tileBgColor = if (isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.secondaryContainer
    val textColor = if (isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSecondaryContainer

    Box(
        modifier = GlanceModifier
            .size(width = tileWidth, height = tileHeight)
            .clickable(actionStartActivity(openIntent)),
        contentAlignment = Alignment.Center,
    ) {
        if (item.coverBitmap != null) {
            Image(
                provider = ImageProvider(item.coverBitmap),
                contentDescription = item.title,
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(6.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(tileBgColor)
                    .cornerRadius(6.dp)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = GlanceModifier.fillMaxSize(),
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_book),
                        contentDescription = null,
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(textColor),
                    )
                    Spacer(modifier = GlanceModifier.height(4.dp))
                    Text(
                        text = item.title.ifBlank { context.getString(R.string.widget_downloaded_books_name) },
                        maxLines = 3,
                        style = TextStyle(
                            color = textColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyDownloadedBooksView(context: Context, isEInk: Boolean) {
    val textColor = if (isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurface
    val textMutedColor = if (isEInk) ColorProvider(Color.DarkGray) else GlanceTheme.colors.onSurfaceVariant
    val launchAppIntent = DownloadedBooksWidget.createLaunchAppIntent(context)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(16.dp)
            .clickable(actionStartActivity(launchAppIntent))
            .semantics { contentDescription = context.getString(R.string.widget_downloaded_open_app) },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_book),
                contentDescription = null,
                modifier = GlanceModifier.size(36.dp),
                colorFilter = ColorFilter.tint(textColor),
            )
            Spacer(modifier = GlanceModifier.height(8.dp))
            Text(
                text = context.getString(R.string.widget_downloaded_empty_title),
                style = TextStyle(
                    color = textColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = context.getString(R.string.widget_downloaded_empty_subtitle),
                style = TextStyle(
                    color = textMutedColor,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(modifier = GlanceModifier.height(10.dp))
            Button(
                text = context.getString(R.string.widget_downloaded_open_app),
                onClick = actionStartActivity(launchAppIntent),
            )
        }
    }
}

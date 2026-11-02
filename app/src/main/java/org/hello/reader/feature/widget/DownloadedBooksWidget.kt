package org.hello.reader.feature.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.GridCells
import androidx.glance.appwidget.lazy.LazyVerticalGrid
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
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
 * - Scrollable, resizable grid of book covers for downloaded books in the active server profile.
 * - Adaptive columns (~72.dp) using Glance [LazyVerticalGrid].
 * - Distinct PendingIntent per book (via unique URI "hello://book/<id>") preventing Android intent collapsing.
 * - Monochrome high-contrast styling for E-ink devices.
 * - Graceful fallback title tile when cover is missing or timeout occurs.
 * - Empty state with direct launch to the app when no books are downloaded.
 */
class DownloadedBooksWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = DownloadedBooksWidgetUpdater.loadWidgetData(context)

        provideContent {
            GlanceTheme {
                WidgetRoot(context, data)
            }
        }
    }

    companion object {
        fun createBookOpenUri(bookId: String): String = "hello://book/${Uri.encode(bookId)}"

        fun createBookOpenIntent(context: Context, bookId: String): Intent {
            return Intent(context, MainActivity::class.java).apply {
                data = Uri.parse(createBookOpenUri(bookId))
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
}

@Composable
private fun WidgetRoot(context: Context, data: DownloadedBooksWidgetData) {
    val rootBgColor = if (data.isEInk) ColorProvider(Color.White) else GlanceTheme.colors.surface

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(rootBgColor)
            .cornerRadius(16.dp)
            .padding(6.dp),
    ) {
        if (data.isEmpty) {
            EmptyDownloadedBooksView(context, isEInk = data.isEInk)
        } else {
            val gridCells = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                GridCells.Adaptive(minSize = 72.dp)
            } else {
                GridCells.Fixed(4)
            }
            LazyVerticalGrid(
                gridCells = gridCells,
                modifier = GlanceModifier.fillMaxSize(),
            ) {
                items(data.books) { item ->
                    DownloadedBookTile(context, item, isEInk = data.isEInk)
                }
            }
        }
    }
}

@Composable
private fun DownloadedBookTile(
    context: Context,
    item: DownloadedBookItem,
    isEInk: Boolean,
) {
    val openIntent = DownloadedBooksWidget.createBookOpenIntent(context, item.bookId)
    val tileBgColor = if (isEInk) ColorProvider(Color.LightGray) else GlanceTheme.colors.surfaceVariant
    val textColor = if (isEInk) ColorProvider(Color.Black) else GlanceTheme.colors.onSurfaceVariant

    Box(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(4.dp)
            .clickable(actionStartActivity(openIntent)),
        contentAlignment = Alignment.Center,
    ) {
        if (item.coverBitmap != null) {
            Image(
                provider = ImageProvider(item.coverBitmap),
                contentDescription = item.title,
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .cornerRadius(6.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(104.dp)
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
                        modifier = GlanceModifier.size(20.dp),
                        colorFilter = ColorFilter.tint(textColor),
                    )
                    Spacer(modifier = GlanceModifier.height(4.dp))
                    Text(
                        text = item.title.ifBlank { context.getString(R.string.widget_downloaded_books_name) },
                        maxLines = 3,
                        style = TextStyle(
                            color = textColor,
                            fontSize = 10.sp,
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
            .clickable(actionStartActivity(launchAppIntent)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
            modifier = GlanceModifier.padding(16.dp),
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
        }
    }
}

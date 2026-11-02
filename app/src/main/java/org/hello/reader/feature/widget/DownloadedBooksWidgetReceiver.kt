package org.hello.reader.feature.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/**
 * Standard [GlanceAppWidgetReceiver] binding [DownloadedBooksWidget] to the home screen.
 */
class DownloadedBooksWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DownloadedBooksWidget()
}

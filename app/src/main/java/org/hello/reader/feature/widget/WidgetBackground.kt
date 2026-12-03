package org.hello.reader.feature.widget

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.unit.ColorProvider
import org.hello.reader.R

@Composable
fun WidgetBackground(
    context: Context,
    opacity: Float,
    themeMode: WidgetThemeMode,
    isEInk: Boolean,
    modifier: GlanceModifier = GlanceModifier,
    content: @Composable () -> Unit,
) {
    if (isEInk) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(R.dimen.widget_corner_radius)
                .background(ColorProvider(Color.White)),
        ) {
            content()
        }
        return
    }

    val isDark = WidgetConfig.resolveIsDark(context, themeMode)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val surfaceColor = WidgetConfig.resolveSurfaceColor(context, isDark, opacity)
        val rimRes = WidgetConfig.getRimDrawable(isDark)

        Box(
            modifier = modifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(R.dimen.widget_corner_radius)
                .background(ColorProvider(surfaceColor)),
        ) {
            // Specular 1dp rim highlight on top of translucent surface
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(R.dimen.widget_corner_radius)
                    .background(ImageProvider(rimRes)),
            ) {}

            content()
        }
    } else {
        // API 26-30: Robust shape drawable with pre-baked alpha and 1dp rim to prevent losing rounded corners
        val bgDrawableRes = WidgetConfig.getFallbackDrawableRes(isDark, opacity)

        Box(
            modifier = modifier
                .fillMaxSize()
                .appWidgetBackground()
                .background(ImageProvider(bgDrawableRes)),
        ) {
            content()
        }
    }
}

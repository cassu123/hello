package org.hello.reader.feature.widget

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.color.ColorProviders
import androidx.glance.material3.ColorProviders
import org.hello.reader.R
import org.hello.reader.ui.theme.NightSeed
import org.hello.reader.ui.theme.PaperSeed
import org.hello.reader.ui.theme.buildColorScheme
import kotlin.math.roundToInt

enum class WidgetThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
}

object WidgetConfig {
    val KEY_OPACITY = floatPreferencesKey("widget_opacity")
    val KEY_THEME_MODE = stringPreferencesKey("widget_theme_mode")

    const val DEFAULT_OPACITY = 0.80f
    const val MIN_OPACITY = 0.20f
    const val MAX_OPACITY = 1.00f

    val HelloWidgetBrandColors: ColorProviders by lazy {
        ColorProviders(
            light = buildColorScheme(PaperSeed),
            dark = buildColorScheme(NightSeed),
        )
    }

    val HelloWidgetForcedDarkColors: ColorProviders by lazy {
        ColorProviders(
            light = buildColorScheme(NightSeed),
            dark = buildColorScheme(NightSeed),
        )
    }

    val HelloWidgetForcedLightColors: ColorProviders by lazy {
        ColorProviders(
            light = buildColorScheme(PaperSeed),
            dark = buildColorScheme(PaperSeed),
        )
    }

    fun resolveIsDark(context: Context, themeMode: WidgetThemeMode): Boolean {
        return when (themeMode) {
            WidgetThemeMode.DARK -> true
            WidgetThemeMode.LIGHT -> false
            WidgetThemeMode.SYSTEM -> {
                val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightMode == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    fun resolveSurfaceColor(context: Context, isDark: Boolean, opacity: Float): Color {
        val clampedOpacity = opacity.coerceIn(MIN_OPACITY, MAX_OPACITY)
        val alphaInt = (clampedOpacity * 255f).roundToInt().coerceIn(0, 255)

        val baseColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val resId = if (isDark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
            try {
                ContextCompat.getColor(context, resId)
            } catch (_: Exception) {
                if (isDark) 0xFF1B1C20.toInt() else 0xFFFBFAF7.toInt()
            }
        } else {
            if (isDark) 0xFF1B1C20.toInt() else 0xFFFBFAF7.toInt()
        }

        val argb = (alphaInt shl 24) or (baseColor and 0x00FFFFFF)
        return Color(argb)
    }

    @DrawableRes
    fun getRimDrawable(isDark: Boolean): Int {
        return if (isDark) R.drawable.widget_glass_rim_dark else R.drawable.widget_glass_rim_light
    }

    @DrawableRes
    fun getFallbackDrawableRes(isDark: Boolean, opacity: Float): Int {
        val pct = (opacity * 100f).roundToInt().coerceIn(20, 100)
        val rounded = ((pct + 5) / 10 * 10).coerceIn(20, 100)
        return when (rounded) {
            20 -> if (isDark) R.drawable.widget_bg_dark_20 else R.drawable.widget_bg_light_20
            30 -> if (isDark) R.drawable.widget_bg_dark_30 else R.drawable.widget_bg_light_30
            40 -> if (isDark) R.drawable.widget_bg_dark_40 else R.drawable.widget_bg_light_40
            50 -> if (isDark) R.drawable.widget_bg_dark_50 else R.drawable.widget_bg_light_50
            60 -> if (isDark) R.drawable.widget_bg_dark_60 else R.drawable.widget_bg_light_60
            70 -> if (isDark) R.drawable.widget_bg_dark_70 else R.drawable.widget_bg_light_70
            80 -> if (isDark) R.drawable.widget_bg_dark_80 else R.drawable.widget_bg_light_80
            90 -> if (isDark) R.drawable.widget_bg_dark_90 else R.drawable.widget_bg_light_90
            else -> if (isDark) R.drawable.widget_bg_dark_100 else R.drawable.widget_bg_light_100
        }
    }

    fun isValidProvider(
        expectedPackage: String,
        provider: android.content.ComponentName?,
        allowedComponents: Set<android.content.ComponentName>,
    ): Boolean {
        if (provider == null) return false
        if (provider.packageName != expectedPackage) return false
        return allowedComponents.contains(provider)
    }
}

fun Preferences?.resolveOpacity(): Float {
    if (this == null) return WidgetConfig.DEFAULT_OPACITY
    return (this[WidgetConfig.KEY_OPACITY] ?: WidgetConfig.DEFAULT_OPACITY).coerceIn(
        WidgetConfig.MIN_OPACITY,
        WidgetConfig.MAX_OPACITY,
    )
}

fun Preferences?.resolveThemeMode(): WidgetThemeMode {
    if (this == null) return WidgetThemeMode.SYSTEM
    val raw = this[WidgetConfig.KEY_THEME_MODE] ?: return WidgetThemeMode.SYSTEM
    return try {
        WidgetThemeMode.valueOf(raw)
    } catch (_: IllegalArgumentException) {
        WidgetThemeMode.SYSTEM
    }
}

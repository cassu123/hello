package org.hello.reader.feature.widget

import android.content.ComponentName
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetConfigTest {

    @Test
    fun testResolveOpacityDefaultsAndClamping() {
        val nullPrefs: Preferences? = null
        assertEquals(WidgetConfig.DEFAULT_OPACITY, nullPrefs.resolveOpacity(), 0.001f)

        val emptyPrefs = preferencesOf()
        assertEquals(WidgetConfig.DEFAULT_OPACITY, emptyPrefs.resolveOpacity(), 0.001f)

        val customPrefs = preferencesOf(WidgetConfig.KEY_OPACITY to 0.60f)
        assertEquals(0.60f, customPrefs.resolveOpacity(), 0.001f)

        val lowPrefs = preferencesOf(WidgetConfig.KEY_OPACITY to 0.05f)
        assertEquals(WidgetConfig.MIN_OPACITY, lowPrefs.resolveOpacity(), 0.001f)

        val highPrefs = preferencesOf(WidgetConfig.KEY_OPACITY to 1.50f)
        assertEquals(WidgetConfig.MAX_OPACITY, highPrefs.resolveOpacity(), 0.001f)
    }

    @Test
    fun testResolveThemeModeDefaultsAndFallback() {
        val nullPrefs: Preferences? = null
        assertEquals(WidgetThemeMode.SYSTEM, nullPrefs.resolveThemeMode())

        val emptyPrefs = preferencesOf()
        assertEquals(WidgetThemeMode.SYSTEM, emptyPrefs.resolveThemeMode())

        val darkPrefs = preferencesOf(WidgetConfig.KEY_THEME_MODE to "DARK")
        assertEquals(WidgetThemeMode.DARK, darkPrefs.resolveThemeMode())

        val lightPrefs = preferencesOf(WidgetConfig.KEY_THEME_MODE to "LIGHT")
        assertEquals(WidgetThemeMode.LIGHT, lightPrefs.resolveThemeMode())

        val invalidPrefs = preferencesOf(WidgetConfig.KEY_THEME_MODE to "UNKNOWN_MODE")
        assertEquals(WidgetThemeMode.SYSTEM, invalidPrefs.resolveThemeMode())
    }

    @Test
    fun testFallbackDrawableResReturnsValidDrawables() {
        for (opacity in listOf(0.2f, 0.5f, 0.8f, 1.0f)) {
            val darkRes = WidgetConfig.getFallbackDrawableRes(isDark = true, opacity = opacity)
            val lightRes = WidgetConfig.getFallbackDrawableRes(isDark = false, opacity = opacity)
            assertTrue("Dark res ID should be positive", darkRes > 0)
            assertTrue("Light res ID should be positive", lightRes > 0)
        }
    }

    @Test
    fun testWidgetStateIsolationBetweenWidgetAAndWidgetB() {
        val widgetAPrefs = preferencesOf(
            WidgetConfig.KEY_OPACITY to 0.40f,
            WidgetConfig.KEY_THEME_MODE to "DARK",
        )
        val widgetBPrefs = preferencesOf(
            WidgetConfig.KEY_OPACITY to 0.90f,
            WidgetConfig.KEY_THEME_MODE to "LIGHT",
        )

        assertEquals(0.40f, widgetAPrefs.resolveOpacity(), 0.001f)
        assertEquals(WidgetThemeMode.DARK, widgetAPrefs.resolveThemeMode())

        assertEquals(0.90f, widgetBPrefs.resolveOpacity(), 0.001f)
        assertEquals(WidgetThemeMode.LIGHT, widgetBPrefs.resolveThemeMode())
    }

    @Test
    fun testWidgetSecurityValidatorRejectsForeignOrUnknownProviders() {
        val appPackage = "org.hello.reader"
        val continueComponent = ComponentName(appPackage, "org.hello.reader.feature.widget.ContinueReadingWidgetReceiver")
        val downloadedComponent = ComponentName(appPackage, "org.hello.reader.feature.widget.DownloadedBooksWidgetReceiver")
        val allowed = setOf(continueComponent, downloadedComponent)

        // 1. Null provider
        assertFalse("Null provider must be rejected", WidgetConfig.isValidProvider(appPackage, null, allowed))

        // 2. Foreign package
        val foreignComponent = ComponentName("com.evil.malware", "com.evil.malware.FakeWidgetReceiver")
        assertFalse("Foreign package must be rejected", WidgetConfig.isValidProvider(appPackage, foreignComponent, allowed))

        // 3. Foreign package attempting spoofed class name
        val spoofedComponent = ComponentName("com.evil.malware", "org.hello.reader.feature.widget.ContinueReadingWidgetReceiver")
        assertFalse("Spoofed class from wrong package must be rejected", WidgetConfig.isValidProvider(appPackage, spoofedComponent, allowed))

        // 4. Same package but unapproved component (e.g. activity or unapproved receiver)
        val activityComponent = ComponentName(appPackage, "org.hello.reader.app.MainActivity")
        assertFalse("Unapproved component in same package must be rejected", WidgetConfig.isValidProvider(appPackage, activityComponent, allowed))

        // 5. Valid approved components
        assertTrue("ContinueReadingWidgetReceiver must be accepted", WidgetConfig.isValidProvider(appPackage, continueComponent, allowed))
        assertTrue("DownloadedBooksWidgetReceiver must be accepted", WidgetConfig.isValidProvider(appPackage, downloadedComponent, allowed))
    }
}

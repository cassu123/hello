package org.hello.reader.core.model

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import org.hello.reader.core.data.ReaderPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `contrast ratios match WCAG reference values`() {
        // Black on white is the maximum, 21:1.
        val max = WcagContrastValidator.evaluate("#FFFFFF", "#000000")!!
        assertEquals(21.0, max.ratio, 0.0)
        assertTrue(max.passesAAA)
        // Order of background/foreground doesn't matter.
        assertEquals(max, WcagContrastValidator.evaluate("#000000", "#FFFFFF"))
        // #767676 on white is the classic "just passes AA" grey (4.54:1).
        val aa = WcagContrastValidator.evaluate("#FFFFFF", "#767676")!!
        assertEquals(4.54, aa.ratio, 0.0)
        assertTrue(aa.passesAA)
        assertFalse(aa.passesAAA)
        // #777777 on white fails AA (4.48:1).
        val fail = WcagContrastValidator.evaluate("#FFFFFF", "#777777")!!
        assertEquals(4.48, fail.ratio, 0.0)
        assertFalse(fail.passesAA)
        // Identical colors are 1:1.
        assertEquals(1.0, WcagContrastValidator.evaluate("#3B2E1E", "#3B2E1E")!!.ratio, 0.0)
    }

    @Test
    fun `contrast accepts ARGB and rejects malformed hex`() {
        assertEquals(21.0, WcagContrastValidator.evaluate("#FFFFFFFF", "FF000000")!!.ratio, 0.0)
        assertNull(WcagContrastValidator.evaluate("#FFF", "#000000"))
        assertNull(WcagContrastValidator.evaluate("#FFFFFF", "#00000G"))
        assertNull(WcagContrastValidator.evaluate("", "#000000"))
    }

    @Test
    fun `custom theme colors only apply with the custom preset`() {
        val custom = ReaderSettings(customBackgroundHex = "#101010", customForegroundHex = "#EFEFEF")
        assertEquals(ReaderThemePreset.PAPER.backgroundHex, custom.effectiveBackgroundHex)
        val selected = custom.copy(themePreset = ReaderThemePreset.CUSTOM)
        assertEquals("#101010", selected.effectiveBackgroundHex)
        assertEquals("#EFEFEF", selected.effectiveForegroundHex)
    }

    @Test
    fun `preferences repository clamps typography and round-trips custom font and letter spacing`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("p.preferences_pb").also { it.delete() } },
            )
            assertEquals(ReaderSettings(), repo.settings.first())

            repo.updateSettings {
                it.copy(
                    fontScalePercent = 400,
                    lineHeightMultiplier = 0.2f,
                    letterSpacingEm = 1f,
                    fontFamily = ReaderFontFamily.CUSTOM,
                    customFontUri = "content://fonts/42",
                )
            }
            val saved = repo.settings.first()
            assertEquals(250, saved.fontScalePercent)
            assertEquals(1.0f, saved.lineHeightMultiplier, 0f)
            assertEquals(0.25f, saved.letterSpacingEm, 0f)
            assertEquals(ReaderFontFamily.CUSTOM, saved.fontFamily)
            assertEquals("content://fonts/42", saved.customFontUri)

            repo.updateSettings { it.copy(fontScalePercent = 10, letterSpacingEm = -1f) }
            val low = repo.settings.first()
            assertEquals(80, low.fontScalePercent)
            assertEquals(-0.05f, low.letterSpacingEm, 0f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `custom theme name and day night mode persist and resolve effective properties`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("theme.preferences_pb").also { it.delete() } },
            )
            repo.updateSettings {
                it.copy(
                    themePreset = ReaderThemePreset.CUSTOM,
                    customThemeName = "Sweetie Amber",
                    customIsNight = true,
                    customBackgroundHex = "#1A1412",
                    customForegroundHex = "#F2E8DF",
                    customHighlightHex = "#E07A5F",
                )
            }
            val saved = repo.settings.first()
            assertEquals(ReaderThemePreset.CUSTOM, saved.themePreset)
            assertEquals("Sweetie Amber", saved.effectiveThemeName)
            assertTrue(saved.isNightTheme)
            assertEquals("#1A1412", saved.effectiveBackgroundHex)
            assertEquals("#F2E8DF", saved.effectiveForegroundHex)
            assertEquals("#E07A5F", saved.effectiveHighlightHex)

            // Preset fallback when preset is not CUSTOM
            val preset = saved.copy(themePreset = ReaderThemePreset.WARM_SEPIA)
            assertEquals("Warm Sepia", preset.effectiveThemeName)
            assertFalse(preset.isNightTheme)
            assertEquals("#F4ECD8", preset.effectiveBackgroundHex)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `withPresetSelected updates day or night slot and flips mode when necessary`() {
        val lightSettings = ReaderSettings(
            darkModePreference = DarkModePreference.LIGHT,
            selectedLightTheme = ReaderThemePreset.PAPER.name,
            selectedDarkTheme = ReaderThemePreset.NIGHT.name,
        )

        // Selecting a night preset while in light mode flips to dark mode
        val flippedDark = lightSettings.withPresetSelected(ReaderThemePreset.SLATE_GRAY)
        assertEquals(ReaderThemePreset.SLATE_GRAY, flippedDark.themePreset)
        assertEquals(ReaderThemePreset.SLATE_GRAY.name, flippedDark.selectedDarkTheme)
        assertEquals(DarkModePreference.DARK, flippedDark.darkModePreference)

        // Selecting a light preset while in dark mode flips to light mode
        val flippedLight = flippedDark.withPresetSelected(ReaderThemePreset.GREEN_TEA)
        assertEquals(ReaderThemePreset.GREEN_TEA, flippedLight.themePreset)
        assertEquals(ReaderThemePreset.GREEN_TEA.name, flippedLight.selectedLightTheme)
        assertEquals(DarkModePreference.LIGHT, flippedLight.darkModePreference)
    }

    @Test
    fun `reading profile matching detects slider changes and deletion`() {
        val settings = ReaderSettings()
        val defaultProfile = DefaultReadingProfiles.first { it.id == "preset_default" }
        assertTrue(defaultProfile.matches(settings))

        // Adjusting font scale breaks the match so active profile is un-highlighted
        val modified = settings.copy(fontScalePercent = 120)
        assertFalse(defaultProfile.matches(modified))

        // Custom profile creation and deletion
        val custom = ReadingProfile(
            id = "custom_1",
            name = "My Profile",
            fontScalePercent = 120,
        )
        val withCustom = modified.copy(readingProfiles = modified.readingProfiles + custom)
        assertTrue(custom.matches(withCustom))

        val deleted = withCustom.removeCustomReadingProfile("custom_1")
        assertFalse(deleted.readingProfiles.any { it.id == "custom_1" })
    }

    @Test
    fun `picking Paper as light theme or Night as dark theme in settings is preserved even after choosing another theme`() {
        val settings = ReaderSettings(
            themePreset = ReaderThemePreset.WARM_SEPIA,
            selectedLightTheme = ReaderThemePreset.WARM_SEPIA.name,
            darkModePreference = DarkModePreference.LIGHT,
        )
        val updated = settings.copy(selectedLightTheme = ReaderThemePreset.PAPER.name)
        val resolved = updated.withDayNightResolved(isSystemInDark = false)
        assertEquals(ReaderThemePreset.PAPER, resolved.themePreset)
        assertEquals(ReaderThemePreset.PAPER.name, resolved.selectedLightTheme)

        val darkSettings = ReaderSettings(
            themePreset = ReaderThemePreset.DUNE,
            selectedDarkTheme = ReaderThemePreset.DUNE.name,
            darkModePreference = DarkModePreference.DARK,
        )
        val updatedDark = darkSettings.copy(selectedDarkTheme = ReaderThemePreset.NIGHT.name)
        val resolvedDark = updatedDark.withDayNightResolved(isSystemInDark = true)
        assertEquals(ReaderThemePreset.NIGHT, resolvedDark.themePreset)
        assertEquals(ReaderThemePreset.NIGHT.name, resolvedDark.selectedDarkTheme)
    }

    @Test
    fun `device mode flips to dark or light when theme selected in Aa sheet and custom night theme is dark`() {
        val deviceSettings = ReaderSettings(
            darkModePreference = DarkModePreference.DEVICE,
            selectedLightTheme = ReaderThemePreset.PAPER.name,
            selectedDarkTheme = ReaderThemePreset.NIGHT.name,
        )

        // Selecting dark preset while system is light flips to DARK
        val pickedNight = deviceSettings.withPresetSelected(ReaderThemePreset.NIGHT, isSystemInDark = false)
        assertEquals(DarkModePreference.DARK, pickedNight.darkModePreference)
        assertEquals(ReaderThemePreset.NIGHT.name, pickedNight.selectedDarkTheme)
        val resolvedAtDay = pickedNight.withDayNightResolved(isSystemInDark = false)
        assertEquals(ReaderThemePreset.NIGHT, resolvedAtDay.themePreset)

        // Selecting light preset while showing dark flips to LIGHT
        val pickedSepia = pickedNight.withPresetSelected(ReaderThemePreset.WARM_SEPIA, isSystemInDark = true)
        assertEquals(DarkModePreference.LIGHT, pickedSepia.darkModePreference)
        assertEquals(ReaderThemePreset.WARM_SEPIA.name, pickedSepia.selectedLightTheme)
        val resolvedAtNight = pickedSepia.withDayNightResolved(isSystemInDark = true)
        assertEquals(ReaderThemePreset.WARM_SEPIA, resolvedAtNight.themePreset)

        val customNight = ReaderSettings(
            darkModePreference = DarkModePreference.LIGHT,
            themePreset = ReaderThemePreset.CUSTOM,
            customIsNight = true,
            customThemeName = "Night Owl",
        ).withPresetSelected(ReaderThemePreset.CUSTOM, isSystemInDark = false)
        assertEquals("CUSTOM", customNight.selectedDarkTheme)
        assertEquals(DarkModePreference.DARK, customNight.darkModePreference)

        val customDay = ReaderSettings(
            darkModePreference = DarkModePreference.DARK,
            themePreset = ReaderThemePreset.CUSTOM,
            customIsNight = false,
            customThemeName = "Sunny Day",
        ).withPresetSelected(ReaderThemePreset.CUSTOM, isSystemInDark = true)
        assertEquals("CUSTOM", customDay.selectedLightTheme)
        assertEquals(DarkModePreference.LIGHT, customDay.darkModePreference)
    }

    @Test
    fun `DEVICE with system light tapping a light preset stays DEVICE`() {
        val deviceSettings = ReaderSettings(
            darkModePreference = DarkModePreference.DEVICE,
            selectedLightTheme = ReaderThemePreset.PAPER.name,
            selectedDarkTheme = ReaderThemePreset.NIGHT.name,
        )

        // When phone is in light mode, tapping Warm Sepia (light) should stay DEVICE
        val updated = deviceSettings.withPresetSelected(ReaderThemePreset.WARM_SEPIA, isSystemInDark = false)
        assertEquals(DarkModePreference.DEVICE, updated.darkModePreference)
        assertEquals(ReaderThemePreset.WARM_SEPIA, updated.themePreset)
        assertEquals(ReaderThemePreset.WARM_SEPIA.name, updated.selectedLightTheme)

        // At night, it will still switch to night theme
        val resolvedAtNight = updated.withDayNightResolved(isSystemInDark = true)
        assertEquals(ReaderThemePreset.NIGHT, resolvedAtNight.themePreset)

        // And in daytime, it shows Warm Sepia
        val resolvedAtDay = updated.withDayNightResolved(isSystemInDark = false)
        assertEquals(ReaderThemePreset.WARM_SEPIA, resolvedAtDay.themePreset)
    }

    @Test
    fun `legacy preferences without selectedLightTheme or selectedDarkTheme migrate from themePreset`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("migration.preferences_pb").also { it.delete() } },
            )
            // Legacy JSON simulating user who previously had WARM_SEPIA
            val legacySepiaJson = """{"themePreset":"WARM_SEPIA","darkModePreference":"DEVICE"}"""
            val decodedSepia = repo.decodeSettings(legacySepiaJson)
            assertEquals(ReaderThemePreset.WARM_SEPIA.name, decodedSepia.selectedLightTheme)
            assertEquals(ReaderThemePreset.NIGHT.name, decodedSepia.selectedDarkTheme)

            // Legacy JSON simulating user who previously had SLATE_GRAY
            val legacySlateJson = """{"themePreset":"SLATE_GRAY","darkModePreference":"DARK"}"""
            val decodedSlate = repo.decodeSettings(legacySlateJson)
            assertEquals(ReaderThemePreset.SLATE_GRAY.name, decodedSlate.selectedDarkTheme)
            assertEquals(ReaderThemePreset.PAPER.name, decodedSlate.selectedLightTheme)

            // Legacy JSON simulating user who had custom night theme
            val legacyCustomJson = """{"themePreset":"CUSTOM","customIsNight":true,"customThemeName":"Dark Star"}"""
            val decodedCustom = repo.decodeSettings(legacyCustomJson)
            assertEquals("CUSTOM", decodedCustom.selectedDarkTheme)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pageTurnAnimation defaults to CURL and round-trips through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        assertEquals(PageTurnAnimation.CURL, defaultSettings.pageTurnAnimation)
        assertEquals("Flip", PageTurnAnimation.CURL.displayName)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("anim_test.preferences_pb").also { it.delete() } },
            )
            val jsonSlide = """{"pageTurnAnimation":"SLIDE"}"""
            val decodedSlide = repo.decodeSettings(jsonSlide)
            assertEquals(PageTurnAnimation.SLIDE, decodedSlide.pageTurnAnimation)

            val jsonCover = """{"pageTurnAnimation":"COVER"}"""
            val decodedCover = repo.decodeSettings(jsonCover)
            assertEquals(PageTurnAnimation.COVER, decodedCover.pageTurnAnimation)

            val jsonNone = """{"pageTurnAnimation":"NONE"}"""
            val decodedNone = repo.decodeSettings(jsonNone)
            assertEquals(PageTurnAnimation.NONE, decodedNone.pageTurnAnimation)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `eInk and volume button settings round-trip through preferences`() = runBlocking {
        assertEquals("#FFFFFF", ReaderThemePreset.E_INK.backgroundHex)
        assertEquals("#000000", ReaderThemePreset.E_INK.foregroundHex)
        assertEquals("#333333", ReaderThemePreset.E_INK.highlightHex)
        assertFalse(ReaderThemePreset.E_INK.isNight)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("eink_test.preferences_pb").also { it.delete() } },
            )
            val json = """{"volumeButtonsTurnPages":true,"eInkOptimized":true,"themePreset":"E_INK","twoPageViewMode":"ON"}"""
            val decoded = repo.decodeSettings(json)
            assertTrue(decoded.volumeButtonsTurnPages)
            assertTrue(decoded.eInkOptimized)
            assertEquals(ReaderThemePreset.E_INK, decoded.themePreset)
            assertEquals(TwoPageViewMode.ON, decoded.twoPageViewMode)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `keepPlayingAfterAppClose defaults to false and round-trips through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        assertFalse(defaultSettings.keepPlayingAfterAppClose)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("keep_playing_test.preferences_pb").also { it.delete() } },
            )
            val jsonTrue = """{"keepPlayingAfterAppClose":true}"""
            val decodedTrue = repo.decodeSettings(jsonTrue)
            assertTrue(decodedTrue.keepPlayingAfterAppClose)

            val jsonFalse = """{"keepPlayingAfterAppClose":false}"""
            val decodedFalse = repo.decodeSettings(jsonFalse)
            assertFalse(decodedFalse.keepPlayingAfterAppClose)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `alwaysShowBackToReadingPosition defaults to false and round-trips through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        assertFalse(defaultSettings.alwaysShowBackToReadingPosition)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("back_to_reading_test.preferences_pb").also { it.delete() } },
            )
            val jsonTrue = """{"alwaysShowBackToReadingPosition":true}"""
            val decodedTrue = repo.decodeSettings(jsonTrue)
            assertTrue(decodedTrue.alwaysShowBackToReadingPosition)

            val jsonFalse = """{"alwaysShowBackToReadingPosition":false}"""
            val decodedFalse = repo.decodeSettings(jsonFalse)
            assertFalse(decodedFalse.alwaysShowBackToReadingPosition)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `keepScreenOn defaults to false and round-trips through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        assertFalse(defaultSettings.keepScreenOn)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("keep_screen_on_test.preferences_pb").also { it.delete() } },
            )
            // JSON without the field decodes to default false
            val jsonEmpty = """{}"""
            val decodedEmpty = repo.decodeSettings(jsonEmpty)
            assertFalse(decodedEmpty.keepScreenOn)

            val jsonTrue = """{"keepScreenOn":true}"""
            val decodedTrue = repo.decodeSettings(jsonTrue)
            assertTrue(decodedTrue.keepScreenOn)

            val jsonFalse = """{"keepScreenOn":false}"""
            val decodedFalse = repo.decodeSettings(jsonFalse)
            assertFalse(decodedFalse.keepScreenOn)

            // Round-trip update through repository
            repo.updateSettings { it.copy(keepScreenOn = true) }
            val saved = repo.settings.first()
            assertTrue(saved.keepScreenOn)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `applyProfile preserves device preference keepScreenOn`() {
        val settings = ReaderSettings(keepScreenOn = true)
        val profile = DefaultReadingProfiles.first()
        val applied = settings.applyProfile(profile)
        assertTrue(applied.keepScreenOn)
    }

    @Test
    fun `brightness settings default to follow system and round-trip through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        assertTrue(defaultSettings.brightnessFollowSystem)
        assertEquals(100, defaultSettings.brightnessPercent)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("brightness_test.preferences_pb").also { it.delete() } },
            )
            val jsonManual = """{"brightnessFollowSystem":false,"brightnessPercent":65}"""
            val decodedManual = repo.decodeSettings(jsonManual)
            assertFalse(decodedManual.brightnessFollowSystem)
            assertEquals(65, decodedManual.brightnessPercent)

            val jsonFollow = """{"brightnessFollowSystem":true,"brightnessPercent":40}"""
            val decodedFollow = repo.decodeSettings(jsonFollow)
            assertTrue(decodedFollow.brightnessFollowSystem)
            assertEquals(40, decodedFollow.brightnessPercent)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `fullRefreshIntervalPages round-trips through preferences`() = runBlocking {
        val defaultSettings = ReaderSettings()
        val expectedDefault = if (org.hello.reader.core.util.DeviceProfile.isCurrentDeviceEInk) 10 else 0
        assertEquals(expectedDefault, defaultSettings.fullRefreshIntervalPages)

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("full_refresh_test.preferences_pb").also { it.delete() } },
            )
            val jsonInterval = """{"fullRefreshIntervalPages":20}"""
            val decoded = repo.decodeSettings(jsonInterval)
            assertEquals(20, decoded.fullRefreshIntervalPages)

            val jsonOff = """{"fullRefreshIntervalPages":0}"""
            val decodedOff = repo.decodeSettings(jsonOff)
            assertEquals(0, decodedOff.fullRefreshIntervalPages)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `withEInkOptimized sets zero animation, ghosting refresh default, and preserves custom interval`() {
        val base = ReaderSettings(
            eInkOptimized = false,
            pageTurnAnimation = PageTurnAnimation.CURL,
            fullRefreshIntervalPages = 0,
        )
        val colorOptimized = base.withEInkOptimized(enabled = true, isColorEInk = true)
        assertTrue(colorOptimized.eInkOptimized)
        assertEquals(PageTurnAnimation.NONE, colorOptimized.pageTurnAnimation)
        assertEquals(5, colorOptimized.fullRefreshIntervalPages)

        val monoOptimized = base.withEInkOptimized(enabled = true, isColorEInk = false)
        assertTrue(monoOptimized.eInkOptimized)
        assertEquals(PageTurnAnimation.NONE, monoOptimized.pageTurnAnimation)
        assertEquals(10, monoOptimized.fullRefreshIntervalPages)

        // Existing user interval is preserved when re-enabling E-Ink mode
        val customInterval = base.copy(fullRefreshIntervalPages = 2).withEInkOptimized(enabled = true, isColorEInk = true)
        assertEquals(2, customInterval.fullRefreshIntervalPages)

        val turnedOff = colorOptimized.withEInkOptimized(enabled = false)
        assertFalse(turnedOff.eInkOptimized)
        assertEquals(PageTurnAnimation.CURL, turnedOff.pageTurnAnimation)
        assertEquals(5, turnedOff.fullRefreshIntervalPages)
    }

    @Test
    fun `eInkImageFilterMode round-trips and E-Ink Crisp preset is present in defaults`() = runBlocking {
        val eInkPreset = DefaultReadingProfiles.firstOrNull { it.id == "preset_eink" }
        assertTrue(eInkPreset != null)
        assertEquals("E-Ink Crisp", eInkPreset!!.name)
        assertEquals(1, eInkPreset.boldWeight)
        assertEquals(105, eInkPreset.fontScalePercent)
        assertEquals(ReadingLayoutMode.PAGED, eInkPreset.layoutMode)

        val applied = ReaderSettings().applyProfile(eInkPreset)
        assertTrue(eInkPreset.matches(applied))

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("eink_filter_test.preferences_pb").also { it.delete() } },
            )
            assertEquals(EInkImageFilterMode.AUTO, ReaderSettings().eInkImageFilterMode)
            repo.updateSettings { it.copy(eInkImageFilterMode = EInkImageFilterMode.VIVID_COLOR) }
            assertEquals(EInkImageFilterMode.VIVID_COLOR, repo.settings.first().eInkImageFilterMode)

            // Upgrading from an install with older saved profiles merges in preset_eink
            val legacyJson = """{"readingProfiles":[{"id":"preset_default","name":"Default"}]}"""
            val upgraded = repo.decodeSettings(legacyJson)
            assertTrue(upgraded.readingProfiles.any { it.id == "preset_default" })
            assertTrue(upgraded.readingProfiles.any { it.id == "preset_eink" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `H7 withEInkOptimized preserves and restores previous pageTurnAnimation across Slide Cover None and Curl`() = runBlocking {
        for (anim in PageTurnAnimation.entries) {
            val initial = ReaderSettings(eInkOptimized = false, pageTurnAnimation = anim)
            val enabled = initial.withEInkOptimized(enabled = true, isColorEInk = false)
            assertTrue(enabled.eInkOptimized)
            assertEquals(PageTurnAnimation.NONE, enabled.pageTurnAnimation)

            val restored = enabled.withEInkOptimized(enabled = false, isColorEInk = false)
            assertFalse(restored.eInkOptimized)
            assertEquals("Expected $anim to be restored after E-Ink off", anim, restored.pageTurnAnimation)
        }

        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val repo = ReaderPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("eink_anim_restore.preferences_pb").also { it.delete() } },
            )
            repo.updateSettings { it.copy(eInkOptimized = false, pageTurnAnimation = PageTurnAnimation.SLIDE) }
            repo.updateSettings { it.withEInkOptimized(enabled = true, isColorEInk = true) }
            repo.updateSettings { it.withEInkOptimized(enabled = false, isColorEInk = true) }
            assertEquals(PageTurnAnimation.SLIDE, repo.settings.first().pageTurnAnimation)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `H2 isSafeSvgMarkup allows standard SVG 1_1 DOCTYPE and runs linearly while blocking XXE and external refs`() {
        val safeSvg = """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100">
              <defs><linearGradient id="g"><stop offset="0%" stop-color="#000"/></linearGradient></defs>
              <rect id="r" width="100" height="100" fill="url(#g)"/>
              <use xlink:href="#r"/>
            </svg>
        """.trimIndent()
        assertTrue(org.hello.reader.app.isSafeSvgMarkup(safeSvg))

        val standardSvg11 = """
            <?xml version="1.0"?>
            <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">
            <svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><rect width="10" height="10"/></svg>
        """.trimIndent()
        assertTrue("Standard SVG 1.1 DOCTYPE should be allowed", org.hello.reader.app.isSafeSvgMarkup(standardSvg11))

        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<!DOCTYPE svg [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><svg/>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<!DOCTYPE svg SYSTEM "https://evil.example/xxe.dtd"><svg/>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<!ENTITY xxe SYSTEM "file:///etc/passwd"><svg/>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image xlink:href="https://evil.example/track.png"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="http://127.0.0.1/local.png"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="file:///etc/passwd"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="../../secret.png"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><rect fill="url(https://evil.example/bg.png)"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><style>@import "https://evil.example/a.css";</style></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<?xml-stylesheet href="https://evil.example/a.css"?><svg/>"""))
        // Embedded raster base64 allowed ONLY on <image> (not SVG/HTML payloads or other resource refs)
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:image/svg+xml;base64,PHN2Zy8+"/></svg>"""))
        assertFalse(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:text/html;base64,PHNjcmlwdD4="/></svg>"""))
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg><image xlink:href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="/></svg>"""))
        val jpeg1x1 = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00, 0xFF.toByte(), 0xD9.toByte()))
        val gif1x1 = java.util.Base64.getEncoder().encodeToString("GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1))
        val webp1x1 = java.util.Base64.getEncoder().encodeToString(
            "RIFF".toByteArray(Charsets.US_ASCII) + byteArrayOf(22, 0, 0, 0) +
                "WEBPVP8X".toByteArray(Charsets.US_ASCII) + byteArrayOf(10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        )
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:image/jpeg;base64,$jpeg1x1"/></svg>"""))
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:image/gif;base64,$gif1x1"/></svg>"""))
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:image/webp;base64,$webp1x1"/></svg>"""))
        assertFalse("Corrupt/truncated embedded raster header without dimensions must be blocked", org.hello.reader.app.isSafeSvgMarkup("""<svg><image href="data:image/jpeg;base64,/9j/4AAQ"/></svg>"""))
        // Links on <a> (credits/licenses) are not fetched by the SVG renderer and must not blank the image
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg><a href="https://creativecommons.org/licenses/by/4.0/"><text>CC BY</text></a></svg>"""))
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("""<svg xmlns:xlink="http://www.w3.org/1999/xlink"><a xlink:href="https://example.com"><rect width="10" height="10"/></a></svg>"""))

        val tStart = System.nanoTime()
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("url(".repeat(16_000)))
        val urlElapsedMs = (System.nanoTime() - tStart) / 1_000_000L
        assertTrue("Expected linear time (<500ms) for 64KB url( input, took ${urlElapsedMs}ms", urlElapsedMs < 500L)

        val cdataStart = System.nanoTime()
        assertTrue(org.hello.reader.app.isSafeSvgMarkup("<svg>" + "<![CDATA[".repeat(60_000) + "]]></svg>"))
        val cdataElapsedMs = (System.nanoTime() - cdataStart) / 1_000_000L
        assertTrue("Expected linear time (<500ms) for repeated CDATA input, took ${cdataElapsedMs}ms", cdataElapsedMs < 500L)

        // Full-stream & encoding checks (SvgProbe cases)
        val bomb = """<!DOCTYPE svg [<!ENTITY a "aaaa">]><svg><text>&a;</text></svg>"""
        assertFalse(org.hello.reader.app.isSafeSvgBytes(("<!--" + " ".repeat(70_000) + "-->" + bomb).toByteArray(Charsets.UTF_8)))
        assertFalse(org.hello.reader.app.isSafeSvgBytes(("\uFEFF" + bomb).toByteArray(Charsets.UTF_16LE)))
        assertFalse(org.hello.reader.app.isSafeSvgBytes(("\uFEFF" + bomb).toByteArray(Charsets.UTF_16BE)))
        assertFalse(org.hello.reader.app.isSafeSvgBytes(bomb.toByteArray(Charsets.UTF_16LE)))
        assertTrue(org.hello.reader.app.isSafeSvgBytes(standardSvg11.toByteArray(Charsets.UTF_8)))
        assertTrue(org.hello.reader.app.isSafeSvgBytes(("\uFEFF" + standardSvg11).toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun `H2 embedded raster data URI enforces pixel limit and SVG use fan-out is bounded linearly`() {
        fun pngHeader(w: Int, h: Int): ByteArray = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 73, 72, 68, 82,
            (w ushr 24).toByte(), (w ushr 16).toByte(), (w ushr 8).toByte(), w.toByte(),
            (h ushr 24).toByte(), (h ushr 16).toByte(), (h ushr 8).toByte(), h.toByte(),
            8, 2, 0, 0, 0,
        )
        fun svgWithPng(w: Int, h: Int): String {
            val b64 = java.util.Base64.getEncoder().encodeToString(pngHeader(w, h))
            return """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100"><image width="100" height="100" xlink:href="data:image/png;base64,$b64"/></svg>"""
        }

        assertTrue("4000x4000 embedded PNG (16 MP <= 36 MP) should be allowed", org.hello.reader.app.isSafeSvgMarkup(svgWithPng(4000, 4000)))
        assertFalse("12000x12000 embedded PNG (144 MP) must be blocked", org.hello.reader.app.isSafeSvgMarkup(svgWithPng(12000, 12000)))
        assertFalse("20000x20000 embedded PNG (400 MP) must be blocked", org.hello.reader.app.isSafeSvgMarkup(svgWithPng(20000, 20000)))

        // Billion-laughs <use> fan-out bomb (10^8 expanded nodes in ~2 KB)
        val defs = StringBuilder("""<g id="l0"><rect width="1" height="1"/></g>""")
        for (l in 1..8) defs.append("<g id=\"l$l\">" + "<use xlink:href=\"#l${l - 1}\"/>".repeat(10) + "</g>")
        val bombSvg = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100"><defs>$defs</defs><use xlink:href="#l8"/></svg>"""
        val t0 = System.nanoTime()
        assertFalse("Exponential <use> fan-out bomb must be rejected", org.hello.reader.app.isSafeSvgMarkup(bombSvg))
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("Expected linear rejection (<500ms), took ${elapsedMs}ms", elapsedMs < 500L)

        // Direct cycle in <use> must also be rejected
        val cyclicSvg = """<svg xmlns="http://www.w3.org/2000/svg"><defs><g id="a"><use href="#b"/></g><g id="b"><use href="#a"/></g></defs><use href="#a"/></svg>"""
        assertFalse("Cyclic <use> must be rejected", org.hello.reader.app.isSafeSvgMarkup(cyclicSvg))

        // Normal benign <use> reuse remains allowed
        val normalUseSvg = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><defs><circle id="dot" r="4"/></defs><use href="#dot" x="10"/><use href="#dot" x="20"/></svg>"""
        assertTrue("Normal benign <use> must remain allowed", org.hello.reader.app.isSafeSvgMarkup(normalUseSvg))
    }
}

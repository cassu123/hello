package org.hello.reader.feature.settings

import kotlinx.serialization.json.Json
import org.hello.reader.core.model.DarkModePreference
import org.hello.reader.core.model.ReaderFontFamily
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReaderThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderThemeAndFontTest {

    private val device = ReaderSettings(darkModePreference = DarkModePreference.DEVICE)

    @Test
    fun `picking a night theme by day keeps following the device`() {
        val picked = device.withThemeSlot(ReaderThemePreset.DUNE, night = true, isSystemInDark = false)
        assertEquals(DarkModePreference.DEVICE, picked.darkModePreference)
        assertEquals("DUNE", picked.selectedDarkTheme)
        assertEquals("PAPER", picked.selectedLightTheme)
        assertEquals(ReaderThemePreset.PAPER, picked.themePreset)
    }

    @Test
    fun `picking the theme that is showing changes the page`() {
        val night = device.withThemeSlot(ReaderThemePreset.DUNE, night = true, isSystemInDark = true)
        assertEquals(ReaderThemePreset.DUNE, night.themePreset)
        val day = device.withThemeSlot(ReaderThemePreset.ARCTIC, night = false, isSystemInDark = false)
        assertEquals(ReaderThemePreset.ARCTIC, day.themePreset)
        assertEquals("NIGHT", day.selectedDarkTheme)
    }

    @Test
    fun `light, device and dark show their own slot`() {
        val both = device.copy(selectedLightTheme = "PEACH", selectedDarkTheme = "DUNE")
        assertEquals(ReaderThemePreset.PEACH, both.withDarkMode(DarkModePreference.LIGHT, true).themePreset)
        assertEquals(ReaderThemePreset.DUNE, both.withDarkMode(DarkModePreference.DARK, false).themePreset)
        assertEquals(ReaderThemePreset.DUNE, both.withDarkMode(DarkModePreference.DEVICE, true).themePreset)
        assertEquals(ReaderThemePreset.PEACH, both.withDarkMode(DarkModePreference.DEVICE, false).themePreset)
    }

    @Test
    fun `a new custom theme starts from the page on screen`() {
        val started = device.withCustomThemeStarted(isSystemInDark = true)
        assertEquals(ReaderThemePreset.CUSTOM, started.themePreset)
        assertEquals("#1B1C20", started.customBackgroundHex)
        assertEquals("#E3E1DC", started.customForegroundHex)
        assertEquals("#A9BDFF", started.customHighlightHex)
        assertTrue(started.customIsNight)
        assertEquals("CUSTOM", started.selectedDarkTheme)
        assertEquals("PAPER", started.selectedLightTheme)
        assertEquals(DarkModePreference.DEVICE, started.darkModePreference)
    }

    @Test
    fun `editing an existing custom theme keeps its colors`() {
        val existing = device.copy(customBackgroundHex = "#EAF0E6", customForegroundHex = "#22301F")
        val started = existing.withCustomThemeStarted(isSystemInDark = true)
        assertEquals("#EAF0E6", started.customBackgroundHex)
        assertFalse(started.customIsNight)
        assertEquals(DarkModePreference.LIGHT, started.darkModePreference)
    }

    @Test
    fun `moving custom to night frees the day slot`() {
        val moved = device.copy(selectedLightTheme = "CUSTOM").withCustomNight(isNight = true, isSystemInDark = false)
        assertEquals("PAPER", moved.selectedLightTheme)
        assertEquals("CUSTOM", moved.selectedDarkTheme)
        assertEquals(DarkModePreference.DARK, moved.darkModePreference)
    }

    @Test
    fun `moving custom to day frees the night slot and leaves other picks alone`() {
        val moved = device.copy(customIsNight = true, selectedDarkTheme = "CUSTOM")
            .withCustomNight(isNight = false, isSystemInDark = true)
        assertEquals("NIGHT", moved.selectedDarkTheme)
        assertEquals("CUSTOM", moved.selectedLightTheme)

        val untouched = device.copy(selectedLightTheme = "ARCTIC").withCustomNight(isNight = true, isSystemInDark = true)
        assertEquals("ARCTIC", untouched.selectedLightTheme)
    }

    @Test
    fun `theme menus split the presets and put custom on its own side`() {
        assertEquals(
            listOf("PAPER", "GREEN_TEA", "WARM_SEPIA", "SOFT_CREAM", "GRAY", "PEACH", "ARCTIC", "E_INK"),
            themeChoices(device, night = false).map { it.name },
        )
        assertEquals(
            listOf("NIGHT", "NORDIC_MIST", "SLATE_GRAY", "SOLARIZED_DARK", "OLED_BLACK", "RIVER_SONG", "CYBERPUNK", "DUNE"),
            themeChoices(device, night = true).map { it.name },
        )
        val withCustom = device.copy(customThemeName = "Evening tea", customIsNight = true)
        assertTrue(ReaderThemePreset.CUSTOM in themeChoices(withCustom, night = true))
        assertFalse(ReaderThemePreset.CUSTOM in themeChoices(withCustom, night = false))
    }

    @Test
    fun `every bundled font is offered exactly once`() {
        val offered = FontGroups.flatMap { it.second }
        assertEquals(16, offered.size)
        assertEquals(ReaderFontFamily.entries.toSet() - ReaderFontFamily.CUSTOM, offered.toSet())
    }

    @Test
    fun `fonts saved by earlier versions still load`() {
        listOf("ATKINSON_HYPERLEGIBLE", "LITERATA", "BOOKERLY", "OPEN_DYSLEXIC", "CUSTOM").forEach { saved ->
            val loaded = Json.decodeFromString(ReaderSettings.serializer(), """{"fontFamily":"$saved"}""")
            assertEquals(saved, loaded.fontFamily.name)
        }
    }
}

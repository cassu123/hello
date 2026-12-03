package org.hello.reader.ui

import androidx.compose.ui.graphics.Color
import org.hello.reader.core.model.ReaderThemePreset
import org.hello.reader.ui.components.needsLightBarIcons
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemBarIconsTest {

    @Test
    fun `every night theme gets light icons and every day theme dark ones`() {
        ReaderThemePreset.entries.forEach { preset ->
            val background = Color((0xFF000000L or preset.backgroundHex.removePrefix("#").toLong(16)).toInt())
            assertEquals(preset.name, preset.isNight, needsLightBarIcons(background))
        }
    }
}

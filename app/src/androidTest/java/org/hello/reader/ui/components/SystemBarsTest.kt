package org.hello.reader.ui.components

import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Clock and battery icons follow what's behind them, whatever the phone's dark mode. */
@RunWith(AndroidJUnit4::class)
class SystemBarsTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun darkIcons(window: Window): Pair<Boolean, Boolean> = rule.runOnUiThread {
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars to isAppearanceLightNavigationBars
        }
    }

    @Test
    fun iconsFollowTheAppThenThePageThenTheAppAgain() {
        var appDark by mutableStateOf(false)
        var page by mutableStateOf<Color?>(null)
        rule.setContent {
            MaterialTheme(colorScheme = if (appDark) darkColorScheme() else lightColorScheme()) {
                SystemBarIconsHost { page?.let { SystemBarBackground(it) } }
            }
        }
        fun expectDarkIcons(dark: Boolean) {
            rule.waitForIdle()
            assertEquals(dark to dark, darkIcons(rule.activity.window))
        }
        expectDarkIcons(true)
        rule.runOnUiThread { page = Color.Black }
        expectDarkIcons(false)
        rule.runOnUiThread { page = Color.White }
        expectDarkIcons(true)
        rule.runOnUiThread { appDark = true }
        expectDarkIcons(true) // the page still wins
        rule.runOnUiThread { page = null }
        expectDarkIcons(false)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun aSheetsOwnWindowFollowsTheTheme() {
        var dark by mutableStateOf(true)
        var sheetWindow: Window? = null
        rule.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                HelloBottomSheet(onDismissRequest = {}) {
                    val view = LocalView.current
                    SideEffect { sheetWindow = (view.parent as? DialogWindowProvider)?.window }
                    Text("Sheet")
                }
            }
        }
        rule.waitForIdle()
        assertEquals(false to false, darkIcons(checkNotNull(sheetWindow)))
        rule.runOnUiThread { dark = false }
        rule.waitForIdle()
        assertEquals(true to true, darkIcons(checkNotNull(sheetWindow)))
    }
}

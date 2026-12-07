package org.hello.reader.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetBookNavigationTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun resumingTheOpenBookKeepsItsReaderEntryAndOpensADifferentBook() {
        lateinit var nav: NavHostController
        rule.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { }
                composable<SettingsRoute> { }
                composable<ReaderRoute> { }
            }
        }

        rule.runOnIdle {
            nav.navigate(ReaderRoute("first", openAudioPlayer = true))
            val existing = checkNotNull(nav.currentBackStackEntry)
            nav.resumeWidgetBook("first")
            assertSame(existing, nav.currentBackStackEntry)

            // When the open book's reader sits below another destination (e.g. Settings),
            // resuming from a widget pops back to the topmost matching ReaderRoute entry.
            nav.navigate(SettingsRoute)
            nav.resumeWidgetBook("first")
            assertSame(existing, nav.currentBackStackEntry)

            nav.resumeWidgetBook("second")
            assertEquals(ReaderRoute("second"), nav.currentBackStackEntry?.toRoute<ReaderRoute>())
            nav.navigate(ReaderRoute("first", openForReading = true))
            val nearestFirst = checkNotNull(nav.currentBackStackEntry)
            nav.navigate(SettingsRoute)
            nav.resumeWidgetBook("first")
            assertSame(nearestFirst, nav.currentBackStackEntry)

            nav.popBackStack()
            assertEquals(ReaderRoute("second"), nav.currentBackStackEntry?.toRoute<ReaderRoute>())
            nav.popBackStack()
            assertSame(existing, nav.currentBackStackEntry)
        }
    }
}

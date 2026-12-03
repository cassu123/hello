package org.hello.reader.ui.components

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensitiveScreenTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun secure(): Boolean =
        rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun flagSecureAndTouchFilterAreOnWhileShownAndRestoredAfter() {
        var show by mutableStateOf(true)
        rule.setContent { if (show) SensitiveScreen() }
        rule.waitForIdle()
        assertTrue("FLAG_SECURE while the sensitive screen is shown", secure())
        assertTrue(rule.activity.window.decorView.findViewById<android.view.View>(android.R.id.content)
            .let { content -> generateSequence(content) { (it as? android.view.ViewGroup)?.getChildAt(0) }.any { it.filterTouchesWhenObscured } })

        show = false
        rule.waitForIdle()
        assertFalse("FLAG_SECURE cleared after leaving", secure())
    }
}

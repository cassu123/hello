package org.hello.reader.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/**
 * SU7: while this composable is on screen, block screenshots / screen recording / the recents
 * thumbnail (FLAG_SECURE) and ignore touches while another app draws over us (tapjacking;
 * minSdk 26 predates Android 12's built-in overlay protection). Both are restored on leave,
 * so the rest of the app (e.g. the reader) can still be screenshotted.
 */
@Composable
fun SensitiveScreen(blockScreenshots: Boolean = true) {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    DisposableEffect(view, activity, blockScreenshots) {
        val previousFilter = view.filterTouchesWhenObscured
        view.filterTouchesWhenObscured = true
        if (blockScreenshots) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            view.filterTouchesWhenObscured = previousFilter
            if (blockScreenshots) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

package org.hello.reader.ui.components

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import org.hello.reader.core.util.findActivity
import org.hello.reader.ui.theme.bestOn

// The scrims enableEdgeToEdge uses by default, for navigation bars that need one.
private val LightNavigationScrim = Color(0xE6FFFFFF)
private val DarkNavigationScrim = Color(0x801B1B1B)

private val LocalBarBackgrounds = staticCompositionLocalOf<MutableList<State<Color>>?> { null }

/** Whether the system bar icons over [background] should be light. */
internal fun needsLightBarIcons(background: Color): Boolean = bestOn(background) == Color.White

/**
 * Colors the status and navigation bar icons for what is behind them: the app background, or the
 * innermost [SystemBarBackground]. The app's theme can differ from the phone's, so the phone's
 * dark mode alone can't decide this.
 */
@Composable
fun SystemBarIconsHost(content: @Composable () -> Unit) {
    val backgrounds = remember { mutableStateListOf<State<Color>>() }
    val lightIcons = needsLightBarIcons(backgrounds.lastOrNull()?.value ?: MaterialTheme.colorScheme.background)
    val activity = LocalView.current.context.findActivity() as? ComponentActivity
    val configuration = LocalConfiguration.current
    LaunchedEffect(activity, lightIcons, configuration) {
        val transparent = Color.Transparent.toArgb()
        activity?.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(transparent, transparent) { lightIcons },
            navigationBarStyle = SystemBarStyle.auto(LightNavigationScrim.toArgb(), DarkNavigationScrim.toArgb()) { lightIcons },
        )
    }
    CompositionLocalProvider(LocalBarBackgrounds provides backgrounds, content = content)
}

/** Declares that [color] is behind the system bars for as long as this is composed (the reading page). */
@Composable
fun SystemBarBackground(color: Color) {
    val backgrounds = LocalBarBackgrounds.current ?: return
    val latest = rememberUpdatedState(color)
    DisposableEffect(backgrounds) {
        backgrounds.add(latest)
        onDispose { backgrounds.remove(latest) }
    }
}

/**
 * [ModalBottomSheet] with bar icons that follow the theme. A sheet is its own window, and Material
 * colors that window's icons from the phone's dark mode. Use this for every sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelloBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    val lightIcons = needsLightBarIcons(MaterialTheme.colorScheme.background)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = containerColor,
        scrimColor = scrimColor,
        dragHandle = dragHandle,
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !lightIcons
                isAppearanceLightNavigationBars = !lightIcons
            }
        }
        content()
    }
}

/**
 * A strip of screen background the height of the status bar. Draw it last, aligned to the top of
 * a scrolling screen, so content scrolled up never runs under the clock and status icons.
 */
@Composable
fun StatusBarScrim(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsTopHeight(WindowInsets.statusBars)
            .background(MaterialTheme.colorScheme.background),
    )
}

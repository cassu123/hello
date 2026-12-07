package org.hello.reader.feature.widget

import android.Manifest
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.hello.reader.app.HelloApplication
import org.hello.reader.core.engine.audio.NowPlaying
import org.hello.reader.core.engine.audio.PlaybackOwner
import org.hello.reader.core.model.Book
import org.hello.reader.core.model.BookMediaType
import org.hello.reader.feature.player.MiniPlayerHost
import org.hello.reader.ui.theme.HelloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class PlaybackSkipDeviceCheck {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun hostedWidgetAndMiniPlayerFollowChangesWithoutRebinding() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as HelloApplication
        val repository = app.container.readerPreferencesRepository
        val original = runBlocking { repository.settings.first() }
        val session = app.container.playbackSession
        val book = Book("local_skip_device_test", "local", title = "The Long Journey", authors = listOf("A. Narrator"), mediaType = BookMediaType.AUDIO_ONLY)
        val skips = LinkedBlockingQueue<Long>()
        val owner = object : PlaybackOwner {
            override fun pauseFromSession() = Unit
            override fun skipBy(deltaMs: Long) { skips.add(deltaMs) }
        }
        val manager = AppWidgetManager.getInstance(app)
        // After a fresh install (connectedAndroidTest reinstalls every run), WorkManager enables its
        // RescheduleReceiver the first time Glance schedules work. That PACKAGE_CHANGED makes the
        // system re-read our widget providers and reset every host view to its default view, once,
        // a second or so after the first update. Count the reset so the check can redraw after it
        // instead of racing it.
        val rescheduleReceiver = ComponentName(app, "androidx.work.impl.background.systemalarm.RescheduleReceiver")
        val expectProviderReset = app.packageManager.getComponentEnabledSetting(rescheduleReceiver) !=
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val providerResets = AtomicInteger()
        val host = object : AppWidgetHost(app, 8462) {
            override fun onProviderChanged(appWidgetId: Int, appWidget: AppWidgetProviderInfo) {
                super.onProviderChanged(appWidgetId, appWidget)
                providerResets.incrementAndGet()
            }
        }
        val id = host.allocateAppWidgetId()
        val widget = NowPlayingWidget()
        val hostWidth = mutableStateOf(250.dp)
        val height = mutableStateOf(80.dp)
        val dark = mutableStateOf(false)
        lateinit var hostView: AppWidgetHostView
        val size = SizeF(250f, 80f)
        val screenshotDir = File(app.externalCacheDir ?: app.cacheDir, "skip-control-checks").apply { mkdirs() }

        fun saveBitmap(name: String, image: Bitmap) {
            File(screenshotDir, "$name.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }

        fun widgetReady(back: Int, forward: Int): Boolean = onMain {
            val views = allViews(hostView).toList()
            val labels = views.filterIsInstance<TextView>().map { it.text.toString() }
            labels.count { it == back.toString() } >= (if (back == forward) 2 else 1) &&
                forward.toString() in labels &&
                views.any { it.contentDescription?.toString() == "Back $back seconds" } &&
                views.any { it.contentDescription?.toString() == "Forward $forward seconds" }
        }

        fun waitWidget(step: String, timeoutMs: Long = 30_000, predicate: () -> Boolean) {
            try {
                rule.waitUntil(timeoutMs, predicate)
            } catch (t: Throwable) {
                val diag = onMain {
                    val views = allViews(hostView).toList()
                    val texts = views.filterIsInstance<TextView>().map { it.text.toString() }
                    val descs = views.mapNotNull { it.contentDescription?.toString() }
                    val dm = hostView.resources.displayMetrics
                    val opts = manager.getAppWidgetOptions(id)
                    val optSizes = opts.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                    "step=$step host=${hostView.width}x${hostView.height} density=${dm.density} " +
                        "pad=(${hostView.paddingLeft},${hostView.paddingTop},${hostView.paddingRight},${hostView.paddingBottom}) " +
                        "optSizes=$optSizes minW=${opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)} " +
                        "children=${hostView.childCount} texts=$texts descs=$descs"
                }
                throw AssertionError("Widget wait timed out ($diag)", t)
            }
        }

        fun captureWidget(name: String) {
            val bitmap = onMain {
                Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888).also {
                    hostView.draw(Canvas(it))
                }
            }
            saveBitmap(name, bitmap)
        }

        fun clickWidget(label: String, expected: Long) {
            rule.runOnIdle {
                val views = allViews(hostView).toList()
                val button = views.firstOrNull { it.contentDescription?.toString() == label }
                    ?: error(
                        "Missing widget control '$label'; host=${hostView.width}x${hostView.height}, " +
                            "texts=${views.filterIsInstance<TextView>().map { it.text.toString() }}, " +
                            "descs=${views.mapNotNull { it.contentDescription?.toString() }}",
                    )
                val origin = IntArray(2).also(hostView::getLocationInWindow)
                val target = IntArray(2).also(button::getLocationInWindow)
                val x = target[0] - origin[0] + button.width / 2f
                val y = target[1] - origin[1] + button.height / 2f
                val bottom = target[1] - origin[1] + button.height
                assertTrue("Widget control $label at $x,$y outside ${hostView.width}x${hostView.height}", x >= 0 && x < hostView.width && y >= 0 && y < hostView.height)
                assertTrue("Widget control $label vertically clipped: ${button.width}x${button.height} (bottom=$bottom vs host=${hostView.height})", button.height >= button.width - 4 && bottom <= hostView.height)
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        assertTrue("Widget control $label did not consume touch action $action", hostView.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
            }
            assertEquals("Skip action for $label", expected, skips.poll(15, TimeUnit.SECONDS))
        }

        try {
            runBlocking { repository.updateSettings { it.copy(skipBackSeconds = 15, skipForwardSeconds = 30) } }
            rule.runOnUiThread {
                session.attach(book, owner)
                session.publish(owner, NowPlaying(book, "Chapter Two", 45_000L, 180_000L, false, 1.25f))
            }
            val provider = ComponentName(app, NowPlayingWidgetReceiver::class.java)
            val options = Bundle().apply {
                putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(size))
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 250)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 80)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 80)
            }
            val bound = if (manager.bindAppWidgetIdIfAllowed(id, provider, options)) {
                true
            } else {
                instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
                try {
                    manager.bindAppWidgetIdIfAllowed(id, provider, options)
                } finally {
                    instrumentation.uiAutomation.dropShellPermissionIdentity()
                }
            }
            assertTrue("Could not bind the temporary app widget host", bound)
            val glanceId = GlanceAppWidgetManager(app).getGlanceIdBy(id)
            rule.runOnUiThread {
                hostView = host.createView(rule.activity, id, checkNotNull(manager.getAppWidgetInfo(id)))
                hostView.setPadding(0, 0, 0, 0)
                host.startListening()
            }
            rule.setContent {
                HelloTheme(darkTheme = dark.value) {
                    Surface {
                        Column(Modifier.width(360.dp).padding(top = 40.dp)) {
                            AndroidView(factory = { hostView }, modifier = Modifier.width(hostWidth.value).height(height.value))
                            MiniPlayerHost(onOpen = {}, modifier = Modifier.testTag("skip-mini-player").width(360.dp))
                        }
                    }
                }
            }
            val wideMidPx = onMain { (120f * hostView.resources.displayMetrics.density).toInt() }
            rule.waitUntil(10_000) { onMain { hostView.width > 0 && hostView.height > 0 && hostView.height < wideMidPx } }
            runBlocking { widget.update(app, glanceId) }
            waitWidget("baseline 15/30") { widgetReady(15, 30) }
            if (expectProviderReset) {
                rule.waitUntil(30_000) {
                    app.packageManager.getComponentEnabledSetting(rescheduleReceiver) ==
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED && providerResets.get() > 0
                }
                runBlocking { widget.update(app, glanceId) }
                waitWidget("baseline 15/30 after provider reset") { widgetReady(15, 30) }
            }
            captureWidget("widget-baseline")
            clickWidget("Back 15 seconds", -15_000L)
            clickWidget("Forward 30 seconds", 30_000L)

            for ((back, forward) in listOf(15 to 30, 45 to 45)) {
                // The existing host must update solely from the settings change.
                runBlocking { repository.updateSettings { it.copy(skipBackSeconds = back, skipForwardSeconds = forward) } }
                waitWidget("settings $back/$forward") { widgetReady(back, forward) }
                rule.onNodeWithContentDescription("Forward $forward seconds").assertIsDisplayed()
                rule.onNodeWithContentDescription("Forward $forward seconds").performClick()
                assertEquals(forward * 1_000L, skips.poll(15, TimeUnit.SECONDS))
                if (back == 45) clickWidget("Back 45 seconds", -45_000L)

                for (theme in listOf(WidgetThemeMode.LIGHT, WidgetThemeMode.DARK)) {
                    val themeName = theme.name.lowercase()
                    rule.runOnIdle { dark.value = theme == WidgetThemeMode.DARK }
                    runBlocking {
                        updateAppWidgetState(app, glanceId) { it[WidgetConfig.KEY_THEME_MODE] = theme.name }
                    }
                    for ((variant, heightDp) in listOf("wide" to 80, "large" to 170)) {
                        val variantSize = SizeF(250f, heightDp.toFloat())
                        val variantOptions = Bundle(options).apply {
                            putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(variantSize))
                            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
                            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
                        }
                        rule.runOnIdle {
                            height.value = heightDp.dp
                            manager.updateAppWidgetOptions(id, variantOptions)
                        }
                        rule.waitUntil(10_000) {
                            onMain { (variant == "large") == (hostView.height >= wideMidPx) }
                        }
                        runBlocking { widget.update(app, glanceId) }
                        waitWidget("$variant $themeName $back/$forward") {
                            widgetReady(back, forward) &&
                                onMain {
                                    val texts = allViews(hostView).filterIsInstance<TextView>()
                                    val title = texts.firstOrNull { it.text.toString() == "The Long Journey" }
                                        ?: return@onMain false
                                    val c = title.currentTextColor
                                    val luma = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
                                    val isLightText = luma > 0.5f
                                    isLightText == (theme == WidgetThemeMode.DARK) &&
                                        texts.any { it.text.toString() == "Chapter Two" } == (variant == "large")
                                }
                        }
                        rule.waitForIdle()
                        onMain {
                            for (desc in listOf("Back $back seconds", "Forward $forward seconds")) {
                                val button = allViews(hostView).first { it.contentDescription?.toString() == desc }
                                val origin = IntArray(2).also(hostView::getLocationInWindow)
                                val pos = IntArray(2).also(button::getLocationInWindow)
                                val bottom = pos[1] - origin[1] + button.height
                                assertTrue(
                                    "$variant $themeName $desc clipped: ${button.width}x${button.height}, bottom=$bottom, hostH=${hostView.height}",
                                    button.height >= button.width - 4 && bottom <= hostView.height,
                                )
                            }
                        }
                        captureWidget("widget-$variant-$themeName-$back-$forward")
                    }
                    saveBitmap(
                        "mini-player-$themeName-$forward",
                        rule.onNodeWithTag("skip-mini-player").captureToImage().asAndroidBitmap(),
                    )
                }
            }

            // Resizing the host container alone (without re-calling widget.update) must switch
            // cleanly across small (140x70) -> wide (250x80) -> large (250x170).
            for ((label, wDp, hDp) in listOf(
                Triple("small", 140, 70),
                Triple("wide", 250, 80),
                Triple("large", 250, 170),
            )) {
                val resizeOpts = Bundle(options).apply {
                    putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(wDp.toFloat(), hDp.toFloat())))
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp)
                }
                rule.runOnIdle {
                    hostWidth.value = wDp.dp
                    height.value = hDp.dp
                    manager.updateAppWidgetOptions(id, resizeOpts)
                }
                waitWidget("resize $label") {
                    onMain {
                        val texts = allViews(hostView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
                        val descs = allViews(hostView).mapNotNull { it.contentDescription?.toString() }.toList()
                        when (label) {
                            "small" -> "Play" in descs && "Back 45 seconds" !in descs
                            "wide" -> "Back 45 seconds" in descs && "Chapter Two" !in texts
                            else -> "Back 45 seconds" in descs && "Chapter Two" in texts
                        }
                    }
                }
                rule.waitForIdle()
                captureWidget("widget-resize-$label")
            }
        } finally {
            rule.runOnUiThread {
                host.stopListening()
                host.deleteAppWidgetId(id)
                session.detach(owner, null)
            }
            runBlocking { repository.updateSettings { original } }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun allViews(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(allViews(view.getChildAt(index)))
        }
    }
}

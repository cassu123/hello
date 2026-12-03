package org.hello.reader.feature.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.hello.reader.R
import org.hello.reader.ui.theme.HelloTheme
import kotlin.math.roundToInt

class WidgetConfigActivity : ComponentActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val appWidgetManager = AppWidgetManager.getInstance(this)
        val info = appWidgetManager.getAppWidgetInfo(appWidgetId)
        val provider = info?.provider
        val continueReadingComponent = ComponentName(this, ContinueReadingWidgetReceiver::class.java)
        val downloadedBooksComponent = ComponentName(this, DownloadedBooksWidgetReceiver::class.java)

        if (!WidgetConfig.isValidProvider(
                expectedPackage = packageName,
                provider = provider,
                allowedComponents = setOf(
                    continueReadingComponent,
                    downloadedBooksComponent,
                    ComponentName(this, NowPlayingWidgetReceiver::class.java),
                ),
            )
        ) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        setContent {
            HelloTheme {
                WidgetConfigScreen(
                    appWidgetId = appWidgetId,
                    onSave = { opacity, themeMode ->
                        saveAndFinish(opacity, themeMode)
                    },
                    onCancel = { finish() },
                )
            }
        }
    }

    private fun saveAndFinish(opacity: Float, themeMode: WidgetThemeMode) {
        lifecycleScope.launch {
            try {
                val manager = GlanceAppWidgetManager(this@WidgetConfigActivity)
                val glanceId = manager.getGlanceIdBy(appWidgetId)

                updateAppWidgetState(this@WidgetConfigActivity, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                    prefs.toMutablePreferences().apply {
                        this[WidgetConfig.KEY_OPACITY] = opacity
                        this[WidgetConfig.KEY_THEME_MODE] = themeMode.name
                    }
                }

                val info = AppWidgetManager.getInstance(this@WidgetConfigActivity).getAppWidgetInfo(appWidgetId)
                val provider = info?.provider
                val continueReadingComponent = ComponentName(this@WidgetConfigActivity, ContinueReadingWidgetReceiver::class.java)
                val downloadedBooksComponent = ComponentName(this@WidgetConfigActivity, DownloadedBooksWidgetReceiver::class.java)

                if (provider == continueReadingComponent) {
                    ContinueReadingWidget().update(this@WidgetConfigActivity, glanceId)
                } else if (provider == downloadedBooksComponent) {
                    DownloadedBooksWidget().update(this@WidgetConfigActivity, glanceId)
                } else if (provider == ComponentName(this@WidgetConfigActivity, NowPlayingWidgetReceiver::class.java)) {
                    NowPlayingWidget().update(this@WidgetConfigActivity, glanceId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                // If glanceId mapping is not found yet, widget will load state on first layout
            } catch (_: IllegalStateException) {
                // Glance state error fallback
            }

            val resultValue = Intent().apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            setResult(RESULT_OK, resultValue)
            finish()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WidgetConfigScreen(
    appWidgetId: Int,
    onSave: (opacity: Float, themeMode: WidgetThemeMode) -> Unit,
    onCancel: () -> Unit,
) {
    var opacity by remember { mutableFloatStateOf(WidgetConfig.DEFAULT_OPACITY) }
    var themeMode by remember { mutableStateOf(WidgetThemeMode.SYSTEM) }
    var loaded by remember { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(appWidgetId) {
        try {
            val manager = GlanceAppWidgetManager(context)
            val glanceId = manager.getGlanceIdBy(appWidgetId)
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            opacity = prefs.resolveOpacity()
            themeMode = prefs.resolveThemeMode()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Use defaults
        }
        loaded = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.widget_config_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Preview Section
            Text(
                text = stringResource(R.string.widget_config_preview),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            WidgetPreviewCard(
                opacity = opacity,
                themeMode = themeMode,
            )

            // Theme Mode Section
            Text(
                text = stringResource(R.string.widget_config_theme),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    WidgetThemeMode.SYSTEM to stringResource(R.string.widget_config_theme_system),
                    WidgetThemeMode.DARK to stringResource(R.string.widget_config_theme_dark),
                    WidgetThemeMode.LIGHT to stringResource(R.string.widget_config_theme_light),
                ).forEach { (mode, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .selectable(
                                selected = (themeMode == mode),
                                onClick = { themeMode = mode },
                            )
                            .padding(vertical = 8.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = (themeMode == mode),
                            onClick = { themeMode = mode },
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }

            // Opacity Section
            Text(
                text = stringResource(R.string.widget_config_opacity, (opacity * 100).roundToInt()),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            Slider(
                value = opacity,
                onValueChange = { newVal ->
                    // Snap to 10% steps
                    val snapped = ((newVal * 10).roundToInt() / 10f).coerceIn(0.20f, 1.00f)
                    opacity = snapped
                },
                valueRange = 0.20f..1.00f,
                steps = 7, // 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.weight(1f, fill = false))

            // Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.cancel))
                }

                Button(
                    onClick = { onSave(opacity, themeMode) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}

@Composable
fun WidgetPreviewCard(
    opacity: Float,
    themeMode: WidgetThemeMode,
) {
    val isDark = when (themeMode) {
        WidgetThemeMode.DARK -> true
        WidgetThemeMode.LIGHT -> false
        WidgetThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
    }

    val baseBg = if (isDark) Color(0xFF1B1C20) else Color(0xFFFBFAF7)
    val cardBg = baseBg.copy(alpha = opacity)
    val contentColor = if (isDark) Color(0xFFE3E1DC) else Color(0xFF18181B)
    val strokeColor = if (isDark) Color(0x33FFFFFF) else Color(0x26000000)

    // Simulated wallpaper background behind widget
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(130.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF354B45)) // Nature wallpaper tone
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(16.dp))
                .background(cardBg)
                .border(1.dp, strokeColor, RoundedCornerShape(16.dp))
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 44.dp, height = 66.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isDark) Color(0xFF2C2D32) else Color(0xFFE5E2DC)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Book",
                        fontSize = 11.sp,
                        color = contentColor,
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "Sample Title",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = contentColor,
                    )
                    Text(
                        text = "Author Name",
                        fontSize = 11.sp,
                        color = contentColor.copy(alpha = 0.7f),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { 0.65f },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                    )
                }
            }
        }
    }
}

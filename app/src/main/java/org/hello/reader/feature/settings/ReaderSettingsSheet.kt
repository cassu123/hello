package org.hello.reader.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.hello.reader.R
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.util.DeviceProfile
import org.hello.reader.ui.components.SegmentedPills
import org.hello.reader.ui.theme.AaSheetTypography
import org.hello.reader.ui.theme.Radius
import org.hello.reader.ui.theme.Spacing
import org.hello.reader.ui.components.HelloBottomSheet

private enum class SheetTab(@StringRes val label: Int, val icon: ImageVector) {
    THEME(R.string.sheet_theme, Icons.Outlined.Palette),
    FONT(R.string.sheet_font, Icons.Outlined.TextFields),
    LAYOUT(R.string.sheet_layout, Icons.Outlined.AutoStories),
    MORE(R.string.sheet_tab_more, Icons.Outlined.Tune),
}

/** The sheet never covers more than about half the screen, so the book stays visible as the preview. */
private const val SHEET_BODY_SCREEN_FRACTION = 0.42f

private val DreamLilac = Color(0xFFB9A5F5)
private val DreamPink = Color(0xFFF3AFCB)

/**
 * The reader's "Aa" sheet: Theme, Font, Layout and More tabs over a soft glow. There is no scrim,
 * so every change is previewed on the page above it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingsSheet(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by rememberSaveable { mutableStateOf(SheetTab.THEME) }
    val bodyHeight = (LocalConfiguration.current.screenHeightDp * SHEET_BODY_SCREEN_FRACTION).dp
    val showGlow = !settings.eInkOptimized && !DeviceProfile.isCurrentDeviceEInk

    MaterialTheme(typography = AaSheetTypography) {
        HelloBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = Radius.Pillow, topEnd = Radius.Pillow),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            scrimColor = Color.Transparent,
            dragHandle = null,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (showGlow) Modifier.dreamGlow(MaterialTheme.colorScheme.primary) else Modifier),
            ) {
                BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
                SheetTabs(selected = tab, onSelect = { tab = it })
                // Keyed so each tab starts at its top.
                key(tab) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = Spacing.S, end = Spacing.S, top = Spacing.S)
                            .height(bodyHeight)
                            // Rounded like the cards, so they don't get square tops while scrolling.
                            .clip(RoundedCornerShape(topStart = Radius.Sheet, topEnd = Radius.Sheet))
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = Spacing.S),
                        verticalArrangement = Arrangement.spacedBy(Spacing.XS),
                    ) {
                        when (tab) {
                            SheetTab.THEME -> ReaderThemeTab(settings, onUpdateSettings)
                            SheetTab.FONT -> ReaderFontTab(settings, onUpdateSettings)
                            SheetTab.LAYOUT -> ReaderLayoutTab(settings, onUpdateSettings)
                            SheetTab.MORE -> ReaderMoreTab(settings, onUpdateSettings)
                        }
                    }
                }
            }
        }
    }
}

/** Soft pools of the theme accent, lilac and pink behind the top of the sheet. */
private fun Modifier.dreamGlow(accent: Color): Modifier = drawBehind {
    fun pool(color: Color, x: Float, y: Float) {
        val center = Offset(size.width * x, y.dp.toPx())
        val radius = size.width * 0.6f
        drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), center, radius), radius, center)
    }
    clipRect {
        pool(accent.copy(alpha = 0.20f), x = 0.05f, y = 0f)
        pool(DreamLilac.copy(alpha = 0.26f), x = 0.60f, y = 10f)
        pool(DreamPink.copy(alpha = 0.22f), x = 1f, y = 90f)
    }
}

@Composable
private fun SheetTabs(selected: SheetTab, onSelect: (SheetTab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.S)
            .selectableGroup(),
    ) {
        SheetTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(Radius.Card))
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) })
                    .padding(vertical = Spacing.XXS),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.XXS),
            ) {
                Box(
                    Modifier
                        .size(width = 56.dp, height = 32.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        tab.icon,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    stringResource(tab.label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A rounded tonal card holding one group of controls. */
@Composable
internal fun SheetGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.Sheet),
        color = MaterialTheme.colorScheme.surfaceBright,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(Spacing.M), verticalArrangement = Arrangement.spacedBy(Spacing.S)) {
            if (title != null) SheetLabel(title)
            content()
        }
    }
}

@Composable
internal fun SheetLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
    )
}

/** Pill-shaped [SegmentedPills] with a tinted selection. */
@Composable
internal fun <T> SheetSegments(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (option: T, isSelected: Boolean) -> Unit,
) {
    SegmentedPills(
        options = options,
        selected = selected,
        onSelect = onSelect,
        modifier = modifier.fillMaxWidth(),
        height = 52.dp,
        shape = CircleShape,
        selectedShape = CircleShape,
        selectedColor = MaterialTheme.colorScheme.primaryContainer,
        content = content,
    )
}

internal const val MIN_FONT_SCALE = 80
internal const val MAX_FONT_SCALE = 250

/** Steps text size by 10%, snapping off-grid values (e.g. 105%) onto the grid first. */
internal fun stepFontScale(current: Int, direction: Int): Int {
    val snapped = (current / 10) * 10
    val next = if (direction > 0) snapped + 10 else if (snapped == current) snapped - 10 else snapped
    return next.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
}

internal val LineSpacingSteps = listOf(1.3f, 1.5f, 1.8f)
internal val MarginSteps = listOf(12, 24, 40)

/** The step closest to [value], so custom slider values still light up the nearest preset. */
internal fun nearestStep(value: Float, steps: List<Float>): Float = steps.minBy { abs(it - value) }

internal fun nearestStep(value: Int, steps: List<Int>): Int = steps.minBy { abs(it - value) }

internal const val LETTER_SPACING_MIN_EM = -0.05f
internal const val LETTER_SPACING_MAX_EM = 0.25f

/** Snaps to 0.01em steps so the persisted value and the label agree. */
internal fun snapLetterSpacing(raw: Float): Float =
    ((raw * 100f).roundToInt() / 100f).coerceIn(LETTER_SPACING_MIN_EM, LETTER_SPACING_MAX_EM)

/** [normalLabel] is shown for zero spacing. */
internal fun formatLetterSpacing(em: Float, normalLabel: String): String = when {
    em == 0f -> normalLabel
    em > 0f -> String.format(Locale.US, "+%.2f em", em)
    else -> String.format(Locale.US, "%.2f em", em)
}

package org.hello.reader.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BrightnessHigh
import androidx.compose.material.icons.outlined.BrightnessLow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.hello.reader.R
import org.hello.reader.core.model.DarkModePreference
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReaderThemePreset
import org.hello.reader.core.model.WcagContrastValidator
import org.hello.reader.core.util.DeviceProfile
import org.hello.reader.feature.reader.rememberReaderFont
import org.hello.reader.ui.components.SegmentLabel
import org.hello.reader.ui.components.SegmentedPills
import org.hello.reader.ui.components.cardNameRes
import org.hello.reader.ui.theme.Literata
import org.hello.reader.ui.theme.Radius
import org.hello.reader.ui.theme.Spacing
import org.hello.reader.ui.theme.parseColorOrNull

/** Tall enough that the Night heading peeks out under the day themes, showing that the menu scrolls. */
private val THEME_MENU_MAX_HEIGHT = 500.dp

/**
 * Theme tab: Light / Device / Dark, the day and night themes as in Settings, and one menu
 * of every theme that switches to the picked one right away.
 */
@Composable
internal fun ReaderThemeTab(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    val isSystemDark = isSystemInDarkTheme()
    val showingDark = settings.isShowingDark(isSystemDark)
    var editingCustom by rememberSaveable { mutableStateOf(false) }

    SheetGroup {
        SheetSegments(
            options = DarkModePreference.entries,
            selected = settings.darkModePreference,
            onSelect = { mode ->
                editingCustom = false
                onUpdateSettings { it.withDarkMode(mode, isSystemDark) }
            },
        ) { mode, isSelected ->
            val (icon, label) = when (mode) {
                DarkModePreference.LIGHT -> Icons.Outlined.LightMode to R.string.dark_mode_light
                DarkModePreference.DEVICE -> Icons.Outlined.SettingsBrightness to R.string.dark_mode_device
                DarkModePreference.DARK -> Icons.Outlined.DarkMode to R.string.dark_mode_dark
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                SegmentLabel(stringResource(label), isSelected)
            }
        }
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(Spacing.XS)) {
            listOf(false, true).forEach { night ->
                ThemeSlotTile(
                    settings = settings,
                    night = night,
                    active = night == showingDark,
                    onSelect = { preset ->
                        editingCustom = false
                        onUpdateSettings { it.withThemeSlot(preset, night, isSystemDark) }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
        AllThemesPicker(
            settings = settings,
            onSelect = { preset ->
                editingCustom = false
                onUpdateSettings { it.withPresetSelected(preset, isSystemDark) }
            },
        )
    }

    if (!DeviceProfile.isCurrentDeviceEInk && !settings.eInkOptimized) {
        SheetGroup(stringResource(R.string.sheet_brightness)) {
            BrightnessControls(settings, onUpdateSettings)
        }
    }

    SheetGroup {
        val editorOpen = editingCustom && settings.themePreset == ReaderThemePreset.CUSTOM
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) {
                    editingCustom = !editorOpen
                    if (!editorOpen) onUpdateSettings { it.withCustomThemeStarted(isSystemDark) }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            Icon(if (settings.hasCustomTheme) Icons.Outlined.Edit else Icons.Outlined.Add, contentDescription = null)
            Text(
                stringResource(if (settings.hasCustomTheme) R.string.edit_theme else R.string.sheet_create_theme),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Icon(if (editorOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
        AnimatedVisibility(editorOpen) {
            CustomThemeEditor(settings, isSystemDark, onUpdateSettings)
        }
    }
}

/** The themes offered for day ([night] = false) or night; the custom theme joins the side it was made for. */
internal fun themeChoices(settings: ReaderSettings, night: Boolean): List<ReaderThemePreset> =
    ReaderThemePreset.entries.filter { preset ->
        if (preset == ReaderThemePreset.CUSTOM) {
            settings.hasCustomTheme && settings.customIsNight == night
        } else {
            preset.isNight == night
        }
    }

@Composable
private fun ReaderThemePreset.themeName(settings: ReaderSettings): String =
    if (this == ReaderThemePreset.CUSTOM) settings.customThemeName else stringResource(cardNameRes())

private fun ReaderThemePreset.pageColors(settings: ReaderSettings): Pair<Color, Color> {
    val shown = settings.copy(themePreset = this)
    return (parseColorOrNull(shown.effectiveBackgroundHex) ?: Color.White) to
        (parseColorOrNull(shown.effectiveForegroundHex) ?: Color.Black)
}

/** A miniature page in the day or night theme; tapping lists that side's themes. */
@Composable
private fun ThemeSlotTile(
    settings: ReaderSettings,
    night: Boolean,
    active: Boolean,
    onSelect: (ReaderThemePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    // Resolved the same way the page is, so the tile can't disagree with what's on screen.
    val preset = settings
        .copy(darkModePreference = if (night) DarkModePreference.DARK else DarkModePreference.LIGHT)
        .withDayNightResolved(night)
        .themePreset
    val (background, foreground) = preset.pageColors(settings)
    val showingNow = stringResource(R.string.sheet_showing_now)
    val shape = RoundedCornerShape(Radius.Tile)

    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .clip(shape)
                .background(background)
                .border(
                    if (active) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape,
                )
                .clickable(role = Role.DropdownList) { open = true }
                .semantics { if (active) stateDescription = showingNow }
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.XS),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Aa",
                    fontFamily = rememberReaderFont(settings).family,
                    fontSize = 28.sp,
                    color = foreground,
                    modifier = Modifier
                        .weight(1f)
                        .clearAndSetSemantics { },
                )
                Icon(if (night) Icons.Outlined.DarkMode else Icons.Outlined.LightMode, contentDescription = null, tint = foreground)
            }
            Text(
                stringResource(if (night) R.string.sheet_night_theme else R.string.sheet_day_theme),
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    preset.themeName(settings),
                    style = MaterialTheme.typography.titleMedium,
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Outlined.ExpandMore, contentDescription = null, tint = foreground)
            }
        }
        ThemeMenu(open, onDismiss = { open = false }) {
            themeChoices(settings, night).forEach { choice ->
                ThemeMenuItem(settings, choice, selected = choice == preset) {
                    open = false
                    onSelect(choice)
                }
            }
        }
    }
}

/** One menu of every theme, grouped into day and night. */
@Composable
private fun AllThemesPicker(settings: ReaderSettings, onSelect: (ReaderThemePreset) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.DropdownList) { open = true }
                .padding(horizontal = Spacing.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            ThemeDot(settings, settings.themePreset)
            Text(stringResource(R.string.sheet_all_themes), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(
                settings.themePreset.themeName(settings),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
            Icon(Icons.Outlined.ExpandMore, contentDescription = null)
        }
        ThemeMenu(open, onDismiss = { open = false }) {
            listOf(false, true).forEach { night ->
                Text(
                    stringResource(if (night) R.string.mode_night else R.string.mode_day),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = Spacing.M, vertical = Spacing.XS)
                        .semantics { heading() },
                )
                themeChoices(settings, night).forEach { choice ->
                    ThemeMenuItem(settings, choice, selected = choice == settings.themePreset) {
                        open = false
                        onSelect(choice)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeMenu(open: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = open,
        onDismissRequest = onDismiss,
        modifier = Modifier
            .width(240.dp)
            .heightIn(max = THEME_MENU_MAX_HEIGHT),
        shape = RoundedCornerShape(Radius.Tile),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = content,
    )
}

@Composable
private fun ThemeMenuItem(settings: ReaderSettings, preset: ReaderThemePreset, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(preset.themeName(settings), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { ThemeDot(settings, preset) },
        trailingIcon = if (selected) {
            { Icon(Icons.Outlined.Check, contentDescription = null) }
        } else {
            null
        },
        onClick = onClick,
        modifier = Modifier.semantics { this.selected = selected },
    )
}

@Composable
private fun ThemeDot(settings: ReaderSettings, preset: ReaderThemePreset) {
    val (background, foreground) = preset.pageColors(settings)
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(background)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text("A", fontFamily = Literata, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = foreground)
    }
}

@Composable
private fun BrightnessControls(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.XS),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            Icon(
                Icons.Outlined.BrightnessLow,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (settings.brightnessFollowSystem) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = settings.brightnessPercent.toFloat().coerceIn(1f, 100f),
                onValueChange = { raw ->
                    onUpdateSettings {
                        it.copy(
                            brightnessFollowSystem = false,
                            brightnessPercent = raw.roundToInt().coerceIn(1, 100),
                        )
                    }
                },
                valueRange = 1f..100f,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Outlined.BrightnessHigh,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (settings.brightnessFollowSystem) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!settings.brightnessFollowSystem) {
                Text(
                    "${settings.brightnessPercent}%",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.widthIn(min = 40.dp),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .toggleable(
                    value = settings.brightnessFollowSystem,
                    role = Role.Switch,
                    onValueChange = { follow ->
                        onUpdateSettings { it.copy(brightnessFollowSystem = follow) }
                    },
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.brightness_follow_system),
                style = MaterialTheme.typography.bodyMedium,
            )
            Switch(
                checked = settings.brightnessFollowSystem,
                onCheckedChange = null,
            )
        }
    }
}

/** Live custom-theme editor: name, day/night, and swatch rows. Applies as you tap. */
@Composable
private fun CustomThemeEditor(
    settings: ReaderSettings,
    isSystemDark: Boolean,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    var name by remember { mutableStateOf(settings.effectiveThemeName) }
    val contrast = WcagContrastValidator.evaluate(settings.customBackgroundHex, settings.customForegroundHex)
    val night = settings.customIsNight

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = Spacing.XS),
        verticalArrangement = Arrangement.spacedBy(Spacing.S),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.S)) {
            OutlinedTextField(
                value = name,
                onValueChange = { value ->
                    name = value
                    onUpdateSettings { it.copy(customThemeName = value) }
                },
                label = { Text(stringResource(R.string.name)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            SegmentedPills(
                options = listOf(false, true),
                selected = night,
                onSelect = { isNight ->
                    onUpdateSettings { current ->
                        val recolored = if (isNight != current.customIsNight) {
                            current.copy(
                                customBackgroundHex = if (isNight) EditorNightBackgrounds[2] else EditorDayBackgrounds[2],
                                customForegroundHex = if (isNight) EditorNightText[1] else EditorDayText[1],
                            )
                        } else {
                            current
                        }
                        recolored.withCustomNight(isNight, isSystemDark)
                    }
                },
                modifier = Modifier
                    .width(112.dp)
                    .padding(top = 6.dp),
                height = 48.dp,
            ) { isNight, isSelected ->
                Icon(
                    if (isNight) Icons.Outlined.DarkMode else Icons.Outlined.LightMode,
                    contentDescription = stringResource(if (isNight) R.string.mode_night else R.string.mode_day),
                    tint = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        // Same palettes and swatches as the full-screen theme editor in Settings.
        ThemeSwatchRow(
            label = stringResource(R.string.color_background),
            currentHex = settings.customBackgroundHex,
            palette = if (night) EditorNightBackgrounds else EditorDayBackgrounds,
            onPick = { hex -> onUpdateSettings { it.copy(customBackgroundHex = hex) } },
        )
        ThemeSwatchRow(
            label = stringResource(R.string.color_text),
            currentHex = settings.customForegroundHex,
            palette = if (night) EditorNightText else EditorDayText,
            onPick = { hex -> onUpdateSettings { it.copy(customForegroundHex = hex) } },
        )
        ThemeSwatchRow(
            label = stringResource(R.string.color_highlight),
            currentHex = settings.customHighlightHex,
            palette = EditorHighlights,
            onPick = { hex -> onUpdateSettings { it.copy(customHighlightHex = hex) } },
        )
        contrast?.let { ContrastBadge(it) }
    }
}

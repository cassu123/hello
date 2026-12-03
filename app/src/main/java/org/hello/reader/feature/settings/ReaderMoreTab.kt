package org.hello.reader.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt
import org.hello.reader.R
import org.hello.reader.core.model.EInkImageFilterMode
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.util.DeviceProfile
import org.hello.reader.ui.components.SegmentLabel
import org.hello.reader.ui.theme.Spacing

/** More tab: exact values for type and spacing, then reading behavior. */
@Composable
internal fun ReaderMoreTab(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    SheetGroup(stringResource(R.string.sheet_fine_tune)) {
        LabeledSlider(
            label = stringResource(R.string.boldness),
            value = stringResource(BOLDNESS_LABELS[settings.boldWeight.coerceIn(0, BOLDNESS_LABELS.lastIndex)]),
        ) {
            Slider(
                value = settings.boldWeight.coerceIn(0, 3).toFloat(),
                onValueChange = { raw -> onUpdateSettings { it.copy(boldWeight = raw.roundToInt().coerceIn(0, 3)) } },
                valueRange = 0f..3f,
                steps = 2,
            )
        }
        LabeledSlider(
            label = stringResource(R.string.letter_spacing),
            value = formatLetterSpacing(settings.letterSpacingEm, stringResource(R.string.letter_spacing_normal)),
        ) {
            Slider(
                value = settings.letterSpacingEm,
                onValueChange = { raw -> onUpdateSettings { it.copy(letterSpacingEm = snapLetterSpacing(raw)) } },
                valueRange = LETTER_SPACING_MIN_EM..LETTER_SPACING_MAX_EM,
            )
        }
        LabeledSlider(label = stringResource(R.string.line_spacing), value = String.format(Locale.US, "%.2f×", settings.lineHeightMultiplier)) {
            Slider(
                value = settings.lineHeightMultiplier,
                onValueChange = { raw -> onUpdateSettings { it.copy(lineHeightMultiplier = ((raw * 20f).roundToInt() / 20f).coerceIn(1.0f, 2.5f)) } },
                valueRange = 1.0f..2.5f,
            )
        }
        LabeledSlider(label = stringResource(R.string.paragraph_spacing), value = String.format(Locale.US, "%.1f em", settings.paragraphSpacingEm)) {
            Slider(
                value = settings.paragraphSpacingEm.coerceIn(0f, 2f),
                onValueChange = { raw -> onUpdateSettings { it.copy(paragraphSpacingEm = ((raw * 10f).roundToInt() / 10f).coerceIn(0f, 2f)) } },
                valueRange = 0f..2f,
            )
        }
        LabeledSlider(label = stringResource(R.string.margins), value = stringResource(R.string.margin_dp, settings.marginHorizontalDp)) {
            Slider(
                value = settings.marginHorizontalDp.toFloat(),
                onValueChange = { raw -> onUpdateSettings { it.copy(marginHorizontalDp = raw.roundToInt().coerceIn(8, 48)) } },
                valueRange = 8f..48f,
            )
        }
    }
    SheetGroup(stringResource(R.string.sheet_while_reading)) {
        SwitchRow(
            title = stringResource(R.string.justify_text),
            checked = settings.textJustified,
            onCheckedChange = { enabled -> onUpdateSettings { it.copy(textJustified = enabled) } },
        )
        SwitchRow(
            title = stringResource(R.string.setting_volume_buttons_turn_pages),
            checked = settings.volumeButtonsTurnPages,
            onCheckedChange = { enabled -> onUpdateSettings { it.copy(volumeButtonsTurnPages = enabled) } },
        )
        SwitchRow(
            title = stringResource(R.string.setting_e_ink_mode),
            checked = settings.eInkOptimized,
            onCheckedChange = { enabled -> onUpdateSettings { it.withEInkOptimized(enabled) } },
        )
        if (settings.eInkOptimized || DeviceProfile.isCurrentDeviceEInk) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = Spacing.XXS),
            ) {
                SheetLabel(stringResource(R.string.setting_full_refresh_interval))
                Text(
                    stringResource(R.string.setting_full_refresh_interval_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.XS),
                )
                val refreshOptions = listOf(0, 2, 5, 10, 20)
                SheetSegments(
                    options = refreshOptions,
                    selected = nearestStep(settings.fullRefreshIntervalPages, refreshOptions),
                    onSelect = { interval -> onUpdateSettings { it.copy(fullRefreshIntervalPages = interval) } },
                ) { interval, isSelected ->
                    val label = when (interval) {
                        0 -> stringResource(R.string.full_refresh_off)
                        2 -> stringResource(R.string.full_refresh_2)
                        5 -> stringResource(R.string.full_refresh_5)
                        10 -> stringResource(R.string.full_refresh_10)
                        20 -> stringResource(R.string.full_refresh_20)
                        else -> "$interval"
                    }
                    SegmentLabel(label, isSelected)
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(vertical = Spacing.XXS),
            ) {
                SheetLabel(stringResource(R.string.setting_e_ink_image_contrast))
                Text(
                    stringResource(R.string.setting_e_ink_image_contrast_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Spacing.XS),
                )
                SheetSegments(
                    options = EInkImageFilterMode.entries,
                    selected = settings.eInkImageFilterMode,
                    onSelect = { mode -> onUpdateSettings { it.copy(eInkImageFilterMode = mode) } },
                ) { mode, isSelected ->
                    val labelRes = when (mode) {
                        EInkImageFilterMode.AUTO -> R.string.e_ink_filter_auto
                        EInkImageFilterMode.VIVID_COLOR -> R.string.e_ink_filter_vivid
                        EInkImageFilterMode.CRISP_INK -> R.string.e_ink_filter_crisp
                        EInkImageFilterMode.ORIGINAL -> R.string.e_ink_filter_original
                    }
                    SegmentLabel(stringResource(labelRes), isSelected)
                }
            }
        }
        SwitchRow(
            title = stringResource(R.string.smart_rewind),
            subtitle = stringResource(R.string.smart_rewind_detail),
            checked = settings.smartRewindEnabled,
            onCheckedChange = { enabled -> onUpdateSettings { it.copy(smartRewindEnabled = enabled) } },
        )
        SwitchRow(
            title = stringResource(R.string.setting_always_show_back_to_reading),
            subtitle = stringResource(R.string.setting_always_show_back_to_reading_detail),
            checked = settings.alwaysShowBackToReadingPosition,
            onCheckedChange = { enabled -> onUpdateSettings { it.copy(alwaysShowBackToReadingPosition = enabled) } },
        )
        SwitchRow(
            title = stringResource(R.string.setting_keep_screen_on),
            subtitle = stringResource(R.string.setting_keep_screen_on_detail),
            checked = settings.keepScreenOn,
            onCheckedChange = { enabled -> onUpdateSettings { it.copy(keepScreenOn = enabled) } },
        )
    }
}

private val BOLDNESS_LABELS = listOf(R.string.weight_regular, R.string.weight_medium, R.string.weight_semibold, R.string.weight_bold)

@Composable
private fun LabeledSlider(label: String, value: String, slider: @Composable () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        slider()
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, subtitle: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

package org.hello.reader.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.hello.reader.R
import org.hello.reader.core.model.ComicReadingMode
import org.hello.reader.core.model.DefaultReadingProfiles
import org.hello.reader.core.model.PageTurnAnimation
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReadingLayoutMode
import org.hello.reader.core.model.ReadingProfile
import org.hello.reader.core.model.TwoPageViewMode
import org.hello.reader.ui.components.SegmentLabel
import org.hello.reader.ui.theme.Spacing

private val LineSpacingLabels = listOf(R.string.line_spacing_tight, R.string.line_spacing_normal, R.string.line_spacing_loose)
private val MarginLabels = listOf(R.string.margins_narrow, R.string.margins_medium, R.string.margins_wide)

/** Layout tab: reading profiles, scroll or pages, spacing and margins. */
@Composable
internal fun ReaderLayoutTab(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    SheetGroup(stringResource(R.string.reading_presets)) {
        ReadingProfilesRow(
            settings = settings,
            onSelectProfile = { profile -> onUpdateSettings { it.applyProfile(profile) } },
            onSaveCurrent = { name ->
                onUpdateSettings { current ->
                    val newProfile = ReadingProfile(
                        id = "custom_preset_${System.currentTimeMillis()}",
                        name = name,
                        fontFamily = current.fontFamily,
                        fontScalePercent = current.fontScalePercent,
                        boldWeight = current.boldWeight,
                        lineHeightMultiplier = current.lineHeightMultiplier,
                        letterSpacingEm = current.letterSpacingEm,
                        marginHorizontalDp = current.marginHorizontalDp,
                        layoutMode = current.layoutMode,
                        textJustified = current.textJustified,
                    )
                    current.copy(
                        readingProfiles = current.readingProfiles + newProfile,
                    )
                }
            },
            onDeleteProfile = { profileId ->
                onUpdateSettings { it.removeCustomReadingProfile(profileId) }
            },
        )
    }
    SheetGroup {
        SheetSegments(
            options = ReadingLayoutMode.entries,
            selected = settings.layoutMode,
            onSelect = { mode -> onUpdateSettings { it.copy(layoutMode = mode) } },
        ) { mode, isSelected ->
            SegmentLabel(stringResource(if (mode == ReadingLayoutMode.PAGED) R.string.layout_pages else R.string.layout_scroll), isSelected)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.XS)) {
                SheetLabel(stringResource(R.string.line_spacing))
                SheetSegments(
                    options = LineSpacingSteps,
                    selected = nearestStep(settings.lineHeightMultiplier, LineSpacingSteps),
                    onSelect = { value -> onUpdateSettings { it.copy(lineHeightMultiplier = value) } },
                ) { value, isSelected ->
                    val step = LineSpacingSteps.indexOf(value)
                    LinesGlyph(gap = step, isSelected = isSelected, label = stringResource(LineSpacingLabels[step]))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.XS)) {
                SheetLabel(stringResource(R.string.margins))
                SheetSegments(
                    options = MarginSteps,
                    selected = nearestStep(settings.marginHorizontalDp, MarginSteps),
                    onSelect = { value -> onUpdateSettings { it.copy(marginHorizontalDp = value) } },
                ) { value, isSelected ->
                    val step = MarginSteps.indexOf(value)
                    MarginGlyph(step = step, isSelected = isSelected, label = stringResource(MarginLabels[step]))
                }
            }
        }
    }
    if (settings.layoutMode == ReadingLayoutMode.PAGED) {
        SheetGroup(stringResource(R.string.sheet_page_animation)) {
            SheetSegments(
                options = PageTurnAnimation.entries,
                selected = settings.pageTurnAnimation,
                onSelect = { anim -> onUpdateSettings { it.copy(pageTurnAnimation = anim) } },
            ) { anim, isSelected ->
                val label = when (anim) {
                    PageTurnAnimation.CURL -> R.string.page_turn_curl
                    PageTurnAnimation.SLIDE -> R.string.page_turn_slide
                    PageTurnAnimation.COVER -> R.string.page_turn_cover
                    PageTurnAnimation.NONE -> R.string.page_turn_none
                }
                SegmentLabel(stringResource(label), isSelected)
            }
            SheetLabel(stringResource(R.string.setting_two_page_view))
            SheetSegments(
                options = TwoPageViewMode.entries,
                selected = settings.twoPageViewMode,
                onSelect = { mode -> onUpdateSettings { it.copy(twoPageViewMode = mode) } },
            ) { mode, isSelected ->
                val label = when (mode) {
                    TwoPageViewMode.AUTO -> R.string.two_page_auto
                    TwoPageViewMode.OFF -> R.string.two_page_off
                    TwoPageViewMode.ON -> R.string.two_page_on
                }
                SegmentLabel(stringResource(label), isSelected)
            }
            SheetLabel(stringResource(R.string.comic_mode_section))
            Text(
                stringResource(R.string.comic_mode_guided_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SheetSegments(
                options = ComicReadingMode.entries,
                selected = settings.comicReadingMode,
                onSelect = { mode -> onUpdateSettings { it.withComicReadingMode(mode) } },
            ) { mode, isSelected ->
                val label = when (mode) {
                    ComicReadingMode.PAGE -> R.string.comic_mode_page
                    ComicReadingMode.GUIDED_PANELS -> R.string.comic_mode_guided
                }
                SegmentLabel(stringResource(label), isSelected)
            }
        }
    }
}

/** Three stacked lines with growing gaps; [gap] 0..2. */
@Composable
private fun LinesGlyph(gap: Int, isSelected: Boolean, label: String) {
    val color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy((2 + gap * 2).dp),
    ) {
        repeat(3) { Box(Modifier.size(width = 18.dp, height = 2.dp).background(color)) }
    }
}

/** Text block between two page edges; wider margins shrink the block. [step] 0..2. */
@Composable
private fun MarginGlyph(step: Int, isSelected: Boolean, label: String) {
    val color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 2.dp, height = 18.dp).background(color))
        Spacer(Modifier.width((2 + step * 2).dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(3) { Box(Modifier.size(width = (14 - step * 4).dp, height = 2.dp).background(color)) }
        }
        Spacer(Modifier.width((2 + step * 2).dp))
        Box(Modifier.size(width = 2.dp, height = 18.dp).background(color))
    }
}

@Composable
private fun ReadingProfilesRow(
    settings: ReaderSettings,
    onSelectProfile: (ReadingProfile) -> Unit,
    onSaveCurrent: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
) {
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    var newProfileName by rememberSaveable { mutableStateOf("") }
    var profileToDelete by remember { mutableStateOf<ReadingProfile?>(null) }

    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        settings.readingProfiles.forEach { profile ->
            val isSelected = profile.matches(settings)
            val isCustom = DefaultReadingProfiles.none { it.id == profile.id }
            val displayName = when (profile.id) {
                "preset_default" -> stringResource(R.string.profile_default)
                "preset_large" -> stringResource(R.string.profile_large_print)
                "preset_compact" -> stringResource(R.string.profile_compact)
                "preset_scroll" -> stringResource(R.string.profile_continuous)
                "preset_eink" -> stringResource(R.string.profile_e_ink)
                else -> profile.name
            }
            FilterChip(
                selected = isSelected,
                onClick = { onSelectProfile(profile) },
                label = { Text(displayName) },
                trailingIcon = if (isCustom) {
                    {
                        IconButton(
                            onClick = { profileToDelete = profile },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.delete_profile),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else null,
                shape = CircleShape,
            )
        }
        AssistChip(
            onClick = { showSaveDialog = true },
            label = { Text(stringResource(R.string.save_preset)) },
            leadingIcon = {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            shape = CircleShape,
        )
    }

    profileToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { profileToDelete = null },
            title = { Text(stringResource(R.string.delete_profile)) },
            text = { Text(stringResource(R.string.delete_profile_confirm, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfile(target.id)
                        profileToDelete = null
                    },
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { profileToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text(stringResource(R.string.save_preset)) },
            text = {
                OutlinedTextField(
                    value = newProfileName,
                    onValueChange = { newProfileName = it.take(30) },
                    label = { Text(stringResource(R.string.preset_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newProfileName.trim()
                        if (trimmed.isNotEmpty()) {
                            onSaveCurrent(trimmed)
                            newProfileName = ""
                            showSaveDialog = false
                        }
                    },
                    enabled = newProfileName.isNotBlank(),
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

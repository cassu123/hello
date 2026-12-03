package org.hello.reader.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import org.hello.reader.R
import org.hello.reader.core.model.ReaderFontFamily
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.feature.reader.ReaderFontLoader
import org.hello.reader.feature.reader.builtInFontFamily
import org.hello.reader.feature.reader.rememberReaderFont
import org.hello.reader.ui.components.chipName
import org.hello.reader.ui.theme.Literata
import org.hello.reader.ui.theme.Radius
import org.hello.reader.ui.theme.Spacing

/** The bundled fonts as the Font tab groups them. */
internal val FontGroups: List<Pair<Int, List<ReaderFontFamily>>> = listOf(
    R.string.sheet_fonts_serif to listOf(
        ReaderFontFamily.LITERATA,
        ReaderFontFamily.LORA,
        ReaderFontFamily.SOURCE_SERIF,
        ReaderFontFamily.NEWSREADER,
        ReaderFontFamily.EB_GARAMOND,
        ReaderFontFamily.CRIMSON_PRO,
        ReaderFontFamily.BITTER,
        ReaderFontFamily.BOOKERLY,
    ),
    R.string.sheet_fonts_sans to listOf(
        ReaderFontFamily.GOOGLE_SANS_FLEX,
        ReaderFontFamily.QUICKSAND,
        ReaderFontFamily.NUNITO,
        ReaderFontFamily.FIGTREE,
        ReaderFontFamily.INTER,
    ),
    R.string.sheet_fonts_easy to listOf(
        ReaderFontFamily.ATKINSON_HYPERLEGIBLE,
        ReaderFontFamily.LEXEND,
        ReaderFontFamily.OPEN_DYSLEXIC,
    ),
)

private const val FONT_COLUMNS = 3

/** Above this system text size three tiles would split names like "Newsreader" mid-word. */
private const val LARGE_TEXT_SCALE = 1.3f

/** Font tab: text size, then every typeface shown in itself. */
@Composable
internal fun ReaderFontTab(
    settings: ReaderSettings,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fontError by remember { mutableStateOf<String?>(null) }
    val fontNotUsable = stringResource(R.string.font_not_usable)

    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            // Only persist a font that actually parses; otherwise the reader would
            // silently fall back to the default typeface on every open.
            if (ReaderFontLoader.load(context, uri.toString()) == null) {
                fontError = fontNotUsable
                return@launch
            }
            fontError = null
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val previous = settings.customFontUri
            onUpdateSettings { current ->
                current.copy(fontFamily = ReaderFontFamily.CUSTOM, customFontUri = uri.toString())
            }
            // Don't accumulate persisted grants for fonts the user replaced.
            if (previous != null && previous != uri.toString()) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        previous.toUri(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
        }
    }
    val pickFont = { fontPickerLauncher.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "*/*")) }

    SheetGroup(stringResource(R.string.sheet_size)) {
        SizeStepper(
            percent = settings.fontScalePercent,
            onChange = { value -> onUpdateSettings { it.copy(fontScalePercent = value) } },
        )
    }
    val customLabel = stringResource(R.string.your_font)
    val columns = if (LocalDensity.current.fontScale >= LARGE_TEXT_SCALE) FONT_COLUMNS - 1 else FONT_COLUMNS
    FontGroups.forEach { (title, families) ->
        SheetGroup(stringResource(title)) {
            families.chunked(columns).forEach { row ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.XS),
                ) {
                    row.forEach { family ->
                        FontTile(
                            name = family.chipName(customLabel),
                            fontFamily = builtInFontFamily(family),
                            selected = settings.fontFamily == family,
                            onClick = { onUpdateSettings { it.copy(fontFamily = family) } },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    SheetGroup(stringResource(R.string.sheet_fonts_yours)) {
        val usingOwn = settings.fontFamily == ReaderFontFamily.CUSTOM
        val hasOwn = settings.customFontUri != null
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.XS)) {
            if (hasOwn) {
                FontTile(
                    name = customLabel,
                    fontFamily = rememberReaderFont(settings.copy(fontFamily = ReaderFontFamily.CUSTOM)).family,
                    selected = usingOwn,
                    onClick = { onUpdateSettings { it.copy(fontFamily = ReaderFontFamily.CUSTOM) } },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                fontError ?: if (usingOwn && hasOwn) stringResource(R.string.using_imported_font) else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (fontError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = pickFont) {
                Text(stringResource(if (hasOwn) R.string.font_replace else R.string.font_import))
            }
        }
    }
}

@Composable
private fun FontTile(name: String, fontFamily: FontFamily, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (selected) Radius.Sheet else Radius.Card)
    Column(
        modifier
            .heightIn(min = 88.dp)
            .clip(shape)
            .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
            .then(if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // A fixed-height slot, since every typeface has its own line height and the names should line up.
        Box(Modifier.height(with(LocalDensity.current) { 40.sp.toDp() }), contentAlignment = Alignment.Center) {
            Text("Aa", fontFamily = fontFamily, fontSize = 28.sp, lineHeight = 36.sp, modifier = Modifier.clearAndSetSemantics { })
        }
        Text(name, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun SizeStepper(percent: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton("A", 14, stringResource(R.string.smaller_text), enabled = percent > MIN_FONT_SCALE) {
            onChange(stepFontScale(percent, -1))
        }
        Text(
            "$percent%",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
        )
        StepButton("A", 20, stringResource(R.string.larger_text), enabled = percent < MAX_FONT_SCALE) {
            onChange(stepFontScale(percent, +1))
        }
    }
}

@Composable
private fun StepButton(glyph: String, size: Int, description: String, enabled: Boolean, onClick: () -> Unit) {
    // The glyph is a size sample, not a word, so it isn't translated.
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            fontFamily = Literata,
            fontWeight = FontWeight.SemiBold,
            fontSize = size.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
        )
    }
}

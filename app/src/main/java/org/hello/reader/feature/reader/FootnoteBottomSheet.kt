package org.hello.reader.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import org.hello.reader.R
import org.hello.reader.ui.theme.Spacing
import org.hello.reader.ui.components.HelloBottomSheet

/**
 * Displays an EPUB 3 footnote or endnote (`<aside epub:type="footnote">` /
 * `<a epub:type="noteref">`) in a compact bottom sheet so the reader keeps their page position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FootnoteBottomSheet(
    state: FootnoteUiState,
    onDismiss: () -> Unit,
) {
    HelloBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = Spacing.Gutter, end = Spacing.Gutter, top = Spacing.XS, bottom = Spacing.L),
            verticalArrangement = Arrangement.spacedBy(Spacing.S),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when {
                        state.label.isEmpty() -> stringResource(R.string.footnote_title)
                        state.label.length <= 4 -> stringResource(R.string.footnote_title_numbered, state.label)
                        else -> state.label
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.footnote_close))
                }
            }
            HorizontalDivider()
            Text(
                text = state.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

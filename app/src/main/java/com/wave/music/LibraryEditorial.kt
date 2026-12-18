package com.wave.music

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LibraryEditorialHeader(
    query: String,
    onQuery: (String) -> Unit,
    onDone: () -> Unit,
    onDownloads: () -> Unit,
    onAdd: () -> Unit
) {
    val accent = LocalScreenAccent.current
    Column(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.nav_library),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 36.sp, lineHeight = 40.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-.9).sp
                ),
                modifier = Modifier.weight(1f).semantics { heading() }
            )
            IconButton(onClick = onAdd, modifier = Modifier.size(48.dp)
                .border(1.dp, Neutral.ink.copy(alpha = .16f), CircleShape)) {
                Icon(Icons.Default.Add, stringResource(R.string.create_or_import_playlist), tint = Neutral.ink)
            }
        }
        BoxWithConstraints {
            // Let long labels and text scales reflow rather than taking the field's usable width.
            val availableWidth = maxWidth
            val stack = availableWidth < 300.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val search: @Composable (Modifier) -> Unit = { modifier ->
                val label = stringResource(R.string.search_in_library)
                val clearAction: (@Composable () -> Unit)? = if (query.isEmpty()) null else ({
                    Glyph(Icons.Default.Close, stringResource(R.string.clear_search), NeutralMuted) { onQuery("") }
                })
                TextField(
                    value = query, onValueChange = onQuery, singleLine = true,
                    placeholder = { Text(label, color = NeutralMuted, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(20.dp), NeutralMuted) },
                    trailingIcon = clearAction,
                    modifier = modifier.semantics { contentDescription = label },
                    shape = RoundedCornerShape(16.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Neutral.selected, unfocusedContainerColor = Neutral.container,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedTextColor = Neutral.ink, unfocusedTextColor = Neutral.ink
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onDone() })
                )
            }
            val downloads: @Composable (Modifier) -> Unit = { modifier ->
                FilledTonalButton(
                    onClick = onDownloads, modifier = modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Neutral.selected,
                        contentColor = accentText(accent, Neutral.selected, Neutral.ink)
                    )
                ) {
                    Icon(StrokeIcons.DownloadDone, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.downloads), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (stack) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    search(Modifier.fillMaxWidth())
                    downloads(Modifier.align(Alignment.End))
                }
            } else {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    search(Modifier.weight(1f))
                    Box(Modifier.widthIn(max = availableWidth * .43f)) { downloads(Modifier) }
                }
            }
        }
    }
}

@Composable
internal fun LibraryEditorialCollectionBar(
    count: Int, loading: Boolean, searching: Boolean, alphabetical: Boolean, onSort: () -> Unit
) {
    val accent = LocalScreenAccent.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        val title = stringResource(if (searching) R.string.saved_items else R.string.studio_eyebrow_library)
        val sorting = stringResource(if (alphabetical) R.string.sort_alphabetical else R.string.sort_catalog)
        val countLabel = if (loading) null else pluralStringResource(R.plurals.library_item_count, count, count)
        val availableWidth = maxWidth
        val stack = availableWidth < 288.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Column(Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = Neutral.ink,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    if (countLabel != null) Text(countLabel, style = MaterialTheme.typography.bodySmall, color = NeutralMuted)
                }
                // Preserve the actual provider/local group order; do not label it as a merged chronological sort.
                TextButton(
                    onClick = onSort,
                    modifier = Modifier.widthIn(min = 48.dp, max = if (stack) availableWidth * .43f else availableWidth * .46f)
                        .heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = accentText(accent, Neutral.surface, Neutral.ink))
                ) {
                    Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(sorting, style = MaterialTheme.typography.labelMedium, maxLines = 2)
                }
            }
            HorizontalDivider(color = Neutral.ink.copy(alpha = .12f))
        }
    }
}

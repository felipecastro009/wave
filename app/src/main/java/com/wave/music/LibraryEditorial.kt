package com.wave.music

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object LibraryLayoutTokens {
    val gutter = 24.dp
    val sectionGap = 16.dp
    val relatedGap = 8.dp
    val actionHeight = 48.dp
}

@Composable
internal fun LibraryEditorialHeader(
    query: String,
    onQuery: (String) -> Unit,
    onDone: () -> Unit,
    onAdd: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(
            start = LibraryLayoutTokens.gutter, end = LibraryLayoutTokens.gutter,
            top = LibraryLayoutTokens.sectionGap
        ),
        verticalArrangement = Arrangement.spacedBy(LibraryLayoutTokens.sectionGap)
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
            Glyph(Icons.Default.Add, stringResource(R.string.create_or_import_playlist),
                Neutral.ink, onClick = onAdd)
        }
        val label = stringResource(R.string.search_in_library)
        StudioSearchField(
            value = query, onValueChange = onQuery, hint = label, onSearch = onDone,
            modifier = Modifier.semantics { contentDescription = label }, useOuterInsets = false
        )
    }
}

@Composable
internal fun LibraryDownloadsShortcut(onDownloads: () -> Unit) {
    val accent = LocalScreenAccent.current
    Box(Modifier.fillMaxWidth().padding(
        horizontal = LibraryLayoutTokens.gutter, vertical = LibraryLayoutTokens.relatedGap
    )) {
        TextButton(
            onClick = onDownloads,
            modifier = Modifier.heightIn(min = LibraryLayoutTokens.actionHeight),
            contentPadding = PaddingValues(end = LibraryLayoutTokens.relatedGap),
            colors = ButtonDefaults.textButtonColors(contentColor = accentText(accent, Neutral.surface, Neutral.ink))
        ) {
            Icon(StrokeIcons.DownloadDone, null, Modifier.size(18.dp))
            Spacer(Modifier.width(LibraryLayoutTokens.relatedGap))
            Text(stringResource(R.string.downloads), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun LibraryEditorialCollectionBar(
    count: Int, loading: Boolean, searching: Boolean, alphabetical: Boolean, onSort: () -> Unit
) {
    val accent = LocalScreenAccent.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = LibraryLayoutTokens.gutter)) {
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

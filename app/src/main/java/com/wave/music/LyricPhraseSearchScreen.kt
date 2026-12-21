package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun LyricPhraseSearchScreen(
    model: MusicModel,
    playback: Playback,
    saved: Set<String>,
    open: (String) -> Unit,
    back: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<LrclibClient.PhraseHit>>(emptyList()) }
    var resolvingKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(input) {
        if (input.trim().length >= 3) {
            delay(350L)
            query = input.trim()
        } else {
            query = ""
            hits = emptyList()
            loading = false
        }
    }

    LaunchedEffect(query) {
        if (query.length < 3) return@LaunchedEffect
        loading = true
        hits = LrclibClient.searchByPhrase(query)
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.lyric_phrase_title), Neutral, back)
        Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            StudioSearchField(
                value = input,
                onValueChange = { input = it },
                hint = stringResource(R.string.lyric_phrase_hint),
                onSearch = {
                    query = input.trim()
                    focusManager.clearFocus()
                },
                useOuterInsets = false,
                backgroundColor = Neutral.surfaceLow
            )
        }
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when {
                query.length < 3 -> item("empty") {
                    Text(
                        stringResource(R.string.lyric_phrase_empty),
                        Modifier.padding(vertical = 20.dp),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                loading -> item("loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = Neutral.accent, strokeWidth = 2.5.dp)
                    }
                }
                hits.isEmpty() -> item("no-results") {
                    Text(
                        stringResource(R.string.lyric_phrase_no_results),
                        Modifier.padding(vertical = 20.dp),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                else -> items(hits, key = { "${it.artistName}|${it.trackName}|${it.durationSeconds}" }) { hit ->
                    val hitKey = "${hit.artistName}|${hit.trackName}"
                    val isResolving = resolvingKey == hitKey
                    val shape = RoundedCornerShape(18.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(Neutral.surfaceLow)
                            .border(1.dp, Neutral.borderSubtle, shape)
                            .clickable(enabled = !isResolving) {
                                focusManager.clearFocus()
                                val yt = model.youtube ?: return@clickable
                                resolvingKey = hitKey
                                scope.launch {
                                    val found = (yt.searchTracks("${hit.artistName} ${hit.trackName}", limit = 1) as? CatalogResult.Success)
                                        ?.items?.firstOrNull()
                                    resolvingKey = null
                                    if (found != null) {
                                        model.playFrom(PlayingFrom(hit.trackName), listOf(found))
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Neutral.accent.copy(alpha = .14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Lyrics, null, Modifier.size(20.dp), tint = Neutral.accent)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                hit.trackName,
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                listOfNotNull(
                                    hit.artistName,
                                    hit.durationSeconds.takeIf { it > 0 }?.let(::formatTime)
                                ).joinToString(" · "),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (hit.snippet.isNotBlank()) {
                                Text(
                                    "“${hit.snippet}”",
                                    color = Neutral.accent,
                                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (isResolving) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Neutral.accent, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(22.dp), tint = Neutral.ink)
                        }
                    }
                }
            }
        }
    }
}

package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.TextButton
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ExcerptTranscriptAvailability { Loading, TemporaryFailure, Missing, Ready }

internal fun excerptTranscriptAvailability(
    loading: Boolean,
    unavailable: Boolean,
    cues: List<TranscriptCue>?
): ExcerptTranscriptAvailability = when {
    loading -> ExcerptTranscriptAvailability.Loading
    unavailable || cues == null -> ExcerptTranscriptAvailability.TemporaryFailure
    cues.isEmpty() -> ExcerptTranscriptAvailability.Missing
    else -> ExcerptTranscriptAvailability.Ready
}

@Composable
internal fun PodcastExcerptSearchSheet(track: Track, model: MusicModel, colors: Tones, onDismiss: () -> Unit) {
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val currentPlayback by model.playback.collectAsStateWithLifecycle()
    var preparing by remember(track.id) { mutableStateOf(false) }
    var cues by remember(track.id) { mutableStateOf<List<TranscriptCue>?>(null) }
    var loadingTranscript by remember(track.id) { mutableStateOf(true) }
    var unavailable by remember(track.id) { mutableStateOf(false) }
    var retryToken by remember(track.id) { mutableIntStateOf(0) }
    var query by remember(track.id) { mutableStateOf("") }
    var failed by remember(track.id, query) { mutableStateOf(false) }
    var results by remember(cues, query) { mutableStateOf<List<TranscriptCue>?>(null) }

    LaunchedEffect(track.id, retryToken) {
        loadingTranscript = true
        unavailable = false
        cues = null
        val context = try {
            withTimeoutOrNull(20_000L) {
                model.youtube?.episodeContext(track.id, withTimedCues = true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (context == null) {
            // Timeout, network failure and unavailable context are temporary, not proof of
            // an episode without a transcript.
            unavailable = true
        } else {
            cues = context.transcriptCues.orEmpty()
        }
        loadingTranscript = false
    }
    LaunchedEffect(cues, query) {
        results = withContext(Dispatchers.Default) { searchPodcastExcerpts(cues.orEmpty(), query) }
    }

    Dialog(
        onDismissRequest = {
            focusManager.clearFocus()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.surface,
            contentColor = colors.ink
        ) {
            Column(
                Modifier.fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), colors.ink) {
                        focusManager.clearFocus()
                        onDismiss()
                    }
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(stringResource(R.string.podcast_excerpt_search), style = MaterialTheme.typography.titleLarge)
                        Text(track.title, style = MaterialTheme.typography.bodySmall, color = colors.strokeInk, maxLines = 1)
                    }
                }
                if (cues?.isNotEmpty() == true) {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = if (query.isNotEmpty()) {
                            { Glyph(Icons.Default.Close, stringResource(R.string.clear_search), colors.ink) { query = "" } }
                        } else null,
                        label = { Text(stringResource(R.string.podcast_excerpt_query)) },
                        singleLine = true,
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = colors.ink,
                            unfocusedTextColor = colors.ink,
                            focusedContainerColor = colors.container,
                            unfocusedContainerColor = colors.container,
                            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent
                        )
                    )
                }
                val transcriptAvailability = excerptTranscriptAvailability(loadingTranscript, unavailable, cues)
                when (transcriptAvailability) {
                    ExcerptTranscriptAvailability.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent)
                    ExcerptTranscriptAvailability.TemporaryFailure -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.podcast_excerpt_unavailable))
                            TextButton(onClick = { retryToken++ }) {
                                Text(stringResource(R.string.retry), color = colors.accent)
                            }
                        }
                    }
                    ExcerptTranscriptAvailability.Missing -> Text(stringResource(R.string.podcast_excerpt_no_transcript))
                    ExcerptTranscriptAvailability.Ready -> if (query.isNotBlank() && results?.isEmpty() == true) {
                        Text(stringResource(R.string.podcast_excerpt_no_matches))
                    }
                }
                if (!unavailable && failed) Text(stringResource(R.string.podcast_excerpt_unavailable), style = MaterialTheme.typography.bodySmall)
                if (transcriptAvailability == ExcerptTranscriptAvailability.Ready &&
                    currentPlayback.hasStarted && currentPlayback.track.id != track.id
                ) {
                    Text(
                        stringResource(R.string.podcast_excerpt_play_hint),
                        color = colors.strokeInk,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                val playLabel = stringResource(R.string.play)
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(results.orEmpty(), key = { it.startMs }) { result ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                                .background(colors.container, RoundedCornerShape(16.dp))
                                .clickable(role = Role.Button, onClickLabel = playLabel) {
                                    if (preparing || unavailable) return@clickable
                                    preparing = true
                                    failed = false
                                    scope.launch {
                                        try {
                                            if (model.playPodcastExcerpt(track, result.startMs)) {
                                                focusManager.clearFocus()
                                                onDismiss()
                                            } else {
                                                failed = true
                                            }
                                        } finally {
                                            preparing = false
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(formatTime((result.startMs / 1_000).toInt()),
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                color = colors.strokeInk)
                            Text(result.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Box(Modifier.size(32.dp).background(colors.accent, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = colors.onAccent)
                            }
                        }
                    }
                }
            }
        }
    }
}

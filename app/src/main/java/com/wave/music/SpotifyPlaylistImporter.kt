package com.wave.music

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class SpotifyTrackRef(
    val title: String,
    val artist: String
)

internal data class SpotifyPlaylistPayload(
    val id: String,
    val name: String,
    val tracks: List<SpotifyTrackRef>
)

/**
 * Resolves the playlist's tracks in a small bounded fan-out.
 *
 * The tracks are independent, and running one search per track in sequence made a 50-track
 * playlist take 20-30s. [resolve] owns its own error handling; the result keeps the playlist
 * order, and [onProgress] fires exactly [refs].size times with a monotonic count.
 */
internal suspend fun matchSpotifyTracksInFanOut(
    refs: List<SpotifyTrackRef>,
    playlistName: String,
    concurrency: Int = SPOTIFY_MATCH_CONCURRENCY,
    onProgress: (done: Int, total: Int, playlistName: String) -> Unit,
    resolve: suspend (SpotifyTrackRef) -> Track?
): List<Track> = coroutineScope {
    val total = refs.size
    val done = java.util.concurrent.atomic.AtomicInteger()
    val gate = Semaphore(concurrency.coerceAtLeast(1))
    refs.map { ref ->
        async {
            gate.withPermit {
                val found = resolve(ref)
                onProgress(done.incrementAndGet(), total, playlistName)
                found
            }
        }
    }.awaitAll().filterNotNull()
}

internal data class SpotifyImportResult(
    val playlistName: String = "",
    val matchedCount: Int = 0,
    val totalCount: Int = 0,
    val error: SpotifyImportError? = null
)

internal enum class SpotifyImportError { InvalidUrl, FetchFailed, EmptyPlaylist, NoMatches }

/**
 * Fetches public Spotify playlists via Spotify's public embed page (`__NEXT_DATA__`),
 * requiring zero API keys or OAuth credentials, and parses them with R8-safe `org.json`.
 */
internal object SpotifyPlaylistImporter {
    /** Localized fallback for playlists without a title; set from the import UI. */
    @Volatile var defaultPlaylistName: String = "Spotify"
    private const val MAX_HTML_BYTES = 2L * 1024L * 1024L
    private val http = OkHttpClient.Builder()
        .waveNetwork("import")
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .qaAudit()
        .build()

    private val URL_REGEX = Regex("""(?:spotify\.com/(?:embed/|intl-[a-z-]+/)?playlist/|spotify:playlist:)([A-Za-z0-9]{16,32})""")
    private val BARE_ID_REGEX = Regex("""^[A-Za-z0-9]{22}$""")
    private val NEXT_DATA_REGEX = Regex("""<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (BARE_ID_REGEX.matches(trimmed)) return trimmed
        return null
    }

    fun parseEmbedHtml(html: String, playlistId: String): SpotifyPlaylistPayload? {
        val jsonText = NEXT_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return runCatching {
            val root = JSONObject(jsonText)
            val entity = root.optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?.optJSONObject("state")
                ?.optJSONObject("data")
                ?.optJSONObject("entity")
                ?: return null
            val name = entity.optString("name").ifBlank { entity.optString("title") }.trim()
            val list = entity.optJSONArray("trackList") ?: return null
            val tracks = buildList {
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val title = item.optString("title").replace('\u00A0', ' ').trim()
                    val artist = item.optString("subtitle").replace('\u00A0', ' ').trim()
                    if (title.isNotBlank()) add(SpotifyTrackRef(title, artist))
                }
            }
            if (tracks.isEmpty()) null
            else SpotifyPlaylistPayload(
                id = playlistId,
                name = name.ifBlank { defaultPlaylistName },
                tracks = tracks
            )
        }.getOrNull()
    }

    suspend fun fetchPlaylist(input: String): Pair<SpotifyPlaylistPayload?, SpotifyImportError?> {
        val id = extractPlaylistId(input) ?: return null to SpotifyImportError.InvalidUrl
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("https://open.spotify.com/embed/playlist/$id")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful || !resp.request.url.host.equals("open.spotify.com", ignoreCase = true)) {
                        return@withContext null to SpotifyImportError.FetchFailed
                    }
                    val source = resp.body.source()
                    if (source.request(MAX_HTML_BYTES + 1L)) return@withContext null to SpotifyImportError.FetchFailed
                    val html = source.buffer.readUtf8()
                    val parsed = parseEmbedHtml(html, id)
                    if (parsed == null) null to SpotifyImportError.EmptyPlaylist
                    else parsed to null
                }
            }.getOrElse { null to SpotifyImportError.FetchFailed }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpotifyImportSheet(
    model: MusicModel,
    onDismiss: () -> Unit
) {
    val defaultName = stringResource(R.string.spotify_import_default_name)
    SideEffect { SpotifyPlaylistImporter.defaultPlaylistName = defaultName }
    var urlInput by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var activeName by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<SpotifyImportResult?>(null) }
    val signedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
    var keepSpotify by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = { if (!importing) onDismiss() },
        containerColor = Neutral.container,
        contentColor = Neutral.ink,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.LibraryMusic, null, Modifier.size(22.dp), Neutral.accent)
                Text(
                    stringResource(R.string.spotify_import_title),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                stringResource(R.string.spotify_import_desc),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it; result = null },
                enabled = !importing,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.spotify_import_hint)) },
                placeholder = { Text("https://open.spotify.com/playlist/…") },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Neutral.surface,
                    unfocusedContainerColor = Neutral.surface,
                    focusedBorderColor = Neutral.accent,
                    unfocusedBorderColor = Neutral.ink.copy(alpha = .12f),
                    focusedTextColor = Neutral.ink,
                    unfocusedTextColor = Neutral.ink
                )
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.spotify_sync_keep),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = keepSpotify,
                    enabled = !importing,
                    onCheckedChange = { keepSpotify = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Neutral.onAccent,
                        checkedTrackColor = Neutral.accent,
                        uncheckedThumbColor = Neutral.ink.copy(alpha = .58f),
                        uncheckedTrackColor = Neutral.surface,
                        uncheckedBorderColor = Neutral.ink.copy(alpha = .18f)
                    )
                )
            }
            if (importing) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (progressTotal > 0) stringResource(R.string.spotify_import_progress, activeName, progressDone, progressTotal)
                        else stringResource(R.string.spotify_import_loading),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                    )
                    if (progressTotal > 0) {
                        LinearProgressIndicator(
                            progress = { (progressDone.toFloat() / progressTotal.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                            color = Neutral.accent,
                            trackColor = Neutral.surface
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                            color = Neutral.accent,
                            trackColor = Neutral.surface
                        )
                    }
                }
            }
            result?.let { res ->
                val shape = RoundedCornerShape(14.dp)
                val ok = res.error == null
                Row(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .background(if (ok) Neutral.accent.copy(alpha = .12f) else MaterialTheme.colorScheme.error.copy(alpha = .12f))
                        .border(0.75.dp, if (ok) Neutral.accent.copy(alpha = .35f) else MaterialTheme.colorScheme.error.copy(alpha = .35f), shape)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (ok) Icon(Icons.Default.CheckCircle, null, Modifier.size(20.dp), Neutral.accent)
                    Text(
                        when (res.error) {
                            null -> pluralStringResource(R.plurals.spotify_import_success, res.totalCount, res.matchedCount, res.totalCount, res.playlistName)
                            SpotifyImportError.InvalidUrl -> stringResource(R.string.spotify_import_error_url)
                            SpotifyImportError.FetchFailed -> stringResource(R.string.spotify_import_error_fetch)
                            SpotifyImportError.EmptyPlaylist -> stringResource(R.string.spotify_import_error_empty)
                            SpotifyImportError.NoMatches -> stringResource(R.string.spotify_import_error_matches)
                        },
                        color = if (ok) Neutral.ink else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss, enabled = !importing) {
                    Text(stringResource(if (result?.error == null && result != null) R.string.done else R.string.cancel), color = NeutralMuted)
                }
                Button(
                    enabled = !importing && urlInput.isNotBlank(),
                    onClick = {
                        importing = true
                        result = null
                        progressDone = 0
                        progressTotal = 0
                        activeName = ""
                        scope.launch {
                            val res = model.importSpotifyPlaylist(
                                urlInput,
                                keepSpotifySynced = keepSpotify
                            ) { done, total, name ->
                                progressDone = done
                                progressTotal = total
                                activeName = name
                            }
                            result = res
                            importing = false
                        }
                    },
                    shape = RoundedCornerShape(RadiusTokens.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
                ) {
                    Text(stringResource(R.string.spotify_import_action))
                }
            }
        }
    }
}

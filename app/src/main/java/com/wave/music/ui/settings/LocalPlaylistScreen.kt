package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.animateFloatAsState
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistDialog(track: Track, model: MusicModel, close: () -> Unit) {
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val accountPlaylists by model.accountPlaylists.collectAsStateWithLifecycle()
    val links by model.syncLinks.collectAsStateWithLifecycle()
    // A local file has nothing to publish to the account, and a playlist the sync engine writes to
    // is already listed below as a local playlist — offering its remote id again would be the same
    // destination twice, the second one bypassing the engine that keeps both copies in step.
    val remote = remember(accountPlaylists, links, track.id) {
        if (track.id.startsWith(YTM_PREFIX)) unmanagedAccountPlaylists(accountPlaylists, links) else emptyList()
    }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // One field, two jobs: it filters the list and names the playlist to create. Keeping them apart
    // gave the sheet two empty text boxes that both looked optional.
    var name by remember { mutableStateOf("") }
    val searching = name.isNotBlank()
    val localMatches = remember(playlists, name) { playlists.filter { playlistMatchesQuery(it.name, name) } }
    val remoteMatches = remember(remote, name) { remote.filter { playlistMatchesQuery(it.name, name) } }
    // The remote playlist being written to, and the last refusal, so the sheet can say what happened.
    var pending by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<RemoteTrackAddition?>(null) }
    // A held playlist explains itself instead of inviting another tap that would not work.
    var held by remember { mutableStateOf(false) }
    val signedOut = stringResource(R.string.remove_from_playlist_signed_out)
    val holdMessage = stringResource(R.string.sync_hold_desc)
    val failed = stringResource(R.string.add_to_playlist_failed)
    // Same fix the update sheet needed: opening at the half-height anchor left the sheet's own
    // primary action below the cut, with nothing on screen saying there was more to reach.
    // A refusal while a write is in flight must stay readable, and refusing `onDismissRequest` is not
    // enough: a drag hides the sheet first and calls back afterwards, leaving the message invisible.
    // Blocking the transition to Hidden is what actually keeps it on screen.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value -> pending == null || value != SheetValue.Hidden }
    )
    ModalBottomSheet(
        onDismissRequest = { if (pending == null) close() },
        sheetState = sheetState,
        containerColor = Neutral.container,
        contentColor = Neutral.ink,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        // The sheet's height has to stop short of the window, or the keyboard closes it: the sheet
        // grows by the IME height, its anchors no longer fit on screen, Material reads that as the
        // sheet having been dragged away and dismisses it. Capped, the list scrolls instead and the
        // field keeps the keyboard without taking the sheet down with it.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cap = (maxHeight * .86f).coerceAtMost(720.dp)
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = cap)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.add_to_playlist),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.playlist_filter_hint), color = NeutralMuted) },
                    leadingIcon = {
                        Icon(Icons.Default.Search, null, Modifier.size(18.dp), NeutralMuted)
                    },
                    trailingIcon = if (searching) ({
                        IconButton(onClick = { name = "" }) {
                            Icon(Icons.Default.Close, null, Modifier.size(18.dp), NeutralMuted)
                        }
                    }) else null,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Neutral.surface,
                        unfocusedContainerColor = Neutral.surface,
                        focusedBorderColor = LocalScreenAccent.current,
                        unfocusedBorderColor = Neutral.ink.copy(alpha = .12f),
                        focusedTextColor = Neutral.ink,
                        unfocusedTextColor = Neutral.ink
                    )
                )
                if (localMatches.isNotEmpty() || remoteMatches.isNotEmpty()) {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(localMatches, key = { "local-${it.id}" }) { playlist ->
                            // A saved or read-only copy is kept in step by the engine; the detail
                            // screen already refuses edits on it, and offering it here wrote a track
                            // the person could not remove afterwards.
                            val editable = links.firstOrNull { it.localPlaylistId == playlist.id }
                                ?.ownership
                                ?.let { it == PlaylistOwnership.LOCAL || it == PlaylistOwnership.OWNED }
                                ?: true
                            PlaylistPickerRow(
                                name = playlist.name,
                                busy = pending == "local-${playlist.id}",
                                enabled = pending == null && editable
                            ) {
                                failure = null
                                held = false
                                pending = "local-${playlist.id}"
                                // The local row is the one most people take: a mirrored playlist is
                                // listed only here. It has to answer like the remote one, because a
                                // held playlist queues nothing and the sheet was closing anyway.
                                scope.launch {
                                    val outcome = model.addToLinkedPlaylist(playlist.id, track)
                                    pending = null
                                    when (outcome) {
                                        PlaylistEntryAddition.ADDED -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                            close()
                                        }
                                        // Only a hold the app could see gets the hold text; a copy
                                        // the app keeps in step is refused as read-only, and any
                                        // other failure says only that it failed.
                                        PlaylistEntryAddition.HELD -> held = true
                                        PlaylistEntryAddition.READ_ONLY,
                                        PlaylistEntryAddition.FAILED,
                                        PlaylistEntryAddition.NOT_LINKED ->
                                            failure = RemoteTrackAddition.Failed
                                    }
                                }
                            }
                        }
                        items(remoteMatches, key = { "account-${it.id}" }) { record ->
                            PlaylistPickerRow(
                                name = record.name,
                                subtitle = stringResource(R.string.sync_preview_remote),
                                busy = pending == record.id,
                                enabled = pending == null,
                                onClick = {
                                    failure = null
                                    held = false
                                    pending = record.id
                                    // The sheet refuses dismissal while this runs, so a request that
                                    // already reached the network is never cancelled by a swipe.
                                    scope.launch {
                                        val outcome = model.addRemotePlaylistTrack(record.id, track)
                                        pending = null
                                        if (outcome == RemoteTrackAddition.Added) {
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                            close()
                                        } else {
                                            failure = outcome
                                        }
                                    }
                                }
                            )
                        }
                    }
                } else {
                    Text(
                        // A search that finds nothing is not an empty library: it has its own sentence,
                        // and the create action below is the answer to it.
                        stringResource(if (searching) R.string.add_to_playlist_no_match else R.string.add_to_playlist_empty),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                val message: String? = if (held) holdMessage else when (failure) {
                    null, RemoteTrackAddition.Added -> null
                    RemoteTrackAddition.SignedOut -> signedOut
                    RemoteTrackAddition.Rejected, RemoteTrackAddition.Failed,
                    is RemoteTrackAddition.ManagedLocally -> failed
                }
                message?.let {
                    Text(it, color = NeutralMuted, style = MaterialTheme.typography.bodyMedium)
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    TextButton(onClick = close, enabled = pending == null) {
                        Text(stringResource(R.string.cancel), color = NeutralMuted)
                    }
                    Button(
                        enabled = searching && pending == null,
                        onClick = { model.createPlaylist(name, track); close() },
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalScreenAccent.current, contentColor = readableOn(LocalScreenAccent.current))
                    ) {
                        Text(stringResource(R.string.create_playlist))
                    }
                }
            }
        }
    }
}

/** One destination in the picker; a blank [subtitle] keeps the row a single line. */
@Composable
private fun PlaylistPickerRow(
    name: String,
    enabled: Boolean = true,
    subtitle: String? = null,
    busy: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(Neutral.surface)
            .border(1.dp, Neutral.ink.copy(alpha = .06f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), color = LocalScreenAccent.current, strokeWidth = 2.dp)
        } else {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, null, Modifier.size(20.dp), LocalScreenAccent.current)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                name,
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun LocalPlaylistScreen(
    id: Long, model: MusicModel, playback: Playback, saved: Set<String>, back: () -> Unit,
    open: ((String) -> Unit)? = null
) {
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()
    val stored by remember(id) { model.playlistEntries(id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val syncLink by remember(id) { model.playlistLink(id) }.collectAsStateWithLifecycle(initialValue = null)
    val readOnly = syncLink?.ownership == PlaylistOwnership.SAVED || syncLink?.ownership == PlaylistOwnership.READ_ONLY
    val linked = syncLink?.syncEnabled == true
    var menu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showUnlink by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showConflict by remember { mutableStateOf(false) }
    // Order shown while dragging or right after a move; resets to the stored order once the store re-emits.
    var pendingOrder by remember(stored) { mutableStateOf<List<LocalPlaylistEntry>?>(null) }
    val shown = pendingOrder ?: stored
    val latestStored by rememberUpdatedState(stored)
    val entries = remember(shown) {
        shown.map { TrackEntry("playlist:${it.id}", libraryTrack(it.snapshot)) }
    }
    val hapticView = LocalView.current
    val title = playlists.firstOrNull { it.id == id }?.name ?: stringResource(R.string.playlists)
    var renameValue by remember(title) { mutableStateOf(title) }
    val source = PlayingFrom.of(title, "local-playlist/$id")
    val artwork = entries.firstOrNull { it.track.record.artworkUrl != null }?.track
    val currentId = activeEntryId(entries, playback)
    val colors = tones(artwork?.record, FloatingTokens.missingArtwork)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // A removal runs under the sync mutex and can finish after the person has already left this
    // screen and opened another one. Navigating then would close the wrong screen.
    var onScreen by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { onScreen = false } }
    val undoLabel = stringResource(R.string.undo)
    val removedMsg = stringResource(R.string.remove_from_playlist)
    val blockedSyncMsg = stringResource(R.string.playlist_removal_blocked_sync)
    val blockedAccountMsg = stringResource(R.string.playlist_removal_blocked_account)
    val retryLabel = stringResource(R.string.retry)
    val createUncertainMsg = stringResource(R.string.playlist_retry_uncertain_create)
    val holdMessage = stringResource(R.string.sync_hold_desc)
    // The one retry that cannot run: an interrupted create may already exist in the account, and
    // repeating it would leave a second copy. Saying that is what tells the person what to do instead.
    fun reportUncertainCreate() {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(createUncertainMsg, duration = SnackbarDuration.Long)
        }
    }
    // Delete and unlink used to refuse in silence, so the buttons read as broken. A refusal that
    // touched nothing says which one it was, and offers the account retry when that is the fix.
    fun reportBlockedRemoval(result: PlaylistRemoval) {
        val retry = result == PlaylistRemoval.SYNC_UNAVAILABLE
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val answer = snackbarHostState.showSnackbar(
                message = if (result == PlaylistRemoval.OTHER_ACCOUNT) blockedAccountMsg else blockedSyncMsg,
                actionLabel = retryLabel.takeIf { retry },
                duration = SnackbarDuration.Long
            )
            // The retry that reaches a held playlist is the per-playlist one. The account-wide pass
            // deliberately leaves holds alone, so this button never helped the case that offered it.
            if (answer == SnackbarResult.ActionPerformed) {
                model.retryPlaylistSync(id) { outcome ->
                    if (outcome == PlaylistRetryResult.UNCERTAIN_CREATE) reportUncertainCreate()
                }
            }
        }
    }
    /**
     * Which refusal the screen says out loud.
     *
     * Everything used to be reported as "sync unavailable", and the snackbar then offered a retry.
     * A playlist linked to an account that is not the one signed in is not a sync problem: retrying
     * changes nothing, and the message sent the person to Settings for a fix that is not there.
     */
    fun removalFor(mutation: PlaylistMutation): PlaylistRemoval = when (mutation) {
        PlaylistMutation.READ_ONLY, PlaylistMutation.NOT_LINKED -> {
            val link = syncLink
            // Signed out is not "another account". With no session the scope is `anonymous`, which
            // matches no link at all, so a link made in an account that is now signed out was
            // reported as belonging to someone else — sending the person to look for a session
            // switch they never made. Only a signed-in scope can differ from the link's.
            val signed = model.ytmSession?.takeIf { it.signedIn.value }?.cacheScope
            if (link != null && signed != null && link.accountScope != signed) PlaylistRemoval.OTHER_ACCOUNT
            else PlaylistRemoval.SYNC_UNAVAILABLE
        }
        // A held playlist, a failed write and a best-effort engine call that did not reach the
        // account share one honest answer: nothing changed and retrying is the offered way out.
        else -> PlaylistRemoval.SYNC_UNAVAILABLE
    }
    // "Nothing was changed, check sync in Settings" promises two things this path cannot: the notice
    // itself may already be gone, and the account-wide retry deliberately leaves holds alone. The
    // banner above the list stays, and it is where the decision belongs.
    fun reportStillHeld() {        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(holdMessage, duration = SnackbarDuration.Long)
        }
    }
    Box(Modifier.fillMaxSize()) {
        EditorialDetail(title, DetailKind.Playlist, colors, back, hero = { anchor ->
            val count = androidx.compose.ui.res.pluralStringResource(R.plurals.track_count, if (entries.size == 0) 2 else entries.size, entries.size)
            EditorialHero(DetailKind.Playlist, title, colors, anchor, metadata = count) { mod, radius ->
                PlaybackArtwork(artwork?.artwork, mod, radius.dp, colors, artwork?.record?.artworkUrl, sharedKey = "local-playlist-$id")
            }
        }) {
            // A playlist whose sync was interrupted has to say so here: every write to it is being
            // refused, and until now nothing on this screen showed it.
            val holdNotice = PlaylistRemovalPolicy.isHoldMark(syncLink?.lastError)
            val conflictNotice = syncLink?.lastError == "CONFLICT"
            if (holdNotice || conflictNotice) item("playlist-sync-notice") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        stringResource(if (holdNotice) R.string.sync_hold_desc else R.string.sync_conflict_desc),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            if (holdNotice) {
                                model.retryPlaylistSync(id) { result ->
                                    when (result) {
                                        // Only an interrupted create needs the "delete or unlink"
                                        // advice; a disabled sync is a different problem.
                                        PlaylistRetryResult.UNCERTAIN_CREATE -> reportUncertainCreate()
                                        PlaylistRetryResult.UNAVAILABLE -> reportStillHeld()
                                        PlaylistRetryResult.QUEUED,
                                        PlaylistRetryResult.NOTHING_TO_DO -> Unit
                                    }
                                }
                            } else {
                                showConflict = true
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(if (holdNotice) R.string.retry else R.string.sync_conflict_resolve)) }
                }
            }
            if (entries.isNotEmpty()) item { CollectionActions(model, entries, colors, playback, source = source) }
            else item { ContentNotice(stringResource(R.string.playlist_empty_title), stringResource(R.string.playlist_empty_hint), colors = colors) }
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val active = entry.id == currentId
                val currentIndex by rememberUpdatedState(index)
                val lastIndex by rememberUpdatedState(shown.lastIndex)
                var distance by remember { mutableFloatStateOf(0f) }
                var rowHeight by remember { mutableIntStateOf(0) }
                var raised by remember { mutableStateOf(false) }
                val reorderLabel = stringResource(R.string.reorder_item, entry.track.title)
                val moveUpLabel = stringResource(R.string.move_up)
                val moveDownLabel = stringResource(R.string.move_down)
                val settle by animateFloatAsState(distance, MotionSystem.spatialSpec(), label = "ordem da playlist")
                fun reorder(from: Int, to: Int, persist: Boolean) {
                    val moved = (pendingOrder ?: latestStored).moved(from, to)
                    pendingOrder = moved
                    if (persist) model.reorderPlaylist(id, moved) { mutation ->
                        // The stored order wins again, and the refusal is said out loud: the drag
                        // used to snap back in silence, which reads as a broken gesture.
                        if (mutation != PlaylistMutation.RAN) {
                            pendingOrder = null
                            reportBlockedRemoval(removalFor(mutation))
                        }
                    }
                    hapticView.playerSegmentTick()
                }
                Box(Modifier.animateItem(placementSpec = if (raised) null else MotionSystem.spatialSpec())
                    .zIndex(if (raised) 1f else 0f)
                    .offset { IntOffset(0, (if (raised) distance else settle).roundToInt()) }
                    .fillMaxWidth().onSizeChanged { rowHeight = it.height }
                    .background(if (raised) colors.selected else Color.Transparent)) {
                PlaylistTrackItem(entry.track, index + 1, active, playback.playing, entry.track.id in downloaded, null, colors,
                    { if (active) model.toggle() else model.playEntriesFrom(source, entries, entry.id) },
                    downloadProgress = downloading[entry.track.id],
                    handle = if (readOnly || entries.size < 2) null else {
                        {
                            Box(
                                Modifier.size(width = 40.dp, height = 48.dp).pointerInput(entry.id) {
                                    var dragIndex = 0
                                    detectVerticalDragGestures(
                                        onDragStart = { dragIndex = currentIndex; distance = 0f; raised = true },
                                        onDragCancel = {
                                            raised = false; distance = 0f
                                            pendingOrder?.let { order ->
                                                model.reorderPlaylist(id, order) { mutation ->
                                                    if (mutation != PlaylistMutation.RAN) {
                                                        pendingOrder = null
                                                        reportBlockedRemoval(removalFor(mutation))
                                                    }
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            raised = false; distance = 0f
                                            pendingOrder?.let { order ->
                                                model.reorderPlaylist(id, order) { mutation ->
                                                    if (mutation != PlaylistMutation.RAN) {
                                                        pendingOrder = null
                                                        reportBlockedRemoval(removalFor(mutation))
                                                    }
                                                }
                                            }
                                        }
                                    ) { change, amount ->
                                        change.consume()
                                        val step = dragReorderStep(distance + amount, rowHeight, dragIndex, 0, lastIndex)
                                        if (step.index != dragIndex) {
                                            reorder(dragIndex, step.index, persist = false)
                                            dragIndex = step.index
                                        }
                                        distance = step.distance
                                    }
                                }.semantics {
                                    contentDescription = reorderLabel
                                    customActions = listOfNotNull(
                                        if (index > 0) CustomAccessibilityAction(moveUpLabel) { reorder(index, index - 1, persist = true); true } else null,
                                        if (index < shown.lastIndex) CustomAccessibilityAction(moveDownLabel) { reorder(index, index + 1, persist = true); true } else null
                                    )
                                }, contentAlignment = Alignment.Center
                            ) { Icon(Icons.Default.DragIndicator, null, Modifier.size(20.dp), tint = colors.ink.copy(alpha = .6f)) }
                        }
                    }) {
                    TrackMenu(entry.track, model, saved, colors, open, onRemoveFromPlaylist = if (readOnly) null else ({
                        val removedEntry = shown.getOrNull(index) ?: return@TrackMenu
                        val removedTrack = entry.track
                        model.removePlaylistEntry(id, removedEntry.id) { mutation ->
                            // A held, read-only or another account's playlist refuses the edit.
                            // Offering "undo" for a removal that never happened is worse than
                            // saying nothing happened — and saying which refusal it was is better
                            // than naming the wrong one.
                            if (mutation != PlaylistMutation.RAN) {
                                reportBlockedRemoval(removalFor(mutation))
                                return@removePlaylistEntry
                            }
                            scope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                val res = snackbarHostState.showSnackbar(
                                    message = "$removedMsg · ${removedTrack.title}",
                                    actionLabel = undoLabel,
                                    duration = SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    model.restorePlaylistEntry(removedEntry)
                                }
                            }
                        }
                    }))
                }
                }
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 4.dp, end = 4.dp)
        ) {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), tint = colors.ink)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (!readOnly) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sync_playlist_rename)) },
                        onClick = { showRename = true; menu = false }
                    )
                }
                if (linked) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sync_playlist_unlink)) },
                        onClick = { showUnlink = true; menu = false }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_playlist_delete)) },
                    onClick = { showDelete = true; menu = false }
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = LocalSurfaceContinuity.current.bottom + 8.dp, start = 16.dp, end = 16.dp)
        )
        if (showRename) {
            AlertDialog(
                onDismissRequest = { showRename = false },
                title = { Text(stringResource(R.string.sync_playlist_rename)) },
                text = {
                    OutlinedTextField(
                        value = renameValue,
                        onValueChange = { renameValue = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.new_playlist_name)) },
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
                },
                confirmButton = {
                    TextButton(onClick = {
                        val name = renameValue.trim()
                        if (name.isNotBlank()) {
                            model.renameLocalPlaylist(id, name) { mutation ->
                                if (mutation != PlaylistMutation.RAN) reportBlockedRemoval(removalFor(mutation))
                            }
                        }
                        showRename = false
                    }) { Text(stringResource(R.string.done)) }
                },
                dismissButton = {
                    TextButton(onClick = { showRename = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
        if (showUnlink) {
            AlertDialog(
                onDismissRequest = { showUnlink = false },
                title = { Text(stringResource(R.string.sync_playlist_unlink)) },
                text = { Text(stringResource(R.string.sync_playlist_unlink_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        showUnlink = false
                        model.unlinkLocalPlaylist(id) { result ->
                            if (result != PlaylistRemoval.UNLINKED) reportBlockedRemoval(result)
                        }
                    }) { Text(stringResource(R.string.sync_playlist_unlink)) }
                },
                dismissButton = {
                    TextButton(onClick = { showUnlink = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
        if (showDelete) {
            AlertDialog(
                onDismissRequest = { showDelete = false },
                title = { Text(stringResource(R.string.sync_playlist_delete)) },
                text = { Text(stringResource(R.string.sync_playlist_delete_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        showDelete = false
                        model.deleteLocalPlaylist(id, deleteRemote = syncLink?.ownership == PlaylistOwnership.OWNED) { result ->
                            // Only a real removal leaves the screen: the playlist is still there
                            // when the engine declined, and the message has to be able to say so.
                            if (result == PlaylistRemoval.REMOVED) {
                                if (onScreen) back()
                            } else {
                                reportBlockedRemoval(result)
                            }
                        }
                    }) { Text(stringResource(R.string.sync_playlist_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { showDelete = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
        if (showConflict) {
            SyncConflictDialog(id, model) { showConflict = false }
        }
    }
}

internal data class CollectionLoadResult(
    val entries: List<TrackEntry>,
    val complete: Boolean
)

internal data class CollectionPageLoad(
    val entries: List<TrackEntry>,
    val cursor: CatalogCursor?,
    val complete: Boolean,
    val failed: Boolean
)

/** Resolves remaining pages for one collection; a failed page stops without inventing completion. */
internal suspend fun loadRemainingCollectionPages(
    id: String,
    initialEntries: List<TrackEntry>,
    initialCursor: CatalogCursor?,
    fetch: suspend (CatalogCursor) -> CatalogResult<RemotePlaylist>
): CollectionPageLoad {
    var all = initialEntries
    var current = initialCursor
    val seenTokens = mutableSetOf<String>()
    var pages = 0
    var failedPage = false
    while (current != null && pages < 200 && seenTokens.add(current.token)) {
        when (val result = fetch(current)) {
            is CatalogResult.Success -> {
                val details = result.items.single()
                all = (all + details.entries).distinctBy(TrackEntry::id)
                current = result.next
            }
            CatalogResult.Empty -> current = null
            else -> {
                failedPage = true
                break
            }
        }
        pages++
    }
    return CollectionPageLoad(
        entries = all,
        cursor = current,
        complete = current == null && !failedPage,
        failed = failedPage
    )
}

/** Real download batches contain each eligible track once; loaded pages are already deduplicated. */
internal fun eligibleDownloadTracks(entries: List<TrackEntry>): List<Track> =
    entries.map(TrackEntry::track).filter(Track::available).distinctBy(Track::id)

internal fun collectionFailureBodyRes(entriesLoaded: Boolean): Int =
    if (entriesLoaded) R.string.track_detail_unavailable else R.string.ai_error_generic

@Composable
internal fun CollectionActions(
    model: MusicModel,
    entries: List<TrackEntry>,
    colors: Tones,
    playback: Playback? = null,
    isSaved: Boolean = false,
    onSave: (() -> Unit)? = null,
    source: PlayingFrom? = null,
    loadAll: (suspend () -> CollectionLoadResult)? = null,
    onSaveCopy: (() -> Unit)? = null
) {
    val actionScope = rememberCoroutineScope()
    var loadingAll by remember { mutableStateOf(false) }
    fun withAll(requireComplete: Boolean = false, action: (List<TrackEntry>) -> Unit) {
        val loader = loadAll
        if (loader == null) {
            action(entries)
            return
        }
        if (loadingAll) return
        loadingAll = true
        actionScope.launch {
            try {
                val result = loader()
                if (!requireComplete || result.complete) action(result.entries)
            } finally {
                loadingAll = false
            }
        }
    }
    var menu by remember { mutableStateOf(false) }
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()
    val tracks = remember(entries) { entries.map(TrackEntry::track).filter(Track::available) }
    val entryIds = remember(entries) { entries.map(TrackEntry::id).toSet() }
    val isThisCollectionActive = playback != null && playback.hasStarted && playback.entryId in entryIds
    val isPlayingHere = isThisCollectionActive && playback.playing
    val doneCount = tracks.count { it.id in downloaded }
    val collectionComplete = loadAll == null
    val allDownloaded = collectionComplete && tracks.isNotEmpty() && doneCount == tracks.size
    val activeTrackProgress = tracks.mapNotNull { downloading[it.id] }.firstOrNull()
    val batchProgress: Float? = if (activeTrackProgress != null && tracks.isNotEmpty()) {
        ((doneCount.toFloat() + activeTrackProgress) / tracks.size.toFloat()).coerceIn(0.03f, 0.99f)
    } else null
    val shuffle = { withAll { all -> model.playEntriesFrom(source, all.shuffled()) } }
    val paused by model.downloadsPaused.collectAsStateWithLifecycle()
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val cancelBatch = { model.cancelDownloads(tracks.map(Track::id)) }
    Box(Modifier.padding(vertical = 4.dp)) {
        MusicActionGroup(
            colors = colors,
            saved = isSaved,
            play = { if (isThisCollectionActive) model.toggle() else withAll { all -> model.playEntriesFrom(source, all) } },
            save = onSave,
            shuffle = shuffle,
            primaryIcon = if (isPlayingHere) StrokeIcons.Pause else StrokeIcons.Play,
            download = if (tracks.isNotEmpty()) {
                {
                    DownloadProgressGlyph(
                        downloaded = allDownloaded,
                        progress = batchProgress,
                        colors = colors,
                        label = if (batchProgress != null) stringResource(R.string.offline_cancel_download_progress, percentLabel(batchProgress, locale))
                            else stringResource(if (allDownloaded) R.string.offline_all_downloaded else R.string.offline_download_all),
                        modifier = Modifier.size(48.dp),
                        ringSize = 24.dp,
                        idleTint = colors.strokeInk,
                        paused = paused
                    ) {
                        if (batchProgress != null) cancelBatch() else if (!allDownloaded) {
                            withAll(requireComplete = true) { all -> model.downloadTracks(eligibleDownloadTracks(all)) }
                        }
                    }
                }
            } else null
        ) { compact ->
            Box {
                Glyph(StrokeIcons.MoreVertical, stringResource(R.string.more_options), colors.strokeInk) { menu = true }
                DropdownMenu(
                    menu,
                    onDismissRequest = { menu = false },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = colors.elevated
                ) {
                    if (compact) DropdownMenuItem(
                        text = { Text(stringResource(R.string.play_shuffled), color = colors.ink) },
                        onClick = { menu = false; shuffle() }
                    )
                    if (tracks.isNotEmpty() && !allDownloaded && batchProgress == null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.offline_download_all), color = colors.ink) },
                        onClick = {
                            menu = false
                            withAll(requireComplete = true) { all -> model.downloadTracks(eligibleDownloadTracks(all)) }
                        }
                    )
                    if (batchProgress != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (paused) R.string.offline_resume_downloads else R.string.offline_pause_downloads), color = colors.ink) },
                            onClick = { menu = false; model.setDownloadsPaused(!paused) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.offline_cancel_downloads), color = colors.ink) },
                            onClick = { menu = false; cancelBatch() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_to_queue), color = colors.ink) },
                        onClick = {
                            menu = false
                            withAll { all -> all.forEach { model.enqueue(it.track) } }
                        }
                    )
                    if (onSaveCopy != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.sync_playlist_save_copy), color = colors.ink) },
                        leadingIcon = {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp), tint = colors.ink)
                        },
                        onClick = {
                            menu = false
                            onSaveCopy()
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun RemotePlaylistScreen(
    id: String, model: MusicModel, playback: Playback, saved: Set<String>, back: () -> Unit, album: Boolean = false,
    initial: CatalogResult.Success<RemotePlaylist>? = null,
    fallback: Tones = FloatingTokens.missingArtwork,
    open: ((String) -> Unit)? = null
) {
    val provider = model.youtube
    if (provider == null) {
        UnavailableTrackDetail(back)
        return
    }
    var releaseYear by remember(id) { mutableStateOf(initial?.items?.singleOrNull()?.releaseYear) }
    var description by remember(id) { mutableStateOf(initial?.items?.singleOrNull()?.description) }
    var record by remember(id) { mutableStateOf(initial?.items?.singleOrNull()?.record) }
    var entries by remember(id) { mutableStateOf(initial?.items?.singleOrNull()?.entries.orEmpty()) }
    var cursor by remember(id) { mutableStateOf(initial?.next) }
    var requesting by remember(id) { mutableStateOf(initial == null) }
    var failed by remember(id) { mutableStateOf(false) }
    var request by remember(id) { mutableIntStateOf(0) }
    // The header is the only place that reports whether this account may edit the playlist.
    var editable by remember(id) { mutableStateOf(initial?.items?.singleOrNull()?.editable == true) }
    var removal by remember(id) { mutableStateOf<TrackEntry?>(null) }
    // Loading all remaining pages is only performed for an explicit play-all/shuffle/enqueue.
    // The first page renders immediately; the footer remains the ordinary pagination path.
    val loadAllEntries: suspend () -> CollectionLoadResult = {
        val loaded = loadRemainingCollectionPages(id, entries, cursor) { token -> provider.playlist(id, token) }
        entries = loaded.entries
        cursor = loaded.cursor
        failed = loaded.failed
        CollectionLoadResult(loaded.entries, loaded.complete)
    }
    val saveScope = rememberCoroutineScope()
    var savingCopy by remember { mutableStateOf(false) }
    LaunchedEffect(id, request) {
        if (!requesting) return@LaunchedEffect
        try {
            when (val result = provider.playlist(id, cursor)) {
                is CatalogResult.Success -> {
                    val details = result.items.single()
                    releaseYear = details.releaseYear ?: releaseYear
                    description = details.description ?: description
                    if (details.editable) editable = true
                    val incoming = details.record
                    record = when {
                        record == null -> incoming
                        incoming.name.isNotBlank() || incoming.artworkUrl != null -> record!!.copy(
                            name = incoming.name.ifBlank { record!!.name },
                            artist = incoming.artist.ifBlank { record!!.artist },
                            artworkUrl = incoming.artworkUrl ?: record!!.artworkUrl
                        )
                        else -> record
                    }
                    entries = (entries + details.entries).distinctBy(TrackEntry::id)
                    cursor = result.next
                    failed = false
                }
                CatalogResult.Empty -> cursor = null
                else -> failed = true
            }
        } finally {
            requesting = false
        }
    }
    val kind = if (album) DetailKind.Album else DetailKind.Playlist
    val downloaded by model.downloaded.collectAsStateWithLifecycle()
    val downloading by model.downloadingProgress.collectAsStateWithLifecycle()
    val current = record
    val cached = model.remoteRecords[id]
    val currentId = activeEntryId(entries, playback)
    val title = current?.name?.ifBlank { null }
        ?: cached?.name?.ifBlank { null }
        ?: stringResource(if (album) R.string.albums else R.string.playlists)
    val source = PlayingFrom.of(current?.name ?: cached?.name, "${if (album) "ytm-album" else "ytm-playlist"}/$id")
    val paletteRecord = current?.takeIf { it.artworkUrl != null } ?: cached?.takeIf { it.artworkUrl != null }
    val colors = tones(paletteRecord, fallback)
    EditorialDetail(title, kind, colors, back, hero = { anchor ->
        val count = if (entries.isEmpty()) "" else
            androidx.compose.ui.res.pluralStringResource(R.plurals.track_count, entries.size, entries.size)
        val metadata = if (album) {
            val totalMinutes = if (cursor == null && entries.all { it.track.seconds > 0 }) {
                entries.sumOf { it.track.seconds } / 60
            } else 0
            val details = listOfNotNull(
                releaseYear,
                count.takeIf { it.isNotBlank() && cursor == null },
                if (totalMinutes > 0) stringResource(R.string.minutes, totalMinutes) else null
            ).joinToString(" · ")
            if (details.isNotEmpty()) stringResource(R.string.album_with, details) else ""
        } else count
        EditorialHero(
            kind, title, colors, anchor,
            subtitle = current?.artist.orEmpty().ifBlank { cached?.artist.orEmpty() },
            metadata = metadata
        ) { mod, radius ->
            PlaybackArtwork(
                paletteRecord?.art?.takeIf { paletteRecord.artworkUrl != null },
                mod, radius.dp, colors, paletteRecord?.artworkUrl,
                sharedKey = if (album) "ytm-album-$id" else "ytm-playlist-$id"
            )
        }
    }) {
            if (entries.isNotEmpty() && model.realPlayback) item {
                val saveKey = libraryKey(LibraryKind.Album, id)
                CollectionActions(
                    model = model,
                    entries = entries,
                    colors = colors,
                    playback = playback,
                    isSaved = saveKey in saved,
                    onSave = { model.save(saveKey, remoteId = id.takeIf { it.startsWith("MPRE") || it.startsWith("OLAK5uy_") }) },
                    source = source,
                    loadAll = if (cursor != null) loadAllEntries else null,
                    onSaveCopy = if (!album) ({
                        if (!savingCopy && entries.isNotEmpty()) {
                            savingCopy = true
                            saveScope.launch {
                                try {
                                    val loaded = loadAllEntries()
                                    if (loaded.complete) {
                                        val localId = model.saveRemotePlaylistCopy(id, title, loaded.entries)
                                        if (localId != null) open?.invoke("local-playlist/$localId")
                                    }
                                } finally {
                                    savingCopy = false
                                }
                            }
                        }
                    }) else null
                )
            }
            itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                val active = entry.id == currentId
                val trackKey = libraryKey(LibraryKind.Track, entry.track.id)
                val onTap: () -> Unit = {
                    if (model.realPlayback) {
                        if (active) model.toggle() else model.playEntriesFrom(source, entries, entry.id)
                    }
                }
                if (album) AlbumTrackItem(
                    entry.track, index + 1, active, playback.playing, trackKey in saved,
                    entry.track.id in downloaded, null, colors, onTap,
                    { model.save(trackKey, entry.track) }, { model.toggleDownload(entry.track) },
                    downloadProgress = downloading[entry.track.id]
                ) {
                    if (model.realPlayback) TrackMenu(
                        entry.track, model, saved, colors, open,
                        onRemoveFromPlaylist = if (editable) ({ removal = entry }) else null
                    )
                } else PlaylistTrackItem(
                    entry.track, index + 1, active, playback.playing, entry.track.id in downloaded,
                    null, colors, onTap, downloadProgress = downloading[entry.track.id]
                ) {
                    if (model.realPlayback) TrackMenu(
                        entry.track, model, saved, colors, open,
                        onRemoveFromPlaylist = if (editable) ({ removal = entry }) else null
                    )
                }
            }
            if (requesting || failed || cursor != null || entries.isEmpty()) item("playlist-footer") {
                when {
                    requesting && entries.isEmpty() -> Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        repeat(4) {
                            ShimmerBox(Modifier.fillMaxWidth().height(56.dp), colors, RoundedCornerShape(14.dp))
                        }
                    }
                    failed -> ContentNotice(
                        stringResource(R.string.state_unavailable),
                        stringResource(collectionFailureBodyRes(entries.isNotEmpty())),
                        retry = { requesting = true; request++ },
                        colors = colors
                    )
                    cursor != null -> {
                        LaunchedEffect(cursor, requesting) {
                            if (!requesting) {
                                requesting = true
                                request++
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = colors.accent,
                                strokeWidth = 2.2.dp
                            )
                        }
                    }
                    requesting -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = colors.accent,
                            strokeWidth = 2.2.dp
                        )
                    }
                    else -> ContentNotice(
                        stringResource(if (album) R.string.albums else R.string.playlists),
                        stringResource(R.string.no_results),
                        colors = colors
                    )
                }
            }
            if (album && cursor == null && !requesting) {
                description?.takeIf(String::isNotBlank)?.let { about ->
                    item("album-about") {
                        Column(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                stringResource(R.string.about_album),
                                Modifier.semantics { heading() },
                                color = colors.ink,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                about,
                                Modifier.fillMaxWidth(),
                                color = colors.ink,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
    }
    removal?.let { pending ->
        RemoveFromPlaylistSheet(
            track = pending.track,
            playlist = record?.name.orEmpty(),
            colors = colors,
            // The occurrence, not the video: a playlist can hold the same track twice, and both are
            // rows on screen now that the pages are read whole. Carrying only the video id removed
            // every copy at once.
            confirm = {
                model.removeRemotePlaylistTrack(
                    id,
                    pending.track.id.removePrefix(YTM_PREFIX),
                    pending.setVideoId
                )
            },
            onOpenLocal = { localId ->
                removal = null
                open?.invoke("local-playlist/$localId")
            },
            onRemoved = {
                // Only the row that was confirmed. Dropping every row with this track id erased the
                // other copy from the screen as well, which had not been touched.
                entries = entries.filterNot { it.id == pending.id }
                removal = null
            },
            onDismiss = { removal = null }
        )
    }
}

/**
 * Approval step for a destructive edit that has no undo. A local playlist removal keeps its
 * instant snackbar path; only the remote playlist, whose change lands on the account, asks first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoveFromPlaylistSheet(
    track: Track,
    playlist: String,
    colors: Tones,
    confirm: suspend () -> RemoteTrackRemoval,
    onOpenLocal: (Long) -> Unit,
    onRemoved: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RemoteTrackRemoval?>(null) }
    val current = outcome
    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.container,
        contentColor = colors.ink,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.remove_from_playlist_title),
                color = colors.ink,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TrackArtwork(track, colors, size = 52.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        track.title,
                        color = colors.ink,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        playlist,
                        color = colors.ink.copy(alpha = .7f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val message: String? = when (current) {
                null -> stringResource(R.string.remove_from_playlist_message, playlist)
                is RemoteTrackRemoval.ManagedLocally -> stringResource(R.string.remove_from_playlist_managed_locally)
                RemoteTrackRemoval.NotFound -> stringResource(R.string.remove_from_playlist_not_found)
                RemoteTrackRemoval.SignedOut -> stringResource(R.string.remove_from_playlist_signed_out)
                RemoteTrackRemoval.Removed -> null
                RemoteTrackRemoval.Rejected, RemoteTrackRemoval.Failed ->
                    stringResource(R.string.remove_from_playlist_failed)
            }
            message?.let {
                Text(it, color = colors.ink.copy(alpha = .72f), style = MaterialTheme.typography.bodyMedium)
            }
            if (current is RemoteTrackRemoval.ManagedLocally) {
                TextButton(onClick = { onOpenLocal(current.localPlaylistId) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.remove_from_playlist_open_local), color = colors.accent)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.cancel), color = colors.ink.copy(alpha = .72f))
                }
                if (current !is RemoteTrackRemoval.ManagedLocally) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            if (busy) return@Button
                            busy = true
                            scope.launch {
                                val result = confirm()
                                busy = false
                                if (result == RemoteTrackRemoval.Removed) {
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                    onRemoved()
                                } else {
                                    outcome = result
                                }
                            }
                        },
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.ink, contentColor = colors.surface)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = colors.surface, strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.remove_from_playlist_confirm))
                        }
                    }
                }
            }
        }
    }
}

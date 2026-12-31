package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * Approved Option 1 empty state: compact dashed prompt strip above All Playlists when 0 folders exist.
 */
@Composable
internal fun LibraryFoldersEmptyStrip(
    onCreate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalScreenAccent.current
    val tone = LocalScreenTones.current
    val shape = RoundedCornerShape(18.dp)
    val dashColor = accent.copy(alpha = 0.30f)
    Column(
        modifier.fillMaxWidth().padding(horizontal = LibraryLayoutTokens.gutter, vertical = SpacingTokens.x8),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.playlist_folders_title).uppercase(),
                color = Neutral.ink,
                style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 1.sp),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(Neutral.surfaceLow)
                .drawBehind {
                    drawRoundRect(
                        color = dashColor,
                        cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
                        style = Stroke(
                            width = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        )
                    )
                }
                .clickable(role = Role.Button, onClick = onCreate)
                .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Box(
                Modifier.size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tone.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.CreateNewFolder, null, Modifier.size(20.dp), tone.accentText)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.playlist_folder_empty_title),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    stringResource(R.string.playlist_folder_empty_body),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier.heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .background(tone.accentSoft)
                    .border(1.dp, accent.copy(alpha = .32f), CircleShape)
                    .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x6),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(R.string.playlist_folder_create_action),
                    color = tone.accentText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Pastas em grade compacta de 2 colunas.
 *
 * Com número ímpar de pastas, o slot livre vira "+ Nova pasta" pontilhado — evita a metade vazia
 * sem duplicar o botão no cabeçalho. Com número par (> 0), o cabeçalho mantém "+ Nova".
 */
@Composable
internal fun LibraryFoldersSection(
    folders: List<PlaylistFolderView>,
    localPlaylists: List<LocalPlaylist>,
    ytmPlaylists: List<Record>,
    onCreate: () -> Unit,
    onOpen: (PlaylistFolderView) -> Unit,
    modifier: Modifier = Modifier
) {
    val hasOddSlot = folders.size % 2 == 1
    Column(
        modifier
            .fillMaxWidth()
            .padding(
                start = LibraryLayoutTokens.gutter,
                end = LibraryLayoutTokens.gutter,
                top = LibraryLayoutTokens.hubSectionGap
            ),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
            ) {
                Text(
                    stringResource(R.string.playlist_folders_title),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-.2).sp
                    ),
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    folders.size.toString(),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
            }
            if (!hasOddSlot) {
                LibrarySectionAction(
                    label = stringResource(R.string.playlist_folder_short_new),
                    onClick = onCreate,
                    icon = Icons.Default.Add
                )
            }
        }
        val rows = folders.chunked(2)
        rows.forEachIndexed { rowIndex, pair ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
            ) {
                pair.forEach { folder ->
                    FolderHubCard(
                        folder = folder,
                        localPlaylists = localPlaylists,
                        ytmPlaylists = ytmPlaylists,
                        onOpen = { onOpen(folder) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (pair.size == 1 && rowIndex == rows.lastIndex) {
                    NewFolderDashedCard(
                        onClick = onCreate,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderHubCard(
    folder: PlaylistFolderView,
    localPlaylists: List<LocalPlaylist>,
    ytmPlaylists: List<Record>,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val members = remember(folder.memberKeys, localPlaylists, ytmPlaylists) {
        resolveFolderMembers(folder.memberKeys, localPlaylists, ytmPlaylists)
    }
    val shape = RoundedCornerShape(SpacingTokens.x16)
    Row(
        modifier
            .heightIn(min = LibraryLayoutTokens.folderRow)
            .clip(shape)
            .background(Neutral.surfaceLow)
            .border(0.75.dp, Neutral.ink.copy(alpha = .06f), shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
    ) {
        FolderMosaic(members = members, modifier = Modifier.size(40.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                folder.name,
                color = Neutral.ink,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                pluralStringResource(R.plurals.playlist_folder_count, members.size, members.size),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun NewFolderDashedCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(SpacingTokens.x16)
    val dashColor = NeutralMuted.copy(alpha = .45f)
    Row(
        modifier
            .heightIn(min = LibraryLayoutTokens.folderRow)
            .clip(shape)
            .drawBehind {
                val radius = 16.dp.toPx()
                drawRoundRect(
                    color = dashColor,
                    cornerRadius = CornerRadius(radius, radius),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )
                )
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Add, null, Modifier.size(18.dp), NeutralMuted)
        Spacer(Modifier.width(SpacingTokens.x6))
        Text(
            stringResource(R.string.playlist_folder_new),
            color = NeutralMuted,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FolderMosaicTile(member: FolderMember, fallbackColor: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.background(fallbackColor),
        contentAlignment = Alignment.Center
    ) {
        when (member) {
            is FolderMember.Remote -> if (member.record.artworkUrl != null) {
                PlaybackArtwork(
                    member.record.art,
                    Modifier.fillMaxSize(),
                    0.dp,
                    Neutral,
                    member.record.artworkUrl
                )
            } else {
                Icon(Icons.Default.LibraryMusic, null, Modifier.size(14.dp), Color.White.copy(alpha = .78f))
            }
            is FolderMember.Local -> Icon(Icons.Default.LibraryMusic, null, Modifier.size(14.dp), Color.White.copy(alpha = .78f))
            is FolderMember.Missing -> Icon(Icons.Default.CloudOff, null, Modifier.size(13.dp), NeutralMuted)
        }
    }
}

@Composable
private fun FolderMosaic(members: List<FolderMember>, modifier: Modifier = Modifier) {
    val palette = listOf(
        Color(0xFF284688),
        Color(0xFF42367A),
        Color(0xFF14597B),
        Color(0xFF1E222B)
    )
    val clipped = modifier.clip(RoundedCornerShape(11.dp))
    val gap = 2.dp
    when (members.size) {
        0 -> Box(
            clipped.background(Neutral.surfaceMid),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Folder, null, Modifier.size(20.dp), NeutralMuted)
        }
        1 -> FolderMosaicTile(members[0], palette[0], clipped)
        2 -> Row(clipped, horizontalArrangement = Arrangement.spacedBy(gap)) {
            FolderMosaicTile(members[0], palette[0], Modifier.weight(1f).fillMaxHeight())
            FolderMosaicTile(members[1], palette[1], Modifier.weight(1f).fillMaxHeight())
        }
        3 -> Row(clipped, horizontalArrangement = Arrangement.spacedBy(gap)) {
            FolderMosaicTile(members[0], palette[0], Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                FolderMosaicTile(members[1], palette[1], Modifier.weight(1f).fillMaxWidth())
                FolderMosaicTile(members[2], palette[2], Modifier.weight(1f).fillMaxWidth())
            }
        }
        else -> Row(clipped, horizontalArrangement = Arrangement.spacedBy(gap)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                FolderMosaicTile(members[0], palette[0], Modifier.weight(1f).fillMaxWidth())
                FolderMosaicTile(members[2], palette[2], Modifier.weight(1f).fillMaxWidth())
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                FolderMosaicTile(members[1], palette[1], Modifier.weight(1f).fillMaxWidth())
                FolderMosaicTile(members[3], palette[3], Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun FolderNameDialog(
    initialName: String = "",
    creating: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val accent = LocalScreenAccent.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Neutral.container,
        titleContentColor = Neutral.ink,
        textContentColor = Neutral.inkSecondary,
        title = {
            Text(
                stringResource(if (creating) R.string.playlist_folder_new else R.string.playlist_folder_rename),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.playlist_folder_name_label)) },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Neutral.surface,
                    unfocusedContainerColor = Neutral.surface,
                    focusedBorderColor = accent,
                    unfocusedBorderColor = Neutral.borderSubtle,
                    focusedTextColor = Neutral.ink,
                    unfocusedTextColor = Neutral.ink
                )
            )
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onSave(name.trim()) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = readableOn(accent))
            ) {
                Text(stringResource(if (creating) R.string.playlist_folder_create_action else R.string.playlist_folder_done))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = NeutralMuted)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderDetailSheet(
    folder: PlaylistFolderView,
    model: MusicModel,
    localPlaylists: List<LocalPlaylist>,
    ytmPlaylists: List<Record>,
    busy: Boolean,
    onPlay: (Boolean) -> Unit,
    onOpenPlaylist: (FolderMember) -> Unit,
    onDismiss: () -> Unit
) {
    val accent = LocalScreenAccent.current
    val tone = LocalScreenTones.current
    val haptics = LocalHapticFeedback.current
    var managing by rememberSaveable(folder.id) { mutableStateOf(false) }
    var renaming by rememberSaveable(folder.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(folder.id) { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val members = remember(folder.memberKeys, localPlaylists, ytmPlaylists) {
        resolveFolderMembers(folder.memberKeys, localPlaylists, ytmPlaylists)
    }
    val allAvailableKeys = remember(localPlaylists, ytmPlaylists) {
        localPlaylists.map { localPlaylistFolderKey(it.id) to it.name } +
            ytmPlaylists.map { ytmPlaylistFolderKey(it.id) to it.name }
    }
    val normalizedSelected = remember(folder.memberKeys) {
        folder.memberKeys.map(::normalizeFolderPlaylistKey).toSet()
    }
    val moveUpLabel = stringResource(R.string.playlist_folder_move_up)
    val moveDownLabel = stringResource(R.string.playlist_folder_move_down)

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        containerColor = Neutral.surface,
        contentColor = Neutral.ink
    ) {
        Column(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = SpacingTokens.x20)
                .padding(bottom = SpacingTokens.x20),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                Box(Modifier.size(64.dp)) {
                    FolderMosaic(members = members, modifier = Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        folder.name,
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        pluralStringResource(R.plurals.playlist_folder_count, members.size, members.size) +
                            " · " + stringResource(R.string.playlist_folder_local_badge),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, null, tint = Neutral.ink)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = Neutral.container
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.playlist_folder_rename), color = Neutral.ink) },
                            onClick = {
                                menuExpanded = false
                                renaming = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.playlist_folder_manage), color = Neutral.ink) },
                            onClick = {
                                menuExpanded = false
                                managing = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.playlist_folder_delete_confirm), color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                confirmDelete = true
                            }
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    enabled = !busy && members.any { it !is FolderMember.Missing },
                    onClick = { onPlay(false) },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = readableOn(accent)),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = readableOn(accent))
                    } else {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.playlist_folder_play_all), maxLines = 1)
                    }
                }
                FilledTonalButton(
                    enabled = !busy && members.any { it !is FolderMember.Missing },
                    onClick = { onPlay(true) },
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Neutral.surfaceLow, contentColor = Neutral.ink),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Default.Shuffle, null, Modifier.size(17.dp))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { managing = !managing }) {
                    Icon(Icons.Default.Tune, null, Modifier.size(15.dp), tone.accentText)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(if (managing) R.string.playlist_folder_done else R.string.playlist_folder_manage),
                        color = tone.accentText,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            if (managing) {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                ) {
                    itemsIndexed(allAvailableKeys, key = { _, pair -> pair.first }) { _, (key, title) ->
                        val checked = key in normalizedSelected
                        val shape = RoundedCornerShape(14.dp)
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(shape)
                                .background(Neutral.surfaceLow)
                                .border(1.dp, Neutral.borderSubtle, shape)
                                .clickable {
                                    val next = if (checked) folder.memberKeys.filterNot { normalizeFolderPlaylistKey(it) == key }
                                    else folder.memberKeys + key
                                    model.setPlaylistFolderMembers(folder.id, next)
                                }
                                .padding(horizontal = SpacingTokens.x10, vertical = SpacingTokens.x6),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { want ->
                                    val next = if (!want) folder.memberKeys.filterNot { normalizeFolderPlaylistKey(it) == key }
                                    else folder.memberKeys + key
                                    model.setPlaylistFolderMembers(folder.id, next)
                                },
                                colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = readableOn(accent))
                            )
                            Text(
                                title,
                                color = Neutral.ink,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            } else if (members.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = SpacingTokens.x24),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                ) {
                    Text(
                        stringResource(R.string.playlist_folder_empty_members),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FilledTonalButton(onClick = { managing = true }, shape = CircleShape) {
                        Text(stringResource(R.string.playlist_folder_manage))
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
                ) {
                    itemsIndexed(members, key = { _, member -> member.key }) { index, member ->
                        val canUp = index > 0
                        val canDown = index < members.lastIndex
                        val shape = RoundedCornerShape(16.dp)
                        val rowModifier = Modifier.fillMaxWidth()
                            .clip(shape)
                            .background(Neutral.surfaceLow)
                            .border(1.dp, Neutral.borderSubtle, shape)
                            .semantics {
                                customActions = listOfNotNull(
                                    if (canUp) CustomAccessibilityAction(moveUpLabel) {
                                        model.movePlaylistInFolderByOffset(folder.id, member.key, -1); true
                                    } else null,
                                    if (canDown) CustomAccessibilityAction(moveDownLabel) {
                                        model.movePlaylistInFolderByOffset(folder.id, member.key, 1); true
                                    } else null
                                )
                            }
                        when (member) {
                            is FolderMember.Local -> {
                                val entries by remember(member.playlist.id) { model.playlistEntries(member.playlist.id) }
                                    .collectAsStateWithLifecycle(initialValue = emptyList())
                                val firstTrack = remember(entries) { entries.firstOrNull()?.let { libraryTrack(it.snapshot) } }
                                Row(
                                    rowModifier.clickable { onOpenPlaylist(member) }.padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    if (firstTrack != null) {
                                        PlaybackArtwork(firstTrack.artwork, Modifier.size(44.dp), 10.dp, Neutral, firstTrack.record.artworkUrl)
                                    } else {
                                        Box(
                                            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Neutral.surfaceMid),
                                            contentAlignment = Alignment.Center
                                        ) { Icon(Icons.Default.LibraryMusic, null, Modifier.size(18.dp), NeutralMuted) }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(member.playlist.name, color = Neutral.ink, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(stringResource(R.string.sync_playlist_local), color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
                                    }
                                    MoveButtons(
                                        canUp = canUp,
                                        canDown = canDown,
                                        onUp = {
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            model.movePlaylistInFolderByOffset(folder.id, member.key, -1)
                                        },
                                        onDown = {
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            model.movePlaylistInFolderByOffset(folder.id, member.key, 1)
                                        }
                                    )
                                }
                            }
                            is FolderMember.Remote -> {
                                Row(
                                    rowModifier.clickable { onOpenPlaylist(member) }.padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    PlaybackArtwork(member.record.art, Modifier.size(44.dp), 10.dp, Neutral, member.record.artworkUrl)
                                    Column(Modifier.weight(1f)) {
                                        Text(member.record.name, color = Neutral.ink, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(stringResource(R.string.playlists), color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
                                    }
                                    MoveButtons(
                                        canUp = canUp,
                                        canDown = canDown,
                                        onUp = {
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            model.movePlaylistInFolderByOffset(folder.id, member.key, -1)
                                        },
                                        onDown = {
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            model.movePlaylistInFolderByOffset(folder.id, member.key, 1)
                                        }
                                    )
                                }
                            }
                            is FolderMember.Missing -> {
                                Row(
                                    rowModifier.padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
                                ) {
                                    Box(
                                        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Neutral.surfaceMid),
                                        contentAlignment = Alignment.Center
                                    ) { Icon(Icons.Default.CloudOff, null, Modifier.size(18.dp), NeutralMuted) }
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.playlist_folder_missing_title), color = Neutral.inkSecondary, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                        Text(stringResource(R.string.playlist_folder_missing_body), color = NeutralMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                    }
                                    IconButton(onClick = { scope.launch { model.removePlaylistFromFolder(folder.id, member.key) } }) {
                                        Icon(Icons.Default.DeleteOutline, null, tint = NeutralMuted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (renaming) {
        FolderNameDialog(
            initialName = folder.name,
            creating = false,
            onDismiss = { renaming = false },
            onSave = {
                model.renamePlaylistFolder(folder.id, it)
                renaming = false
            }
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Neutral.container,
            titleContentColor = Neutral.ink,
            textContentColor = Neutral.inkSecondary,
            title = { Text(stringResource(R.string.playlist_folder_delete_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.playlist_folder_delete_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        model.deletePlaylistFolder(folder.id)
                        onDismiss()
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text(stringResource(R.string.playlist_folder_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel), color = NeutralMuted)
                }
            }
        )
    }
}

@Composable
private fun MoveButtons(canUp: Boolean, canDown: Boolean, onUp: () -> Unit, onDown: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onUp, enabled = canUp, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Default.ArrowUpward,
                stringResource(R.string.playlist_folder_move_up),
                Modifier.size(16.dp),
                tint = if (canUp) Neutral.ink else NeutralMuted.copy(alpha = .35f)
            )
        }
        IconButton(onClick = onDown, enabled = canDown, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Default.ArrowDownward,
                stringResource(R.string.playlist_folder_move_down),
                Modifier.size(16.dp),
                tint = if (canDown) Neutral.ink else NeutralMuted.copy(alpha = .35f)
            )
        }
    }
}

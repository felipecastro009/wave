package com.wave.music

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowCircleUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The status line the About row shows for the updater. The row itself only navigates, so this is
 * the one place that answers "what is going on with updates" without opening the page.
 */
@Composable
internal fun updateStatusLine(
    checking: Boolean,
    available: UpdateCheckResult.UpdateAvailable?,
    state: UpdateUiState,
    lastCheckedLabel: String?
): String = when {
    checking -> stringResource(R.string.settings_updates_checking)
    available != null -> stringResource(R.string.updater_available_pill, available.tag)
    state is UpdateUiState.UpToDate -> stringResource(R.string.settings_updates_latest)
    state is UpdateUiState.Error -> stringResource(R.string.settings_updates_error)
    lastCheckedLabel != null -> stringResource(R.string.updater_last_checked, lastCheckedLabel)
    else -> stringResource(
        if (UpdateController.followsPrereleases()) R.string.updater_channel_beta
        else R.string.updater_channel_stable
    )
}

@Composable
internal fun UpdaterStatusPill(
    label: String,
    icon: ImageVector,
    bg: Color,
    fg: Color
) {
    Row(
        Modifier.clip(RoundedCornerShape(RadiusTokens.pill))
            .background(bg)
            .padding(horizontal = SpacingTokens.x10, vertical = SpacingTokens.x4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = fg)
        Text(
            label,
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Root-level host mounted once inside MainActivity so the sheet stays decoupled from routes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InAppUpdateSheetHost(context: Context) {
    val visible by UpdateController.sheetVisible.collectAsStateWithLifecycle()
    val state by UpdateController.state.collectAsStateWithLifecycle()
    if (!visible) return

    val canDismiss = state !is UpdateUiState.Verifying
    // A sheet that settles at half height cuts its own last row: the primary action and the two
    // secondary ones sat below the fold, with nothing on screen saying there was more to scroll.
    // The content decides the height, and the column inside scrolls on the screens where it is
    // taller than the window.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) UpdateController.dismissSheet() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        containerColor = Neutral.container,
        contentColor = Neutral.ink
    ) {
        InAppUpdateSheetContent(
            state = state,
            context = context,
            onDismiss = { UpdateController.dismissSheet() }
        )
    }
}

@Composable
private fun InAppUpdateSheetContent(
    state: UpdateUiState,
    context: Context,
    onDismiss: () -> Unit
) {
    // The ceiling is the window: `verticalScroll` only bounds itself when something above it does,
    // so a screen with large text would otherwise push the actions past the bottom edge. Eight
    // percent of the window is left above the sheet, which keeps the drag handle reachable.
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * 0.92f }
    val stacked = LocalDensity.current.fontScale >= 1.3f
    Column(
        Modifier.fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = SpacingTokens.x20)
            .padding(bottom = if (stacked) SpacingTokens.x12 else SpacingTokens.x24),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
    ) {
        UpdateStateBody(state = state, context = context, onDismiss = onDismiss)
    }
}

/**
 * The whole update flow for one state, without a scroll container of its own: the sheet wraps it
 * in a scrolling column, and the Updates page places it inside a lazy list. The page is why this
 * is separated — a `verticalScroll` nested in a `LazyColumn` is not allowed.
 */
@Composable
internal fun UpdateStateBody(
    state: UpdateUiState,
    context: Context,
    onDismiss: () -> Unit
) {
    val stacked = LocalDensity.current.fontScale >= 1.3f
    when (state) {
        is UpdateUiState.Available -> AvailableContent(
            release = state.release,
            stacked = stacked,
            onUpdate = { UpdateController.startUpdateFlow(context, state.release) },
            onViewGitHub = { UpdateController.openGitHub(context, state.release.url) },
            onLater = { UpdateController.dismissBadge(context) }
        )
        is UpdateUiState.NeedsInstallPermission -> PermissionContent(
            release = state.release,
            stacked = stacked,
            onContinue = { UpdateController.openInstallPermissionSettings(context) },
            onGitHub = { UpdateController.openGitHub(context, state.release.url) },
            onNotNow = onDismiss
        )
        is UpdateUiState.Downloading -> DownloadingContent(
            release = state.release,
            bytesDownloaded = state.bytesDownloaded,
            totalBytes = state.totalBytes,
            isMetered = state.isMetered,
            onCancel = { UpdateController.cancelDownload(context) }
        )
        is UpdateUiState.Verifying -> VerifyingContent(
            release = state.release,
            sha256Prefix = state.sha256Prefix,
            onCancel = { UpdateController.cancelDownload(context) }
        )
        is UpdateUiState.ReadyToInstall -> ReadyContent(
            state = state,
            stacked = stacked,
            onInstall = { UpdateController.installNow(context, state.apkFile) },
            onLater = onDismiss,
            onDiscard = { UpdateController.discardPending(context) }
        )
        is UpdateUiState.Error -> ErrorContent(
            state = state,
            stacked = stacked,
            onRetry = {
                val release = state.release
                if (release != null) UpdateController.startUpdateFlow(context, release)
                else UpdateController.checkNow(context, openSheetOnAvailable = true)
            },
            onGitHub = {
                val url = state.release?.url ?: "https://github.com/felipecastro009/wave/releases"
                UpdateController.openGitHub(context, url)
            },
            onClose = onDismiss
        )
        else -> {
            Spacer(Modifier.height(SpacingTokens.x16))
        }
    }
}

@Composable
private fun SheetHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconBg: Color = Neutral.accentSoft,
    iconTint: Color = Neutral.accent
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
    ) {
        Box(
            Modifier.size(SpacingTokens.x48)
                .clip(RoundedCornerShape(14.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                modifier = Modifier.semantics { heading() },
                color = Neutral.ink,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                subtitle,
                // "Wave v1.0.0-beta.13 · 9,6 MB" is Latin text with a number; read as a
                // right-to-left paragraph the size unit jumps to the far side of the number. Each
                // paragraph follows its own first strong character instead.
                //
                // That fixes the order but pins the paragraph to left-to-right, and `Start` and
                // `End` both resolve against the paragraph, not the layout — so neither value alone
                // stays under the title: `Start` left the wrapped line adrift in Arabic, `End`
                // pulled it away from the title in English. The edge that is wanted is the title's,
                // and that one follows the layout.
                textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
                    TextAlign.End
                } else {
                    TextAlign.Start
                },
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = "tnum",
                    textDirection = TextDirection.Content
                )
            )
        }
    }
}

@Composable
private fun SemanticBanner(
    icon: ImageVector,
    text: String,
    bg: Color,
    fg: Color,
    live: Boolean = false
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
            .padding(horizontal = SpacingTokens.x12, vertical = SpacingTokens.x10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(
            text,
            color = fg,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SecondaryActionsRow(
    stacked: Boolean,
    firstLabel: String?,
    onFirst: () -> Unit,
    secondLabel: String,
    onSecond: () -> Unit,
    secondColor: Color = NeutralMuted
) {
    if (stacked) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
            if (firstLabel != null) {
                TextButton(
                    onClick = onFirst,
                    modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48)
                ) { Text(firstLabel, color = Neutral.accent, fontWeight = FontWeight.SemiBold) }
            }
            TextButton(
                onClick = onSecond,
                modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48)
            ) { Text(secondLabel, color = secondColor, fontWeight = FontWeight.Medium) }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
            if (firstLabel != null) {
                TextButton(
                    onClick = onFirst,
                    modifier = Modifier.weight(1f).heightIn(min = SpacingTokens.x48)
                ) { Text(firstLabel, color = Neutral.accent, fontWeight = FontWeight.SemiBold) }
            }
            TextButton(
                onClick = onSecond,
                modifier = Modifier.weight(1f).heightIn(min = SpacingTokens.x48)
            ) { Text(secondLabel, color = secondColor, fontWeight = FontWeight.Medium) }
        }
    }
}

@Composable
private fun releaseNotesText(lines: List<ReleaseNotes.Line>): AnnotatedString =
    remember(lines) {
        buildAnnotatedString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                if (line.bullet) append("•  ")
                for (segment in line.segments) {
                    if (segment.bold || line.heading) {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(segment.text) }
                    } else {
                        append(segment.text)
                    }
                }
            }
        }
    }

@Composable
private fun AvailableContent(
    release: UpdateCheckResult.UpdateAvailable,
    stacked: Boolean,
    onUpdate: () -> Unit,
    onViewGitHub: () -> Unit,
    onLater: () -> Unit
) {
    val sizeText = release.asset?.let { " · ${UpdateController.formatMegabytes(it.sizeBytes)}" }.orEmpty()
    SheetHeader(
        icon = StrokeIcons.Download,
        title = stringResource(R.string.updater_sheet_available_title),
        subtitle = "Wave ${release.tag}$sizeText"
    )
    Text(
        stringResource(R.string.updater_sheet_available_subtitle),
        color = Neutral.inkSecondary,
        style = MaterialTheme.typography.bodyMedium
    )
    val whatsNewLabel = stringResource(R.string.updater_whats_new)
    val notes = remember(release.notes, whatsNewLabel) {
        ReleaseNotes.parse(release.notes, dropHeadings = setOf(whatsNewLabel))
    }
    if (notes.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Neutral.surfaceMid)
                .border(1.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(14.dp))
                .padding(SpacingTokens.x14),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
        ) {
            Text(
                whatsNewLabel.uppercase(),
                color = Neutral.accent,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
            val scroll = rememberScrollState()
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (stacked) 120.dp else 176.dp)
            ) {
                Text(
                    releaseNotesText(notes),
                    // Bounded and scrollable instead of cut at six lines: the notes are the reason
                    // the sheet exists, and an ellipsis in the middle of a sentence hides the one
                    // thing the user opened it to read. The box gives up height when the text is
                    // already large, so the buttons keep their place on the screen.
                    //
                    // `Content` reads each paragraph in its own direction: the notes come from the
                    // release page, often in English, and with the layout's right-to-left base they
                    // were laid out backwards — a full stop at the start of the line, the bullet at
                    // the end of it. Localized labels around the block keep the layout direction.
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .verticalScroll(scroll),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content)
                )
                // A soft edge where the text keeps going, so a scroll area does not look like a
                // sentence cut in half.
                if (scroll.canScrollForward) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(if (stacked) 28.dp else 24.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Neutral.surfaceMid.copy(alpha = 0f), Neutral.surfaceMid)
                                )
                            )
                    )
                }
            }
        }
    }
    SemanticBanner(
        icon = Icons.Default.VerifiedUser,
        text = stringResource(R.string.updater_security_verified_after),
        bg = stateSuccessSoft,
        fg = stateSuccess
    )
    // A build without in-app installation sends the primary button to GitHub, so repeating the
    // same label underneath would offer the same destination twice. Only the dismissal remains.
    val installsInApp = BuildConfig.IN_APP_UPDATER_ENABLED && release.asset != null
    val primaryLabel = if (installsInApp) {
        stringResource(R.string.updater_action_update_now)
    } else {
        stringResource(R.string.updater_action_view_github)
    }
    Button(
        onClick = onUpdate,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill),
        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
    ) {
        Icon(
            if (installsInApp) StrokeIcons.Download else Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.size(SpacingTokens.x8))
        Text(primaryLabel, fontWeight = FontWeight.Bold)
    }
    SecondaryActionsRow(
        stacked = stacked,
        firstLabel = stringResource(R.string.updater_action_view_github).takeIf { installsInApp },
        onFirst = onViewGitHub,
        secondLabel = stringResource(R.string.updater_action_later),
        onSecond = onLater
    )
}

@Composable
private fun PermissionContent(
    release: UpdateCheckResult.UpdateAvailable,
    stacked: Boolean,
    onContinue: () -> Unit,
    onGitHub: () -> Unit,
    onNotNow: () -> Unit
) {
    SheetHeader(
        icon = Icons.Default.Security,
        title = stringResource(R.string.updater_perm_title),
        subtitle = "Wave ${release.tag}"
    )
    Text(
        stringResource(R.string.updater_perm_body),
        color = Neutral.inkSecondary,
        style = MaterialTheme.typography.bodyMedium
    )
    SemanticBanner(
        icon = Icons.Default.Lock,
        text = stringResource(R.string.updater_perm_security_note),
        bg = Neutral.surfaceMid,
        fg = Neutral.ink
    )
    Button(
        onClick = onContinue,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill),
        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
    ) {
        Text(stringResource(R.string.updater_perm_continue), fontWeight = FontWeight.Bold)
    }
    SecondaryActionsRow(
        stacked = stacked,
        firstLabel = stringResource(R.string.updater_action_view_github),
        onFirst = onGitHub,
        secondLabel = stringResource(R.string.updater_perm_not_now),
        onSecond = onNotNow
    )
}

@Composable
private fun DownloadingContent(
    release: UpdateCheckResult.UpdateAvailable,
    bytesDownloaded: Long,
    totalBytes: Long,
    isMetered: Boolean,
    onCancel: () -> Unit
) {
    val fraction = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val percent = (fraction * 100f).toInt()
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
    ) {
        Box(
            Modifier.size(SpacingTokens.x48)
                .clip(RoundedCornerShape(14.dp))
                .background(Neutral.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(StrokeIcons.Download, null, tint = Neutral.accent, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.updater_downloading_title),
                modifier = Modifier.semantics { heading() },
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "${release.tag} · ${UpdateController.formatMegabytes(bytesDownloaded)} / ${UpdateController.formatMegabytes(totalBytes)}",
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
            )
        }
        Text(
            "$percent%",
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = Neutral.accent,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold
        )
    }
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
        color = Neutral.accent,
        trackColor = Neutral.surfaceMid
    )
    if (isMetered) {
        SemanticBanner(
            icon = Icons.Default.Warning,
            text = stringResource(R.string.updater_metered_warning),
            bg = stateWarningSoft,
            fg = stateWarning
        )
    }
    Text(
        stringResource(R.string.updater_playback_continues),
        color = NeutralMuted,
        style = MaterialTheme.typography.bodySmall
    )
    OutlinedButton(
        onClick = onCancel,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill)
    ) {
        Text(stringResource(R.string.updater_action_cancel_download), color = Neutral.ink)
    }
}

@Composable
private fun VerifyingContent(
    release: UpdateCheckResult.UpdateAvailable,
    sha256Prefix: String?,
    onCancel: () -> Unit
) {
    SheetHeader(
        icon = Icons.Default.VerifiedUser,
        title = stringResource(R.string.updater_verifying_title),
        subtitle = "Wave ${release.tag}"
    )
    LinearProgressIndicator(
        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
        color = Neutral.accent,
        trackColor = Neutral.surfaceMid
    )
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Neutral.surfaceMid)
            .border(1.dp, Neutral.ink.copy(alpha = .08f), RoundedCornerShape(16.dp))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(SpacingTokens.x14),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
    ) {
        VerifyChecklistRow(Icons.Default.CheckCircle, stateSuccess, stringResource(R.string.updater_verify_hash), sha256Prefix)
        HorizontalDivider(color = Neutral.ink.copy(alpha = .08f))
        VerifyChecklistRow(Icons.Default.Security, Neutral.accent, stringResource(R.string.updater_verify_signature), null)
        HorizontalDivider(color = Neutral.ink.copy(alpha = .08f))
        VerifyChecklistRow(Icons.Default.AutoAwesome, NeutralMuted, stringResource(R.string.updater_verify_compat), null)
    }
    SemanticBanner(
        icon = Icons.Default.Info,
        text = stringResource(R.string.updater_verify_note),
        bg = Neutral.accentSoft,
        fg = Neutral.ink
    )
    OutlinedButton(
        onClick = onCancel,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill)
    ) {
        Text(stringResource(R.string.updater_action_cancel_download), color = Neutral.ink)
    }
}

@Composable
private fun VerifyChecklistRow(
    icon: ImageVector,
    tint: Color,
    label: String,
    monoDetail: String?
) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = Neutral.ink, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!monoDetail.isNullOrBlank()) {
                Text(
                    monoDetail,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .background(stateSuccessSoft)
                        .padding(horizontal = SpacingTokens.x8, vertical = 2.dp),
                    color = stateSuccess,
                    fontFamily = WaveMono,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@Composable
private fun ReadyContent(
    state: UpdateUiState.ReadyToInstall,
    stacked: Boolean,
    onInstall: () -> Unit,
    onLater: () -> Unit,
    onDiscard: () -> Unit
) {
    SheetHeader(
        icon = Icons.Default.CheckCircle,
        title = stringResource(R.string.updater_ready_title),
        subtitle = stringResource(R.string.updater_ready_body, state.versionName),
        iconBg = stateSuccessSoft,
        iconTint = stateSuccess
    )
    SemanticBanner(
        icon = Icons.Default.VerifiedUser,
        text = stringResource(R.string.updater_ready_security),
        bg = stateSuccessSoft,
        fg = stateSuccess,
        live = true
    )
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Neutral.surfaceMid)
            .padding(SpacingTokens.x14),
        verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
    ) {
        MetaLine(stringResource(R.string.updater_meta_version), "${state.versionName} (${state.versionCode})", mono = false)
        MetaLine(
            stringResource(R.string.updater_meta_size),
            UpdateController.formatMegabytes(state.apkFile.length()),
            mono = false
        )
        MetaLine("SHA-256", UpdateController.formatShortHash(state.sha256).orEmpty(), mono = true)
    }
    SemanticBanner(
        icon = Icons.Default.MusicNote,
        text = stringResource(R.string.updater_ready_playback_note),
        bg = Neutral.accentSoft,
        fg = Neutral.ink
    )
    Button(
        onClick = onInstall,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill),
        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
    ) {
        Icon(StrokeIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(SpacingTokens.x8))
        Text(stringResource(R.string.updater_action_install_now), fontWeight = FontWeight.Bold)
    }
    SecondaryActionsRow(
        stacked = stacked,
        firstLabel = stringResource(R.string.updater_action_install_later),
        onFirst = onLater,
        secondLabel = stringResource(R.string.updater_action_discard),
        onSecond = onDiscard
    )
}

@Composable
private fun MetaLine(label: String, value: String, mono: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
        Text(
            value,
            color = Neutral.ink,
            fontFamily = if (mono) WaveMono else MaterialTheme.typography.bodySmall.fontFamily,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ErrorContent(
    state: UpdateUiState.Error,
    stacked: Boolean,
    onRetry: () -> Unit,
    onGitHub: () -> Unit,
    onClose: () -> Unit
) {
    val (icon, titleRes, bodyRes, isWarn) = when (state.kind) {
        UpdateUiErrorKind.OFFLINE -> Quad(Icons.Default.WifiOff, R.string.updater_error_offline_title, R.string.updater_error_offline_body, true)
        UpdateUiErrorKind.METERED_BLOCKED -> Quad(Icons.Default.WifiOff, R.string.updater_error_metered_title, R.string.updater_error_metered_body, true)
        UpdateUiErrorKind.HASH_MISMATCH -> Quad(Icons.Default.Security, R.string.updater_error_hash_title, R.string.updater_error_hash_body, false)
        UpdateUiErrorKind.SIGNATURE_MISMATCH -> Quad(Icons.Default.Key, R.string.updater_error_signature_title, R.string.updater_error_signature_body, false)
        else -> Quad(Icons.Default.Warning, R.string.updater_error_generic_title, R.string.updater_error_generic_body, false)
    }
    val bg = if (isWarn) stateWarningSoft else stateErrorSoft
    val fg = if (isWarn) stateWarning else stateError
    SheetHeader(
        icon = icon,
        title = stringResource(titleRes),
        subtitle = state.release?.tag?.let { "Wave $it" } ?: "Wave ${BuildConfig.VERSION_NAME}",
        iconBg = bg,
        iconTint = fg
    )
    SemanticBanner(
        icon = icon,
        text = stringResource(bodyRes),
        bg = bg,
        fg = fg,
        live = true
    )
    Button(
        onClick = onGitHub,
        modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48),
        shape = RoundedCornerShape(RadiusTokens.pill),
        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
    ) {
        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(SpacingTokens.x8))
        Text(stringResource(R.string.updater_action_open_release), fontWeight = FontWeight.Bold)
    }
    SecondaryActionsRow(
        stacked = stacked,
        firstLabel = stringResource(R.string.updater_action_retry),
        onFirst = onRetry,
        secondLabel = stringResource(R.string.updater_action_later),
        onSecond = onClose
    )
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/** Subtle 8dp dot overlay on the existing Home Settings gear/avatar button. */
@Composable
internal fun UpdateHeaderBadgeDot(modifier: Modifier = Modifier) {
    val release by UpdateController.availableRelease.collectAsStateWithLifecycle()
    val prefs by UpdateController.prefs.collectAsStateWithLifecycle()
    if (!UpdateController.shouldShowHomeBadge(release, prefs.dismissedTag)) return
    Box(
        modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(Neutral.accent)
            .border(1.5.dp, Neutral.surface, CircleShape)
    )
}

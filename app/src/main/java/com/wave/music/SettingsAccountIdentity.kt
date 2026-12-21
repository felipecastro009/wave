package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Fit the actual account and localized action, not a nominal phone-width breakpoint. */
@Composable
internal fun SettingsAccountIdentity(
    signedIn: Boolean, avatarUrl: String?, title: String, subtitle: String,
    signIn: () -> Unit, signOut: () -> Unit
) {
    var confirming by remember(signedIn, title, subtitle) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val action = stringResource(if (signedIn) R.string.ytm_sign_out else R.string.ytm_sign_in)
    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    val subtitleStyle = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val actionClick: () -> Unit = {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        if (signedIn) confirming = true else signIn()
    }
    SubcomposeLayout(Modifier.fillMaxWidth().padding(16.dp)) { constraints ->
        val width = constraints.maxWidth
        val button = subcompose("action") {
            if (signedIn) TextButton(onClick = actionClick, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Neutral.ink)) { Text(action) }
            else FilledTonalButton(onClick = actionClick, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Neutral.accent, contentColor = Neutral.onAccent)) { Text(action) }
        }.single().measure(Constraints(maxWidth = width))
        val textWidth = maxOf(
            measurer.measure(AnnotatedString(title), titleStyle, softWrap = false, maxLines = 1).size.width,
            measurer.measure(AnnotatedString(subtitle), subtitleStyle, softWrap = false, maxLines = 1).size.width)
        val gap = 12.dp.roundToPx()
        val sideBySide = 44.dp.roundToPx() + gap + textWidth + gap + button.width <= width
        val identityWidth = if (sideBySide) width - button.width - gap else width
        val identity = subcompose("identity") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape)
                    .background(if (signedIn) Neutral.selected else Neutral.surface), contentAlignment = Alignment.Center) {
                    if (avatarUrl != null) PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 22.dp,
                        FloatingTokens.missingArtwork, avatarUrl)
                    else Icon(Icons.Default.AccountCircle, null, Modifier.size(26.dp),
                        if (signedIn) Neutral.accent else NeutralMuted)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, color = Neutral.ink, style = titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = NeutralMuted, style = subtitleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }.single().measure(Constraints.fixedWidth(identityWidth))
        val rowGap = 4.dp.roundToPx()
        val height = if (sideBySide) maxOf(identity.height, button.height) else identity.height + rowGap + button.height
        layout(width, height) {
            identity.placeRelative(0, if (sideBySide) (height - identity.height) / 2 else 0)
            button.placeRelative(if (sideBySide || signedIn) width - button.width else 0,
                if (sideBySide) (height - button.height) / 2 else identity.height + rowGap)
        }
    }
    if (confirming && signedIn) {
        // Capture these in the screen's resources. The separate dialog window can otherwise
        // resolve the system locale rather than the app locale on older Android versions.
        val titleText = stringResource(R.string.account_logout_title)
        val bodyText = stringResource(R.string.account_logout_body)
        val cancelText = stringResource(R.string.cancel)
        AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(titleText) },
        text = { Text(bodyText) },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(cancelText) } },
        confirmButton = {
            TextButton(onClick = {
                if (confirming) { confirming = false; signOut() }
            }) { Text(action) }
        }
        )
    }
}

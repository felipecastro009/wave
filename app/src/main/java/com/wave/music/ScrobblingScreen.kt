package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Optional external scrobbling configuration. Secrets are persisted only through [ScrobbleSecretsStore]. */
@Composable
internal fun ScrobblingScreen(model: MusicModel, back: () -> Unit) {
    val listenBrainzConfigured by model.listenBrainzConfigured.collectAsStateWithLifecycle()
    val lastFmConfigured by model.lastFmConfigured.collectAsStateWithLifecycle()
    val listenBrainzEnabled by model.listenBrainzEnabled.collectAsStateWithLifecycle()
    val lastFmEnabled by model.lastFmEnabled.collectAsStateWithLifecycle()

    var listenBrainzToken by remember { mutableStateOf("") }
    var lastFmApiKey by remember { mutableStateOf("") }
    var lastFmSharedSecret by remember { mutableStateOf("") }
    var lastFmSessionKey by remember { mutableStateOf("") }
    var listenBrainzSaved by remember { mutableStateOf<Boolean?>(null) }
    var lastFmSaved by remember { mutableStateOf<Boolean?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Neutral.surface,
        unfocusedContainerColor = Neutral.surface,
        focusedBorderColor = Neutral.accent.copy(alpha = .6f),
        unfocusedBorderColor = Neutral.ink.copy(alpha = .10f),
        focusedTextColor = Neutral.ink,
        unfocusedTextColor = Neutral.ink
    )
    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = Neutral.onAccent,
        checkedTrackColor = Neutral.accent,
        uncheckedThumbColor = Neutral.ink.copy(alpha = .58f),
        uncheckedTrackColor = Neutral.surface,
        uncheckedBorderColor = Neutral.ink.copy(alpha = .18f)
    )

    Column(
        Modifier.fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.settings_scrobbling), Neutral, back)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item {
                SettingsSection(stringResource(R.string.scrobbling_listenbrainz_title), index = "01") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.scrobbling_listenbrainz_send),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(
                                        if (listenBrainzConfigured) R.string.scrobbling_configured
                                        else R.string.scrobbling_not_configured
                                    ),
                                    color = if (listenBrainzConfigured) Neutral.accent else NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = listenBrainzConfigured && listenBrainzEnabled,
                                onCheckedChange = model::setListenBrainzEnabled,
                                enabled = listenBrainzConfigured,
                                colors = switchColors
                            )
                        }
                        Text(
                            stringResource(R.string.scrobbling_listenbrainz_help),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = listenBrainzToken,
                            onValueChange = { listenBrainzToken = it; listenBrainzSaved = null },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(stringResource(R.string.scrobbling_listenbrainz_token)) },
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Password
                            ),
                            visualTransformation = PasswordVisualTransformation(),
                            shape = RoundedCornerShape(16.dp),
                            colors = fieldColors
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    listenBrainzSaved = model.saveListenBrainzToken(listenBrainzToken)
                                    if (listenBrainzSaved == true) listenBrainzToken = ""
                                },
                                enabled = listenBrainzToken.trim().length >= 8
                            ) {
                                Text(stringResource(R.string.scrobbling_save))
                            }
                            if (listenBrainzConfigured) {
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = {
                                    model.clearListenBrainzToken()
                                    listenBrainzSaved = null
                                }) {
                                    Text(stringResource(R.string.scrobbling_clear), color = NeutralMuted)
                                }
                            }
                        }
                        listenBrainzSaved?.let { saved ->
                            Text(
                                stringResource(if (saved) R.string.scrobbling_saved else R.string.scrobbling_save_failed),
                                color = if (saved) Neutral.accent else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item {
                SettingsSection(stringResource(R.string.scrobbling_lastfm_title), index = "02") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.scrobbling_lastfm_send),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(
                                        if (lastFmConfigured) R.string.scrobbling_configured
                                        else R.string.scrobbling_not_configured
                                    ),
                                    color = if (lastFmConfigured) Neutral.accent else NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = lastFmConfigured && lastFmEnabled,
                                onCheckedChange = model::setLastFmEnabled,
                                enabled = lastFmConfigured,
                                colors = switchColors
                            )
                        }
                        Text(
                            stringResource(R.string.scrobbling_lastfm_help),
                            color = NeutralMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                        ScrobbleField(
                            value = lastFmApiKey,
                            onValueChange = { lastFmApiKey = it; lastFmSaved = null },
                            label = stringResource(R.string.scrobbling_lastfm_api_key),
                            colors = fieldColors
                        )
                        ScrobbleField(
                            value = lastFmSharedSecret,
                            onValueChange = { lastFmSharedSecret = it; lastFmSaved = null },
                            label = stringResource(R.string.scrobbling_lastfm_shared_secret),
                            colors = fieldColors
                        )
                        ScrobbleField(
                            value = lastFmSessionKey,
                            onValueChange = { lastFmSessionKey = it; lastFmSaved = null },
                            label = stringResource(R.string.scrobbling_lastfm_session_key),
                            colors = fieldColors
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    lastFmSaved = model.saveLastFmCredentials(
                                        lastFmApiKey,
                                        lastFmSharedSecret,
                                        lastFmSessionKey
                                    )
                                    if (lastFmSaved == true) {
                                        lastFmApiKey = ""
                                        lastFmSharedSecret = ""
                                        lastFmSessionKey = ""
                                    }
                                },
                                enabled = lastFmApiKey.trim().isNotEmpty() &&
                                    lastFmSharedSecret.trim().isNotEmpty() &&
                                    lastFmSessionKey.trim().isNotEmpty()
                            ) {
                                Text(stringResource(R.string.scrobbling_save))
                            }
                            if (lastFmConfigured) {
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = {
                                    model.clearLastFmCredentials()
                                    lastFmSaved = null
                                }) {
                                    Text(stringResource(R.string.scrobbling_clear), color = NeutralMuted)
                                }
                            }
                        }
                        lastFmSaved?.let { saved ->
                            Text(
                                stringResource(if (saved) R.string.scrobbling_saved else R.string.scrobbling_save_failed),
                                color = if (saved) Neutral.accent else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    stringResource(R.string.scrobbling_privacy_note),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            }
        }
    }
}

@Composable
private fun ScrobbleField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    colors: androidx.compose.material3.TextFieldColors
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        shape = RoundedCornerShape(16.dp),
        colors = colors
    )
}

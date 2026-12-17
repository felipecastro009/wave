package com.wave.music

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
internal fun MuzoDataScreen(model: MusicModel, back: () -> Unit) {
    val state by model.muzoData.state.collectAsStateWithLifecycle()
    val audioSettings by model.audioSourceSettings.settings.collectAsStateWithLifecycle()
    val sourceEnabled = AudioSourceId.MuzoData in audioSettings.enabled
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val currentKey = model.muzoData.currentKeyForDisplay().orEmpty()
    var editing by remember(state.configured) { mutableStateOf(!state.configured) }
    var input by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    var messageRes by remember { mutableStateOf<Int?>(null) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Neutral.surface,
        unfocusedContainerColor = Neutral.surface,
        focusedBorderColor = Neutral.accent.copy(alpha = .6f),
        unfocusedBorderColor = Neutral.ink.copy(alpha = .10f),
        focusedTextColor = Neutral.ink,
        unfocusedTextColor = Neutral.ink
    )
    val shownValue = if (editing) input else currentKey
    val visual = if (revealed) VisualTransformation.None else PasswordVisualTransformation()

    fun errorRes(reason: MuzoFailureReason): Int = when (reason) {
        MuzoFailureReason.InvalidInput -> R.string.muzo_validation_error
        MuzoFailureReason.InvalidKey -> R.string.muzo_invalid_key
        MuzoFailureReason.PlanRequired -> R.string.muzo_plan_error
        MuzoFailureReason.QuotaExhausted, MuzoFailureReason.RateLimited -> R.string.muzo_quota_error
        MuzoFailureReason.ConsentRequired -> R.string.muzo_credit_consent_required
        MuzoFailureReason.Unavailable -> R.string.muzo_unavailable
        MuzoFailureReason.Network, MuzoFailureReason.ServiceUnavailable -> R.string.muzo_network_error
        else -> R.string.ai_error_generic
    }

    Column(
        Modifier.fillMaxSize()
            .background(Neutral.surface)
            .statusBarsPadding()
    ) {
        ContentTopBar(stringResource(R.string.muzo_title), Neutral, back)
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item("intro") {
                Column(Modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.muzo_subtitle),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        stringResource(R.string.muzo_cost_note),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            item("account") {
                SettingsSection(stringResource(R.string.muzo_title), index = "01") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            stringResource(
                                when {
                                    state.connected -> R.string.muzo_connected
                                    state.configured -> R.string.muzo_not_configured
                                    else -> R.string.muzo_not_configured
                                }
                            ),
                            color = if (state.connected) Neutral.accent else NeutralMuted,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            MuzoStatusLine(
                                label = stringResource(R.string.muzo_status_key),
                                value = stringResource(if (state.configured) R.string.muzo_state_configured else R.string.muzo_state_not_configured),
                                active = state.configured
                            )
                            MuzoStatusLine(
                                label = stringResource(R.string.muzo_status_connection),
                                value = stringResource(if (state.connected) R.string.muzo_state_validated else R.string.muzo_state_validation_required),
                                active = state.connected
                            )
                            MuzoStatusLine(
                                label = stringResource(R.string.muzo_status_source),
                                value = stringResource(if (sourceEnabled) R.string.muzo_state_enabled else R.string.muzo_state_disabled),
                                active = sourceEnabled
                            )
                            MuzoStatusLine(
                                label = stringResource(R.string.muzo_status_credits),
                                value = stringResource(if (state.creditConsent) R.string.muzo_state_credits_allowed else R.string.muzo_state_credits_blocked),
                                active = state.creditConsent
                            )
                            MuzoStatusLine(
                                label = stringResource(R.string.muzo_status_lossless),
                                value = stringResource(
                                    if (state.connected && state.creditConsent && state.losslessPromotionConsent) {
                                        R.string.muzo_state_credits_allowed
                                    } else {
                                        R.string.muzo_state_credits_blocked
                                    }
                                ),
                                active = state.losslessPromotionConsent
                            )
                        }
                        val usage = state.usage
                        if (state.connected && usage != null) {
                            Text(
                                stringResource(R.string.muzo_credits),
                                color = NeutralMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                stringResource(R.string.muzo_credits_value, usage.remainingToday, usage.dailyLimit),
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        OutlinedTextField(
                            value = shownValue,
                            onValueChange = { if (editing) { input = it; messageRes = null } },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            readOnly = !editing,
                            label = { Text(stringResource(R.string.muzo_api_key)) },
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Password
                            ),
                            visualTransformation = visual,
                            shape = RoundedCornerShape(16.dp),
                            colors = fieldColors
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { revealed = !revealed }) {
                                Text(stringResource(if (revealed) R.string.muzo_hide else R.string.muzo_show))
                            }
                            if (editing) {
                                TextButton(onClick = {
                                    clipboard.getText()?.text?.trim()?.takeIf(String::isNotBlank)?.let {
                                        input = it
                                        revealed = false
                                        messageRes = null
                                    }
                                }) {
                                    Text(stringResource(R.string.muzo_paste))
                                }
                            }
                            TextButton(onClick = {
                                uriHandler.openUri("https://data.kouzu.in/")
                            }) {
                                Text(stringResource(R.string.muzo_get_key))
                            }
                        }
                        messageRes?.let { res ->
                            Text(
                                stringResource(res),
                                color = if (res == R.string.muzo_key_saved) Neutral.accent else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (editing) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        when (val result = model.muzoData.validateAndSave(input)) {
                                            is MuzoResult.Success -> {
                                                messageRes = R.string.muzo_key_saved
                                                input = ""
                                                revealed = false
                                                editing = false
                                            }
                                            is MuzoResult.Failure -> messageRes = errorRes(result.reason)
                                        }
                                        model.onMuzoConnectionChanged()
                                    }
                                },
                                enabled = !state.testing && input.isNotBlank()
                            ) {
                                Text(stringResource(R.string.muzo_validate_save))
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            when (val result = model.muzoData.testConnection()) {
                                                is MuzoResult.Success -> {
                                                    messageRes = null
                                                    revealed = false
                                                }
                                                is MuzoResult.Failure -> messageRes = errorRes(result.reason)
                                            }
                                            model.onMuzoConnectionChanged()
                                        }
                                    },
                                    enabled = !state.testing
                                ) {
                                    Text(stringResource(R.string.muzo_test_connection))
                                }
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = {
                                            input = ""
                                            revealed = false
                                            editing = true
                                            messageRes = null
                                        }
                                    ) {
                                        Text(stringResource(R.string.muzo_change_key))
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                model.muzoData.disconnect()
                                                model.onMuzoConnectionChanged()
                                                revealed = false
                                                editing = true
                                                messageRes = R.string.muzo_key_removed
                                            }
                                        }
                                    ) {
                                        Text(stringResource(R.string.muzo_disconnect))
                                    }
                                }
                            }
                        }
                        SettingsDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.muzo_credit_consent_title),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.muzo_credit_consent_desc),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (!state.connected) {
                                    Text(
                                        stringResource(R.string.muzo_credit_consent_locked),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            Switch(
                                checked = state.creditConsent,
                                onCheckedChange = { granted ->
                                    scope.launch {
                                        val saved = model.setMuzoCreditConsent(granted)
                                        if (!saved) {
                                            messageRes = R.string.muzo_unavailable
                                        } else {
                                            messageRes = null
                                        }
                                    }
                                },
                                enabled = state.connected && !state.testing,
                                colors = settingsSwitchColors()
                            )
                        }
                        SettingsDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.muzo_lossless_consent_title),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.muzo_lossless_consent_desc),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (!state.connected || !state.creditConsent) {
                                    Text(
                                        stringResource(R.string.muzo_lossless_consent_locked),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            Switch(
                                checked = state.losslessPromotionConsent,
                                onCheckedChange = { granted ->
                                    scope.launch {
                                        val saved = model.setMuzoLosslessPromotionConsent(granted)
                                        if (!saved) {
                                            messageRes = R.string.muzo_unavailable
                                        } else {
                                            messageRes = null
                                        }
                                    }
                                },
                                enabled = state.connected && !state.testing && state.creditConsent,
                                colors = settingsSwitchColors()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MuzoStatusLine(label: String, value: String, active: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "$label:",
            modifier = Modifier.weight(0.42f),
            color = NeutralMuted,
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            value,
            modifier = Modifier.weight(0.58f),
            color = if (active) Neutral.accent else NeutralMuted,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End
        )
    }
}

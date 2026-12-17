package com.wave.music

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

internal fun countryFlag(isoCode: String): String {
    if (isoCode.length != 2) return "🌍"
    val first = Character.codePointAt(isoCode.uppercase(), 0) - 0x41 + 0x1F1E6
    val second = Character.codePointAt(isoCode.uppercase(), 1) - 0x41 + 0x1F1E6
    return String(Character.toChars(first)) + String(Character.toChars(second))
}

/** Flag plus localized country name of a catalog region; a blank region reads as [globalLabel]. */
internal fun marketLabel(market: String, displayLocale: Locale, globalLabel: String): String =
    if (market.isBlank()) "${countryFlag("")} $globalLabel"
    else "${countryFlag(market)} ${Locale.Builder().setRegion(market).build().getDisplayCountry(displayLocale)}"

/** Catalog region picker shared by Settings and the welcome flow. Calls [onSelect] and then [onDismiss] on a pick. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RegionPickerSheet(market: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val displayLocale = LocalConfiguration.current.locales[0]
    val globalLabel = stringResource(R.string.home_market_global)
    val allRegions = remember(displayLocale, globalLabel) {
        val sorted = YTM_REGIONS.map { code ->
            val name = Locale.Builder().setRegion(code).build().getDisplayCountry(displayLocale)
            code to name
        }.sortedBy { it.second.lowercase(displayLocale) }
        listOf("" to globalLabel) + sorted
    }
    var regionQuery by remember { mutableStateOf("") }
    val filteredRegions = remember(allRegions, regionQuery) {
        val q = regionQuery.trim().lowercase(displayLocale)
        if (q.isEmpty()) allRegions
        else allRegions.filter { (code, name) ->
            name.lowercase(displayLocale).contains(q) || code.lowercase(displayLocale) == q
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
        containerColor = Neutral.container,
        contentColor = Neutral.ink
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.78f).navigationBarsPadding()
        ) {
            Text(
                stringResource(R.string.home_market_setting),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = regionQuery,
                onValueChange = { regionQuery = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null, tint = NeutralMuted) },
                trailingIcon = if (regionQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { regionQuery = "" }) {
                            Icon(Icons.Default.Close, stringResource(R.string.clear_search), tint = NeutralMuted)
                        }
                    }
                } else null,
                placeholder = { Text(stringResource(R.string.nav_search), color = NeutralMuted) },
                shape = RoundedCornerShape(RadiusTokens.pill),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Neutral.surface,
                    unfocusedContainerColor = Neutral.surface,
                    focusedTextColor = Neutral.ink,
                    unfocusedTextColor = Neutral.ink,
                    focusedBorderColor = Neutral.accent,
                    unfocusedBorderColor = Neutral.ink.copy(alpha = .12f)
                )
            )
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(filteredRegions.size, key = { idx -> "reg-${filteredRegions[idx].first}" }) { idx ->
                    val (code, name) = filteredRegions[idx]
                    val isSelected = code == market
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(isSelected, role = Role.RadioButton) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(code)
                                onDismiss()
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(countryFlag(code), style = MaterialTheme.typography.titleMedium)
                        Text(
                            name,
                            Modifier.weight(1f),
                            color = if (isSelected) Neutral.accent else Neutral.ink,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isSelected) Icon(Icons.Default.Check, null, Modifier.size(20.dp), Neutral.accent)
                    }
                }
            }
        }
    }
}

package com.wave.music

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal object AppLanguages {
    internal val languages = linkedMapOf(
        "en" to "English",
        "pt-BR" to "Português (Brasil)",
        "pt-PT" to "Português (Portugal)",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
        "it" to "Italiano",
        "ar" to "العربية",
        "bn" to "বাংলা",
        "cs" to "Čeština",
        "el" to "Ελληνικά",
        "fa" to "فارسی",
        "fil" to "Filipino",
        "he" to "עברית",
        "hi" to "हिन्दी",
        "hu" to "Magyar",
        "id" to "Bahasa Indonesia",
        "ja" to "日本語",
        "ko" to "한국어",
        "ms" to "Bahasa Melayu",
        "nl" to "Nederlands",
        "pl" to "Polski",
        "ro" to "Română",
        "ru" to "Русский",
        "sv" to "Svenska",
        "th" to "ไทย",
        "tr" to "Türkçe",
        "uk" to "Українська",
        "ur" to "اردو",
        "vi" to "Tiếng Việt",
        "zh-CN" to "简体中文",
        "zh-TW" to "繁體中文"
    )

    private fun normalizeTag(tag: String): String = when (tag) {
        "in" -> "id"
        "iw" -> "he"
        else -> tag
    }

    fun selected(context: Context): String {
        val raw = if (Build.VERSION.SDK_INT >= 33)
            context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString("language", "").orEmpty()
        return normalizeTag(raw.substringBefore(','))
    }

    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val language = selected(context)
        if (language.isEmpty()) return context
        AppLocale.current = java.util.Locale.forLanguageTag(language)
        return context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(language))
        })
    }

    fun select(activity: Activity, tag: String) {
        require(tag.isEmpty() || tag in languages)
        if (tag == selected(activity)) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("language", tag).apply()
            activity.recreate()
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Settings(
        activity: Activity,
        back: () -> Unit,
        signedIn: Boolean?,
        signIn: () -> Unit,
        signOut: () -> Unit,
        market: String,
        selectMarket: (String) -> Unit,
        themeMode: ThemeMode = ThemeMode.Dark,
        selectTheme: (ThemeMode) -> Unit = {},
        sponsorBlockEnabled: Boolean = false,
        setSponsorBlockEnabled: (Boolean) -> Unit = {},
        openListeningInsights: () -> Unit = {},
        openLocalFiles: () -> Unit = {},
        openAudioSources: () -> Unit = {},
        openSoundTransitions: () -> Unit = {},
        openScrobbling: () -> Unit = {},
        geminiConfigured: Boolean = false,
        saveGeminiKey: (String) -> Boolean = { false },
        clearGeminiKey: () -> Unit = {},
        testGeminiKey: suspend (String?) -> Pair<Boolean, String?> = { false to null },
        accountProfile: AccountProfile? = null,
        openOnboarding: () -> Unit = {},
        model: MusicModel
    ) {
        val activeLang = selected(activity)
        val edge = LocalSurfaceContinuity.current
        val haptics = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val langOptions = listOf("" to stringResource(R.string.system_language)) + languages.toList()
        val activeLangLabel = langOptions.firstOrNull { it.first == activeLang }?.second ?: stringResource(R.string.system_language)
        val displayLocale = activity.resources.configuration.locales[0]
        val globalLabel = stringResource(R.string.home_market_global)
        val activeMarketLabel = remember(market, displayLocale, globalLabel) { marketLabel(market, displayLocale, globalLabel) }
        var showLanguages by remember { mutableStateOf(false) }
        var showRegions by remember { mutableStateOf(false) }
        var updateChecking by remember { mutableStateOf(false) }
        var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
        var geminiInput by remember { mutableStateOf("") }
        var geminiTesting by remember { mutableStateOf(false) }
        var geminiStatus by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
        var showGeminiInfo by remember { mutableStateOf(false) }
        val listState = rememberLazyListState()
        var sectionIndex = 0
        fun nextIndex(): String {
            sectionIndex += 1
            return sectionIndex.toString().padStart(2, '0')
        }

        Column(
            Modifier.fillMaxSize()
                .background(Neutral.surface)
                .padding(top = edge.top)
        ) {
            ContentTopBar(stringResource(R.string.settings), Neutral, back)
            LazyColumn(
                Modifier.fillMaxSize().scrollAwareContinuity(listState),
                state = listState,
                contentPadding = edge.padding(top = 8.dp, bottom = edge.bottom + 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                val accountIdx = nextIndex()
                item("account-card") {
                    val isSignedIn = signedIn == true
                    val avatarUrl = accountProfile?.avatarUrl?.takeIf { isSignedIn && it.startsWith("https://") }
                    val profileName = accountProfile?.name?.takeIf { isSignedIn && it.isNotBlank() }
                    val profileHandle = accountProfile?.handle?.takeIf { isSignedIn && it.isNotBlank() }
                    val privateSession by model.privateSession.collectAsStateWithLifecycle()
                    val privateLabel = stringResource(R.string.settings_private_session)
                    val privateHint = stringResource(R.string.settings_private_session_desc)
                    SettingsSection(stringResource(R.string.settings_account_sync), index = accountIdx) {
                        Column {
                            BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
                                val stack = maxWidth < 440.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                                val identity: @Composable () -> Unit = {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(
                                    Modifier.size(44.dp).clip(CircleShape)
                                        .background(if (isSignedIn) Neutral.selected else Neutral.surface),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (avatarUrl != null) {
                                        PlaybackArtwork(ArtKey.Night, Modifier.fillMaxSize(), 22.dp, FloatingTokens.missingArtwork, avatarUrl)
                                    } else {
                                        Icon(
                                            Icons.Default.AccountCircle,
                                            null,
                                            Modifier.size(26.dp),
                                            if (isSignedIn) Neutral.accent else NeutralMuted
                                        )
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        profileName ?: "YouTube Music",
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        profileHandle ?: stringResource(if (isSignedIn) R.string.ytm_signed_in else R.string.ytm_signed_out),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                    }
                                }
                                val action: @Composable () -> Unit = {
                                FilledTonalButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        if (isSignedIn) signOut() else signIn()
                                    },
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = if (isSignedIn) Neutral.surface else Neutral.accent,
                                        contentColor = if (isSignedIn) Neutral.ink else Neutral.onAccent
                                    )
                                ) {
                                    Text(stringResource(if (isSignedIn) R.string.ytm_sign_out else R.string.ytm_sign_in))
                                }
                                }
                                if (stack) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    identity(); action()
                                } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Box(Modifier.weight(1f)) { identity() }; action()
                                }
                            }
                            SettingsDivider()
                            Box(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .clearAndSetSemantics { }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    SettingsIconBadge(Icons.Default.VisibilityOff)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            privateLabel,
                                            color = Neutral.ink,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            privateHint,
                                            color = NeutralMuted,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    Switch(
                                        checked = privateSession,
                                        onCheckedChange = null,
                                        colors = settingsSwitchColors()
                                    )
                                }
                                // Give Android one actual leaf for the whole row, rather than a focusable
                                // toggle and a separate virtual child carrying only its spoken label.
                                Spacer(Modifier.matchParentSize()
                                    .toggleable(value = privateSession, role = Role.Switch, onValueChange = model::setPrivateSession)
                                    .semantics { contentDescription = "$privateLabel. $privateHint" })
                            }
                            if (isSignedIn) {
                                SettingsDivider()
                                SyncSettingsContent(model)
                            }
                        }
                    }
                }

                val appearanceIdx = nextIndex()
                item("appearance-card") {
                    SettingsSection(stringResource(R.string.settings_appearance), index = appearanceIdx) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                stringResource(R.string.settings_app_theme),
                                color = Neutral.ink,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            val modes = listOf(
                                Triple(ThemeMode.System, stringResource(R.string.settings_theme_system), Icons.Default.BrightnessAuto),
                                Triple(ThemeMode.Dark, stringResource(R.string.settings_theme_dark), Icons.Default.DarkMode),
                                Triple(ThemeMode.Light, stringResource(R.string.settings_theme_light), Icons.Default.LightMode)
                            )
                            val segSpec: androidx.compose.animation.core.AnimationSpec<Color> =
                                if (MotionSystem.reducedMotion()) androidx.compose.animation.core.snap()
                                else androidx.compose.animation.core.tween(MotionSystem.state)
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(RadiusTokens.pill))
                                    .background(Neutral.surface)
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                modes.forEach { (mode, label, icon) ->
                                    val selected = themeMode == mode
                                    val interaction = remember { MutableInteractionSource() }
                                    val bgColor by androidx.compose.animation.animateColorAsState(
                                        if (selected) Neutral.selected else Neutral.surface,
                                        segSpec,
                                        label = "theme-seg-bg"
                                    )
                                    val fgColor by androidx.compose.animation.animateColorAsState(
                                        if (selected) Neutral.accent else Neutral.ink.copy(alpha = .78f),
                                        segSpec,
                                        label = "theme-seg-fg"
                                    )
                                    Row(
                                        Modifier.weight(1f)
                                            .heightIn(min = 48.dp)
                                            .tactilePress(interaction, .96f)
                                            .clip(RoundedCornerShape(RadiusTokens.pill))
                                            .background(bgColor)
                                            .selectable(selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) {
                                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                                selectTheme(mode)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(icon, null, Modifier.size(18.dp), fgColor)
                                        Text(
                                            label,
                                            color = fgColor,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val playbackIdx = nextIndex()
                item("playback-card") {
                    PlaybackSettingsCard(
                        model = model,
                        index = playbackIdx,
                        openAudioSources = openAudioSources,
                        openSoundTransitions = openSoundTransitions
                    )
                }

                val storageIdx = nextIndex()
                item("storage-card") {
                    StorageSettingsCard(
                        model = model,
                        index = storageIdx,
                        openLocalFiles = openLocalFiles
                    )
                }

                val regionIdx = nextIndex()
                item("region-card") {
                    SettingsSection(stringResource(R.string.settings_language_discovery), index = regionIdx) {
                        Column {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showLanguages = true
                                    }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Default.Language)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(R.string.language), color = Neutral.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                                    Text(activeLangLabel, color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
                                }
                                SettingsChevron(NeutralMuted)
                            }
                            SettingsDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showRegions = true
                                    }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Default.Public)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(R.string.home_market_setting), color = Neutral.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                                    Text(activeMarketLabel, color = NeutralMuted, style = MaterialTheme.typography.bodySmall)
                                }
                                SettingsChevron(NeutralMuted)
                            }
                        }
                    }
                }

                val aiIdx = nextIndex()
                item("ai-card") {
                    SettingsSection(stringResource(R.string.settings_advanced_ai), index = aiIdx) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Box(
                                    Modifier.size(38.dp).clip(CircleShape)
                                        .background(if (geminiConfigured) Neutral.selected else Neutral.surface),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        null,
                                        Modifier.size(20.dp),
                                        if (geminiConfigured) Neutral.accent else NeutralMuted
                                    )
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.ai_provider_name),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(if (geminiConfigured) R.string.ai_status_ready else R.string.ai_status_off),
                                        color = if (geminiConfigured) Neutral.accent else NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showGeminiInfo = !showGeminiInfo
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Info,
                                        contentDescription = stringResource(R.string.ai_info_label),
                                        tint = if (showGeminiInfo) Neutral.accent else NeutralMuted
                                    )
                                }
                            }
                            AnimatedVisibility(
                                visible = showGeminiInfo,
                                enter = if (MotionSystem.reducedMotion()) androidx.compose.animation.fadeIn(androidx.compose.animation.core.snap())
                                    else androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(MotionSystem.state)) +
                                        androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(MotionSystem.state)),
                                exit = if (MotionSystem.reducedMotion()) androidx.compose.animation.fadeOut(androidx.compose.animation.core.snap())
                                    else androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(MotionSystem.feedback)) +
                                        androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(MotionSystem.feedback))
                            ) {
                                val tipShape = RoundedCornerShape(14.dp)
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clip(tipShape)
                                        .background(Neutral.surface)
                                        .border(1.dp, Neutral.accent.copy(alpha = .24f), tipShape)
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.ai_info_label),
                                        color = Neutral.accent,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.ai_info_tooltip),
                                        color = Neutral.ink.copy(alpha = .86f),
                                        style = MaterialTheme.typography.bodySmall,
                                        lineHeight = 19.sp
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = geminiInput,
                                onValueChange = { geminiInput = it; geminiStatus = null },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = {
                                    Text(
                                        stringResource(R.string.ai_key_hint),
                                        color = NeutralMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                                visualTransformation = PasswordVisualTransformation(),
                                shape = RoundedCornerShape(RadiusTokens.compactCard),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = Neutral.surface,
                                    unfocusedContainerColor = Neutral.surface,
                                    focusedBorderColor = Neutral.accent.copy(alpha = .6f),
                                    unfocusedBorderColor = Neutral.ink.copy(alpha = .10f),
                                    focusedTextColor = Neutral.ink,
                                    unfocusedTextColor = Neutral.ink
                                )
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        if (saveGeminiKey(geminiInput)) {
                                            haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                                            geminiInput = ""
                                            geminiStatus = true to null
                                        }
                                    },
                                    enabled = geminiInput.trim().length >= 16,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = Neutral.accent,
                                        contentColor = Neutral.onAccent
                                    )
                                ) {
                                    Text(stringResource(R.string.ai_save_key))
                                }
                                FilledTonalButton(
                                    onClick = {
                                        if (geminiTesting) return@FilledTonalButton
                                        geminiTesting = true
                                        geminiStatus = null
                                        val candidate = geminiInput.trim().takeIf(String::isNotBlank)
                                        scope.launch {
                                            geminiStatus = testGeminiKey(candidate)
                                            geminiTesting = false
                                        }
                                    },
                                    enabled = !geminiTesting && (geminiConfigured || geminiInput.trim().length >= 16),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = Neutral.surface,
                                        contentColor = Neutral.ink
                                    )
                                ) {
                                    Text(stringResource(R.string.ai_test_key))
                                }
                                if (geminiConfigured) {
                                    Spacer(Modifier.weight(1f))
                                    TextButton(onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
                                        clearGeminiKey()
                                        geminiStatus = null
                                    }) {
                                        Text(stringResource(R.string.ai_remove_key), color = NeutralMuted)
                                    }
                                }
                            }
                            geminiStatus?.let { (ok, _) ->
                                Text(
                                    stringResource(if (ok) R.string.ai_test_ok else R.string.ai_test_fail),
                                    color = if (ok) Neutral.accent else MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                val activityIdx = nextIndex()
                item("activity-card") {
                    SettingsSection(stringResource(R.string.settings_activity), index = activityIdx) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = Role.Button) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    openListeningInsights()
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            SettingsIconBadge(Icons.Default.Insights)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.settings_listening_insights),
                                    color = Neutral.ink,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_listening_insights_desc),
                                    color = NeutralMuted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            SettingsChevron(NeutralMuted)
                        }
                    }
                }

                val integrationsIdx = nextIndex()
                item("integrations-card") {
                    SettingsSection(stringResource(R.string.settings_integrations), index = integrationsIdx) {
                        Column {
                            val integrationSwitchColors = settingsSwitchColors()
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Default.SkipNext)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.settings_sponsorblock),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        stringResource(R.string.settings_sponsorblock_desc),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Switch(
                                    checked = sponsorBlockEnabled,
                                    onCheckedChange = {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        setSponsorBlockEnabled(it)
                                    },
                                    colors = integrationSwitchColors
                                )
                            }
                            SettingsDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        openScrobbling()
                                    }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Default.Sync)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.settings_scrobbling),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        stringResource(R.string.settings_scrobbling_desc),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                SettingsChevron(NeutralMuted)
                            }
                        }
                    }
                }

                val aboutIdx = nextIndex()
                item("about-card") {
                    SettingsSection(stringResource(R.string.settings_about), index = aboutIdx) {
                        Column {
                            Row(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                WaveMark(size = 44.dp)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Wave ${BuildConfig.VERSION_NAME}",
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        stringResource(R.string.settings_about_subtitle),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    // R10: the selected signature appears once, in About, with Wave first.
                                    Text(
                                        stringResource(R.string.wave_signature),
                                        color = Neutral.ink.copy(alpha = .78f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            SettingsDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        openOnboarding()
                                    }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Rounded.Explore)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.onboarding_replay_title),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        stringResource(R.string.onboarding_replay_desc),
                                        color = NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                SettingsChevron(NeutralMuted)
                            }
                            SettingsDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(enabled = !updateChecking, role = Role.Button) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val available = updateResult as? UpdateCheckResult.UpdateAvailable
                                        if (available != null) {
                                            runCatching {
                                                activity.startActivity(
                                                    android.content.Intent(
                                                        android.content.Intent.ACTION_VIEW,
                                                        android.net.Uri.parse(available.url)
                                                    )
                                                )
                                            }
                                        } else {
                                            updateChecking = true
                                            scope.launch {
                                                updateResult = UpdateChecker.checkLatest(BuildConfig.VERSION_NAME)
                                                updateChecking = false
                                            }
                                        }
                                    }
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                SettingsIconBadge(Icons.Default.SystemUpdate)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        stringResource(R.string.settings_check_updates),
                                        color = Neutral.ink,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    val updateSubtitle = when {
                                        updateChecking -> stringResource(R.string.settings_updates_checking)
                                        updateResult is UpdateCheckResult.UpdateAvailable ->
                                            stringResource(R.string.settings_updates_available, (updateResult as UpdateCheckResult.UpdateAvailable).tag)
                                        updateResult is UpdateCheckResult.UpToDate ->
                                            stringResource(R.string.settings_updates_latest)
                                        updateResult is UpdateCheckResult.Error ->
                                            stringResource(R.string.settings_updates_error)
                                        else -> "v${BuildConfig.VERSION_NAME}"
                                    }
                                    Text(
                                        updateSubtitle,
                                        color = if (updateResult is UpdateCheckResult.UpdateAvailable) Neutral.accent else NeutralMuted,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                SettingsChevron(NeutralMuted)
                            }
                        }
                    }
                }
            }
        }
        if (showLanguages) {
            var langQuery by remember { mutableStateOf("") }
            val filteredLanguages = remember(langOptions, langQuery, displayLocale) {
                val q = langQuery.trim().lowercase(displayLocale)
                if (q.isEmpty()) langOptions
                else langOptions.filter { (tag, nativeName) ->
                    val localizedName = if (tag.isBlank()) "" else java.util.Locale.forLanguageTag(tag).getDisplayName(displayLocale)
                    nativeName.lowercase(displayLocale).contains(q) ||
                        localizedName.lowercase(displayLocale).contains(q) ||
                        tag.lowercase(java.util.Locale.ROOT).contains(q)
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showLanguages = false },
                shape = RoundedCornerShape(topStart = RadiusTokens.sheet, topEnd = RadiusTokens.sheet),
                containerColor = Neutral.container,
                contentColor = Neutral.ink
            ) {
                Column(
                    Modifier.fillMaxWidth().fillMaxHeight(0.78f).navigationBarsPadding()
                ) {
                    Text(
                        stringResource(R.string.language),
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = langQuery,
                        onValueChange = { langQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, null, tint = NeutralMuted) },
                        trailingIcon = if (langQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { langQuery = "" }) {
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
                        items(filteredLanguages.size, key = { idx -> "lang-${filteredLanguages[idx].first}" }) { idx ->
                            val (tag, name) = filteredLanguages[idx]
                            val isSelected = tag == activeLang
                            val localized = if (tag.isBlank()) null else java.util.Locale.forLanguageTag(tag).getDisplayName(displayLocale)
                                .replaceFirstChar { it.titlecase(displayLocale) }
                                .takeIf { !it.equals(name, ignoreCase = true) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(isSelected, role = Role.RadioButton) {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        showLanguages = false
                                        select(activity, tag)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    Modifier.width(48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) Neutral.selected else Neutral.surface)
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        if (tag.isBlank()) stringResource(R.string.language_auto_badge) else tag.uppercase(java.util.Locale.ROOT),
                                        color = if (isSelected) Neutral.accent else NeutralMuted,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                            fontSize = 11.sp
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(
                                        name,
                                        color = if (isSelected) Neutral.accent else Neutral.ink,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (localized != null) {
                                        Text(
                                            localized,
                                            color = NeutralMuted,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (isSelected) Icon(Icons.Default.Check, null, Modifier.size(20.dp), Neutral.accent)
                            }
                        }
                    }
                }
            }
        }
        if (showRegions) RegionPickerSheet(market, selectMarket) { showRegions = false }
    }
}

@Composable
internal fun SettingsSection(title: String, index: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!index.isNullOrBlank()) {
                Text(
                    index,
                    color = Neutral.accent,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            Text(
                title.uppercase(),
                color = Neutral.ink.copy(alpha = .72f),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    letterSpacing = 1.2.sp
                ),
                fontWeight = FontWeight.SemiBold
            )
        }
        val shape = RoundedCornerShape(RadiusTokens.recap)
        Box(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), shape)
        ) {
            content()
        }
    }
}

@Composable
internal fun SettingsIconBadge(icon: ImageVector) {
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(Neutral.surface),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.size(20.dp), Neutral.accent)
    }
}

@Composable
private fun SettingsRowHeader(icon: ImageVector, title: String, subtitle: String?, monospaceSubtitle: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsIconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = Neutral.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = if (monospaceSubtitle) Neutral.accent else NeutralMuted,
                    style = if (monospaceSubtitle) {
                        MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold
                        )
                    } else MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline, color = Neutral.ink.copy(alpha = .09f))
}

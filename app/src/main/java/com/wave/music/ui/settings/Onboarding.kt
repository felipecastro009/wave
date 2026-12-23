package com.wave.music

import android.app.Activity
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

internal fun onboardingPendingMarket(marketChosen: Boolean, market: String, suggested: String): String =
    if (marketChosen) market else suggested

internal object OnboardingPrefs {
    private const val PREFS = "wave_onboarding"
    private const val KEY_DONE = "completed_v1"

    fun isCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    fun markCompleted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnboardingScreen(
    activity: Activity,
    themeMode: ThemeMode,
    selectTheme: (ThemeMode) -> Unit,
    signedIn: Boolean?,
    accountProfile: AccountProfile?,
    market: String,
    marketChosen: Boolean,
    selectMarket: (String) -> Unit,
    onConnectGoogle: () -> Unit,
    onFinish: () -> Unit,
    revisiting: Boolean = false,
    initialAutoSync: Boolean = false,
    initialHistory: Boolean = false,
    onSaveSyncPreferences: (Boolean, Boolean) -> Unit = { _, _ -> },
    preferredQuality: PlaybackQualityPreference = PlaybackQualityPreference.Automatic,
    selectPreferredQuality: (PlaybackQualityPreference) -> Unit = {}
) {
    val haptics = LocalHapticFeedback.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    val hasSyncStep = signedIn == true
    val maxStep = if (hasSyncStep) 3 else 2
    val totalSteps = 3
    val progress by animateFloatAsState(
        targetValue = (minOf(step, 2) + 1) / totalSteps.toFloat(),
        animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.color, easing = FastOutSlowInEasing),
        label = "onboarding-progress"
    )
    val activeLang = AppLanguages.selected(activity)
    // Pre-selected from the system country unless the user already chose a region; persisted on pick and on Next.
    var pendingMarket by rememberSaveable {
        mutableStateOf(onboardingPendingMarket(
            marketChosen,
            market,
            YtRegion.suggestedMarket(java.util.Locale.getDefault().country)
        ))
    }
    var autoSyncChoice by rememberSaveable(signedIn) { mutableStateOf(initialAutoSync) }
    var historyChoice by rememberSaveable(signedIn) { mutableStateOf(initialHistory) }

    Column(
        Modifier.fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Neutral.accent.copy(alpha = if (isAppLightTheme) .08f else .16f),
                        Neutral.surface
                    ),
                    center = Offset(0f, 0f),
                    radius = 1100f
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Studio Progress Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x14),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Text(
                "0${minOf(step, 2) + 1} / 0$totalSteps",
                color = Neutral.accent,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = WaveMono,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            )
            if (step == 3) {
                Text(
                    "+ ${stringResource(R.string.settings_sync).uppercase()}",
                    color = Neutral.accent,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = WaveMono,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = .6.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Neutral.ink.copy(alpha = .10f))
            ) {
                Box(
                    Modifier.fillMaxWidth(progress).height(3.dp).clip(CircleShape).background(Neutral.accent)
                )
            }
            if (step < maxStep) {
                TextButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onFinish()
                    },
                    modifier = Modifier.heightIn(min = SpacingTokens.x48)
                ) {
                    Text(stringResource(R.string.onboarding_skip), color = NeutralMuted)
                }
            } else {
                Spacer(Modifier.height(SpacingTokens.x48))
            }
        }

        val isSyncFooter = hasSyncStep && step == maxStep
        // Let short final content hug its actions; overflowing content scrolls above a fixed footer.
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f, fill = !isSyncFooter).fillMaxWidth(),
            transitionSpec = {
                if (MotionSystem.reducedMotion()) fadeIn(snap()) togetherWith fadeOut(snap())
                else {
                    val forward = targetState >= initialState
                    (slideInHorizontally(tween(MotionSystem.color, easing = FastOutSlowInEasing)) { if (forward) it / 4 else -it / 4 } +
                        fadeIn(tween(MotionSystem.color)))
                        .togetherWith(
                            slideOutHorizontally(tween(MotionSystem.feedback, easing = FastOutSlowInEasing)) { if (forward) -it / 5 else it / 5 } +
                                fadeOut(tween(MotionSystem.feedback))
                        )
                }
            },
            label = "onboarding-step"
        ) { currentStep ->
            Column(
                (if (isSyncFooter && currentStep == maxStep) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = SpacingTokens.x24, vertical = SpacingTokens.x12),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x20)
            ) {
                when (currentStep) {
                    0 -> WelcomeStep()
                    1 -> SetupPreferencesStep(
                        activity = activity,
                        themeMode = themeMode,
                        selectTheme = selectTheme,
                        activeLang = activeLang,
                        market = pendingMarket,
                        selectMarket = {
                            pendingMarket = it
                            selectMarket(it)
                        },
                        preferredQuality = preferredQuality,
                        selectPreferredQuality = selectPreferredQuality
                    )
                    2 -> ConnectAccountStep(
                        signedIn = signedIn == true,
                        accountProfile = accountProfile,
                        onConnectGoogle = onConnectGoogle
                    )
                    else -> SyncStep(
                        autoSync = autoSyncChoice,
                        onAutoSyncChange = {
                            autoSyncChoice = it
                            if (!it) historyChoice = false
                        },
                        historyEnabled = historyChoice,
                        onHistoryChange = { historyChoice = it }
                    )
                }
                Spacer(Modifier.height(SpacingTokens.x12))
            }
        }

        // Keep both primary navigation actions in one row. The signed-in opt-out
        // has its own row so large text does not pull the back button off-axis.
        Column(
            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x20, vertical = SpacingTokens.x16),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
            ) {
                if (step > 0) {
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            step -= 1
                        },
                        modifier = Modifier.size(54.dp),
                        shape = CircleShape,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(SpacingTokens.x0),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Neutral.ink.copy(alpha = .14f))
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), Modifier.size(SpacingTokens.x20), Neutral.ink)
                    }
                }
                if (step < maxStep) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            if (step == 1) selectMarket(pendingMarket)
                            step += 1
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
                    ) {
                        Text(
                            stringResource(if (step == 0) R.string.onboarding_start else R.string.onboarding_next),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.width(SpacingTokens.x8))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(SpacingTokens.x18))
                    }
                } else if (hasSyncStep && step == maxStep) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            onSaveSyncPreferences(autoSyncChoice, autoSyncChoice && historyChoice)
                            onFinish()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
                    ) {
                        Text(
                            stringResource(R.string.onboarding_save_preferences),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.width(SpacingTokens.x8))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(SpacingTokens.x18))
                    }
                } else {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            onFinish()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                        shape = RoundedCornerShape(RadiusTokens.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Neutral.container,
                            contentColor = Neutral.ink
                        )
                    ) {
                        Text(
                            stringResource(R.string.onboarding_continue_without_account),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.width(SpacingTokens.x8))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(SpacingTokens.x18))
                    }
                }
            }
            if (isSyncFooter) {
                TextButton(
                    onClick = {
                        if (!revisiting) onSaveSyncPreferences(false, false)
                        onFinish()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = SpacingTokens.x48)
                ) {
                    Text(stringResource(if (revisiting) R.string.rc_leave_unchanged else R.string.rc_continue_without_sync), color = NeutralMuted)
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep() {
    val isLight = isAppLightTheme
    Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x20)) {
        Box(
            Modifier.fillMaxWidth().padding(top = SpacingTokens.x8),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                Modifier.size(116.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Neutral.accent.copy(alpha = if (isLight) .16f else .24f), Color.Transparent)
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                WaveMark(size = 76.dp)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x10)) {
            OnboardingEyebrow(stringResource(R.string.onboarding_eyebrow_welcome))
            Text(
                stringResource(R.string.onboarding_welcome_title),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.onboarding_welcome_body),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 24.sp
            )
        }

        val cardShape = RoundedCornerShape(22.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), cardShape)
                .padding(SpacingTokens.x18),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x16)
        ) {
            OnboardingFeatureRow(
                icon = Icons.Default.GraphicEq,
                title = stringResource(R.string.onboarding_feat_playback_title),
                subtitle = stringResource(R.string.onboarding_feat_playback_desc)
            )
            OnboardingFeatureRow(
                icon = Icons.Default.Tune,
                title = stringResource(R.string.onboarding_feat_home_title),
                subtitle = stringResource(R.string.onboarding_feat_home_desc)
            )
            OnboardingFeatureRow(
                icon = Icons.Default.Podcasts,
                title = stringResource(R.string.onboarding_feat_podcasts_title),
                subtitle = stringResource(R.string.onboarding_feat_podcasts_desc)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupPreferencesStep(
    activity: Activity,
    themeMode: ThemeMode,
    selectTheme: (ThemeMode) -> Unit,
    activeLang: String,
    market: String,
    selectMarket: (String) -> Unit,
    preferredQuality: PlaybackQualityPreference,
    selectPreferredQuality: (PlaybackQualityPreference) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    var showRegions by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x20)) {
        Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
            OnboardingEyebrow(stringResource(R.string.onboarding_eyebrow_setup))
            Text(
                stringResource(R.string.onboarding_setup_title),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.onboarding_setup_body),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        // Theme selector (live preview!)
        val cardShape = RoundedCornerShape(22.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), cardShape)
                .padding(SpacingTokens.x16),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Text(
                stringResource(R.string.settings_app_theme),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            val modes = listOf(
                Triple(ThemeMode.System, stringResource(R.string.settings_theme_system), Icons.Default.BrightnessAuto),
                Triple(ThemeMode.Light, stringResource(R.string.settings_theme_light), Icons.Default.LightMode),
                Triple(ThemeMode.Dark, stringResource(R.string.settings_theme_dark), Icons.Default.DarkMode)
            )
            val colorSpec: androidx.compose.animation.core.AnimationSpec<Color> =
                if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.state)
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(RadiusTokens.pill))
                    .background(Neutral.surface)
                    .padding(SpacingTokens.x4),
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x4)
            ) {
                modes.forEach { (mode, label, icon) ->
                    val selected = themeMode == mode
                    val interaction = remember { MutableInteractionSource() }
                    val bg by animateColorAsState(if (selected) Neutral.accentSoft else Neutral.surface, colorSpec, label = "ob-theme-bg")
                    val fg by animateColorAsState(if (selected) Neutral.accentText else Neutral.inkSecondary, colorSpec, label = "ob-theme-fg")
                    Row(
                        Modifier.weight(1f)
                            .heightIn(min = SpacingTokens.x48)
                            .tactilePress(interaction, .96f)
                            .clip(RoundedCornerShape(RadiusTokens.pill))
                            .background(bg)
                            .selectable(selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                selectTheme(mode)
                            }
                            .padding(horizontal = SpacingTokens.x8, vertical = SpacingTokens.x10),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, null, Modifier.size(17.dp), fg)
                        Text(label, color = fg, style = MaterialTheme.typography.labelMedium, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // Catalog region selector (shared picker with Settings)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), cardShape)
                .padding(SpacingTokens.x16),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                Text(
                    stringResource(R.string.home_market_setting),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    stringResource(R.string.onboarding_region_hint),
                    color = NeutralMuted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            val displayLocale = activity.resources.configuration.locales[0]
            val globalLabel = stringResource(R.string.home_market_global)
            val marketText = remember(market, displayLocale, globalLabel) { marketLabel(market, displayLocale, globalLabel) }
            val regionInteraction = remember { MutableInteractionSource() }
            val regionShape = RoundedCornerShape(RadiusTokens.pill)
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = SpacingTokens.x48)
                    .tactilePress(regionInteraction, .98f)
                    .clip(regionShape)
                    .background(Neutral.surface)
                    .clickable(
                        interactionSource = regionInteraction,
                        indication = ripple(),
                        onClickLabel = stringResource(R.string.home_market_setting),
                        role = Role.Button
                    ) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showRegions = true
                    }
                    .padding(horizontal = SpacingTokens.x16, vertical = SpacingTokens.x10),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
            ) {
                Text(
                    marketText,
                    Modifier.weight(1f),
                    color = Neutral.ink,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                SettingsChevron(NeutralMuted)
            }
        }
        // Preferred audio quality selector
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), cardShape)
                .padding(SpacingTokens.x16),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Text(
                stringResource(R.string.audio_sources_quality),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
            ) {
                PlaybackQualityPreference.entries.forEach { option ->
                    val selected = preferredQuality == option
                    val chipShape = RoundedCornerShape(RadiusTokens.pill)
                    val interaction = remember { MutableInteractionSource() }
                    val labelRes = when (option) {
                        PlaybackQualityPreference.Automatic -> R.string.audio_sources_quality_auto
                        PlaybackQualityPreference.High -> R.string.audio_sources_quality_high
                        PlaybackQualityPreference.Lossless -> R.string.audio_sources_quality_lossless
                    }
                    Row(
                        Modifier.heightIn(min = SpacingTokens.x48)
                            .clip(chipShape)
                            .background(if (selected) Neutral.accentSoft else Neutral.surfaceLow)
                            .border(
                                1.dp,
                                if (selected) Neutral.accent.copy(alpha = .25f) else Neutral.borderSubtle,
                                chipShape
                            )
                            .selectable(selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) {
                                if (!selected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    selectPreferredQuality(option)
                                }
                            }
                            .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x10),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                    ) {
                        if (selected) {
                            Icon(Icons.Default.Check, null, Modifier.size(15.dp), Neutral.accentText)
                        }
                        Text(
                            stringResource(labelRes),
                            color = if (selected) Neutral.accentText else Neutral.inkSecondary,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
            val noteRes = when (preferredQuality) {
                PlaybackQualityPreference.Automatic -> R.string.audio_sources_quality_note_auto
                PlaybackQualityPreference.High -> R.string.audio_sources_quality_note_high
                PlaybackQualityPreference.Lossless -> R.string.audio_sources_quality_note_lossless
            }
            Text(
                stringResource(noteRes),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }

        // Language selector (immediate switch)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .07f), cardShape)
                .padding(SpacingTokens.x16),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x12)
        ) {
            Text(
                stringResource(R.string.language),
                color = Neutral.ink,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            val langOptions = listOf("" to stringResource(R.string.system_language)) + AppLanguages.languages.toList()
            FlowRow(
                Modifier.fillMaxWidth().verticalEdgeFade(topFade = SpacingTokens.x0, bottomFade = SpacingTokens.x32).padding(bottom = SpacingTokens.x8),
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x8),
                verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)
            ) {
                langOptions.forEach { (tag, label) ->
                    val selected = activeLang == tag
                    val chipShape = RoundedCornerShape(RadiusTokens.pill)
                    val interaction = remember { MutableInteractionSource() }
                    Row(
                        Modifier.heightIn(min = SpacingTokens.x48)
                            .clip(chipShape)
                            .background(if (selected) Neutral.accentSoft else Neutral.surfaceLow)
                            .border(
                                1.dp,
                                if (selected) Neutral.accent.copy(alpha = .25f) else Neutral.borderSubtle,
                                chipShape
                            )
                            .selectable(selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton) {
                                if (!selected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    AppLanguages.select(activity, tag)
                                }
                            }
                            .padding(horizontal = SpacingTokens.x14, vertical = SpacingTokens.x10),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x6)
                    ) {
                        if (selected) {
                            Icon(Icons.Default.Check, null, Modifier.size(15.dp), Neutral.accentText)
                        }
                        Text(
                            label,
                            color = if (selected) Neutral.accentText else Neutral.inkSecondary,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
        }

    }
    if (showRegions) RegionPickerSheet(market, selectMarket) { showRegions = false }
}

@Composable
private fun SyncStep(
    autoSync: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    historyEnabled: Boolean,
    onHistoryChange: (Boolean) -> Unit
) {
    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = Neutral.onAccent,
        checkedTrackColor = Neutral.accent,
        uncheckedThumbColor = Neutral.ink.copy(alpha = .58f),
        uncheckedTrackColor = Neutral.surface,
        uncheckedBorderColor = Neutral.ink.copy(alpha = .18f)
    )
    Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x20)) {
        Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
            OnboardingEyebrow(stringResource(R.string.onboarding_eyebrow_sync))
            Text(
                stringResource(R.string.onboarding_sync_title),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.onboarding_sync_body),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodyMedium,
                lineHeight = 22.sp
            )
        }
        val cardShape = RoundedCornerShape(22.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(1.dp, Neutral.ink.copy(alpha = .08f), cardShape)
                .padding(SpacingTokens.x18),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x16)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                    Text(
                        stringResource(R.string.onboarding_sync_auto),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.onboarding_sync_auto_desc),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 20.sp
                    )
                }
                val label = stringResource(R.string.onboarding_sync_auto)
                Switch(
                    modifier = Modifier.semantics { contentDescription = label },
                    checked = autoSync,
                    onCheckedChange = onAutoSyncChange,
                    colors = switchColors
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Neutral.ink.copy(alpha = .08f)))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x4)) {
                    Text(
                        stringResource(R.string.sync_history_title),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.sync_history_desc),
                        color = NeutralMuted,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 20.sp
                    )
                }
                val label = stringResource(R.string.sync_history_title)
                Switch(
                    modifier = Modifier.semantics { contentDescription = label },
                    checked = autoSync && historyEnabled,
                    enabled = autoSync,
                    onCheckedChange = onHistoryChange,
                    colors = switchColors
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x4),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(SpacingTokens.x16), NeutralMuted)
            Text(
                stringResource(R.string.onboarding_sync_private),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ConnectAccountStep(
    signedIn: Boolean,
    accountProfile: AccountProfile?,
    onConnectGoogle: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x20)) {
        Spacer(Modifier.height(SpacingTokens.x20))
        Column(verticalArrangement = Arrangement.spacedBy(SpacingTokens.x8)) {
            OnboardingEyebrow(stringResource(R.string.onboarding_eyebrow_account))
            Text(
                stringResource(R.string.onboarding_account_title),
                color = Neutral.ink,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                stringResource(R.string.onboarding_account_body),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodyMedium,
                lineHeight = 22.sp
            )
        }

        val cardShape = RoundedCornerShape(22.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Neutral.container)
                .border(
                    1.dp,
                    if (signedIn) Neutral.accent.copy(alpha = .45f) else Neutral.ink.copy(alpha = .08f),
                    cardShape
                )
                .padding(SpacingTokens.x18),
            verticalArrangement = Arrangement.spacedBy(SpacingTokens.x16)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
            ) {
                val avatarUrl = accountProfile?.avatarUrl?.takeIf { signedIn && it.startsWith("https://") }
                if (avatarUrl != null) {
                    AsyncImage(
                        model = avatarUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(SpacingTokens.x48).clip(CircleShape)
                    )
                } else {
                    Box(
                        Modifier.size(SpacingTokens.x48).clip(CircleShape)
                            .background(if (signedIn) Neutral.accentSoft else Neutral.surface),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (signedIn) Icons.Default.Check else Icons.Default.AccountCircle,
                            null,
                            Modifier.size(26.dp),
                            if (signedIn) Neutral.accentText else NeutralMuted
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
                    Text(
                        accountProfile?.name?.takeIf { signedIn && it.isNotBlank() }
                            ?: stringResource(if (signedIn) R.string.onboarding_account_connected else R.string.ytm_account),
                        color = Neutral.ink,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        accountProfile?.handle?.takeIf { signedIn && it.isNotBlank() }
                            ?: stringResource(if (signedIn) R.string.ytm_signed_in else R.string.ytm_signed_out),
                        color = if (signedIn) Neutral.accent else NeutralMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (!signedIn) {
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onConnectGoogle()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    shape = RoundedCornerShape(RadiusTokens.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = Neutral.accent, contentColor = Neutral.onAccent)
                ) {
                    Text(
                        stringResource(R.string.onboarding_connect_google),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Honest privacy note
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SpacingTokens.x4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x10)
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(SpacingTokens.x16), NeutralMuted)
            Text(
                stringResource(R.string.onboarding_privacy_note),
                color = NeutralMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun OnboardingEyebrow(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(Modifier.size(SpacingTokens.x6).clip(CircleShape).background(Neutral.accent))
        Text(
            text.uppercase(),
            color = Neutral.accent,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = WaveMono,
                letterSpacing = 1.6.sp,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

@Composable
private fun OnboardingFeatureRow(icon: ImageVector, title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(SpacingTokens.x14)
    ) {
        Box(
            Modifier.size(SpacingTokens.x40).clip(CircleShape).background(Neutral.surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(SpacingTokens.x20), Neutral.accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpacingTokens.x2)) {
            Text(title, color = Neutral.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = NeutralMuted, style = MaterialTheme.typography.bodySmall, lineHeight = 19.sp)
        }
    }
}

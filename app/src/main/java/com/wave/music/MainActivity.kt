@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package com.wave.music

import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.Log
import android.os.SystemClock
import android.os.Build
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.navigation
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

class MainActivity : ComponentActivity() {
    private val fixture by lazy {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            intent.getStringExtra("wave.fixture") else null
    }
    // Debug-only QA shortcut: open a utility route without needing a signed-in account.
    private val debugStartRoute: String? by lazy {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            intent.getStringExtra("wave.route")?.takeIf { it in setOf("settings", "listening-insights", "local-files", "audio-sources", "muzo-data", "sound-transitions", "youtube-music-source", "scrobbling") }
        else null
    }
    private val music by lazy {
        val factory = if (fixture == "adversarial") {
            viewModelFactory { initializer { MusicModel(application, AdversarialCatalog) } }
        } else defaultViewModelProviderFactory
        ViewModelProvider(this, factory)[MusicModel::class.java]
    }

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLanguages.wrap(newBase))

    private var homeReadyReported = false
    private var qaAuditReceiver: android.content.BroadcastReceiver? = null

    internal fun reportHomeReadyOnce() {
        if (homeReadyReported) return
        homeReadyReported = true
        reportFullyDrawn()
    }

    private val notificationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        QaFaults.configure(intent.getStringExtra("wave.qa"))
        qaAuditReceiver = QaAudit.registerReceiver(this)
        // Android 12+ holds the native splash over the first app frame. The Compose layer starts on
        // the inherited isolated three-ribbon symbol and only begins moving when this window is
        // released. The native view is removed at once: its paper, symbol geometry and the first
        // Compose frame match.
        val splashExited = mutableStateOf(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    Log.d("WaveSplash", "native exit")
                }
                splashView.remove()
                splashExited.value = true
            }
        } else {
            // Android 8-11 has no system splash API. The launch theme paints the same static
            // symbol over paper; the first real draw hands it to Compose and removes the bridge
            // background so it can never sit behind or reappear over normal app content.
            val decor = window.decorView
            lateinit var firstDraw: ViewTreeObserver.OnDrawListener
            firstDraw = object : ViewTreeObserver.OnDrawListener {
                private var handled = false
                override fun onDraw() {
                    if (handled) return
                    handled = true
                    decor.post {
                        if (!isFinishing && !isDestroyed) {
                            window.setBackgroundDrawable(
                                ColorDrawable(getColor(R.color.wave_start_paper))
                            )
                        }
                        if (decor.viewTreeObserver.isAlive) {
                            decor.viewTreeObserver.removeOnDrawListener(firstDraw)
                        }
                        splashExited.value = true
                    }
                }
            }
            decor.viewTreeObserver.addOnDrawListener(firstDraw)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        RecomposeCounter.enabled = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val continuityMode = if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            when (intent.getStringExtra("wave.continuity")) {
                "off" -> ContinuityMode.Off
                "tonal" -> ContinuityMode.Tonal
                else -> ContinuityMode.Hybrid
            } else ContinuityMode.Hybrid
        val fixtures = DemoFixtures(music.catalog)
        if (savedInstanceState == null) when (fixture) {
            "adversarial" -> music.play(music.catalog.tracks)
            "long" -> music.play(listOf(fixtures.longTitle))
            "missing" -> music.play(listOf(fixtures.missingArtwork))
            "blue" -> music.play(listOf(fixtures.blue))
            "ended" -> music.play(listOf(fixtures.short))
            "lyrics-plain", "lyrics-missing" -> music.play(listOf(music.catalog.tracks.last()))
        }
        // Cold/warm/hot is resolved from the process gate plus the real launch intent, not from
        // savedInstanceState alone. Only a normal launcher start in a new process gets the full
        // brand; warm, notification, widget, media-search and history starts get a short symbol
        // bridge. Configuration changes, onboarding, fixtures, probes and reduced motion get none.
        val firstActivityInProcess = WaveSplashGate.claim()
        val launcherStart = intent.action == Intent.ACTION_MAIN &&
            intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true &&
            intent.data == null
        val launchedFromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val launchKind = splashLaunchKind(
            firstActivityInProcess = firstActivityInProcess,
            recreating = isChangingConfigurations,
            launcherStart = launcherStart,
            launchedFromHistory = launchedFromHistory,
            onboardingCompleted = OnboardingPrefs.isCompleted(this),
            reducedMotion = MotionSystem.reducedMotion(),
            fixture = fixture != null,
            probe = PlaybackProbe.enabled
        )
        val entranceMode = when (launchKind) {
            SplashLaunchKind.Full -> WaveSplashMode.Full
            SplashLaunchKind.Reduced -> WaveSplashMode.Reduced
            SplashLaunchKind.None -> null
        }
        val waitForNativeSplash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            firstActivityInProcess
        } else {
            // The Android 8-11 bridge is handed over at the first real draw.
            true
        }
        val systemLight =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
                Configuration.UI_MODE_NIGHT_YES
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            Log.d("WaveSplash", "launch first=$firstActivityInProcess rec=${isChangingConfigurations} " +
                "launcher=$launcherStart history=$launchedFromHistory action=${intent.action} " +
                "categories=${intent.categories} data=${intent.data} mode=$launchKind wait=$waitForNativeSplash")
        }
        setContent {
            val themeMode by music.themeMode.collectAsStateWithLifecycle()
            val dynamicColorsEnabled by music.dynamicColorsEnabled.collectAsStateWithLifecycle()
            var showLaunchEntrance by remember { mutableStateOf(entranceMode != null) }
            WaveTheme(themeMode, dynamicColorsEnabled) {
                Surface(color = Neutral.surface, contentColor = Neutral.ink) {
                    CompositionLocalProvider(LocalRealPlayback provides music.realPlayback) {
                        Box(Modifier.fillMaxSize()) {
                            MusicApp(music, window, fixture, continuityMode, debugStartRoute)
                            if (entranceMode != null) {
                                if (showLaunchEntrance) {
                                    WaveSplashOverlay(
                                        mode = entranceMode,
                                        started = splashExited,
                                        waitForNativeSplash = waitForNativeSplash,
                                        systemLight = systemLight,
                                        onFinished = { showLaunchEntrance = false }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        music.foreground(true)
    }

    override fun onPause() {
        music.foreground(false)
        super.onPause()
    }

    override fun onDestroy() {
        qaAuditReceiver?.let { runCatching { unregisterReceiver(it) } }
        qaAuditReceiver = null
        super.onDestroy()
    }
}

/** Destinations that live inside the selected tab's catalog navigation graph. */
private val TAB_SCOPED_FAMILIES = setOf(
    "record", "artist", "popular", "mb-record", "mb-artist", "local-playlist",
    "ytm-playlist", "ytm-album", "ytm-artist", "ytm-podcast", "podcast-episode",
    "track-detail", "personal-mix", "station", "genre"
)

internal fun tabScopedDestination(destination: String, selectedTab: Int): String =
    if (destination.substringBefore('/') in TAB_SCOPED_FAMILIES) "catalog/$selectedTab/$destination" else destination

private val tabs = listOf(R.string.nav_home, R.string.nav_podcasts, R.string.nav_search, R.string.nav_library)
private val tabIconsOutlined = listOf(Icons.Outlined.Home, Icons.Outlined.Podcasts, Icons.Outlined.Search, Icons.Outlined.LibraryMusic)
private val tabIconsSelected = listOf(Icons.Rounded.Home, Icons.Rounded.Podcasts, Icons.Rounded.Search, Icons.Rounded.LibraryMusic)

@Composable
private fun MusicApp(model: MusicModel, window: Window, fixture: String?, continuityMode: ContinuityMode, debugStartRoute: String? = null) {
    if (PlaybackProbe.enabled) SideEffect { PlaybackProbe.recordComposition("root") }
    if (RecomposeCounter.enabled) {
        SideEffect { RecomposeCounter.root++ }
        LaunchedEffect(Unit) { RecomposeCounter.report() }
    }
    WarmCatalogArtwork(model.catalog.records)
    val playback by model.playback.collectAsStateWithLifecycle()
    WarmPlaybackArtwork(playback)
    val forwardDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val nav = rememberNavController()
    val saved by model.saved.collectAsStateWithLifecycle()
    SyncPreviewHost(model)
    val entry by nav.currentBackStackEntryAsState()
    val selected = entry?.destination?.hierarchy?.firstNotNullOfOrNull { destination ->
        destination.route?.takeIf { it.startsWith("catalog/") && it.count { c -> c == '/' } == 1 }
            ?.substringAfter('/')?.toIntOrNull()
    }
    val rawRoute = entry?.destination?.route
    val route = if (selected != null) rawRoute?.removePrefix("catalog/${selected}/") else rawRoute
    LaunchedEffect(entry?.id) { QaAudit.markScreen(entry?.destination?.route) }
    fun selectTab(tab: Int) {
        val route = "catalog/$tab"
        nav.navigate(route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    var collapsePlayer: () -> Unit = {}
    val open: (String) -> Unit = { destination ->
        val family = destination.substringBefore('/')
        if (family !in listOf("queue", "lyrics")) collapsePlayer()
        if (family == "tab") selectTab(destination.substringAfter('/').toInt())
        else {
            val target = tabScopedDestination(destination, selected ?: 0)
            nav.navigate(target) { launchSingleTop = true }
        }
    }
    val back: () -> Unit = { nav.popBackStack() }
    fun backTo(fallback: String): () -> Unit = {
        if (!nav.popBackStack()) {
            nav.navigate(fallback) { launchSingleTop = true }
        }
    }

    val activity = requireNotNull(LocalActivity.current)
    val track = playback.queue.getOrNull(playback.index)
    val detailRecord = entry?.arguments?.getString("id")?.let { id ->
        when (route) {
            "mb-record/{id}", "mb-artist/{id}", "ytm-artist/{id}", "ytm-album/{id}", "ytm-playlist/{id}", "ytm-podcast/{id}", "podcast-episode/{id}" ->
                model.remoteRecords[id]?.takeIf { it.artworkUrl != null }
            "track-detail/{kind}/{id}" -> (model.detailTracks[id] ?: track?.takeIf { it.id == id })
                ?.record?.takeIf { it.artworkUrl != null }
            else -> model.catalog.records.find { it.id == id }
        }
    }
    val browseVisible = selected != null
    val artistHero = route == "artist/{id}" || route == "mb-artist/{id}" || route == "ytm-artist/{id}" ||
        (route == "track-detail/{kind}/{id}" && entry?.arguments?.getString("kind") == "artist")
    val paletteRecord = remember(track) {
        track?.artwork?.let { art ->
            if (track.record.id == "mostarda" && track.record == model.catalog.records[1]) track.record
            else track.record.copy(art = art)
        }
    }
    val playerTones = tones(paletteRecord, FloatingTokens.missingArtwork)
    val mediaLoaded = playback.hasStarted || (PlaybackProbe.enabled && track != null)
    // The player's internal queue is an overlay, not a NavHost route; mirror its visibility so the
    // status-bar tone follows the queue's top even for that path.
    var queueOverlayVisible by remember { mutableStateOf(false) }
    var showPlayerEpisodeSummary by remember(track?.id) { mutableStateOf(false) }
    var showPlayerExcerptSearch by remember(track?.id) { mutableStateOf(false) }
    if (mediaLoaded && track?.isPodcast == true && showPlayerExcerptSearch) {
        PodcastExcerptSearchSheet(
            track = track,
            model = model,
            colors = playerTones,
            onDismiss = { showPlayerExcerptSearch = false }
        )
    }
    if (mediaLoaded && track?.isPodcast == true && showPlayerEpisodeSummary) {
        EpisodeAiSummarySheet(
            track = track,
            model = model,
            colors = playerTones,
            openSettings = { open("settings") },
            onDismiss = { showPlayerEpisodeSummary = false }
        )
    }
    var editorialTones by remember(entry?.id) { mutableStateOf<Tones?>(null) }
    val publishEditorialTones: (Tones) -> Unit = { editorialTones = it }
    var editorialPhotoVisible by remember(entry?.id) { mutableStateOf(false) }
    val publishEditorialPhoto: (Boolean) -> Unit = { editorialPhotoVisible = it }
    val isRealDetail = route in listOf("mb-record/{id}", "mb-artist/{id}", "ytm-artist/{id}", "ytm-album/{id}", "ytm-playlist/{id}", "ytm-podcast/{id}", "podcast-episode/{id}", "track-detail/{kind}/{id}", "local-playlist/{id}")
    val isRootTab = route?.startsWith("tab/") == true || route == "settings" || route == "onboarding" ||
        route == "listening-insights" || route == "local-files" || route == "audio-sources" || route == "muzo-data" || route == "sound-transitions" || route == "youtube-music-source" || route == "scrobbling"
    val fallbackFrame = tones(detailRecord, if (isRealDetail) FloatingTokens.missingArtwork else Neutral)
    val rawFrame = when {
        route == "lyrics" -> playerTones
        isRootTab -> Neutral
        else -> editorialTones ?: fallbackFrame
    }
    val frameDuration = if (isRootTab) 130 else MotionSystem.state
    val frame = if (PlaybackProbe.arm == PlaybackProbe.Arm.Color) rawFrame
        else key(isAppLightTheme) {
            val frameSpec: androidx.compose.animation.core.AnimationSpec<Color> =
                if (MotionSystem.reducedMotion()) snap() else tween(frameDuration)
            val frameSurface by animateColorAsState(rawFrame.surface, frameSpec, label = "frame-surface")
            val frameContainer by animateColorAsState(rawFrame.container, frameSpec, label = "frame-container")
            val frameInk by animateColorAsState(rawFrame.ink, frameSpec, label = "frame-ink")
            val frameAccent by animateColorAsState(rawFrame.accent, frameSpec, label = "frame-accent")
            val frameOnAccent by animateColorAsState(rawFrame.onAccent, frameSpec, label = "frame-on-accent")
            val frameMid by animateColorAsState(rawFrame.surfaceMid, frameSpec, label = "frame-mid")
            val frameHigh by animateColorAsState(rawFrame.surfaceHigh, frameSpec, label = "frame-high")
            val frameSecondary by animateColorAsState(rawFrame.inkSecondary, frameSpec, label = "frame-secondary")
            val frameMuted by animateColorAsState(rawFrame.inkMuted, frameSpec, label = "frame-muted")
            val frameAccentSoft by animateColorAsState(rawFrame.accentSoft, frameSpec, label = "frame-accent-soft")
            val frameAccentText by animateColorAsState(rawFrame.accentText, frameSpec, label = "frame-accent-text")
            Tones(
                frameSurface, frameContainer, frameInk, frameAccent, frameOnAccent,
                frameMid, frameHigh, frameSecondary, frameMuted, frameAccentSoft, frameAccentText
            )
        }
    val hasDetailContext = detailRecord != null || editorialTones != null
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val scope = rememberCoroutineScope()
    var owner by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val entryId = entry?.id
    val belongsHere = owner != null && owner == entryId
    LaunchedEffect(entryId) {
        settle?.cancel()
        settle = null
        if (PlaybackProbe.enabled && entryId != null) {
            owner = entryId
            expanded = true
            progress = 1f
        } else progress = if (belongsHere && expanded) 1f else 0f
    }
    fun moveTo(openPlayer: Boolean, velocity: Float = 0f) {
        settle?.cancel()
        owner = entryId
        expanded = openPlayer
        val target = if (openPlayer) 1f else 0f
        if (MotionSystem.reducedMotion()) {
            progress = target
            settle = null
            return
        }
        settle = scope.launch {
            animate(progress, target, initialVelocity = velocity,
                animationSpec = MotionSystem.spatial(visibilityThreshold = 0.001f)) { value, _ ->
                progress = value.coerceIn(0f, 1f)
            }
            settle = null
        }
    }
    collapsePlayer = { if (expanded) moveTo(false) }
    LaunchedEffect(mediaLoaded) {
        if (!mediaLoaded) {
            settle?.cancel()
            expanded = false
            progress = 0f
            if (route == "queue" || route == "lyrics") back()
        }
    }
    // Continuous player progress is kept in state objects and read only inside layer/layout/draw
    // lambdas or in the isolated player overlay. Reading it here made every frame invalidate the
    // navigation root (and therefore Home, with all its cards and artwork).
    val pState = remember(mediaLoaded, belongsHere, browseVisible, imeVisible) {
        derivedStateOf { if (mediaLoaded && belongsHere && browseVisible && !imeVisible) progress else 0f }
    }
    val playerContentHidden by remember(pState) { derivedStateOf { pState.value >= .90f } }
    val artistBarsMixState = remember(pState) {
        derivedStateOf { ((pState.value - .94f) / .06f).coerceIn(0f, 1f) }
    }
    val topColorState = remember(
        pState, route, queueOverlayVisible, playerTones, artistHero, editorialPhotoVisible,
        editorialTones, frame, artistBarsMixState
    ) {
        derivedStateOf {
            val p = pState.value
            when {
                // The queue paints its own full-screen gradient; the system-bar area must match its top,
                // not the player frame that is still behind the queue transition.
                route == "queue" || queueOverlayVisible -> playerTones.container
                artistHero -> artistBarTopColor(
                    photoVisible = editorialPhotoVisible,
                    editorialSurface = editorialTones?.surface ?: Color(0xFF474747),
                    playerMix = artistBarsMixState.value
                )
                route == "lyrics" -> frame.container
                else -> lerp(frame.surface, playerTones.surface, p)
            }
        }
    }
    val lifted = browseVisible || route == "settings" || route == "onboarding" ||
        route == "listening-insights" || route == "local-files" || route == "audio-sources" || route == "muzo-data" || route == "sound-transitions" || route == "youtube-music-source" || route == "scrobbling"
    val systemInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val (statusInset, navigationInset) = continuityInsets(systemInsets, lifted)
    var footerHeight by remember { mutableIntStateOf(0) }
    val lowerTint = contextualEdge(frame.surface, playerTones.container, mediaLoaded && !hasDetailContext)
    val bottomColorState = remember(pState, lowerTint, playerTones) {
        derivedStateOf { lerp(lowerTint, playerTones.surface, pState.value) }
    }
    val request = FloatingVisibilityRequest(selected, mediaLoaded, imeVisible, pState)
    // Option A: the unified dock stays fixed. Scroll never collapses the mini player into a bubble.
    val navigationWidthPx = remember { mutableIntStateOf(0) }
    AppScaffold(window, topColorState, bottomColorState, liftVertical = lifted, request = request) { floating ->
        val footerExpected = floating.hasFooter
        val targetFooterPadding = if (!footerExpected) 0.dp else with(density) { footerHeight.toDp() }
        val footerPadding by animateDpAsState(
            targetValue = targetFooterPadding,
            animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(220, easing = MotionSystem.easeOut),
            label = "footer-padding"
        )
        val protectionProvider = remember(floating.navigationOpacity) {
            { floating.navigationOpacity.value }
        }
        val continuityModeForFrame by remember(pState, continuityMode) {
            derivedStateOf { if (pState.value >= .96f) ContinuityMode.Off else continuityMode }
        }
        val decorativeMotionAllowed by remember(pState, route) {
            derivedStateOf { pState.value < .96f || route == "queue" || route == "lyrics" }
        }
        val continuity = SurfaceContinuity(
            continuityModeForFrame, statusInset, navigationInset,
            footerPadding, frame.surface, lowerTint, hero = artistHero, keyboard = imeVisible,
            miniPlayer = floating.miniPlayer,
            floatingProtection = 1f, glassSupported = supportsFloatingGlass(),
            floatingProtectionProvider = protectionProvider
        )
        CompositionLocalProvider(
            LocalSurfaceContinuity provides continuity,
            LocalDecorativeMotionAllowed provides decorativeMotionAllowed
        ) {
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
            val viewport = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
            val playerArtDecodePx = remember { artworkRequestSize(viewport.width) }
            val travel = (viewport.height * .78f).coerceAtLeast(1f)
            var rootOffset by remember { mutableStateOf(Offset.Zero) }
            var miniPrimary by remember { mutableStateOf<Rect?>(null) }
            var expandedPrimary by remember { mutableStateOf<Rect?>(null) }
            var miniBounds by remember { mutableStateOf<Rect?>(null) }
            var miniCover by remember { mutableStateOf<Rect?>(null) }
            var miniTitle by remember { mutableStateOf<Rect?>(null) }
            var fullCover by remember { mutableStateOf<Rect?>(null) }
            var fullTitle by remember { mutableStateOf<Rect?>(null) }
            var dragOrigin by remember { mutableStateOf(false) }
            val isSettling by rememberUpdatedState(settle != null)
            val beginDrag by rememberUpdatedState {
                settle?.cancel()
                settle = null
                dragOrigin = expanded && owner == entryId
                owner = entryId
            }
            val dragBy by rememberUpdatedState<(Float) -> Unit>({ delta ->
                progress = (progress - delta / travel).coerceIn(0f, 1f)
            })
            val releaseDrag by rememberUpdatedState<(Float, Boolean) -> Unit>({ velocity, cancelled ->
                val fractionVelocity = -velocity / travel
                val target = playerSettleTarget(progress, fractionVelocity, dragOrigin, cancelled)
                moveTo(target, if (cancelled) 0f else fractionVelocity)
            })
            val playerHaptics = LocalHapticFeedback.current
            val playerHapticView = LocalView.current
            val gesture = Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val velocity = VelocityTracker()
                    var distance = 0f
                    var lastMove = down.uptimeMillis
                    var initialDelta = 0f
                    val interrupted = isSettling
                    val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, over ->
                        initialDelta = over
                        change.consume()
                    } ?: return@awaitEachGesture

                    beginDrag()
                    var thresholdArmed = false
                    fun updateThreshold() {
                        val threshold = if (dragOrigin) 1f - PlayerCloseCommitFraction else PlayerOpenCommitFraction
                        val armed = if (dragOrigin) progress <= threshold else progress >= threshold
                        if (armed != thresholdArmed) {
                            thresholdArmed = armed
                            if (armed) playerHaptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            else performSwipeDeactivateHaptic(playerHapticView, playerHaptics)
                        }
                    }
                    velocity.addPosition(start.uptimeMillis, Offset.Zero)
                    fun update(change: PointerInputChange, delta: Float) {
                        distance += delta
                        lastMove = change.uptimeMillis
                        velocity.addPosition(lastMove, Offset(0f, distance))
                        dragBy(delta)
                        updateThreshold()
                    }
                    if (initialDelta != 0f) update(start, initialDelta)
                    val completed = verticalDrag(start.id) { change ->
                        val delta = change.positionChange().y
                        change.consume()
                        update(change, delta)
                    }
                    val speed = if (SystemClock.uptimeMillis() - lastMove < 100L) velocity.calculateVelocity().y else 0f
                    val cancelled = !completed || (interrupted && distance == 0f)
                    val target = playerSettleTarget(progress, -speed / travel, dragOrigin, cancelled)
                    if (!cancelled && target != dragOrigin) {
                        playerHaptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    releaseDrag(speed, cancelled)
                }
            }
            val artworkSharedState = remember(pState) {
                derivedStateOf { pState.value > 0f && pState.value < 1f && miniCover != null && fullCover != null }
            }
            val sharedControl = false
            val emphasizedEnter = remember { CubicBezierEasing(0.23f, 1f, 0.32f, 1f) }
            val emphasizedExit = remember { CubicBezierEasing(0.23f, 1f, 0.32f, 1f) }
            val targetAccent = remember(playerTones, mediaLoaded, isAppLightTheme) { screenAccent(playerTones, mediaLoaded) }
            val screenAccentColor by animateColorAsState(targetAccent, MotionSystem.tweenSpec(MotionSystem.color), label = "acento da tela")
            val screenTones = remember(screenAccentColor, isAppLightTheme, isHighContrast) {
                screenTonesFor(Neutral, screenAccentColor)
            }
            Box(Modifier.fillMaxSize().onGloballyPositioned { rootOffset = it.positionInRoot() }) {
                Box(Modifier.fillMaxSize().then(
                    if (playerContentHidden) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier
                )) {
                    CompositionLocalProvider(
                        LocalScreenAccent provides screenAccentColor,
                        LocalScreenTones provides screenTones,
                        LocalEditorialPhoto provides publishEditorialPhoto
                    ) {
                    SharedTransitionLayout(Modifier.fillMaxSize()) {
                        val transition = this
                        val showOnboardingOnStart = remember {
                            fixture == null && !PlaybackProbe.enabled && !OnboardingPrefs.isCompleted(activity)
                        }
                        fun isOverlayRoute(r: String) = r == "queue" || r == "lyrics"
                        fun isUtilitySheetRoute(r: String) = r == "settings" || r == "ytm-login" || r == "onboarding" || r == "listening-insights" || r == "local-files" || r == "audio-sources" || r == "muzo-data" || r == "sound-transitions" || r == "youtube-music-source" || r == "scrobbling"
                        NavHost(
                            nav, startDestination = when {
                                debugStartRoute != null -> debugStartRoute
                                fixture in listOf("loading", "skeleton", "empty", "error", "partial", "unavailable", "album", "playlist", "playlist-paged") -> "fixture"
                                fixture in listOf("lyrics-plain", "lyrics-missing") -> "lyrics"
                                showOnboardingOnStart -> "onboarding"
                                else -> "catalog/0"
                            },
                            enterTransition = {
                                val target = targetState.destination.route.orEmpty()
                                val source = initialState.destination.route.orEmpty()
                                val srcTab = source.removePrefix("tab/").toIntOrNull()
                                val dstTab = target.removePrefix("tab/").toIntOrNull()
                                when {
                                    MotionSystem.reducedMotion() -> EnterTransition.None
                                    isOverlayRoute(target) ->
                                        slideInVertically(tween(240, easing = emphasizedEnter)) { it / 4 } +
                                            fadeIn(tween(180, easing = emphasizedEnter))
                                    isUtilitySheetRoute(target) ->
                                        slideInHorizontally(tween(240, easing = emphasizedEnter)) { it * forwardDirection }
                                    srcTab != null && dstTab != null -> EnterTransition.None
                                    else ->
                                        slideInHorizontally(tween(240, easing = emphasizedEnter)) { (it * 0.24f).roundToInt() * forwardDirection } +
                                            fadeIn(tween(180, easing = emphasizedEnter))
                                }
                            },
                            exitTransition = {
                                val target = targetState.destination.route.orEmpty()
                                val source = initialState.destination.route.orEmpty()
                                val srcTab = source.removePrefix("tab/").toIntOrNull()
                                val dstTab = target.removePrefix("tab/").toIntOrNull()
                                when {
                                    MotionSystem.reducedMotion() -> ExitTransition.None
                                    isOverlayRoute(target) ->
                                        ExitTransition.KeepUntilTransitionsFinished
                                    isUtilitySheetRoute(target) ->
                                        slideOutHorizontally(tween(240, easing = emphasizedEnter)) { -it * forwardDirection / 6 } +
                                            fadeOut(tween(240, easing = LinearEasing), targetAlpha = 0.88f)
                                    srcTab != null && dstTab != null -> ExitTransition.None
                                    else ->
                                        slideOutHorizontally(tween(200, easing = emphasizedExit)) { -(it * 0.08f).roundToInt() * forwardDirection } +
                                            fadeOut(tween(180, easing = emphasizedExit), targetAlpha = 0.88f)
                                }
                            },
                            popEnterTransition = {
                                val target = targetState.destination.route.orEmpty()
                                val source = initialState.destination.route.orEmpty()
                                val srcTab = source.removePrefix("tab/").toIntOrNull()
                                val dstTab = target.removePrefix("tab/").toIntOrNull()
                                when {
                                    MotionSystem.reducedMotion() -> EnterTransition.None
                                    isOverlayRoute(source) ->
                                        fadeIn(tween(160, easing = emphasizedEnter))
                                    isUtilitySheetRoute(source) ->
                                        slideInHorizontally(tween(200, easing = emphasizedEnter)) { -it * forwardDirection / 6 } +
                                            fadeIn(tween(180, easing = LinearEasing), initialAlpha = 0.88f)
                                    srcTab != null && dstTab != null -> EnterTransition.None
                                    else ->
                                        slideInHorizontally(tween(200, easing = emphasizedEnter)) { -(it * 0.08f).roundToInt() * forwardDirection } +
                                            fadeIn(tween(180, easing = emphasizedEnter), initialAlpha = 0.88f)
                                }
                            },
                            popExitTransition = {
                                val target = targetState.destination.route.orEmpty()
                                val source = initialState.destination.route.orEmpty()
                                val srcTab = source.removePrefix("tab/").toIntOrNull()
                                val dstTab = target.removePrefix("tab/").toIntOrNull()
                                when {
                                    MotionSystem.reducedMotion() -> ExitTransition.None
                                    isOverlayRoute(source) ->
                                        slideOutVertically(tween(180, easing = emphasizedExit)) { it / 4 } +
                                            fadeOut(tween(150))
                                    isUtilitySheetRoute(source) ->
                                        slideOutHorizontally(tween(190, easing = emphasizedExit)) { it * forwardDirection }
                                    srcTab != null && dstTab != null -> ExitTransition.None
                                    else ->
                                        slideOutHorizontally(tween(180, easing = emphasizedExit)) { (it * 0.20f).roundToInt() * forwardDirection } +
                                            fadeOut(tween(150))
                                }
                            }
                        ) {
                            for (tab in tabs.indices) navigation(startDestination = "tab/$tab", route = "catalog/$tab") {
                            composable("tab/$tab") {
                                Box(Modifier.fillMaxSize().background(Neutral.surface)) {
                                CompositionLocalProvider(LocalArtworkTransition provides ArtworkTransition(transition, this@composable)) {
                                    when (tab) {
                                        0 -> if (fixture == "home" || fixture == "home-empty") Home(open, { model.play(model.catalog.tracksFor(it)) }, catalog = model.catalog,
                                            sections = listOf(HomeSection.Tracks, HomeSection.Genres, HomeSection.Releases, HomeSection.Artists),
                                            records = model.catalog.records.take(3),
                                            recommendations = if (fixture == "home-empty") emptyList() else DemoFixtures(model.catalog).run { listOf(longTitle, missingArtwork, blue) },
                                            playTrack = { model.play(listOf(it)) })
                                        else {
                                            val activity = LocalActivity.current
                                            LaunchedEffect(Unit) {
                                                // The local Home is usable before the authenticated refresh finishes.
                                                withFrameNanos { }
                                                withFrameNanos { }
                                                (activity as? MainActivity)?.reportHomeReadyOnce()
                                            }
                                            val history by model.listeningHistory.collectAsStateWithLifecycle()
                                            val favorites by model.savedTracks.collectAsStateWithLifecycle()
                                            val market by model.market.collectAsStateWithLifecycle()
                                            val rhythms by model.rhythms.collectAsStateWithLifecycle()
                                            val signedInState = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value
                                            val remoteScope by model.remoteSessionScope.collectAsStateWithLifecycle()
                                            var homeFeed by remember(remoteScope) { mutableStateOf(model.lastHomeFeed) }
                                            var selectedTheme by rememberSaveable(remoteScope) { mutableStateOf("") }
                                            var themeFeed by remember(remoteScope) { mutableStateOf<RemoteHomeFeed?>(null) }
                                            var themeLoading by remember(remoteScope) { mutableStateOf(false) }
                                            var refreshing by remember { mutableStateOf(false) }
                                            var homeSheetTrack by remember { mutableStateOf<Track?>(null) }
                                            val accountProfile by model.accountProfile.collectAsStateWithLifecycle()
                                            val homeModuleOrder by model.homeModuleOrder.collectAsStateWithLifecycle()
                                            val hiddenHomeModules by model.hiddenHomeModules.collectAsStateWithLifecycle()
                                            val sessionSignedIn = model.ytmSession?.signedIn?.collectAsStateWithLifecycle()?.value == true
                                            LaunchedEffect(sessionSignedIn) {
                                                model.refreshAccountProfile(sessionSignedIn)
                                            }
                                            val geminiConfigured by model.geminiConfigured.collectAsStateWithLifecycle()
                                            val aiDiscoveryTracks by model.aiDiscoveryTracks.collectAsStateWithLifecycle()
                                            var basedOnTracks by remember(remoteScope) { mutableStateOf(model.lastBasedOnTracks) }
                                            var basedOnArtist by remember(remoteScope) { mutableStateOf<RemoteArtistPage?>(null) }
                                            var accountHistory by remember(remoteScope) { mutableStateOf(model.lastAccountHistory) }
                                            LaunchedEffect(remoteScope) {
                                                if (homeFeed.shelves.isEmpty() || accountHistory.isEmpty() || basedOnTracks.isEmpty()) {
                                                    val (cachedFeed, cachedBased, cachedHist) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                        Triple(
                                                            model.homeFeedCache.load(remoteScope),
                                                            model.homeFeedCache.loadTracks(remoteScope, "based_on"),
                                                            model.homeFeedCache.loadTracks(remoteScope, "account_history")
                                                        )
                                                    }
                                                    if (cachedFeed != null && homeFeed.shelves.isEmpty()) {
                                                        homeFeed = cachedFeed
                                                        model.lastHomeFeed = cachedFeed
                                                    }
                                                    if (cachedBased.isNotEmpty() && basedOnTracks.isEmpty()) {
                                                        basedOnTracks = cachedBased
                                                        model.lastBasedOnTracks = cachedBased
                                                    }
                                                    if (cachedHist.isNotEmpty() && accountHistory.isEmpty()) {
                                                        accountHistory = cachedHist
                                                        model.lastAccountHistory = cachedHist
                                                    }
                                                }
                                            }
                                            val mergedHistory = remember(history, accountHistory) { (history + accountHistory).distinctBy(Track::id) }
                                            val recentListens = remember(history, accountHistory) {
                                                buildListenAgain(history, accountHistory, limit = 5)
                                            }
                                            val topOfMonth = remember(history, favorites, accountHistory) {
                                                model.playStats.topOfMonthSummary(history, favorites, accountHistory)
                                            }
                                            val retrospective = remember(history, favorites, accountHistory, homeFeed.quickPicks) {
                                                model.playStats.retrospectiveSummary(history, favorites, accountHistory, homeFeed.quickPicks)
                                            }
                                            LaunchedEffect(topOfMonth, retrospective) {
                                                model.personalMixes["top-month"] = topOfMonth
                                                model.personalMixes["rewind"] = retrospective
                                            }
                                            val seedTrack = (mergedHistory + favorites).firstOrNull { it.id.startsWith(YTM_PREFIX) }
                                            val seedArtistName = (mergedHistory + favorites).flatMap(Track::artists).firstOrNull(String::isNotBlank)
                                            val lifecycle = LocalLifecycleOwner.current.lifecycle
                                            LaunchedEffect(signedInState, lifecycle, remoteScope) {
                                                if (!model.realPlayback) return@LaunchedEffect
                                                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                                    // The provider owns freshness (including language/market and
                                                    // stale-while-revalidate); the screen never extends it on a hit.
                                                    val fresh = model.youtube?.homeFeed()
                                                    if (fresh != null && (fresh.shelves.isNotEmpty() || fresh.chips.isNotEmpty())) {
                                                        homeFeed = fresh
                                                        model.lastHomeFeed = fresh
                                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                            model.homeFeedCache.save(remoteScope, fresh)
                                                        }
                                                        // 2-page background continuation prefetch buffer: page 1 renders immediately,
                                                        // then up to 2 continuation pages merge incrementally into state and disk cache.
                                                        mergeHomeContinuations(
                                                            initial = fresh,
                                                            maxPages = 2,
                                                            fetch = { token -> model.youtube?.homeContinuation(token) },
                                                            onMerged = { merged ->
                                                                homeFeed = merged
                                                                model.lastHomeFeed = merged
                                                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                    model.homeFeedCache.save(remoteScope, merged)
                                                                }
                                                            }
                                                        )
                                                    }
                                                    val remoteHistory = model.youtube?.accountHistory().orEmpty()
                                                    if (remoteHistory.isNotEmpty()) {
                                                        accountHistory = remoteHistory
                                                        model.lastAccountHistory = remoteHistory
                                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                            model.homeFeedCache.saveTracks(remoteScope, "account_history", remoteHistory)
                                                        }
                                                    }
                                                }
                                            }
                                            val discoverySeeds = remember(topOfMonth.tracks, favorites, accountHistory, history) {
                                                (listOfNotNull(
                                                    topOfMonth.tracks.firstOrNull(),
                                                    favorites.firstOrNull(),
                                                    accountHistory.firstOrNull(),
                                                    history.firstOrNull()
                                                ) + favorites.take(2) + accountHistory.take(3))
                                                    .filter { it.id.startsWith(YTM_PREFIX) }
                                                    .distinctBy(Track::id)
                                            }
                                            val discoveryKey = discoverySeeds.take(3).joinToString(",") { it.id }
                                            LaunchedEffect(discoveryKey, seedArtistName, remoteScope) {
                                                if (!model.realPlayback) return@LaunchedEffect
                                                val youtube = model.youtube ?: return@LaunchedEffect
                                                if (discoverySeeds.isNotEmpty()) {
                                                    val exclude = (history.take(12) + accountHistory.take(8)).mapTo(mutableSetOf(), Track::id)
                                                    val recs = youtube.curatedRecommendations(discoverySeeds, excludeIds = exclude, limit = 10)
                                                    if (recs.isNotEmpty()) {
                                                        basedOnTracks = recs
                                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                            model.homeFeedCache.saveTracks(remoteScope, "based_on", recs)
                                                        }
                                                    }
                                                }
                                                if (seedArtistName != null && basedOnArtist == null) {
                                                    val directId = seedTrack?.id?.let(youtube::artistIdFor)
                                                    val res = if (directId != null) youtube.artistPage(directId)
                                                        else youtube.resolveArtistPageByName(seedArtistName)
                                                    basedOnArtist = (res as? CatalogResult.Success)?.items?.singleOrNull()
                                                }
                                            }
                                            LaunchedEffect(selectedTheme, remoteScope) {
                                                if (!model.realPlayback || selectedTheme.isBlank()) {
                                                    themeFeed = null
                                                    themeLoading = false
                                                    return@LaunchedEffect
                                                }
                                                themeLoading = true
                                                val youtube = model.youtube
                                                val chipParams = homeFeed.chips.firstOrNull { it.label == selectedTheme }?.params
                                                themeFeed = if (youtube == null) null
                                                    else if (chipParams != null) youtube.homeFeed(chipParams)
                                                    else youtube.themeFeed(selectedTheme)
                                                themeLoading = false
                                            }
                                            val locale = LocalConfiguration.current.locales[0]
                                            val recentArtistsForAi = remember(mergedHistory, favorites) {
                                                (mergedHistory + favorites).map { it.artistLabel }.filter(String::isNotBlank).distinct().take(10)
                                            }
                                            LaunchedEffect(geminiConfigured, recentArtistsForAi.take(4)) {
                                                if (geminiConfigured && model.realPlayback && recentArtistsForAi.isNotEmpty()) {
                                                    model.loadAiDiscovery(recentArtistsForAi, locale.toLanguageTag())
                                                }
                                            }
                                            val marketLabel = market.takeIf(String::isNotEmpty)
                                                ?.let { java.util.Locale.Builder().setRegion(it).build().getDisplayCountry(locale) }
                                            val radioSource = PlayingFrom(stringResource(R.string.radio))
                                            Home(open, { model.play(model.catalog.tracksFor(it)) },
                                                sections = if (model.realPlayback) listOf(HomeSection.Tracks, HomeSection.Releases, HomeSection.Mixes, HomeSection.Artists)
                                                    else listOf(HomeSection.Recent, HomeSection.Releases, HomeSection.Mixes, HomeSection.Artists),
                                                catalog = model.catalog, recommendations = mergedHistory.take(8),
                                                listenedTracks = recentListens,
                                                playTrack = { model.play(listOf(it)) }, realPlayback = model.realPlayback,
                                                signedIn = signedInState,
                                                pilot = model.remote != null, trending = model.trending.collectAsStateWithLifecycle().value,
                                                retryTrending = model::refreshTrending, marketLabel = marketLabel,
                                                rhythms = rhythms,
                                                toggleRhythm = model::toggleRhythm,
                                                openRemoteRecord = { record ->
                                                    model.remoteRecords[record.id] = record
                                                    open("mb-record/${record.id}")
                                                },
                                                homeFeed = if (selectedTheme.isNotBlank() && themeFeed != null) themeFeed!! else homeFeed,
                                                ambientAccent = screenAccentColor,
                                                openYtmAlbum = { record ->
                                                    model.remoteRecords[record.id] = record
                                                    open("ytm-album/${record.id}")
                                                },
                                                openYtmPlaylist = { record ->
                                                    model.remoteRecords[record.id] = record
                                                    open("ytm-playlist/${record.id}")
                                                },
                                                playYtmPlaylist = { record ->
                                                    scope.launch {
                                                        val res = model.youtube?.playlist(record.id) as? CatalogResult.Success
                                                        val tracks = res?.items?.singleOrNull()?.entries?.map(TrackEntry::track).orEmpty()
                                                        if (tracks.isNotEmpty()) model.playFrom(PlayingFrom.of(record.name, "ytm-playlist/${record.id}"), tracks)
                                                        else {
                                                            model.remoteRecords[record.id] = record
                                                            open("ytm-playlist/${record.id}")
                                                        }
                                                    }
                                                },
                                                openYtmArtist = { record ->
                                                    model.remoteRecords[record.id] = record
                                                    open("ytm-artist/${record.id}")
                                                },
                                                basedOnTracks = basedOnTracks,
                                                basedOnArtist = basedOnArtist,
                                                selectedTheme = selectedTheme,
                                                themeLoading = themeLoading,
                                                onSelectTheme = { selectedTheme = it },
                                                homeChips = homeFeed.chips,
                                                activeTrackId = if (mediaLoaded) playback.track.id else null,
                                                isPlaying = playback.playing,
                                                onTrackLongPress = { homeSheetTrack = it },
                                                onQuickRadio = {
                                                    val seeds = (discoverySeeds.shuffled() + homeFeed.quickPicks.shuffled()).distinctBy(Track::id)
                                                    if (seeds.isNotEmpty()) {
                                                        scope.launch {
                                                            val curated = model.youtube?.curatedRecommendations(seeds, limit = 15).orEmpty()
                                                            val seed = listOf(seeds.first())
                                                            val excluded = model.dislikedTrackIds.value + model.sessionEarlySkippedIds.value
                                                            val station = seed + curated.uniqueSuggestions(existing = seed, excludedIds = excluded)
                                                            model.playFrom(radioSource, station)
                                                        }
                                                    }
                                                },
                                                refreshing = refreshing,
                                                onRefresh = {
                                                    if (!refreshing) scope.launch {
                                                        refreshing = true
                                                        val youtube = model.youtube
                                                        if (youtube != null) {
                                                            if (selectedTheme.isNotBlank()) {
                                                                val chipParams = homeFeed.chips.firstOrNull { it.label == selectedTheme }?.params
                                                                themeFeed = if (chipParams != null) youtube.homeFeed(chipParams, forceRefresh = true)
                                                                    else youtube.themeFeed(selectedTheme)
                                                            } else {
                                                                val fresh = youtube.homeFeed(forceRefresh = true)
                                                                if (fresh.shelves.isNotEmpty() || fresh.chips.isNotEmpty()) {
                                                                    homeFeed = fresh
                                                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                        model.homeFeedCache.save(remoteScope, fresh)
                                                                    }
                                                                }
                                                                val remoteHist = youtube.accountHistory()
                                                                if (remoteHist.isNotEmpty()) {
                                                                    accountHistory = remoteHist
                                                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                        model.homeFeedCache.saveTracks(remoteScope, "account_history", remoteHist)
                                                                    }
                                                                }
                                                                if (discoverySeeds.isNotEmpty()) {
                                                                    val exclude = (history.take(12) + accountHistory.take(8)).mapTo(mutableSetOf(), Track::id)
                                                                    val recs = youtube.curatedRecommendations(discoverySeeds.shuffled(), excludeIds = exclude, limit = 10)
                                                                    if (recs.isNotEmpty()) {
                                                                        basedOnTracks = recs
                                                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                            model.homeFeedCache.saveTracks(remoteScope, "based_on", recs)
                                                                        }
                                                                    }
                                                                }
                                                                if (geminiConfigured && recentArtistsForAi.isNotEmpty()) {
                                                                    model.loadAiDiscovery(recentArtistsForAi, locale.toLanguageTag(), forceRefresh = true)
                                                                }
                                                            }
                                                        }
                                                        refreshing = false
                                                    }
                                                },
                                                favoriteTracks = favorites,
                                                topOfMonth = topOfMonth,
                                                retrospective = retrospective,
                                                playQueue = { model.play(it) },
                                                onOpenStation = { spec ->
                                                    model.stationSpecs[spec.id] = spec
                                                    open("station/${spec.id}")
                                                },
                                                aiDiscoveryTracks = aiDiscoveryTracks,
                                                accountProfile = accountProfile,
                                                homeModuleOrder = homeModuleOrder,
                                                hiddenHomeModules = hiddenHomeModules,
                                                onMoveHomeModule = model::moveHomeModule,
                                                onToggleHomeModule = model::toggleHomeModule,
                                                onResetHomeLayout = model::resetHomeLayout)
                                            homeSheetTrack?.let { sheetTrack ->
                                                val sheetTones = tones(sheetTrack.record.takeIf { it.artworkUrl != null })
                                                TrackActionsSheet(
                                                    track = sheetTrack,
                                                    model = model,
                                                    saved = saved,
                                                    colors = sheetTones,
                                                    open = open,
                                                    onDismiss = { homeSheetTrack = null }
                                                )
                                            }
                                        }
                                        1 -> PodcastsScreen(model, playback, open)
                                        2 -> Search(model, playback, saved, open)
                                        3 -> Library(model, playback, saved, open)
                                    }
                                }
                                }
                            }
                            for (kind in listOf("record", "artist")) composable("catalog/$tab/$kind/{id}") { screen ->
                                val record = model.catalog.records.firstOrNull { it.id == screen.arguments?.getString("id") }
                                if (record != null) {
                                    CompositionLocalProvider(LocalArtworkTransition provides ArtworkTransition(transition, this)) {
                                        Detail(record, kind == "artist", model, playback, saved, back, open, frame)
                                    }
                                } else UnavailableTrackDetail(back)
                            }
                            for (kind in listOf("mb-record", "mb-artist")) composable("catalog/$tab/$kind/{id}") { screen ->
                                CompositionLocalProvider(
                                    LocalArtworkTransition provides ArtworkTransition(transition, this),
                                    LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                ) {
                                    RemoteDetail(screen.arguments?.getString("id").orEmpty(), kind == "mb-artist", model, back, open, Neutral)
                                }
                            }
                            for (kind in listOf("ytm-playlist", "ytm-album")) composable("catalog/$tab/$kind/{id}") { screen ->
                                screen.arguments?.getString("id")?.let { id ->
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        RemotePlaylistScreen(id, model, playback, saved, back, album = kind == "ytm-album", open = open)
                                    }
                                }
                            }
                            composable("catalog/$tab/ytm-artist/{id}") { screen ->
                                screen.arguments?.getString("id")?.let { id ->
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        RemoteArtistScreen(id, model, playback, saved, back, open)
                                    }
                                }
                            }
                            composable("catalog/$tab/ytm-podcast/{id}") { screen ->
                                screen.arguments?.getString("id")?.let { id ->
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        PodcastShowScreen(id, model, playback, saved, back, open)
                                    }
                                }
                            }
                            composable("catalog/$tab/podcast-episode/{id}") { screen ->
                                screen.arguments?.getString("id")?.let { rawId ->
                                    val decodedId = android.net.Uri.decode(rawId)
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        PodcastEpisodeDetailScreen(decodedId, model, playback, saved, back, open)
                                    }
                                }
                            }
                            composable("catalog/$tab/personal-mix/{kind}") { screen ->
                                val key = screen.arguments?.getString("kind").orEmpty()
                                val kind = if (key == "top-month") PersonalMixKind.TopMonth else PersonalMixKind.Rewind
                                val title = stringResource(if (key == "top-month") R.string.home_top_month else R.string.home_retrospective)
                                val summary = model.personalMixes[key] ?: PersonalMixSummary(emptyList(), "")
                                CompositionLocalProvider(
                                    LocalArtworkTransition provides ArtworkTransition(transition, this),
                                    LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                ) {
                                    PersonalMixScreen(kind, title, summary, model, playback, saved, back, open)
                                }
                            }
                            composable("catalog/$tab/station/{id}") { screen ->
                                val id = screen.arguments?.getString("id").orEmpty()
                                val spec = model.stationSpecs[id]
                                if (spec != null) {
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        StationDetailScreen(spec, model, playback, saved, back, open)
                                    }
                                }
                            }
                            composable("catalog/$tab/genre/{id}") { screen ->
                                val id = screen.arguments?.getString("id").orEmpty()
                                val spec = model.genreSpecs[id]
                                if (spec != null) {
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        GenreDetailScreen(spec, model, playback, saved, back, open)
                                    }
                                }
                            }
                            composable("catalog/$tab/local-playlist/{id}") { screen ->
                                screen.arguments?.getString("id")?.toLongOrNull()?.let { id ->
                                    CompositionLocalProvider(
                                        LocalArtworkTransition provides ArtworkTransition(transition, this),
                                        LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                    ) {
                                        LocalPlaylistScreen(id, model, playback, saved, back, open = open)
                                    }
                                }
                            }
                            composable("catalog/$tab/track-detail/{kind}/{id}") { screen ->
                                val id = screen.arguments?.getString("id")
                                val track = model.detailTracks[id] ?: playback.queue.firstOrNull { it.id == id }
                                if (track == null) UnavailableTrackDetail(back)
                                else CompositionLocalProvider(
                                    LocalArtworkTransition provides ArtworkTransition(transition, this),
                                    LocalEditorialTones provides if (screen.id == entry?.id) publishEditorialTones else ({})
                                ) {
                                    TrackDetails(track, screen.arguments?.getString("kind") == "artist",
                                        model, playback, saved, back, open)
                                }
                            }
                            composable("catalog/$tab/popular/{id}") { screen ->
                                val record = model.catalog.records.find { it.id == screen.arguments?.getString("id") }
                                if (record != null) CompositionLocalProvider(LocalArtworkTransition provides ArtworkTransition(transition, this)) {
                                    ArtistTracks(record, model, playback, saved, frame, back, open)
                                }
                            }
                            }
                            composable("settings") {
                                val session = model.ytmSession
                                val market by model.market.collectAsStateWithLifecycle()
                                val themeMode by model.themeMode.collectAsStateWithLifecycle()
                                val dynamicColorsEnabled by model.dynamicColorsEnabled.collectAsStateWithLifecycle()
                                val geminiConfigured by model.geminiConfigured.collectAsStateWithLifecycle()
                                val sponsorBlockEnabled by model.sponsorBlockEnabled.collectAsStateWithLifecycle()
                                AppLanguages.Settings(
                                    activity = activity,
                                    back = back,
                                    signedIn = session?.signedIn?.collectAsStateWithLifecycle()?.value,
                                    signIn = { open("ytm-login") },
                                    signOut = { model.signOut() },
                                    market = market,
                                    selectMarket = model::setMarket,
                                    themeMode = themeMode,
                                    selectTheme = model::setThemeMode,
                                    dynamicColorsEnabled = dynamicColorsEnabled,
                                    setDynamicColorsEnabled = model::setDynamicColorsEnabled,
                                    sponsorBlockEnabled = sponsorBlockEnabled,
                                    setSponsorBlockEnabled = model::setSponsorBlockEnabled,
                                    openListeningInsights = { open("listening-insights") },
                                    openLocalFiles = { open("local-files") },
                                    openAudioSources = { open("audio-sources") },
                                    openSoundTransitions = { open("sound-transitions") },
                                    openScrobbling = { open("scrobbling") },
                                    geminiConfigured = geminiConfigured,
                                    saveGeminiKey = model::saveGeminiKey,
                                    clearGeminiKey = model::clearGeminiKey,
                                    testGeminiKey = { candidate ->
                                        val k = candidate ?: model.geminiApiKey()
                                        if (k == null) false to "No key saved" else GeminiClient.testKeyDetailed(k)
                                    },
                                    accountProfile = model.accountProfile.collectAsStateWithLifecycle().value,
                                    openOnboarding = { open("onboarding") },
                                    model = model
                                )
                            }
                            composable("onboarding") {
                                val themeMode by model.themeMode.collectAsStateWithLifecycle()
                                val onboardingMarket by model.market.collectAsStateWithLifecycle()
                                val session = model.ytmSession
                                val signedInState = session?.signedIn?.collectAsStateWithLifecycle()?.value
                                val profile by model.accountProfile.collectAsStateWithLifecycle()
                                val initialAutoSync by model.syncAutoEnabled.collectAsStateWithLifecycle()
                                val initialHistory by model.syncHistoryEnabled.collectAsStateWithLifecycle()
                                LaunchedEffect(signedInState) {
                                    model.refreshAccountProfile(signedInState == true)
                                }
                                OnboardingScreen(
                                    activity = activity,
                                    themeMode = themeMode,
                                    selectTheme = model::setThemeMode,
                                    signedIn = signedInState,
                                    accountProfile = profile,
                                    market = onboardingMarket,
                                    marketChosen = model.marketChosen,
                                    selectMarket = model::setMarket,
                                    onConnectGoogle = { open("ytm-login") },
                                    revisiting = OnboardingPrefs.isCompleted(activity),
                                    initialAutoSync = initialAutoSync,
                                    initialHistory = initialHistory,
                                    onSaveSyncPreferences = model::setSyncPreferences,
                                    onFinish = {
                                        OnboardingPrefs.markCompleted(activity)
                                        if (!nav.popBackStack()) {
                                            nav.navigate("catalog/0") {
                                                popUpTo("onboarding") { inclusive = true }
                                            }
                                        }
                                    }
                                )
                            }
                            composable("ytm-login") { model.ytmSession?.let { YouTubeMusicLogin(it, back) } }
                            composable("listening-insights") { ListeningInsightsScreen(model, openExplore = { open("tab/2") }, back = back) }
                            composable("local-files") { LocalFilesScreen(model, back) }
                            composable("audio-sources") { AudioSourcesScreen(
                                model = model,
                                back = backTo("settings"),
                                openLocalFiles = { open("local-files") },
                                openYouTubeMusicSource = { open("youtube-music-source") },
                                openMuzoData = { open("muzo-data") }
                            ) }
                            composable("youtube-music-source") { YouTubeMusicSourceScreen(model, backTo("audio-sources")) }
                            composable("muzo-data") { MuzoDataScreen(model, backTo("audio-sources")) }
                            composable("sound-transitions") { SoundTransitionsScreen(model, backTo("settings")) }
                            composable("scrobbling") { ScrobblingScreen(model, back) }
                            composable("queue") { if (mediaLoaded) QueueScreen(model, playback, back) }
                            composable("lyrics") {
                                if (mediaLoaded) LyricsScreen(model, playback, { if (!nav.popBackStack()) open("tab/0") }, frame,
                                    when (fixture) {
                                        "lyrics-plain" -> LyricsPresentation.Plain
                                        "lyrics-missing" -> LyricsPresentation.Unavailable
                                        else -> null
                                    })
                            }
                            composable("fixture") {
                                DataReadinessScreen(fixture.orEmpty(), model, playback, { open("tab/0") })
                            }
                        }
                    }
                    }
                    var lastVisibleTab by remember { mutableIntStateOf(0) }
                    if (floating.tab != null) lastVisibleTab = floating.tab
                    androidx.compose.animation.AnimatedVisibility(
                        visible = footerExpected,
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        enter = if (MotionSystem.reducedMotion()) fadeIn(snap())
                            else slideInVertically(tween(260, easing = emphasizedEnter)) { it } + fadeIn(tween(200)),
                        exit = if (MotionSystem.reducedMotion()) fadeOut(snap())
                            else slideOutVertically(tween(220, easing = emphasizedExit)) { it } + fadeOut(tween(160))
                    ) {
                        val visibleTab = floating.tab ?: lastVisibleTab
                        val dockContext = if (isRootTab) Neutral else frame
                        Box(
                            Modifier.fillMaxWidth().padding(bottom = navigationInset)
                                .onSizeChanged { footerHeight = it.height }
                        ) {
                            ControlsInteractiveHost(floating.controlsInteractive) { interactive ->
                                val semantics = if (interactive && floating.tab != null) Modifier else
                                    Modifier.clearAndSetSemantics { hideFromAccessibility() }
                                val reducedFooterMotion = MotionSystem.reducedMotion()
                                val navWidthPx = navigationWidthPx.intValue.takeIf { it > 0 }
                                    ?: with(LocalDensity.current) { 240.dp.roundToPx() }
                                Box(
                                    Modifier.fillMaxWidth().graphicsLayer {
                                        alpha = floating.navigationOpacity.value
                                        if (!reducedFooterMotion) {
                                            val navEased = MotionSystem.easeOut.transform(pState.value.coerceIn(0f, 1f))
                                            translationY = navEased * 40.dp.toPx()
                                        }
                                    }.then(semantics),
                                    contentAlignment = Alignment.BottomCenter
                                ) {
                                    UnifiedBottomDock(
                                        model = model,
                                        playback = playback,
                                        context = dockContext,
                                        music = playerTones,
                                        rootContext = isRootTab,
                                        visibleTab = visibleTab,
                                        hasTrack = floating.miniPlayer,
                                        interactive = interactive && floating.tab != null,
                                        navigationOpacity = floating.navigationOpacity,
                                        pState = pState,
                                        onSelectTab = { tab ->
                                            if (interactive && floating.tab != null) {
                                                if (tab != visibleTab) selectTab(tab)
                                                else nav.popBackStack("tab/$tab", inclusive = false)
                                            }
                                        },
                                        onOpenPlayer = { moveTo(true) },
                                        gesture = gesture,
                                        artworkShared = artworkSharedState.value,
                                        onPanelBounds = { miniBounds = it },
                                        onCoverBounds = { miniCover = it },
                                        onTitleBounds = { miniTitle = it },
                                        onPrimaryBounds = { miniPrimary = it },
                                        sharedControl = sharedControl,
                                        navigationWidthPx = navWidthPx,
                                        navigationModifier = Modifier.onSizeChanged { navigationWidthPx.intValue = it.width }
                                    )
                                }
                            }
                        }
                    }
                }
                PlayerOverlayGate(pState) {
                    // Progress is consumed only in layout/draw/layer lambdas here. The overlay subtree
                    // composes once when mounted and does not restart on every animation frame.
                    PredictiveBackHandler(enabled = true) { backFlow ->
                        val start = progress
                        settle?.cancel()
                        settle = null
                        try {
                            backFlow.collect { event ->
                                progress = (start * (1f - event.progress * .35f)).coerceIn(0f, 1f)
                            }
                            moveTo(false)
                        } catch (_: CancellationException) {
                            moveTo(true)
                        }
                    }
                    val artworkShared by artworkSharedState
                    val panelClipModifier = remember {
                        Modifier.graphicsLayer {
                            val p = pState.value
                            val compact = miniBounds
                            if (compact != null && p < 1f) {
                                val panel = interpolateBounds(compact, Rect(rootOffset, viewport), p).translate(-rootOffset)
                                val corner = (FloatingTokens.miniRadius * (1f - p)).toPx()
                                shape = GenericShape { _, _ -> addRoundRect(RoundRect(panel, CornerRadius(corner))) }
                                clip = true
                            } else {
                                clip = false
                            }
                        }
                    }
                    val sharedArtLayout = remember {
                        Modifier.layout { measurable, constraints ->
                            val p = pState.value
                            val from = miniCover
                            val to = fullCover
                            if (from != null && to != null) {
                                val artwork = interpolateBounds(from, to, p)
                                val w = artwork.width.roundToInt().coerceAtLeast(1)
                                val h = artwork.height.roundToInt().coerceAtLeast(1)
                                val placeable = measurable.measure(Constraints.fixed(w, h))
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    placeable.place(
                                        artwork.left.roundToInt() - rootOffset.x.roundToInt(),
                                        artwork.top.roundToInt() - rootOffset.y.roundToInt()
                                    )
                                }
                            } else {
                                val placeable = measurable.measure(constraints)
                                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize().drawBehind {
                        val p = pState.value
                        val panel = miniBounds?.let { compact ->
                            interpolateBounds(compact, Rect(rootOffset, viewport), p).translate(-rootOffset)
                        }
                        if (panel != null) {
                            val radius = FloatingTokens.miniRadius * (1f - p)
                            drawRoundRect(
                                brush = Brush.verticalGradient(listOf(
                                    lerp(FloatingTokens.miniTop(playerTones), playerTones.surface, p),
                                    lerp(miniPlayerBase(playerTones), playerTones.surface, p)
                                )),
                                topLeft = panel.topLeft,
                                size = panel.size,
                                cornerRadius = CornerRadius(radius.toPx())
                            )
                        }
                    }) {
                    if (PlaybackProbe.enabled) SideEffect { PlaybackProbe.recordComposition("player") }
                    if (artworkShared) {
                        Box(Modifier.fillMaxSize().then(panelClipModifier)) {
                            // One reusable clip/layout for the moving art container, driven in draw/layout
                            // so the artwork and its image keep the same cache identity across the morph.
                            Box(
                                sharedArtLayout
                                    .graphicsLayer {
                                        clip = true
                                        shape = RoundedCornerShape(FloatingTokens.miniArtworkRadius * (1f - pState.value))
                                    }
                                    .then(gesture)
                                    .testTag("player-shared-cover")
                            ) {
                                Crossfade(
                                    playback.track.artwork to playback.track.record.artworkUrl,
                                    Modifier.fillMaxSize(),
                                    animationSpec = if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.color),
                                    label = "arte compartilhada"
                                ) { (art, url) ->
                                    PlaybackArtwork(art, Modifier.fillMaxSize(), 0.dp, playerTones, url, decodePx = playerArtDecodePx)
                                }
                                // The player's fixed bottom melt is suspended while shared; the same
                                // gradient travels in the art box and grows in from 0 to its full strength.
                                Box(
                                    Modifier.fillMaxWidth()
                                        .fillMaxHeight(0.54f)
                                        .align(Alignment.BottomCenter)
                                        .graphicsLayer { alpha = pState.value }
                                        .background(
                                            Brush.verticalGradient(
                                                0f to Color.Transparent,
                                                0.42f to playerTones.surface.copy(alpha = .46f),
                                                0.78f to playerTones.surface.copy(alpha = .92f),
                                                1f to playerTones.surface
                                            )
                                        )
                                )
                            }
                        }
                    }
                    // Queue and lyrics are full-screen overlays; the player underneath must stop its
                    // decorative wave and marquees while the visible route keeps its own motion.
                    CompositionLocalProvider(LocalDecorativeMotionAllowed provides (route != "queue" && route != "lyrics")) {
                        Player(
                            model, playback, saved, { moveTo(false) }, open, playerTones,
                            modifier = gesture,
                            panelClip = panelClipModifier,
                            progress = pState, sharedArtwork = artworkShared, drawBehindTop = lifted,
                            coverBounds = { fullCover = it }, titleBounds = { fullTitle = it },
                            primaryBounds = { expandedPrimary = it }, sharedPrimary = sharedControl,
                            openEpisodeSummary = { showPlayerEpisodeSummary = true },
                            openEpisodeSearch = { showPlayerExcerptSearch = true },
                            onQueueVisibilityChanged = { queueOverlayVisible = it }
                        )
                    }
                    }
                }
                if (artistHero && editorialPhotoVisible) {
                    val safeDrawing = WindowInsets.safeDrawing
                    val inset = with(density) { safeDrawing.getTop(density).toDp() }
                    if (inset > 0.dp) {
                        val scrimHeight = inset + 22.dp
                        val alpha = 1f - artistBarsMixState.value
                        val scrimBase = Color.Black
                        Box(Modifier.fillMaxWidth().height(scrimHeight).background(
                            Brush.verticalGradient(
                                0f to scrimBase.copy(alpha = .73f * alpha),
                                (inset.value / scrimHeight.value) to scrimBase.copy(alpha = .56f * alpha),
                                1f to Color.Transparent
                            )
                        ))
                    }
                }
            }
        }
    }
}
}

internal fun artistBarTopColor(photoVisible: Boolean, editorialSurface: Color, playerMix: Float): Color =
    if (photoVisible && playerMix <= 0f) Color.Black
    else lerp(editorialSurface, NeutralDark.surface, playerMix)

internal fun LayoutCoordinates.boundsInRoot(): Rect =
    Rect(positionInRoot(), Size(size.width.toFloat(), size.height.toFloat()))

internal fun interpolateBounds(start: Rect, end: Rect, p: Float): Rect = Rect(
    start.left + (end.left - start.left) * p,
    start.top + (end.top - start.top) * p,
    start.right + (end.right - start.right) * p,
    start.bottom + (end.bottom - start.bottom) * p
)

@Composable
private fun PlayerOverlayGate(progress: State<Float>, content: @Composable () -> Unit) {
    val active by remember(progress) { derivedStateOf { progress.value > 0f } }
    if (active) content()
}

@Composable
private fun ControlsInteractiveHost(controlsInteractive: State<Boolean>, content: @Composable (Boolean) -> Unit) {
    content(controlsInteractive.value)
}

@Composable
private fun Modifier.placeAt(rect: Rect): Modifier {
    val density = LocalDensity.current
    return absoluteOffset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
        .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
}

@Composable
private fun AppScaffold(
    window: Window, top: State<Color>, bottom: State<Color>, liftVertical: Boolean,
    request: FloatingVisibilityRequest,
    content: @Composable ColumnScope.(FloatingVisibility) -> Unit
) {
    val controller = remember(window) { WindowCompat.getInsetsController(window, window.decorView) }
    val darkStatus by remember(top) {
        derivedStateOf { contrast(Color.Black, top.value) >= contrast(Color.White, top.value) }
    }
    val darkNavigation by remember(bottom) {
        derivedStateOf { contrast(Color.Black, bottom.value) >= contrast(Color.White, bottom.value) }
    }
    LaunchedEffect(controller, darkStatus, darkNavigation) {
        controller.isAppearanceLightStatusBars = darkStatus
        controller.isAppearanceLightNavigationBars = darkNavigation
    }
    val systemInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val contentInsets = if (liftVertical) systemInsets.only(WindowInsetsSides.Horizontal)
        else systemInsets
    Column(
        Modifier.fillMaxSize()
            .drawBehind { drawRect(Brush.verticalGradient(listOf(top.value, bottom.value))) }
            .windowInsetsPadding(contentInsets)
            .imePadding()
    ) {
        content(request.resolve())
    }
}

@Composable
internal fun FloatingNavigation(
    selected: Int,
    context: Tones,
    music: Tones? = null,
    loaded: Boolean = music != null,
    enabled: Boolean = true,
    activeLabelCollapse: () -> Float = { 0f },
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val presence by animateFloatAsState(if (loaded) 1f else 0f, MotionSystem.tweenSpec(MotionSystem.color), label = "pigmento")
    val targetColors = FloatingTokens.navigationColors(context, music, presence)
    val navColors = key(isAppLightTheme) {
        val navColorSpec: androidx.compose.animation.core.AnimationSpec<Color> =
            if (MotionSystem.reducedMotion()) snap() else tween(MotionSystem.color)
        val s by animateColorAsState(targetColors.surface, navColorSpec, label = "nav-surface")
        val i by animateColorAsState(targetColors.ink, navColorSpec, label = "nav-ink")
        val sel by animateColorAsState(targetColors.selection, navColorSpec, label = "nav-selection")
        val selInk by animateColorAsState(targetColors.selectedInk, navColorSpec, label = "nav-selected-ink")
        FloatingTokens.NavigationColors(s, i, sel, selInk)
    }
    val surface = navColors.surface
    val ink = navColors.ink
    val selection = navColors.selection
    val selectedInk = navColors.selectedInk
    val continuity = LocalSurfaceContinuity.current
    val pillShape = RoundedCornerShape(RadiusTokens.pill)
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val labels = tabs.map { stringResource(it) }
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    val isDragging = dragIndex != null
    val activeIndex = dragIndex ?: selected
    val latestSelected by rememberUpdatedState(selected)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()
    val reduced = MotionSystem.reducedMotion()
    val outerPad = 4.dp
    val slotHeight = 52.dp
    val preferredSlotWidth = 58.dp
    val preferredCapsuleWidth = preferredSlotWidth * labels.size + outerPad * 2
    BoxWithConstraints(
        modifier.layout { measurable, constraints ->
            val width = preferredCapsuleWidth.coerceAtMost(constraints.maxWidth.toDp())
                .roundToPx().coerceAtLeast(constraints.minWidth)
            val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }.testTag("floating-navigation")
            .clip(pillShape)
            .tonalTranslucency(lerp(surface, ink, .02f), surface, continuity.navigationOpacity, tonalVeil = !continuity.floatingGlass, pill = true)
            .border(
                0.75.dp,
                Brush.verticalGradient(listOf(ink.copy(alpha = .11f), ink.copy(alpha = .04f))),
                pillShape
            )
            .padding(outerPad).selectableGroup()
    ) {
        val slotWidth = maxWidth / labels.size
        val starts = List(labels.size + 1) { idx -> slotWidth * idx }
        val indicatorSize = slotHeight.coerceAtMost(slotWidth)
        val indicatorInsetX = (slotWidth - indicatorSize) / 2f
        val pillOffsetAnim = remember {
            androidx.compose.animation.core.Animatable(with(density) { starts[selected].toPx() })
        }
        LaunchedEffect(selected, slotWidth, isDragging) {
            if (!isDragging) {
                val targetPx = with(density) { starts[selected].toPx() }
                if (reduced) pillOffsetAnim.snapTo(targetPx)
                else pillOffsetAnim.animateTo(targetPx, MotionSystem.spatialSpec())
            }
        }
        val dragScale by animateFloatAsState(
            if (isDragging && !reduced) 1.06f else 1f,
            MotionSystem.spatialSpec(),
            label = "nav-drag-scale"
        )
        val pillFill by animateColorAsState(
            if (isDragging) lerp(selection, selectedInk, .10f) else selection,
            MotionSystem.tweenSpec(160),
            label = "nav-pill-fill"
        )
        val pillRingAlpha by animateFloatAsState(
            if (isDragging) .24f else 0f,
            MotionSystem.tweenSpec(160),
            label = "nav-pill-ring"
        )
        Box(Modifier.fillMaxWidth().height(slotHeight).pointerInput(enabled, rtl, slotWidth, reduced) {
            if (!enabled) return@pointerInput
            val slotPx = with(density) { slotWidth.toPx() }
            fun updateDrag(position: Float, haptic: Boolean) {
                val fromStart = (if (rtl) size.width - position else position).coerceIn(0f, size.width.toFloat())
                val index = (fromStart / slotPx).toInt().coerceIn(0, labels.lastIndex)
                if (haptic && index != dragIndex) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                dragIndex = index
                val clamped = (fromStart - slotPx / 2f).coerceIn(0f, (size.width - slotPx).coerceAtLeast(0f))
                scope.launch { pillOffsetAnim.snapTo(clamped) }
            }
            fun settleTo(targetIndex: Int) {
                val targetPx = with(density) { starts[targetIndex].toPx() }
                scope.launch {
                    if (reduced) pillOffsetAnim.snapTo(targetPx)
                    else pillOffsetAnim.animateTo(targetPx, MotionSystem.spatialSpec())
                }
            }
            detectHorizontalDragGestures(
                onDragStart = { updateDrag(it.x, haptic = false) },
                onDragEnd = {
                    val target = dragIndex ?: latestSelected
                    dragIndex = null
                    if (target != latestSelected) latestOnSelect(target)
                    settleTo(target)
                },
                onDragCancel = {
                    dragIndex = null
                    settleTo(latestSelected)
                },
                onHorizontalDrag = { change, _ ->
                    change.consume()
                    updateDrag(change.position.x, haptic = true)
                }
            )
        }) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
                Box(
                    Modifier.offset { IntOffset((pillOffsetAnim.value + indicatorInsetX.toPx()).roundToInt(), 0) }
                        .size(indicatorSize)
                        .graphicsLayer {
                            scaleX = dragScale
                            scaleY = dragScale
                        }
                        .background(pillFill, pillShape)
                        .then(
                            when {
                                isHighContrast -> Modifier.border(1.5.dp, ink, pillShape)
                                pillRingAlpha > .01f -> Modifier.border(1.dp, selectedInk.copy(alpha = pillRingAlpha), pillShape)
                                else -> Modifier
                            }
                        )
                )
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                labels.forEachIndexed { index, label ->
                    val isSelected = index == activeIndex
                    val tint = if (isSelected) selectedInk else ink.copy(alpha = if (isHighContrast) 1f else .64f)
                    val tabScale by animateFloatAsState(
                        if (isDragging && isSelected && !reduced) 1.08f else 1f,
                        MotionSystem.spatialSpec(),
                        label = "nav-tab-scale-$index"
                    )
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clip(pillShape)
                            .selectable(index == selected, enabled = enabled, role = Role.Tab, onClick = {
                                if (index != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(index)
                            })
                            .semantics { contentDescription = label }
                            .graphicsLayer {
                                scaleX = tabScale
                                scaleY = tabScale
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isSelected) tabIconsSelected[index] else tabIconsOutlined[index],
                            null,
                            Modifier.size(24.dp),
                            tint
                        )
                    }
                }
            }
        }
    }
}

internal val UnifiedDockShapeDp = 28.dp
internal val UnifiedDockTabPillDp = 22.dp
internal val UnifiedDockMiniArtworkDp = 44.dp
internal val UnifiedDockMiniArtworkRadius = 10.dp
internal val UnifiedDockMiniRowHeight = 56.dp
internal val UnifiedDockWaveHeight = 48.dp
internal val UnifiedDockTabsHeight = 64.dp
internal val UnifiedDockMiniHeight = 104.dp
internal val UnifiedDockHorizontalMargin = 16.dp
internal val UnifiedDockBottomMargin = 8.dp
internal val UnifiedDockMaxWidth = 520.dp

internal data class UnifiedDockGeometry(
    val hasTrack: Boolean,
    val miniHeight: Dp,
    val dividerHeight: Dp,
    val tabsHeight: Dp,
    val gap: Dp,
    val horizontalMargin: Dp,
    val bottomMargin: Dp,
    val maxWidth: Dp,
    val radius: Dp
) {
    val totalHeight: Dp get() = miniHeight + dividerHeight + tabsHeight + gap
}

/** Fixed Option A geometry: mini player + wave + divider + tabs, or only the tabs row without media. */
internal fun unifiedDockGeometry(hasTrack: Boolean): UnifiedDockGeometry = UnifiedDockGeometry(
    hasTrack = hasTrack,
    miniHeight = if (hasTrack) UnifiedDockMiniHeight else 0.dp,
    dividerHeight = if (hasTrack) 1.dp else 0.dp,
    tabsHeight = UnifiedDockTabsHeight,
    gap = 0.dp,
    horizontalMargin = UnifiedDockHorizontalMargin,
    bottomMargin = UnifiedDockBottomMargin,
    maxWidth = UnifiedDockMaxWidth,
    radius = UnifiedDockShapeDp
)

/** Dock surface follows the active page context; root tabs only take a 6% now-playing tint when dynamic colors are on. */
internal fun unifiedDockSurface(
    context: Tones,
    music: Tones,
    rootContext: Boolean,
    hasTrack: Boolean,
    dynamicColors: Boolean = dynamicColorsActive
): Color = if (rootContext && dynamicColors && hasTrack) {
    lerp(context.surfaceHigh, music.accent, .06f)
} else context.surfaceHigh

/** Active-tab pigment follows the playing cover on root tabs, instead of staying brand blue. */
internal fun unifiedDockNavigationContext(
    context: Tones,
    music: Tones,
    rootContext: Boolean,
    hasTrack: Boolean,
    dynamicColors: Boolean = dynamicColorsActive
): Tones = if (rootContext && dynamicColors && hasTrack) music else context

internal data class UnifiedDockPlayColors(val background: Color, val tint: Color, val retry: Boolean)

internal fun unifiedDockPlayColors(failed: Boolean, music: Tones, light: Boolean = isAppLightTheme): UnifiedDockPlayColors =
    if (failed) UnifiedDockPlayColors(
        background = if (light) Color(0xFFFDECEB) else Color(0xFF411B1B),
        tint = if (light) Color(0xFFB3261E) else Color(0xFFF2B8B5),
        retry = true
    ) else UnifiedDockPlayColors(
        background = FloatingTokens.primaryControl(music),
        tint = music.onAccent,
        retry = false
    )

/** Beside navigation keeps the slot constant; the unified dock never reserves a bubble slot. */
private fun unifiedDockShift(direction: LayoutDirection, bubblePx: Float, gapPx: Float): Float =
    miniNavigationShift(0f, bubblePx, gapPx, beside = false, layoutDirection = direction)

/**
 * Fixed continuous bottom capsule (Option A): mini player + progress wave + divider + four tabs.
 * The dock never collapses into a bubble while scrolling.
 */
@Composable
private fun UnifiedBottomDock(
    model: MusicModel,
    playback: Playback,
    context: Tones,
    music: Tones,
    rootContext: Boolean,
    visibleTab: Int,
    hasTrack: Boolean,
    interactive: Boolean,
    navigationOpacity: State<Float>,
    pState: State<Float>,
    onSelectTab: (Int) -> Unit,
    onOpenPlayer: () -> Unit,
    gesture: Modifier,
    artworkShared: Boolean,
    onPanelBounds: (Rect) -> Unit,
    onCoverBounds: (Rect) -> Unit,
    onTitleBounds: (Rect) -> Unit,
    onPrimaryBounds: (Rect) -> Unit,
    sharedControl: Boolean,
    navigationWidthPx: Int,
    navigationModifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(UnifiedDockShapeDp)
    val geometry = unifiedDockGeometry(hasTrack)
    val continuity = LocalSurfaceContinuity.current
    val reduced = MotionSystem.reducedMotion()
    val dockSurface = unifiedDockSurface(context, music, rootContext, hasTrack)
    val borderColor = if (context.surface.luminance() < .5f) Color.White.copy(alpha = .14f)
        else context.ink.copy(alpha = .08f)
    val direction = LocalLayoutDirection.current
    val contentShift = unifiedDockShift(direction, with(LocalDensity.current) { 56.dp.toPx() }, with(LocalDensity.current) { 8.dp.toPx() })
    Box(
        Modifier.fillMaxWidth().padding(horizontal = geometry.horizontalMargin).padding(bottom = geometry.bottomMargin)
            .testTag("unified-bottom-dock"),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = geometry.maxWidth)
                .shadow(8.dp, shape)
                .clip(shape)
                .tonalTranslucency(dockSurface, dockSurface,
                    if (continuity.enabled) MiniTranslucency else 1f, tonalVeil = !continuity.floatingGlass)
                .border(1.dp, borderColor, shape)
        ) {
            AnimatedVisibility(
                visible = hasTrack,
                enter = if (reduced) fadeIn(snap())
                    else fadeIn(tween(280)) + expandVertically(MotionSystem.spatialSpec()),
                exit = if (reduced) fadeOut(snap())
                    else fadeOut(tween(150)) + shrinkVertically(MotionSystem.spatialSpec())
            ) {
                if (playback.queue.isNotEmpty()) {
                    val controlBase = lerp(dockSurface, context.ink, if (context.surface.luminance() > .5f) .06f else .10f)
                    val dockTones = Tones(
                        surface = dockSurface,
                        container = controlBase,
                        ink = context.ink,
                        accent = music.accent,
                        onAccent = music.onAccent,
                        surfaceMid = context.surfaceMid,
                        surfaceHigh = context.surfaceHigh,
                        inkSecondary = context.inkSecondary,
                        inkMuted = context.inkMuted,
                        accentSoft = context.accentSoft,
                        accentText = context.accentText
                    )
                    MiniPlayer(
                        model = model,
                        playback = playback,
                        colors = dockTones,
                        expand = onOpenPlayer,
                        modifier = gesture,
                        progress = pState,
                        sharedArtwork = artworkShared,
                        panelBounds = onPanelBounds,
                        coverBounds = onCoverBounds,
                        titleBounds = onTitleBounds,
                        primaryBounds = onPrimaryBounds,
                        sharedPrimary = sharedControl
                    )
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(geometry.dividerHeight)
                            .background(context.borderSubtle)
                    )
                }
            }
            UnifiedNavigationRow(
                selected = visibleTab,
                context = unifiedDockNavigationContext(context, music, rootContext, hasTrack),
                enabled = interactive,
                navigationWidthPx = navigationWidthPx,
                modifier = navigationModifier.graphicsLayer { translationX = contentShift },
                onSelect = onSelectTab
            )
        }
    }
}

@Composable
private fun UnifiedNavigationRow(
    selected: Int,
    context: Tones,
    enabled: Boolean,
    navigationWidthPx: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reduced = MotionSystem.reducedMotion()
    val labels = tabs.map { stringResource(it) }
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    val isDragging = dragIndex != null
    val activeIndex = dragIndex ?: selected
    val latestSelected by rememberUpdatedState(selected)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()
    val pillShape = RoundedCornerShape(UnifiedDockTabPillDp)
    BoxWithConstraints(
        modifier.fillMaxWidth().height(UnifiedDockTabsHeight).padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag("floating-navigation").selectableGroup()
    ) {
        val slotWidth = maxWidth / labels.size
        val starts = List(labels.size + 1) { index -> slotWidth * index }
        val pillOffset = remember {
            androidx.compose.animation.core.Animatable(with(density) { starts[selected].toPx() })
        }
        LaunchedEffect(selected, slotWidth, isDragging, navigationWidthPx) {
            if (!isDragging) {
                val target = with(density) { starts[selected].toPx() }
                if (reduced) pillOffset.snapTo(target)
                else pillOffset.animateTo(target, MotionSystem.spatialSpec())
            }
        }
        Box(
            Modifier.fillMaxSize().pointerInput(enabled, rtl, slotWidth, reduced) {
                if (!enabled) return@pointerInput
                val slotPx = with(density) { slotWidth.toPx() }
                fun updateDrag(position: Float, haptic: Boolean) {
                    val fromStart = (if (rtl) size.width - position else position).coerceIn(0f, size.width.toFloat())
                    val index = (fromStart / slotPx).toInt().coerceIn(0, labels.lastIndex)
                    if (haptic && index != dragIndex) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    dragIndex = index
                    val clamped = (fromStart - slotPx / 2f).coerceIn(0f, (size.width - slotPx).coerceAtLeast(0f))
                    scope.launch { pillOffset.snapTo(clamped) }
                }
                fun settleTo(targetIndex: Int) {
                    val targetPx = with(density) { starts[targetIndex].toPx() }
                    scope.launch {
                        if (reduced) pillOffset.snapTo(targetPx)
                        else pillOffset.animateTo(targetPx, MotionSystem.spatialSpec())
                    }
                }
                detectHorizontalDragGestures(
                    onDragStart = { updateDrag(it.x, haptic = false) },
                    onDragEnd = {
                        val target = dragIndex ?: latestSelected
                        dragIndex = null
                        if (target != latestSelected) latestOnSelect(target)
                        settleTo(target)
                    },
                    onDragCancel = {
                        dragIndex = null
                        settleTo(latestSelected)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        updateDrag(change.position.x, haptic = true)
                    }
                )
            }
        ) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
                Box(
                    Modifier.offset { IntOffset(pillOffset.value.roundToInt(), 0) }
                        .width(slotWidth)
                        .fillMaxHeight()
                        .padding(horizontal = 2.dp)
                        .clip(pillShape)
                        .background(context.accentSoft, pillShape)
                        .then(if (isHighContrast) Modifier.border(1.5.dp, context.ink, pillShape) else Modifier)
                )
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                labels.forEachIndexed { index, label ->
                    val isSelected = index == activeIndex
                    val tint = if (isSelected) context.accentText else context.inkSecondary
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clip(pillShape)
                            .selectable(index == selected, enabled = enabled, role = Role.Tab, onClick = {
                                if (index != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(index)
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                if (isSelected) tabIconsSelected[index] else tabIconsOutlined[index],
                                null,
                                Modifier.size(20.dp),
                                tint
                            )
                            Text(
                                label,
                                color = tint,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ).capFontScale(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}


package com.wave.music

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Layout coverage gate. The five main screens are rendered at the widths phones ship, at three
 * text scales and in both directions — 175 combinations — and each one is checked for the three
 * failures a phone actually hits:
 *
 *  - content pushed outside the window on the horizontal axis,
 *  - a control smaller than a finger (40 dp, Material's floor),
 *  - two controls landing on top of each other.
 *
 * A fourth check catches a screen that mounted but drew almost nothing. The gate also runs a
 * deliberately broken screen and requires the checks to flag it, so a harness that stopped
 * measuring cannot pass as green.
 *
 * The frame is a fixed-size Box and `LocalConfiguration` is overridden to match, because the
 * screens read their width from `LocalConfiguration.screenWidthDp`; `LocalDensity` carries the
 * device density so insets, sp and dp scale together. Run it on an emulator resized larger than
 * the widest frame; the failures are also written to `files/coverage/report.txt`.
 */
class LayoutCoverageTest {
    @get:Rule(order = 0) val offline = OfflineCatalogRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val widths = listOf(320, 360, 384, 411, 432, 448, 480)
    private val screens = listOf("home", "library", "settings", "sources", "updater")

    /** The system default, the accessibility step, and the maximum the platform allows. */
    private val scales = listOf(1f, 1.5f, 2f)

    private data class Combo(
        val screen: String,
        val width: Int,
        val fontScale: Float,
        val rtl: Boolean
    )

    @Test fun everyPhoneWidthSurvivesBothDirectionsAndLargeText() {
        val activity = compose.activity
        val model = compose.runOnUiThread {
            ViewModelProvider(activity, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MusicModel(activity.application, AdversarialCatalog) as T
            })[MusicModel::class.java]
        }
        val density = activity.resources.displayMetrics.density
        val ptBr = Locale.forLanguageTag("pt-BR")
        val arabic = Locale.forLanguageTag("ar")
        val baseLtr = Configuration(activity.resources.configuration).apply {
            setLocale(ptBr)
            setLayoutDirection(ptBr)
        }
        val baseRtl = Configuration(activity.resources.configuration).apply {
            setLocale(arabic)
            setLayoutDirection(arabic)
        }
        val combo = mutableStateOf(Combo("home", widths.first(), 1f, false))

        compose.setContent {
            val current by combo
            val height = (current.width * 2.17f).toInt()
            val base = if (current.rtl) baseRtl else baseLtr
            val cfg = remember(current) {
                Configuration(base).apply {
                    screenWidthDp = current.width
                    screenHeightDp = height
                }
            }
            CompositionLocalProvider(
                LocalConfiguration provides cfg,
                LocalDensity provides Density(density, current.fontScale),
                LocalLayoutDirection provides if (current.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalActivityResultRegistryOwner provides activity,
                LocalOnBackPressedDispatcherOwner provides activity
            ) {
                WaveTheme(mode = ThemeMode.Light) {
                    Box(Modifier.size(current.width.dp, height.dp).testTag("sweep-frame")) {
                        when (current.screen) {
                            "home" -> Home(open = {}, play = {}, catalog = AdversarialCatalog)
                            "library" -> {
                                val playback by model.playback.collectAsStateWithLifecycle()
                                Library(model, playback, emptySet(), {})
                            }
                            "settings" -> AppLanguages.Settings(
                                activity = activity,
                                back = {},
                                signedIn = false,
                                signIn = {},
                                signOut = {},
                                market = "BR",
                                selectMarket = {},
                                model = model
                            )
                            "sources" -> AudioSourcesScreen(
                                model = model,
                                back = {},
                                openLocalFiles = {},
                                openYouTubeMusicSource = {},
                                openMuzoData = {}
                            )
                            "updater" -> UpdaterScreen(back = {})
                            "deliberately-broken" -> DeliberatelyBrokenScreen()
                        }
                    }
                }
            }
        }

        val report = StringBuilder()
        var checked = 0
        for (screen in screens) {
            for (width in widths) {
                for (scale in scales) {
                    for (rtl in listOf(false, true)) {
                        // Both directions at the default and the maximum scale: the ends are what
                        // break, and this keeps the run inside half a minute.
                        if (rtl && scale == 1.5f) continue
                        val current = Combo(screen, width, scale, rtl)
                        compose.runOnUiThread { combo.value = current }
                        compose.waitForIdle()
                        val problems = check(current, density, activity)
                        checked++
                        if (problems.isNotEmpty()) {
                            report.appendLine("${screen} ${width}dp ${scale}x ${if (rtl) "rtl" else "ltr"}")
                            problems.forEach { report.appendLine("  - $it") }
                        }
                    }
                }
            }
        }

        // The harness proves itself: a screen built to break every rule must be reported.
        compose.runOnUiThread { combo.value = Combo("deliberately-broken", 320, 1f, false) }
        compose.waitForIdle()
        val selfCheck = check(Combo("deliberately-broken", 320, 1f, false), density, activity, minNodes = 0)
        selfCheck.forEach { report.appendLine("auto-verificação: $it") }
        val violations = report.lines().count { it.startsWith("  - ") }
        val out = File(activity.getExternalFilesDir(null), "coverage").apply { mkdirs() }
        File(out, "report.txt").writeText("combinations=$checked violations=$violations\n\n$report")

        assertTrue(
            "a varredura não detectou a tela deliberadamente quebrada; o portão não está medindo nada",
            selfCheck.any { it.startsWith("fora da moldura") } &&
                selfCheck.any { it.startsWith("alvo de toque baixo") } &&
                selfCheck.any { it.startsWith("controles sobrepostos") }
        )
        assertTrue("quebras de layout nas combinações reais:\n$report", violations == 0)
    }

    /**
     * One child wider than the window, one control below the finger minimum, and two controls on
     * the same pixels. If the checks stop seeing any of these, the gate is decoration.
     */
    @Composable
    private fun DeliberatelyBrokenScreen() {
        // requiredSize, not size: the parent's constraints would otherwise cap the child and there
        // would be nothing to overflow.
        Box(Modifier.requiredSize(600.dp, 40.dp).background(Color.Red).testTag("broken-wide"))
        Box(
            Modifier.offset(x = 8.dp, y = 80.dp).size(30.dp).background(Color.Blue)
                .clickable {}.testTag("broken-small")
        )
        Box(
            Modifier.offset(x = 8.dp, y = 140.dp).size(60.dp).background(Color.Green)
                .clickable {}.testTag("broken-overlap-a")
        )
        Box(
            Modifier.offset(x = 20.dp, y = 150.dp).size(60.dp).background(Color.Magenta)
                .clickable {}.testTag("broken-overlap-b")
        )
    }

    private fun check(
        combo: Combo,
        density: Float,
        activity: ComponentActivity,
        minNodes: Int = 12
    ): List<String> {
        val frame = compose.onNodeWithTag("sweep-frame").fetchSemanticsNode().boundsInRoot
        val all = compose.onAllNodes(SemanticsMatcher("qualquer nó") { true }, useUnmergedTree = true)
            .fetchSemanticsNodes()
        val problems = mutableListOf<String>()
        val minTarget = 40f * density
        val interactive = mutableListOf<Pair<String, androidx.compose.ui.geometry.Rect>>()
        for (node in all) {
            val bounds = node.boundsInRoot
            if (bounds.width <= 0f || bounds.height <= 0f) continue
            // A node inside a scroll container may sit beyond the viewport: the container clips
            // it, and the peek is the affordance, not a defect.
            val inScroller = generateSequence(node.parent) { it.parent }
                .any { hasScrollAction().matches(it) }
            val label = describe(node)
            if (!inScroller && (bounds.left < frame.left - 1f || bounds.right > frame.right + 1f)) {
                problems += "fora da moldura: $label (${bounds.left.toInt()}..${bounds.right.toInt()}, " +
                    "moldura ${frame.left.toInt()}..${frame.right.toInt()})"
            }
            if (hasClickAction().matches(node) && !inScroller) {
                if (bounds.height < minTarget) {
                    problems += "alvo de toque baixo: $label (${bounds.height.toInt()}px, " +
                        "mínimo ${minTarget.toInt()}px)"
                }
                interactive += label to bounds
            }
        }
        if (all.size < minNodes) problems += "tela quase vazia: ${all.size} nós"
        for (i in interactive.indices) {
            for (j in i + 1 until interactive.size) {
                val (nameA, a) = interactive[i]
                val (nameB, b) = interactive[j]
                val overlapX = minOf(a.right, b.right) - maxOf(a.left, b.left)
                val overlapY = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                if (overlapX > 2f * density && overlapY > 2f * density) {
                    problems += "controles sobrepostos: $nameA × $nameB"
                }
            }
        }
        // The top bar is the one thing that must be on screen before any scrolling.
        val anchor = when (combo.screen) {
            "home" -> activity.getString(R.string.home_overline)
            "updater" -> activity.getString(R.string.updater_title)
            "library" -> activity.getString(R.string.search_in_library)
            else -> activity.getString(R.string.back)
        }
        val found = all.any { node ->
            val texts = if (node.config.contains(SemanticsProperties.Text)) {
                node.config[SemanticsProperties.Text].map { it.text }
            } else emptyList()
            val descriptions = if (node.config.contains(SemanticsProperties.ContentDescription)) {
                node.config[SemanticsProperties.ContentDescription]
            } else emptyList()
            (texts + descriptions).any { it.equals(anchor, ignoreCase = true) }
        }
        if (!found) problems += "cabeçalho ausente: “$anchor”"
        if (combo.screen == "library" && all.none { hasSetTextAction().matches(it) }) {
            problems += "campo de busca da Library não renderizou"
        }
        return problems
    }

    private fun describe(node: SemanticsNode): String {
        val config = node.config
        val text = if (config.contains(SemanticsProperties.Text)) {
            config[SemanticsProperties.Text].joinToString(" ") { it.text }
        } else null
        val description = if (config.contains(SemanticsProperties.ContentDescription)) {
            config[SemanticsProperties.ContentDescription].joinToString(" ")
        } else null
        val tag = if (config.contains(SemanticsProperties.TestTag)) config[SemanticsProperties.TestTag] else null
        return (text ?: description ?: tag ?: "nó sem rótulo").take(48).replace("\n", " ")
    }
}
